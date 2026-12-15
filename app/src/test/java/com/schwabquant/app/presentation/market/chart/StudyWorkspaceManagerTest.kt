package com.schwabquant.app.presentation.market.chart

import app.cash.turbine.test
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class StudyWorkspaceManagerTest {

    @Test
    fun `study set save-as, update, select, delete, and reset round-trip through DataStore persistence`() = runTest {
        var nowMs = 1_000L
        val harness = createHarness(
            nowEpochMsProvider = { nowMs++ },
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        try {
            harness.manager.start(harness.managerScope)
            testScheduler.advanceUntilIdle()

            assertEquals(ToSStudyCatalog.DEFAULT_SWING_SET_ID, harness.manager.state.value.activeStudySetId)
            assertEquals(4, harness.manager.state.value.studySets.size)

            // Add SMA (UPPER) and save as a new custom study set
            harness.manager.handleAction(StudyWorkspaceAction.AddStudy(StudyType.SMA))
            testScheduler.advanceUntilIdle()
            assertTrue(harness.manager.state.value.activeStudies.any { it.type == StudyType.SMA })

            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.SaveStudySetAs("  Momentum Swing  "))
                testScheduler.advanceUntilIdle()
                assertEquals("Saved new study set \"Momentum Swing\".", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }

            val createdId = harness.manager.state.value.activeStudySetId
            assertTrue(createdId.startsWith("custom_"))
            assertEquals(5, harness.manager.state.value.studySets.size)
            assertEquals("Momentum Swing", harness.manager.state.value.studySets.last().name)
            assertFalse(harness.manager.state.value.studySets.last().isBuiltIn)

            // Modify active studies on the custom set and persist with SaveCurrentStudySet
            val ema9 = harness.manager.state.value.activeStudies.first { it.type == StudyType.EMA }
            harness.manager.handleAction(
                StudyWorkspaceAction.UpdateStudy(ema9.copy(intParams = mapOf("period" to 12)))
            )
            testScheduler.advanceUntilIdle()

            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.SaveCurrentStudySet)
                testScheduler.advanceUntilIdle()
                assertEquals("Saved study set \"Momentum Swing\".", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(createdId, harness.activeSetIdFlow.value)
            assertNotNull(harness.customJsonFlow.value)

            // Re-create a fresh manager backed by the same persisted DataStore flows to verify JSON round-trip
            val restoredScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            try {
                val restoredManager = StudyWorkspaceManager(
                    preferences = harness.preferences,
                    customThinkScriptRepository = harness.repository,
                    thinkScriptEvaluator = harness.evaluator,
                    nowEpochMsProvider = { nowMs++ },
                    defaultDispatcher = StandardTestDispatcher(testScheduler)
                )
                restoredManager.start(restoredScope)
                testScheduler.advanceUntilIdle()

                assertEquals(createdId, restoredManager.state.value.activeStudySetId)
                assertEquals(5, restoredManager.state.value.studySets.size)
                val restoredEma = restoredManager.state.value.activeStudies.first { it.instanceId == ema9.instanceId }
                assertEquals(12, restoredEma.intParams["period"])

                // Select built-in Mean Reversion, then back to custom, then delete custom
                restoredManager.handleAction(StudyWorkspaceAction.SelectStudySet(ToSStudyCatalog.MEAN_REVERSION_SET_ID))
                testScheduler.advanceUntilIdle()
                assertEquals(ToSStudyCatalog.MEAN_REVERSION_SET_ID, restoredManager.state.value.activeStudySetId)

                // Built-in preset cannot be deleted
                restoredManager.messages.test {
                    restoredManager.handleAction(StudyWorkspaceAction.DeleteStudySet(ToSStudyCatalog.MEAN_REVERSION_SET_ID))
                    assertEquals("Built-in presets cannot be deleted. Use Reset to restore defaults.", awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }

                // Switch back to custom set and delete it -> falls back to DEFAULT_SWING_SET_ID
                restoredManager.handleAction(StudyWorkspaceAction.SelectStudySet(createdId))
                testScheduler.advanceUntilIdle()
                restoredManager.handleAction(StudyWorkspaceAction.DeleteStudySet(createdId))
                testScheduler.advanceUntilIdle()
                assertEquals(ToSStudyCatalog.DEFAULT_SWING_SET_ID, restoredManager.state.value.activeStudySetId)
                assertEquals(4, restoredManager.state.value.studySets.size)

                // Remove a study from Default Swing, then reset all sets back to defaults
                val firstStudy = restoredManager.state.value.activeStudies.first()
                restoredManager.handleAction(StudyWorkspaceAction.RemoveStudy(firstStudy.instanceId))
                testScheduler.advanceUntilIdle()
                assertFalse(restoredManager.state.value.activeStudies.any { it.instanceId == firstStudy.instanceId })

                restoredManager.messages.test {
                    restoredManager.handleAction(StudyWorkspaceAction.ResetStudySets)
                    testScheduler.advanceUntilIdle()
                    assertEquals("Study sets reset to ThinkorSwim defaults.", awaitItem())
                    cancelAndIgnoreRemainingEvents()
                }
                assertEquals(
                    ToSStudyCatalog.defaultSwingStudies().size,
                    restoredManager.state.value.activeStudies.size
                )
            } finally {
                restoredScope.cancel()
            }
        } finally {
            harness.managerScope.cancel()
        }
    }

    @Test
    fun `custom script validation runs on defaultDispatcher and caches unchanged scripts across toggles and mutations`() = runTest {
        var dispatchCount = 0
        val delegate = StandardTestDispatcher(testScheduler)
        val trackingDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                dispatchCount++
                delegate.dispatch(context, block)
            }
        }
        val spyEvaluator = spyk(ThinkScriptEvaluator())
        val harness = createHarness(
            evaluator = spyEvaluator,
            defaultDispatcher = trackingDispatcher
        )
        try {
            val upperScript = CustomThinkScriptStudy(
                id = "s_upper",
                name = "Upper MA",
                sourceCode = "declare upper;\nplot ma = close;",
                isEnabled = true
            )
            val lowerScript = CustomThinkScriptStudy(
                id = "s_lower",
                name = "Lower Osc",
                sourceCode = "declare lower;\nplot osc = close - open;",
                isEnabled = true
            )

            harness.repository.setStudies(listOf(upperScript, lowerScript))
            harness.manager.start(harness.managerScope)
            testScheduler.advanceUntilIdle()

            assertTrue(dispatchCount >= 1, "Expected validation to dispatch onto defaultDispatcher")
            verify(exactly = 2) { spyEvaluator.validate(any(), StudyWorkspaceManager.CHART_THINK_SCRIPT_OPTIONS) }
            assertEquals(ThinkScriptPlacement.UPPER, harness.manager.state.value.customValidationsById["s_upper"]?.placement)
            assertEquals(ThinkScriptPlacement.LOWER, harness.manager.state.value.customValidationsById["s_lower"]?.placement)
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount) // 2 ToS (RSI, MACD) + 1 custom LOWER

            // Toggling script enabled (same id + sourceCode) must NOT re-validate either script
            val dispatchesBeforeToggle = dispatchCount
            harness.manager.handleAction(StudyWorkspaceAction.ToggleCustomScriptEnabled("s_lower"))
            testScheduler.advanceUntilIdle()
            assertEquals(dispatchesBeforeToggle, dispatchCount)
            verify(exactly = 2) { spyEvaluator.validate(any(), StudyWorkspaceManager.CHART_THINK_SCRIPT_OPTIONS) }
            assertEquals(2, harness.manager.state.value.activeLowerPaneCount)

            // Re-enabling s_lower uses cached validation for the lower-pane cap check (0 extra validates)
            harness.manager.handleAction(StudyWorkspaceAction.ToggleCustomScriptEnabled("s_lower"))
            testScheduler.advanceUntilIdle()
            assertEquals(dispatchesBeforeToggle, dispatchCount)
            verify(exactly = 2) { spyEvaluator.validate(any(), StudyWorkspaceManager.CHART_THINK_SCRIPT_OPTIONS) }
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // Mutating built-in studies (AddStudy / SelectStudySet) must NOT re-validate
            harness.manager.handleAction(StudyWorkspaceAction.AddStudy(StudyType.SMA))
            harness.manager.handleAction(StudyWorkspaceAction.SelectStudySet(ToSStudyCatalog.MEAN_REVERSION_SET_ID))
            testScheduler.advanceUntilIdle()
            verify(exactly = 2) { spyEvaluator.validate(any(), StudyWorkspaceManager.CHART_THINK_SCRIPT_OPTIONS) }

            // Changing sourceCode of s_lower must re-validate ONLY s_lower (total 3 calls, not 4)
            harness.repository.setStudies(
                listOf(
                    upperScript,
                    lowerScript.copy(sourceCode = "declare lower;\nplot osc2 = high - low;")
                )
            )
            testScheduler.advanceUntilIdle()
            verify(exactly = 3) { spyEvaluator.validate(any(), StudyWorkspaceManager.CHART_THINK_SCRIPT_OPTIONS) }
            assertTrue(dispatchCount > dispatchesBeforeToggle)
        } finally {
            harness.managerScope.cancel()
        }
    }

    @Test
    fun `combined MAX_LOWER_PANES cap is enforced across AddStudy, ToggleStudyEnabled, ToggleCustomScriptEnabled, and UpdateStudy`() = runTest {
        val harness = createHarness(defaultDispatcher = StandardTestDispatcher(testScheduler))
        try {
            val customLower1 = CustomThinkScriptStudy(
                id = "c_lower_1",
                name = "Custom Lower 1",
                sourceCode = "declare lower;\nplot l1 = close;",
                isEnabled = true
            )
            val customLower2 = CustomThinkScriptStudy(
                id = "c_lower_2",
                name = "Custom Lower 2",
                sourceCode = "declare lower;\nplot l2 = open;",
                isEnabled = false
            )
            val customBrokenLower = CustomThinkScriptStudy(
                id = "c_lower_broken",
                name = "Broken Lower",
                sourceCode = "declare lower;\nplot broken = ;",
                isEnabled = true
            )
            harness.repository.setStudies(listOf(customLower1, customLower2, customBrokenLower))
            harness.manager.start(harness.managerScope)
            testScheduler.advanceUntilIdle()

            // Default Swing has RSI + MACD (2 ToS LOWER) + c_lower_1 (1 valid LOWER) = 3.
            // Broken script has errors so it does not consume a lower pane slot.
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // 1. AddStudy(LOWER = ATR) is blocked and emits message; AddStudy(UPPER = SMA) succeeds
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.AddStudy(StudyType.ATR))
                assertEquals("Maximum 3 lower subgraph panes allowed (3/3 active).", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertFalse(harness.manager.state.value.activeStudies.any { it.type == StudyType.ATR })

            harness.manager.handleAction(StudyWorkspaceAction.AddStudy(StudyType.SMA))
            testScheduler.advanceUntilIdle()
            assertTrue(harness.manager.state.value.activeStudies.any { it.type == StudyType.SMA && it.enabled })

            // 2. ToggleCustomScriptEnabled(c_lower_2) is blocked at 3/3 and never calls repository
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.ToggleCustomScriptEnabled("c_lower_2"))
                assertEquals("Maximum 3 lower subgraph panes allowed (3/3 active).", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(0, harness.repository.setStudyEnabledCalls)

            // 3. Disable MACD -> count drops to 2; now enabling c_lower_2 succeeds (count returns to 3)
            val macd = harness.manager.state.value.activeStudies.first { it.type == StudyType.MACD }
            harness.manager.handleAction(StudyWorkspaceAction.ToggleStudyEnabled(macd.instanceId))
            testScheduler.advanceUntilIdle()
            assertEquals(2, harness.manager.state.value.activeLowerPaneCount)

            harness.manager.handleAction(StudyWorkspaceAction.ToggleCustomScriptEnabled("c_lower_2"))
            testScheduler.advanceUntilIdle()
            assertEquals(1, harness.repository.setStudyEnabledCalls)
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // 4. Re-enabling MACD via ToggleStudyEnabled is now blocked because 2 custom + RSI = 3/3
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.ToggleStudyEnabled(macd.instanceId))
                assertEquals("Maximum 3 lower subgraph panes allowed (3/3 active).", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertFalse(harness.manager.state.value.activeStudies.first { it.instanceId == macd.instanceId }.enabled)

            // 5. UpdateStudy enabling MACD is capped back to disabled with message
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.UpdateStudy(macd.copy(enabled = true)))
                assertEquals("Maximum 3 lower subgraph panes allowed (3/3 active).", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertFalse(harness.manager.state.value.activeStudies.first { it.instanceId == macd.instanceId }.enabled)
        } finally {
            harness.managerScope.cancel()
        }
    }

    @Test
    fun `SelectStudySet, DeleteStudySet, and ResetStudySets enforce combined MAX_LOWER_PANES cap with custom LOWER scripts`() = runTest {
        var nowMs = 5_000L
        val harness = createHarness(
            nowEpochMsProvider = { nowMs++ },
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        try {
            val customLower1 = CustomThinkScriptStudy(
                id = "c_1",
                name = "Custom Lower 1",
                sourceCode = "declare lower;\nplot p1 = close;",
                isEnabled = true
            )
            val customLower2 = CustomThinkScriptStudy(
                id = "c_2",
                name = "Custom Lower 2",
                sourceCode = "declare lower;\nplot p2 = high;",
                isEnabled = true
            )
            harness.repository.setStudies(listOf(customLower1))
            harness.manager.start(harness.managerScope)
            testScheduler.advanceUntilIdle()

            // MEAN_REVERSION_SET_ID has 3 ToS LOWER studies (RSI, CCI, STOCHASTIC_SLOW).
            // With 1 custom LOWER active, only 2 ToS LOWER studies may remain enabled.
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.SelectStudySet(ToSStudyCatalog.MEAN_REVERSION_SET_ID))
                assertEquals(
                    "Maximum 3 lower subgraph panes allowed; extra lower studies disabled.",
                    awaitItem()
                )
                cancelAndIgnoreRemainingEvents()
            }
            testScheduler.advanceUntilIdle()
            val mrEnabledLower = harness.manager.state.value.activeStudies.filter { it.enabled && it.pane == StudyPane.LOWER }
            assertEquals(2, mrEnabledLower.size)
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // Add a 2nd custom LOWER script and save a custom study set, then delete it -> falls back to Default Swing (2 LOWER -> capped to 1)
            harness.repository.setStudies(listOf(customLower1, customLower2))
            testScheduler.advanceUntilIdle()
            harness.manager.handleAction(StudyWorkspaceAction.SaveStudySetAs("Temp Custom"))
            testScheduler.advanceUntilIdle()
            val tempSetId = harness.manager.state.value.activeStudySetId

            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.DeleteStudySet(tempSetId))
                assertEquals(
                    "Maximum 3 lower subgraph panes allowed; extra lower studies disabled.",
                    awaitItem()
                )
                cancelAndIgnoreRemainingEvents()
            }
            testScheduler.advanceUntilIdle()
            assertEquals(1, harness.manager.state.value.activeStudies.count { it.enabled && it.pane == StudyPane.LOWER })
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // ResetStudySets with 2 custom LOWER scripts caps Default Swing's 2 ToS LOWER studies down to 1
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.ResetStudySets)
                assertEquals(
                    "Study sets reset to ThinkorSwim defaults. Maximum 3 lower subgraph panes allowed; extra lower studies disabled.",
                    awaitItem()
                )
                cancelAndIgnoreRemainingEvents()
            }
            testScheduler.advanceUntilIdle()
            assertEquals(1, harness.manager.state.value.activeStudies.count { it.enabled && it.pane == StudyPane.LOWER })
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)
        } finally {
            harness.managerScope.cancel()
        }
    }

    @Test
    fun `CustomThinkScriptRepository CRUD, error propagation, and ImportCustomScript validation callback behave faithfully`() = runTest {
        var nowMs = 9_000L
        val harness = createHarness(
            nowEpochMsProvider = { nowMs++ },
            defaultDispatcher = StandardTestDispatcher(testScheduler)
        )
        try {
            harness.manager.start(harness.managerScope)
            testScheduler.advanceUntilIdle()

            // 1. SaveCustomScript
            val upper = CustomThinkScriptStudy(
                id = "custom_1",
                name = "My Ribbon",
                sourceCode = "declare upper;\nplot line1 = close;",
                isEnabled = true
            )
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.SaveCustomScript(upper))
                testScheduler.advanceUntilIdle()
                assertEquals("Saved script \"My Ribbon\".", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertEquals(1, harness.manager.state.value.customScripts.size)

            // 2. UpdateCustomScriptInputs
            harness.manager.handleAction(
                StudyWorkspaceAction.UpdateCustomScriptInputs("custom_1", mapOf("length" to "21"))
            )
            testScheduler.advanceUntilIdle()
            assertEquals(1, harness.repository.updateInputOverridesCalls)
            assertEquals("21", harness.manager.state.value.customScripts.first().inputOverrides["length"])

            // 3. ImportCustomScript with valid UPPER script
            var importedUpperRes: ThinkScriptValidationResult? = null
            harness.manager.messages.test {
                harness.manager.handleAction(
                    StudyWorkspaceAction.ImportCustomScript(
                        name = "  Imported Upper  ",
                        sourceCode = "declare upper;\nplot p = high;",
                        onValidationResult = { importedUpperRes = it }
                    )
                )
                testScheduler.advanceUntilIdle()
                assertEquals("Saved script \"Imported Upper\".", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
            assertNotNull(importedUpperRes)
            assertFalse(importedUpperRes!!.hasErrors)
            assertEquals(ThinkScriptPlacement.UPPER, importedUpperRes!!.placement)
            assertEquals(2, harness.manager.state.value.customScripts.size)

            // 4. ImportCustomScript with invalid syntax invokes callback with errors and skips upsert
            var invalidRes: ThinkScriptValidationResult? = null
            harness.manager.handleAction(
                StudyWorkspaceAction.ImportCustomScript(
                    name = "Broken",
                    sourceCode = "declare lower;\nplot bad = ;",
                    onValidationResult = { invalidRes = it }
                )
            )
            testScheduler.advanceUntilIdle()
            assertNotNull(invalidRes)
            assertTrue(invalidRes!!.hasErrors)
            assertEquals(2, harness.manager.state.value.customScripts.size)

            // 5. ImportCustomScript LOWER when 3/3 lower panes are already active saves disabled with cap message
            harness.manager.handleAction(StudyWorkspaceAction.AddStudy(StudyType.ATR)) // 2 (RSI, MACD) + 1 = 3/3
            testScheduler.advanceUntilIdle()
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            var importedLowerRes: ThinkScriptValidationResult? = null
            harness.manager.messages.test {
                harness.manager.handleAction(
                    StudyWorkspaceAction.ImportCustomScript(
                        name = "Capped Lower",
                        sourceCode = "declare lower;\nplot l = close;",
                        onValidationResult = { importedLowerRes = it }
                    )
                )
                testScheduler.advanceUntilIdle()
                assertEquals(
                    "Imported \"Capped Lower\" disabled: maximum 3 lower subgraph panes active.",
                    awaitItem()
                )
                cancelAndIgnoreRemainingEvents()
            }
            assertNotNull(importedLowerRes)
            assertFalse(importedLowerRes!!.hasErrors)
            val savedCapped = harness.manager.state.value.customScripts.first { it.name == "Capped Lower" }
            assertFalse(savedCapped.isEnabled)
            assertEquals(3, harness.manager.state.value.activeLowerPaneCount)

            // 6. DeleteCustomScript + failure propagation + ShowMessage
            harness.manager.handleAction(StudyWorkspaceAction.DeleteCustomScript("custom_1"))
            testScheduler.advanceUntilIdle()
            assertEquals(1, harness.repository.deleteStudyCalls)
            assertFalse(harness.manager.state.value.customScripts.any { it.id == "custom_1" })

            harness.repository.deleteFailure = IllegalStateException("db failure")
            harness.manager.messages.test {
                harness.manager.handleAction(StudyWorkspaceAction.DeleteCustomScript("missing"))
                testScheduler.advanceUntilIdle()
                assertEquals("db failure", awaitItem())

                harness.manager.handleAction(StudyWorkspaceAction.ShowMessage("Exported \"Test.ts\""))
                assertEquals("Exported \"Test.ts\"", awaitItem())
                cancelAndIgnoreRemainingEvents()
            }
        } finally {
            harness.managerScope.cancel()
        }
    }

    private class FakeCustomThinkScriptRepository : CustomThinkScriptRepository {
        private val _studies = MutableStateFlow<List<CustomThinkScriptStudy>>(emptyList())
        override val studies: StateFlow<List<CustomThinkScriptStudy>> = _studies.asStateFlow()

        var setStudyEnabledCalls = 0
        var updateInputOverridesCalls = 0
        var deleteStudyCalls = 0
        var deleteFailure: Throwable? = null

        fun setStudies(list: List<CustomThinkScriptStudy>) {
            _studies.value = list
        }

        override suspend fun upsertStudy(study: CustomThinkScriptStudy): Result<CustomThinkScriptStudy> {
            val current = _studies.value.toMutableList()
            val idx = current.indexOfFirst { it.id == study.id }
            if (idx >= 0) current[idx] = study else current.add(study)
            _studies.value = current
            return Result.success(study)
        }

        override suspend fun setStudyEnabled(id: String, enabled: Boolean): Result<Unit> {
            setStudyEnabledCalls++
            _studies.value = _studies.value.map {
                if (it.id == id) it.copy(isEnabled = enabled) else it
            }
            return Result.success(Unit)
        }

        override suspend fun updateInputOverrides(id: String, overrides: Map<String, String>): Result<Unit> {
            updateInputOverridesCalls++
            _studies.value = _studies.value.map {
                if (it.id == id) it.copy(inputOverrides = overrides) else it
            }
            return Result.success(Unit)
        }

        override suspend fun deleteStudy(id: String): Result<Unit> {
            deleteStudyCalls++
            deleteFailure?.let { return Result.failure(it) }
            _studies.value = _studies.value.filterNot { it.id == id }
            return Result.success(Unit)
        }
    }

    private data class Harness(
        val manager: StudyWorkspaceManager,
        val managerScope: CoroutineScope,
        val preferences: AppPreferencesDataStore,
        val repository: FakeCustomThinkScriptRepository,
        val evaluator: ThinkScriptEvaluator,
        val customJsonFlow: MutableStateFlow<String?>,
        val activeSetIdFlow: MutableStateFlow<String>
    )

    private fun TestScope.createHarness(
        evaluator: ThinkScriptEvaluator = ThinkScriptEvaluator(),
        nowEpochMsProvider: () -> Long = { 10_000L },
        defaultDispatcher: CoroutineDispatcher = StandardTestDispatcher(testScheduler)
    ): Harness {
        val customJsonFlow = MutableStateFlow<String?>(null)
        val activeSetIdFlow = MutableStateFlow(ToSStudyCatalog.DEFAULT_SWING_SET_ID)

        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { customStudySetsJson } returns customJsonFlow
            every { activeStudySetId } returns activeSetIdFlow
            coEvery { saveStudySets(any(), any()) } coAnswers {
                val json = firstArg<String>()
                val setId = secondArg<String?>()
                customJsonFlow.value = json
                if (!setId.isNullOrBlank()) {
                    activeSetIdFlow.value = setId
                }
            }
            coEvery { setActiveStudySetId(any()) } coAnswers {
                val clean = firstArg<String>().trim().ifEmpty { ToSStudyCatalog.DEFAULT_SWING_SET_ID }
                activeSetIdFlow.value = clean
            }
        }

        val repository = FakeCustomThinkScriptRepository()
        val managerScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
        val manager = StudyWorkspaceManager(
            preferences = preferences,
            customThinkScriptRepository = repository,
            thinkScriptEvaluator = evaluator,
            nowEpochMsProvider = nowEpochMsProvider,
            defaultDispatcher = defaultDispatcher
        )

        return Harness(
            manager = manager,
            managerScope = managerScope,
            preferences = preferences,
            repository = repository,
            evaluator = evaluator,
            customJsonFlow = customJsonFlow,
            activeSetIdFlow = activeSetIdFlow
        )
    }
}
