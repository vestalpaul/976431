package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudySet
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnostic
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalOptions
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

data class StudyWorkspaceState(
    val studySets: List<StudySet> = ToSStudyCatalog.builtInStudySets(),
    val activeStudySetId: String = ToSStudyCatalog.DEFAULT_SWING_SET_ID,
    val activeStudies: List<StudyInstance> = ToSStudyCatalog.defaultSwingStudies(),
    val customScripts: List<CustomThinkScriptStudy> = emptyList(),
    val customValidationsById: Map<String, ThinkScriptValidationResult> = emptyMap(),
    val activeLowerPaneCount: Int = ToSStudyCatalog.defaultSwingStudies()
        .count { it.enabled && it.pane == StudyPane.LOWER }
)

data class StudyWorkspaceUiModel(
    val studySets: List<StudySet>,
    val activeStudySetId: String,
    val activeStudies: List<StudyInstance>,
    val isIntradayTimeframe: Boolean,
    val customScripts: List<CustomThinkScriptStudy> = emptyList(),
    val customValidationsById: Map<String, ThinkScriptValidationResult> = emptyMap(),
    val customScriptDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>> = emptyMap(),
    val customLowerPaneCapWarning: String? = null,
    val activeLowerPaneCount: Int = activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
)

sealed interface StudyWorkspaceAction {
    data class SelectStudySet(val setId: String) : StudyWorkspaceAction
    data object SaveCurrentStudySet : StudyWorkspaceAction
    data class SaveStudySetAs(val name: String) : StudyWorkspaceAction
    data class DeleteStudySet(val setId: String) : StudyWorkspaceAction
    data object ResetStudySets : StudyWorkspaceAction
    data class AddStudy(val type: StudyType) : StudyWorkspaceAction
    data class ToggleStudyEnabled(val instanceId: String) : StudyWorkspaceAction
    data class UpdateStudy(val instance: StudyInstance) : StudyWorkspaceAction
    data class RemoveStudy(val instanceId: String) : StudyWorkspaceAction
    data class SaveCustomScript(val study: CustomThinkScriptStudy) : StudyWorkspaceAction
    data class ToggleCustomScriptEnabled(val studyId: String) : StudyWorkspaceAction
    data class UpdateCustomScriptInputs(val studyId: String, val overrides: Map<String, String>) : StudyWorkspaceAction
    data class DeleteCustomScript(val studyId: String) : StudyWorkspaceAction
    data class ImportCustomScript(
        val name: String,
        val sourceCode: String,
        val onValidationResult: (ThinkScriptValidationResult) -> Unit
    ) : StudyWorkspaceAction

    data class ShowMessage(val message: String) : StudyWorkspaceAction
}

/**
 * Coordinates ThinkorSwim built-in study sets, custom thinkScript studies, off-main-thread cached
 * script validation, and the combined 3-lower-subgraph pane limit for chart study management.
 */
class StudyWorkspaceManager internal constructor(
    private val preferences: AppPreferencesDataStore,
    private val customThinkScriptRepository: CustomThinkScriptRepository? = null,
    private val thinkScriptEvaluator: ThinkScriptEvaluator = ThinkScriptEvaluator(),
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {
    @Inject
    constructor(
        preferences: AppPreferencesDataStore,
        customThinkScriptRepository: CustomThinkScriptRepository,
        thinkScriptEvaluator: ThinkScriptEvaluator
    ) : this(
        preferences = preferences,
        customThinkScriptRepository = customThinkScriptRepository as CustomThinkScriptRepository?,
        thinkScriptEvaluator = thinkScriptEvaluator,
        nowEpochMsProvider = System::currentTimeMillis,
        defaultDispatcher = Dispatchers.Default
    )

    private data class ValidationCacheKey(
        val id: String,
        val sourceCode: String
    )

    private val studySetsJsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    private val validationCache = ConcurrentHashMap<ValidationCacheKey, ThinkScriptValidationResult>()
    private val _state = MutableStateFlow(StudyWorkspaceState())
    val state: StateFlow<StudyWorkspaceState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 32)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    private var activeScope: CoroutineScope? = null
    private var studySetsJob: Job? = null
    private var customScriptsJob: Job? = null

    fun start(scope: CoroutineScope) {
        val customActive = customThinkScriptRepository == null || customScriptsJob?.isActive == true
        if (activeScope === scope && studySetsJob?.isActive == true && customActive) {
            return
        }
        studySetsJob?.cancel()
        customScriptsJob?.cancel()
        activeScope = scope
        observeStudySets(scope)
        observeCustomThinkScriptStudies(scope)
    }

    fun validateThinkScript(sourceCode: String): ThinkScriptValidationResult =
        thinkScriptEvaluator.validate(sourceCode, CHART_THINK_SCRIPT_OPTIONS)

    fun handleAction(action: StudyWorkspaceAction) {
        when (action) {
            is StudyWorkspaceAction.SelectStudySet -> selectStudySet(action.setId)
            StudyWorkspaceAction.SaveCurrentStudySet -> saveCurrentStudySet()
            is StudyWorkspaceAction.SaveStudySetAs -> saveStudySetAs(action.name)
            is StudyWorkspaceAction.DeleteStudySet -> deleteStudySet(action.setId)
            StudyWorkspaceAction.ResetStudySets -> resetStudySetsToDefaults()
            is StudyWorkspaceAction.AddStudy -> addStudy(action.type)
            is StudyWorkspaceAction.ToggleStudyEnabled -> toggleStudyEnabled(action.instanceId)
            is StudyWorkspaceAction.UpdateStudy -> updateStudyInstance(action.instance)
            is StudyWorkspaceAction.RemoveStudy -> removeStudy(action.instanceId)
            is StudyWorkspaceAction.SaveCustomScript -> saveCustomThinkScriptStudy(action.study)
            is StudyWorkspaceAction.ToggleCustomScriptEnabled -> toggleCustomThinkScriptStudy(action.studyId)
            is StudyWorkspaceAction.UpdateCustomScriptInputs ->
                updateCustomThinkScriptInputs(action.studyId, action.overrides)
            is StudyWorkspaceAction.DeleteCustomScript -> deleteCustomThinkScriptStudy(action.studyId)
            is StudyWorkspaceAction.ImportCustomScript ->
                importCustomThinkScript(action.name, action.sourceCode, action.onValidationResult)
            is StudyWorkspaceAction.ShowMessage -> postMessage(action.message)
        }
    }

    private fun observeStudySets(scope: CoroutineScope) {
        studySetsJob = scope.launch {
            combine(
                preferences.customStudySetsJson,
                preferences.activeStudySetId
            ) { customJson, activeId ->
                customJson to activeId
            }.collect { (customJson, activeId) ->
                val builtIns = ToSStudyCatalog.builtInStudySets()
                val parsed = if (customJson.isNullOrBlank()) {
                    emptyList()
                } else {
                    runCatching {
                        studySetsJsonCodec.decodeFromString(
                            ListSerializer(StudySet.serializer()),
                            customJson
                        )
                    }.getOrDefault(emptyList())
                }
                val parsedById = parsed.associateBy { it.id }
                val mergedBuiltIns = builtIns.map { preset ->
                    parsedById[preset.id]?.copy(isBuiltIn = true, name = preset.name) ?: preset
                }
                val builtInIds = builtIns.mapTo(HashSet()) { it.id }
                val customOnly = parsed.filter { it.id !in builtInIds }.map { it.copy(isBuiltIn = false) }
                val mergedSets = mergedBuiltIns + customOnly
                val resolvedActive = mergedSets.firstOrNull { it.id == activeId } ?: mergedSets.first()

                _state.update { latest ->
                    val customLower = enabledCustomLowerCount(latest)
                    val remainingSlots = (MAX_LOWER_PANES - customLower).coerceAtLeast(0)
                    val cappedStudies = ToSStudyCatalog.enforceLowerPaneCap(
                        studies = resolvedActive.studies,
                        maxLowerPanes = remainingSlots
                    )
                    latest.copy(
                        studySets = mergedSets,
                        activeStudySetId = resolvedActive.id,
                        activeStudies = cappedStudies,
                        activeLowerPaneCount = computeActiveLowerPaneCount(
                            activeStudies = cappedStudies,
                            customScripts = latest.customScripts,
                            validationsById = latest.customValidationsById
                        )
                    )
                }
            }
        }
    }

    private fun observeCustomThinkScriptStudies(scope: CoroutineScope) {
        val repo = customThinkScriptRepository ?: return
        customScriptsJob = scope.launch {
            repo.studies.collectLatest { scripts ->
                val validationsById = resolveValidationsForScripts(scripts)
                _state.update { latest ->
                    latest.copy(
                        customScripts = scripts,
                        customValidationsById = validationsById,
                        activeLowerPaneCount = computeActiveLowerPaneCount(
                            activeStudies = latest.activeStudies,
                            customScripts = scripts,
                            validationsById = validationsById
                        )
                    )
                }
            }
        }
    }

    private suspend fun resolveValidationsForScripts(
        scripts: List<CustomThinkScriptStudy>
    ): Map<String, ThinkScriptValidationResult> {
        if (scripts.isEmpty()) {
            validationCache.clear()
            return emptyMap()
        }
        val activeKeys = scripts.mapTo(HashSet(scripts.size)) {
            ValidationCacheKey(it.id, it.sourceCode)
        }
        val uncached = scripts.filter {
            !validationCache.containsKey(ValidationCacheKey(it.id, it.sourceCode))
        }
        val computed = if (uncached.isEmpty()) {
            emptyMap()
        } else {
            withContext(defaultDispatcher) {
                uncached.associate { script ->
                    ValidationCacheKey(script.id, script.sourceCode) to
                        validateThinkScript(script.sourceCode)
                }
            }
        }
        validationCache.keys.retainAll(activeKeys)
        validationCache.putAll(computed)
        return scripts.associate { script ->
            val key = ValidationCacheKey(script.id, script.sourceCode)
            val result = validationCache[key] ?: computed[key]
                ?: withContext(defaultDispatcher) { validateThinkScript(script.sourceCode) }.also {
                    validationCache[key] = it
                }
            script.id to result
        }
    }

    private fun selectStudySet(setId: String) {
        val cur = _state.value
        val targetSet = cur.studySets.firstOrNull { it.id == setId } ?: return
        val customLower = enabledCustomLowerCount(cur)
        val remainingSlots = (MAX_LOWER_PANES - customLower).coerceAtLeast(0)
        val capped = ToSStudyCatalog.enforceLowerPaneCap(targetSet.studies, remainingSlots)
        val requestedLowerCount = targetSet.studies.count { it.enabled && it.pane == StudyPane.LOWER }
        val cappedLowerCount = capped.count { it.enabled && it.pane == StudyPane.LOWER }
        if (cappedLowerCount < requestedLowerCount) {
            postMessage(
                "Maximum $MAX_LOWER_PANES lower subgraph panes allowed; extra lower studies disabled."
            )
        }
        _state.update { latest ->
            val latestCustomLower = enabledCustomLowerCount(latest)
            val latestRemaining = (MAX_LOWER_PANES - latestCustomLower).coerceAtLeast(0)
            val latestCapped = ToSStudyCatalog.enforceLowerPaneCap(targetSet.studies, latestRemaining)
            latest.copy(
                activeStudySetId = targetSet.id,
                activeStudies = latestCapped,
                activeLowerPaneCount = computeActiveLowerPaneCount(
                    activeStudies = latestCapped,
                    customScripts = latest.customScripts,
                    validationsById = latest.customValidationsById
                )
            )
        }
        launchOnScope {
            preferences.setActiveStudySetId(targetSet.id)
        }
    }

    private fun saveCurrentStudySet() {
        val cur = _state.value
        val activeId = cur.activeStudySetId
        val activeSet = cur.studySets.firstOrNull { it.id == activeId } ?: return
        val updatedSet = activeSet.copy(studies = cur.activeStudies)
        val updatedSets = cur.studySets.map { if (it.id == activeId) updatedSet else it }
        _state.update { it.copy(studySets = updatedSets) }
        persistCustomStudySets(updatedSets, activeId)
        postMessage("Saved study set \"${updatedSet.name}\".")
    }

    private fun saveStudySetAs(name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val cur = _state.value
        val baseId = "custom_${nowEpochMsProvider()}"
        var newId = baseId
        var suffix = 1
        while (cur.studySets.any { it.id == newId }) {
            newId = "${baseId}_${suffix++}"
        }
        val newSet = StudySet(
            id = newId,
            name = cleanName,
            isBuiltIn = false,
            studies = cur.activeStudies
        )
        val updatedSets = cur.studySets + newSet
        _state.update {
            it.copy(
                studySets = updatedSets,
                activeStudySetId = newId
            )
        }
        persistCustomStudySets(updatedSets, newId)
        postMessage("Saved new study set \"$cleanName\".")
    }

    private fun deleteStudySet(setId: String) {
        val cur = _state.value
        val target = cur.studySets.firstOrNull { it.id == setId } ?: return
        if (target.isBuiltIn) {
            postMessage("Built-in presets cannot be deleted. Use Reset to restore defaults.")
            return
        }
        val remaining = cur.studySets.filterNot { it.id == setId }
        val nextActive = if (cur.activeStudySetId == setId) {
            remaining.firstOrNull { it.id == ToSStudyCatalog.DEFAULT_SWING_SET_ID } ?: remaining.first()
        } else {
            remaining.firstOrNull { it.id == cur.activeStudySetId } ?: remaining.first()
        }
        val customLower = enabledCustomLowerCount(cur)
        val remainingSlots = (MAX_LOWER_PANES - customLower).coerceAtLeast(0)
        val capped = ToSStudyCatalog.enforceLowerPaneCap(nextActive.studies, remainingSlots)
        if (capped.count { it.enabled && it.pane == StudyPane.LOWER } <
            nextActive.studies.count { it.enabled && it.pane == StudyPane.LOWER }
        ) {
            postMessage(
                "Maximum $MAX_LOWER_PANES lower subgraph panes allowed; extra lower studies disabled."
            )
        }
        _state.update { latest ->
            val latestCustomLower = enabledCustomLowerCount(latest)
            val latestRemaining = (MAX_LOWER_PANES - latestCustomLower).coerceAtLeast(0)
            val latestCapped = ToSStudyCatalog.enforceLowerPaneCap(nextActive.studies, latestRemaining)
            latest.copy(
                studySets = remaining,
                activeStudySetId = nextActive.id,
                activeStudies = latestCapped,
                activeLowerPaneCount = computeActiveLowerPaneCount(
                    activeStudies = latestCapped,
                    customScripts = latest.customScripts,
                    validationsById = latest.customValidationsById
                )
            )
        }
        persistCustomStudySets(remaining, nextActive.id)
    }

    private fun resetStudySetsToDefaults() {
        val cur = _state.value
        val builtIns = ToSStudyCatalog.builtInStudySets()
        val defaultSet = builtIns.first()
        val customLower = enabledCustomLowerCount(cur)
        val remainingSlots = (MAX_LOWER_PANES - customLower).coerceAtLeast(0)
        val capped = ToSStudyCatalog.enforceLowerPaneCap(defaultSet.studies, remainingSlots)
        val truncatedLower = capped.count { it.enabled && it.pane == StudyPane.LOWER } <
            defaultSet.studies.count { it.enabled && it.pane == StudyPane.LOWER }
        _state.update { latest ->
            val latestCustomLower = enabledCustomLowerCount(latest)
            val latestRemaining = (MAX_LOWER_PANES - latestCustomLower).coerceAtLeast(0)
            val latestCapped = ToSStudyCatalog.enforceLowerPaneCap(defaultSet.studies, latestRemaining)
            latest.copy(
                studySets = builtIns,
                activeStudySetId = defaultSet.id,
                activeStudies = latestCapped,
                activeLowerPaneCount = computeActiveLowerPaneCount(
                    activeStudies = latestCapped,
                    customScripts = latest.customScripts,
                    validationsById = latest.customValidationsById
                )
            )
        }
        persistCustomStudySets(builtIns, defaultSet.id)
        if (truncatedLower) {
            postMessage(
                "Study sets reset to ThinkorSwim defaults. Maximum $MAX_LOWER_PANES lower subgraph panes allowed; extra lower studies disabled."
            )
        } else {
            postMessage("Study sets reset to ThinkorSwim defaults.")
        }
    }

    private fun addStudy(type: StudyType) {
        val meta = ToSStudyCatalog.metadataFor(type)
        val curState = _state.value
        val curStudies = curState.activeStudies
        if (meta.defaultPane == StudyPane.LOWER &&
            activeCombinedLowerPaneCount(curState) >= MAX_LOWER_PANES
        ) {
            postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
            return
        }
        val instanceId = "study_${type.name.lowercase(Locale.US)}_${nowEpochMsProvider()}_${curStudies.size}"
        val nextStudy = ToSStudyCatalog.createDefaultInstance(type = type, instanceId = instanceId)
        val remainingSlots = (MAX_LOWER_PANES - enabledCustomLowerCount(curState)).coerceAtLeast(0)
        val updatedStudies = ToSStudyCatalog.enforceLowerPaneCap(curStudies + nextStudy, remainingSlots)
        applyActiveStudiesMutation(updatedStudies)
    }

    private fun toggleStudyEnabled(instanceId: String) {
        val curState = _state.value
        val curStudies = curState.activeStudies
        val target = curStudies.firstOrNull { it.instanceId == instanceId } ?: return
        if (!target.enabled &&
            target.pane == StudyPane.LOWER &&
            activeCombinedLowerPaneCount(curState) >= MAX_LOWER_PANES
        ) {
            postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
            return
        }
        val remainingSlots = (MAX_LOWER_PANES - enabledCustomLowerCount(curState)).coerceAtLeast(0)
        val updatedStudies = ToSStudyCatalog.enforceLowerPaneCap(
            curStudies.map { if (it.instanceId == instanceId) it.copy(enabled = !it.enabled) else it },
            remainingSlots
        )
        applyActiveStudiesMutation(updatedStudies)
    }

    private fun updateStudyInstance(updated: StudyInstance) {
        val curState = _state.value
        val curStudies = curState.activeStudies
        if (curStudies.none { it.instanceId == updated.instanceId }) return
        val replaced = curStudies.map { if (it.instanceId == updated.instanceId) updated else it }
        val remainingSlots = (MAX_LOWER_PANES - enabledCustomLowerCount(curState)).coerceAtLeast(0)
        val capped = ToSStudyCatalog.enforceLowerPaneCap(replaced, remainingSlots)
        if (capped.count { it.enabled && it.pane == StudyPane.LOWER } <
            replaced.count { it.enabled && it.pane == StudyPane.LOWER }
        ) {
            postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
        }
        applyActiveStudiesMutation(capped)
    }

    private fun removeStudy(instanceId: String) {
        val curStudies = _state.value.activeStudies
        val updatedStudies = curStudies.filterNot { it.instanceId == instanceId }
        if (updatedStudies.size == curStudies.size) return
        applyActiveStudiesMutation(updatedStudies)
    }

    private fun saveCustomThinkScriptStudy(study: CustomThinkScriptStudy) {
        val repo = customThinkScriptRepository ?: return
        launchOnScope {
            repo.upsertStudy(study)
                .onSuccess { saved ->
                    postMessage("Saved script \"${saved.name}\".")
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to save custom script.")
                }
        }
    }

    private fun toggleCustomThinkScriptStudy(studyId: String) {
        val repo = customThinkScriptRepository ?: return
        val cur = _state.value
        val target = cur.customScripts.firstOrNull { it.id == studyId } ?: return
        if (!target.isEnabled) {
            val cachedValidation = cur.customValidationsById[studyId]
                ?: validationCache[ValidationCacheKey(target.id, target.sourceCode)]
            if (cachedValidation != null) {
                if (!cachedValidation.hasErrors &&
                    cachedValidation.placement == ThinkScriptPlacement.LOWER &&
                    activeCombinedLowerPaneCount(cur) >= MAX_LOWER_PANES
                ) {
                    postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
                    return
                }
            } else {
                launchOnScope {
                    val computed = withContext(defaultDispatcher) {
                        validateThinkScript(target.sourceCode)
                    }
                    validationCache[ValidationCacheKey(target.id, target.sourceCode)] = computed
                    if (!computed.hasErrors &&
                        computed.placement == ThinkScriptPlacement.LOWER &&
                        activeCombinedLowerPaneCount(_state.value) >= MAX_LOWER_PANES
                    ) {
                        postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
                        return@launchOnScope
                    }
                    repo.setStudyEnabled(studyId, true)
                        .onFailure { t ->
                            if (t is CancellationException) throw t
                            postMessage(t.message ?: "Unable to update custom script.")
                        }
                }
                return
            }
        }
        launchOnScope {
            repo.setStudyEnabled(studyId, !target.isEnabled)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to update custom script.")
                }
        }
    }

    private fun updateCustomThinkScriptInputs(studyId: String, overrides: Map<String, String>) {
        val repo = customThinkScriptRepository ?: return
        launchOnScope {
            repo.updateInputOverrides(studyId, overrides)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to update script inputs.")
                }
        }
    }

    private fun deleteCustomThinkScriptStudy(studyId: String) {
        val repo = customThinkScriptRepository ?: return
        launchOnScope {
            repo.deleteStudy(studyId)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to delete custom script.")
                }
        }
    }

    private fun importCustomThinkScript(
        name: String,
        sourceCode: String,
        onValidationResult: (ThinkScriptValidationResult) -> Unit
    ) {
        val scope = activeScope
        if (scope == null) {
            onValidationResult(validateThinkScript(sourceCode))
            return
        }
        scope.launch {
            val validation = withContext(defaultDispatcher) {
                validateThinkScript(sourceCode)
            }
            if (!validation.hasErrors) {
                val cur = _state.value
                val cleanName = name.trim().ifBlank { "Imported Script" }
                val lowerBlocked = validation.placement == ThinkScriptPlacement.LOWER &&
                    activeCombinedLowerPaneCount(cur) >= MAX_LOWER_PANES
                val nowMs = nowEpochMsProvider()
                val newStudy = CustomThinkScriptStudy(
                    id = "ts_${nowMs}_${cur.customScripts.size}",
                    name = cleanName,
                    sourceCode = sourceCode,
                    isEnabled = !lowerBlocked,
                    inputOverrides = emptyMap(),
                    updatedAtEpochMillis = nowMs
                )
                validationCache[ValidationCacheKey(newStudy.id, newStudy.sourceCode)] = validation
                customThinkScriptRepository?.let { repo ->
                    repo.upsertStudy(newStudy)
                        .onSuccess { saved ->
                            if (lowerBlocked) {
                                postMessage(
                                    "Imported \"${saved.name}\" disabled: maximum $MAX_LOWER_PANES lower subgraph panes active."
                                )
                            } else {
                                postMessage("Saved script \"${saved.name}\".")
                            }
                        }
                        .onFailure { t ->
                            if (t is CancellationException) throw t
                            postMessage(t.message ?: "Unable to save custom script.")
                        }
                }
            }
            onValidationResult(validation)
        }
    }

    private fun applyActiveStudiesMutation(updatedStudies: List<StudyInstance>) {
        val cur = _state.value
        val activeId = cur.activeStudySetId
        val updatedSets = cur.studySets.map { set ->
            if (set.id == activeId) set.copy(studies = updatedStudies) else set
        }
        _state.update { latest ->
            latest.copy(
                studySets = updatedSets,
                activeStudies = updatedStudies,
                activeLowerPaneCount = computeActiveLowerPaneCount(
                    activeStudies = updatedStudies,
                    customScripts = latest.customScripts,
                    validationsById = latest.customValidationsById
                )
            )
        }
        persistCustomStudySets(updatedSets, activeId)
    }

    private fun persistCustomStudySets(sets: List<StudySet>, activeSetId: String) {
        val defaultMap = ToSStudyCatalog.builtInStudySets().associateBy { it.id }
        val toPersist = sets.filter { set ->
            !set.isBuiltIn || defaultMap[set.id] != set
        }
        val encoded = runCatching {
            studySetsJsonCodec.encodeToString(ListSerializer(StudySet.serializer()), toPersist)
        }.getOrNull() ?: return
        launchOnScope {
            preferences.saveStudySets(customSetsJson = encoded, activeSetId = activeSetId)
        }
    }

    private fun enabledCustomLowerCount(state: StudyWorkspaceState): Int =
        state.customScripts.count { script ->
            val validation = state.customValidationsById[script.id]
            script.isEnabled &&
                validation != null &&
                !validation.hasErrors &&
                validation.placement == ThinkScriptPlacement.LOWER
        }

    private fun activeCombinedLowerPaneCount(state: StudyWorkspaceState): Int =
        computeActiveLowerPaneCount(
            activeStudies = state.activeStudies,
            customScripts = state.customScripts,
            validationsById = state.customValidationsById
        )

    private fun computeActiveLowerPaneCount(
        activeStudies: List<StudyInstance>,
        customScripts: List<CustomThinkScriptStudy>,
        validationsById: Map<String, ThinkScriptValidationResult>
    ): Int {
        val tosLower = activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
        val customLower = customScripts.count { script ->
            val validation = validationsById[script.id]
            script.isEnabled &&
                validation != null &&
                !validation.hasErrors &&
                validation.placement == ThinkScriptPlacement.LOWER
        }
        return tosLower + customLower
    }

    private fun postMessage(msg: String) {
        if (!_messages.tryEmit(msg)) {
            launchOnScope {
                _messages.emit(msg)
            }
        }
    }

    private fun launchOnScope(block: suspend CoroutineScope.() -> Unit) {
        activeScope?.launch(block = block)
    }

    companion object {
        const val MAX_LOWER_PANES = 3
        val CHART_THINK_SCRIPT_OPTIONS = ThinkScriptEvalOptions(allowLookAhead = true)
    }
}
