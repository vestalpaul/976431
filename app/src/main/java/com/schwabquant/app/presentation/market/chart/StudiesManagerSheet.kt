package com.schwabquant.app.presentation.market.chart

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.studies.StudyCategory
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyMetadata
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPlotStyle
import com.schwabquant.app.core.quant.studies.StudyPriceSource
import com.schwabquant.app.core.quant.studies.StudySet
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnostic
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnosticSeverity
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.roundToInt

private val STUDY_COLOR_SWATCHES = listOf(
    "#29B6F6",
    "#FFA726",
    "#AB47BC",
    "#EC407A",
    "#26A69A",
    "#EF5350",
    "#FFCA28",
    "#58A6FF",
    "#66BB6A",
    "#FFFFFF"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudiesManagerSheet(
    studySets: List<StudySet>,
    activeStudySetId: String,
    activeStudies: List<StudyInstance>,
    isIntradayTimeframe: Boolean,
    customScripts: List<CustomThinkScriptStudy> = emptyList(),
    customScriptDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>> = emptyMap(),
    customLowerPaneCapWarning: String? = null,
    onSelectStudySet: (String) -> Unit,
    onSaveCurrentSet: () -> Unit,
    onSaveStudySetAs: (String) -> Unit,
    onDeleteStudySet: (String) -> Unit,
    onResetStudySets: () -> Unit,
    onAddStudy: (StudyType) -> Unit,
    onToggleStudyEnabled: (String) -> Unit,
    onUpdateStudy: (StudyInstance) -> Unit,
    onRemoveStudy: (String) -> Unit,
    onValidateCustomScript: (String) -> ThinkScriptValidationResult = {
        ThinkScriptValidationResult(ThinkScriptPlacement.UPPER, false, emptyList(), emptyList())
    },
    onSaveCustomScript: (CustomThinkScriptStudy) -> Unit = {},
    onToggleCustomScriptEnabled: (String) -> Unit = {},
    onDeleteCustomScript: (String) -> Unit = {},
    onImportCustomScript: (String, String) -> ThinkScriptValidationResult = { _, src -> onValidateCustomScript(src) },
    onCustomScriptMessage: (String) -> Unit = {},
    onDismiss: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(0) } // 0 = Active, 1 = ToS (38), 2 = Scripts
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<StudyCategory?>(null) }
    var editingStudyId by remember { mutableStateOf<String?>(null) }
    var showSaveAsDialog by rememberSaveable { mutableStateOf(false) }

    var showCustomEditor by remember { mutableStateOf(false) }
    var editingCustomScript by remember { mutableStateOf<CustomThinkScriptStudy?>(null) }
    var importedDraftName by remember { mutableStateOf<String?>(null) }
    var importedDraftSource by remember { mutableStateOf<String?>(null) }
    var pendingExportScript by remember { mutableStateOf<CustomThinkScriptStudy?>(null) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val customValidations = remember(customScripts) {
        customScripts.associate { it.id to onValidateCustomScript(it.sourceCode) }
    }
    val activeLowerCount = remember(activeStudies, customScripts, customValidations) {
        val tosLower = activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
        val customLower = customScripts.count { s ->
            val valRes = customValidations[s.id]
            s.isEnabled && valRes != null && !valRes.hasErrors && valRes.placement == ThinkScriptPlacement.LOWER
        }
        tosLower + customLower
    }

    val importLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val readOutcome = withContext(Dispatchers.IO) {
                runCatching {
                    val fileName = resolveDisplayName(context, uri)
                    val maxBytes = ThinkScriptLimits.MAX_SOURCE_CHARS * 4
                    val bytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                        readBoundedBytes(stream, maxBytes)
                    } ?: throw IllegalStateException("Unable to open selected file.")
                    if (bytes.size > maxBytes) {
                        throw IllegalArgumentException(
                            "File exceeds ${ThinkScriptLimits.MAX_SOURCE_CHARS}-char script limit."
                        )
                    }
                    if (bytes.any { it == 0.toByte() }) {
                        throw IllegalArgumentException("Binary file rejected; select a UTF-8 .ts thinkScript file.")
                    }
                    val decoder = StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)
                    val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF")
                    if (decoded.length > ThinkScriptLimits.MAX_SOURCE_CHARS) {
                        throw IllegalArgumentException(
                            "Script exceeds ${ThinkScriptLimits.MAX_SOURCE_CHARS} character limit."
                        )
                    }
                    if (decoded.isBlank()) {
                        throw IllegalArgumentException("Selected .ts file is empty.")
                    }
                    fileName to decoded
                }
            }
            readOutcome
                .onSuccess { (displayName, source) ->
                    val validation = onImportCustomScript(displayName, source)
                    if (validation.hasErrors) {
                        editingCustomScript = null
                        importedDraftName = displayName
                        importedDraftSource = source
                        showCustomEditor = true
                        onCustomScriptMessage("Imported draft has syntax errors — review diagnostics in editor.")
                    } else {
                        selectedTab = 2
                    }
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    onCustomScriptMessage(t.message ?: "Failed to import .ts script.")
                }
        }
    }

    val exportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        val script = pendingExportScript
        pendingExportScript = null
        if (uri == null || script == null) return@rememberLauncherForActivityResult
        scope.launch {
            val writeResult = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(script.sourceCode.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } ?: throw IllegalStateException("Unable to open destination file.")
                }
            }
            writeResult
                .onSuccess {
                    onCustomScriptMessage("Exported \"${script.name}.ts\"")
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    onCustomScriptMessage(t.message ?: "Failed to export .ts script.")
                }
        }
    }

    val activeSet = remember(studySets, activeStudySetId) {
        studySets.firstOrNull { it.id == activeStudySetId }
    }
    val allCatalog = remember { ToSStudyCatalog.allMetadata() }
    val filteredCatalog = remember(allCatalog, searchQuery, selectedCategory) {
        val q = searchQuery.trim()
        allCatalog.filter { meta ->
            (selectedCategory == null || meta.category == selectedCategory) &&
                (q.isEmpty() ||
                    meta.displayName.contains(q, ignoreCase = true) ||
                    meta.shortName.contains(q, ignoreCase = true) ||
                    meta.type.name.contains(q, ignoreCase = true))
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "ThinkorSwim Studies & Sets",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    val enabledCustomCount = customScripts.count { it.isEnabled }
                    Text(
                        text = "${activeStudies.count { it.enabled } + enabledCustomCount} active • Lower Subgraphs: $activeLowerCount/3",
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = if (activeLowerCount >= 3) {
                            SchwabQuantTheme.colors.warning
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Done")
                }
            }

            // Study Sets Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(studySets, key = { it.id }) { set ->
                    FilterChip(
                        selected = set.id == activeStudySetId,
                        onClick = { onSelectStudySet(set.id) },
                        label = {
                            Text(
                                text = set.name,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    )
                }
            }

            // Study Set Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onSaveCurrentSet,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { showSaveAsDialog = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save As", maxLines = 1, softWrap = false)
                }
                if (activeSet != null && !activeSet.isBuiltIn) {
                    IconButton(onClick = { onDeleteStudySet(activeSet.id) }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete Study Set",
                            tint = SchwabQuantTheme.colors.loss
                        )
                    }
                }
                IconButton(onClick = onResetStudySets) {
                    Icon(
                        Icons.Filled.RestartAlt,
                        contentDescription = "Reset Study Sets to Defaults"
                    )
                }
            }

            // Active Studies vs Catalog vs Custom Scripts Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    label = {
                        Text(
                            text = "Active (${activeStudies.size})",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = {
                        Text(
                            text = "ToS (38)",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = selectedTab == 2,
                    onClick = { selectedTab = 2 },
                    label = {
                        Text(
                            text = "Scripts (${customScripts.size})",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            when (selectedTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 380.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (activeStudies.isEmpty()) {
                            item(key = "no_active_studies") {
                                Text(
                                    text = "No studies in this set. Switch to \"ToS (38)\" to add indicators.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            }
                        } else {
                            items(activeStudies, key = { it.instanceId }) { study ->
                                val meta = remember(study.type) { ToSStudyCatalog.metadataFor(study.type) }
                                ActiveStudyCard(
                                    study = study,
                                    meta = meta,
                                    isIntradayTimeframe = isIntradayTimeframe,
                                    lowerPaneCapReached = activeLowerCount >= 3,
                                    onToggle = { onToggleStudyEnabled(study.instanceId) },
                                    onEdit = { editingStudyId = study.instanceId },
                                    onDelete = { onRemoveStudy(study.instanceId) }
                                )
                            }
                        }
                    }
                }
                1 -> {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text("Search 38 ToS studies (e.g. RSI, Cloud, Squeeze, Profile)") },
                        leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { searchQuery = "" }) {
                                    Icon(Icons.Filled.Close, contentDescription = "Clear search")
                                }
                            }
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        item(key = "cat_all") {
                            FilterChip(
                                selected = selectedCategory == null,
                                onClick = { selectedCategory = null },
                                label = { Text("All (38)") }
                            )
                        }
                        items(StudyCategory.entries, key = { it.name }) { cat ->
                            FilterChip(
                                selected = selectedCategory == cat,
                                onClick = { selectedCategory = cat },
                                label = { Text(cat.displayTitle()) }
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 320.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(filteredCatalog, key = { it.type.name }) { meta ->
                            CatalogStudyRow(
                                meta = meta,
                                lowerPaneCapReached = meta.defaultPane == StudyPane.LOWER && activeLowerCount >= 3,
                                onAdd = {
                                    onAddStudy(meta.type)
                                    selectedTab = 0
                                }
                            )
                        }
                    }
                }
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = {
                                editingCustomScript = null
                                importedDraftName = null
                                importedDraftSource = null
                                showCustomEditor = true
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("New Script", maxLines = 1, softWrap = false)
                        }
                        OutlinedButton(
                            onClick = {
                                importLauncher.launch(
                                    arrayOf("text/*", "application/octet-stream", "*/*")
                                )
                            },
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Import .ts", maxLines = 1, softWrap = false)
                        }
                    }

                    if (!customLowerPaneCapWarning.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = SchwabQuantTheme.colors.warning.copy(alpha = 0.14f),
                            border = BorderStroke(1.dp, SchwabQuantTheme.colors.warning),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = customLowerPaneCapWarning,
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                color = SchwabQuantTheme.colors.warning,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 340.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (customScripts.isEmpty()) {
                            item(key = "no_custom_scripts") {
                                Text(
                                    text = "No custom thinkScript studies yet. Tap \"New Script\" for starter templates or \"Import .ts\" to load a file.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(vertical = 12.dp)
                                )
                            }
                        } else {
                            items(customScripts, key = { it.id }) { script ->
                                val validation = customValidations[script.id]
                                val runtimeDiagnostics = customScriptDiagnosticsById[script.id]
                                    ?: validation?.diagnostics.orEmpty()
                                val placement = validation?.placement ?: ThinkScriptPlacement.UPPER
                                val canEnable = script.isEnabled ||
                                    placement != ThinkScriptPlacement.LOWER ||
                                    activeLowerCount < 3
                                CustomThinkScriptCard(
                                    script = script,
                                    placement = placement,
                                    diagnostics = runtimeDiagnostics,
                                    canEnable = canEnable,
                                    onToggle = { onToggleCustomScriptEnabled(script.id) },
                                    onEdit = {
                                        editingCustomScript = script
                                        importedDraftName = null
                                        importedDraftSource = null
                                        showCustomEditor = true
                                    },
                                    onExport = {
                                        pendingExportScript = script
                                        val fileName = "${ThinkScriptSanitizer.sanitizeFileName(script.name)}.ts"
                                        exportLauncher.launch(fileName)
                                    },
                                    onDelete = { onDeleteCustomScript(script.id) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCustomEditor) {
        ThinkScriptEditorDialog(
            initialStudy = editingCustomScript,
            initialTemplateName = importedDraftName,
            initialTemplateSource = importedDraftSource,
            onValidate = onValidateCustomScript,
            onSave = { saved ->
                onSaveCustomScript(saved)
                showCustomEditor = false
                editingCustomScript = null
                importedDraftName = null
                importedDraftSource = null
            },
            onDismiss = {
                showCustomEditor = false
                editingCustomScript = null
                importedDraftName = null
                importedDraftSource = null
            }
        )
    }

    val studyToEdit = editingStudyId?.let { id -> activeStudies.firstOrNull { it.instanceId == id } }
    if (studyToEdit != null) {
        StudyParameterEditorDialog(
            instance = studyToEdit,
            onDismiss = { editingStudyId = null },
            onSave = { updated ->
                onUpdateStudy(updated)
                editingStudyId = null
            }
        )
    }

    if (showSaveAsDialog) {
        var newName by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("Save Study Set As") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Study Set Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.trim().isNotEmpty(),
                    onClick = {
                        onSaveStudySetAs(newName.trim())
                        showSaveAsDialog = false
                    }
                ) {
                    Text("Save Set")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ActiveStudyCard(
    study: StudyInstance,
    meta: StudyMetadata,
    isIntradayTimeframe: Boolean,
    lowerPaneCapReached: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val primaryColor = study.plotStyles.firstOrNull()?.colorHex
        ?: meta.defaultPlotStyles.firstOrNull()?.colorHex
        ?: "#58A6FF"
    val intradayDisabled = meta.intradayOnly && !isIntradayTimeframe
    val canEnable = study.enabled || study.pane == StudyPane.UPPER || !lowerPaneCapReached

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(parseStudyHex(primaryColor, MaterialTheme.colorScheme.primary))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meta.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val paneLabel = if (study.pane == StudyPane.UPPER) "Upper Chart" else "Lower Subgraph"
                val paramSummary = buildParamSummary(study, meta)
                val suffix = if (intradayDisabled) " • Intraday only" else ""
                Text(
                    text = "$paneLabel${if (paramSummary.isNotEmpty()) " • $paramSummary" else ""}$suffix",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit parameters", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Remove study",
                    tint = SchwabQuantTheme.colors.loss,
                    modifier = Modifier.size(18.dp)
                )
            }
            Switch(
                checked = study.enabled,
                enabled = canEnable,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

@Composable
private fun CatalogStudyRow(
    meta: StudyMetadata,
    lowerPaneCapReached: Boolean,
    onAdd: () -> Unit
) {
    val primaryColor = meta.defaultPlotStyles.firstOrNull()?.colorHex ?: "#58A6FF"
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !lowerPaneCapReached, onClick = onAdd)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(parseStudyHex(primaryColor, MaterialTheme.colorScheme.primary))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${meta.displayName} (${meta.shortName})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val paneTag = if (meta.defaultPane == StudyPane.UPPER) "Upper" else "Lower"
                val intradayTag = if (meta.intradayOnly) " • Intraday Only" else ""
                val capTag = if (lowerPaneCapReached) " • 3/3 Lower Limit" else ""
                Text(
                    text = "${meta.category.displayTitle()} • $paneTag$intradayTag$capTag",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onAdd,
                enabled = !lowerPaneCapReached,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add ${meta.displayName}")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudyParameterEditorDialog(
    instance: StudyInstance,
    onDismiss: () -> Unit,
    onSave: (StudyInstance) -> Unit
) {
    val meta = remember(instance.type) { ToSStudyCatalog.metadataFor(instance.type) }
    var selectedPriceSource by remember(instance) { mutableStateOf(instance.priceSource) }

    val intValues = remember(instance) {
        mutableStateMapOf<String, Int>().apply {
            meta.intParams.forEach { spec ->
                put(spec.key, ToSStudyCatalog.resolveIntParam(instance, spec))
            }
        }
    }
    val doubleValues = remember(instance) {
        mutableStateMapOf<String, Double>().apply {
            meta.doubleParams.forEach { spec ->
                put(spec.key, ToSStudyCatalog.resolveDoubleParam(instance, spec))
            }
        }
    }
    val plotStyles = remember(instance) {
        val byKey = instance.plotStyles.associateBy { it.plotKey }
        mutableStateMapOf<String, StudyPlotStyle>().apply {
            meta.defaultPlotStyles.forEach { def ->
                put(def.plotKey, byKey[def.plotKey] ?: def)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configure ${meta.displayName}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (meta.supportsPriceSource) {
                    Text(
                        text = "Price Source",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        StudyPriceSource.entries.forEach { src ->
                            FilterChip(
                                selected = selectedPriceSource == src,
                                onClick = { selectedPriceSource = src },
                                label = { Text(src.name) }
                            )
                        }
                    }
                }

                meta.intParams.forEach { spec ->
                    val cur = intValues[spec.key] ?: spec.defaultValue
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(spec.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = cur.toString(),
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = cur.toFloat(),
                            onValueChange = { raw ->
                                val stepped = ((raw / spec.step).roundToInt() * spec.step)
                                    .coerceIn(spec.minValue, spec.maxValue)
                                intValues[spec.key] = stepped
                            },
                            valueRange = spec.minValue.toFloat()..spec.maxValue.toFloat()
                        )
                    }
                }

                meta.doubleParams.forEach { spec ->
                    val cur = doubleValues[spec.key] ?: spec.defaultValue
                    var textVal by remember(spec.key) {
                        mutableStateOf(String.format(Locale.US, "%.2f", cur))
                    }
                    OutlinedTextField(
                        value = textVal,
                        onValueChange = { raw ->
                            textVal = raw
                            raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { parsed ->
                                doubleValues[spec.key] = parsed.coerceIn(spec.minValue, spec.maxValue)
                            }
                        },
                        label = {
                            Text(
                                "${spec.label} (${String.format(Locale.US, "%.2f", spec.minValue)}–${
                                    String.format(Locale.US, "%.2f", spec.maxValue)
                                })"
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (meta.defaultPlotStyles.isNotEmpty()) {
                    Text(
                        text = "Plots, Colors & Line Styles",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    meta.defaultPlotStyles.forEach { def ->
                        val style = plotStyles[def.plotKey] ?: def
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(style.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Switch(
                                    checked = style.visible,
                                    onCheckedChange = { vis ->
                                        plotStyles[def.plotKey] = style.copy(visible = vis)
                                    }
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                STUDY_COLOR_SWATCHES.forEach { hex ->
                                    val selected = style.colorHex.equals(hex, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(parseStudyHex(hex, MaterialTheme.colorScheme.primary))
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) Color.White else SchwabQuantTheme.colors.borderSubtle,
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                plotStyles[def.plotKey] = style.copy(colorHex = hex)
                                            }
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StudyLineStyle.entries.forEach { ls ->
                                    FilterChip(
                                        selected = style.style == ls,
                                        onClick = { plotStyles[def.plotKey] = style.copy(style = ls) },
                                        label = { Text(ls.name) }
                                    )
                                }
                                listOf(1, 2, 3).forEach { w ->
                                    FilterChip(
                                        selected = style.lineWidth == w,
                                        onClick = { plotStyles[def.plotKey] = style.copy(lineWidth = w) },
                                        label = { Text("${w}px") }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val updatedStyles = meta.defaultPlotStyles.map { def ->
                        plotStyles[def.plotKey] ?: def
                    }
                    onSave(
                        instance.copy(
                            priceSource = selectedPriceSource,
                            intParams = intValues.toMap(),
                            doubleParams = doubleValues.toMap(),
                            plotStyles = updatedStyles
                        )
                    )
                }
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun StudyCategory.displayTitle(): String = when (this) {
    StudyCategory.MOVING_AVERAGES -> "Moving Averages"
    StudyCategory.VOLATILITY_CHANNELS -> "Volatility & Channels"
    StudyCategory.MOMENTUM -> "Momentum"
    StudyCategory.VOLUME_STRUCTURE -> "Volume & Structure"
}

private fun buildParamSummary(study: StudyInstance, meta: StudyMetadata): String {
    val parts = mutableListOf<String>()
    meta.intParams.forEach { spec ->
        parts += ToSStudyCatalog.resolveIntParam(study, spec).toString()
    }
    meta.doubleParams.forEach { spec ->
        parts += String.format(Locale.US, "%.1f", ToSStudyCatalog.resolveDoubleParam(study, spec))
    }
    return parts.joinToString(", ")
}

private fun parseStudyHex(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

@Composable
private fun CustomThinkScriptCard(
    script: CustomThinkScriptStudy,
    placement: ThinkScriptPlacement,
    diagnostics: List<ThinkScriptDiagnostic>,
    canEnable: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit
) {
    val errCount = diagnostics.count { it.severity == ThinkScriptDiagnosticSeverity.ERROR }
    val warnCount = diagnostics.count { it.severity == ThinkScriptDiagnosticSeverity.WARNING }
    val diagSummary = when {
        errCount > 0 -> "$errCount error${if (errCount > 1) "s" else ""}"
        warnCount > 0 -> "$warnCount warn${if (warnCount > 1) "s" else ""}"
        else -> "0 errors"
    }
    val diagColor = when {
        errCount > 0 -> SchwabQuantTheme.colors.loss
        warnCount > 0 -> SchwabQuantTheme.colors.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = script.name,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${placement.name} • $diagSummary",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = diagColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit script", modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onExport, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Filled.Download, contentDescription = "Export .ts", modifier = Modifier.size(17.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(30.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Delete script",
                    tint = SchwabQuantTheme.colors.loss,
                    modifier = Modifier.size(17.dp)
                )
            }
            Switch(
                checked = script.isEnabled,
                enabled = canEnable,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

private fun readBoundedBytes(input: java.io.InputStream, maxBytes: Int): ByteArray {
    val buffer = ByteArray(4096)
    val out = ByteArrayOutputStream()
    var total = 0
    while (true) {
        val read = input.read(buffer)
        if (read <= 0) break
        total += read
        if (total > maxBytes) {
            out.write(buffer, 0, read - (total - maxBytes - 1).coerceAtLeast(0))
            break
        }
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

private fun resolveDisplayName(context: android.content.Context, uri: android.net.Uri): String {
    val queried = runCatching {
        context.contentResolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else {
                null
            }
        }
    }.getOrNull()
    val rawName = queried ?: uri.lastPathSegment ?: "Imported Script"
    val base = rawName.substringAfterLast('/')
        .removeSuffix(".ts")
        .removeSuffix(".TS")
        .removeSuffix(".txt")
        .trim()
    return ThinkScriptSanitizer.sanitizeDisplayText(base, ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS)
        .ifBlank { "Imported Script" }
}
