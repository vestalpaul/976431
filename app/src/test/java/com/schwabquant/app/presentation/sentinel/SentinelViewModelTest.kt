package com.schwabquant.app.presentation.sentinel

import android.content.Context
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import com.schwabquant.app.service.SentinelRuntimeCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class SentinelViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `MEDIUM-1 addRule rejects sub-half-cent trigger prices that round to 0_00 and scientific notation DoS`() = runTest(mainDispatcher) {
        val sentinelRepo = mockk<SentinelRepository>(relaxed = true) {
            every { observeRules() } returns MutableStateFlow(emptyList())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(com.schwabquant.app.data.remote.streamer.StreamerConnectionState.DISCONNECTED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val coordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { serviceStatus } returns MutableStateFlow(com.schwabquant.app.domain.model.SentinelServiceStatus())
            every { ruleTelemetry } returns MutableStateFlow(emptyMap())
        }
        val orderRepo = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
            every { observeRecentAuditLogs(any()) } returns MutableStateFlow(emptyList())
        }
        val portfolioRepo = mockk<PortfolioRepository>(relaxed = true) {
            every { observePositions(any()) } returns MutableStateFlow(emptyList())
        }

        val viewModel = SentinelViewModel(
            preferences = prefs,
            sentinelRepository = sentinelRepo,
            streamerClient = streamer,
            runtimeCoordinator = coordinator,
            marketSessionResolver = MarketSessionResolver(),
            alertBuilder = OvernightAlertBuilder(),
            orderRepository = orderRepo,
            portfolioRepository = portfolioRepo,
            stagedOrderHolder = StagedOrderHolder()
        )
        val ctx = mockk<Context>(relaxed = true)

        assertFalse(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "GOOG",
                    ruleType = SentinelRuleType.TAKE_PROFIT,
                    triggerPrice = "0.004",
                    quantity = "10"
                ),
                ctx
            )
        )
        assertFalse(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "GOOG",
                    ruleType = SentinelRuleType.SHORT_STOP_LOSS,
                    triggerPrice = "1e999999",
                    quantity = "10"
                ),
                ctx
            )
        )
        assertFalse(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "GOOG",
                    ruleType = SentinelRuleType.TAKE_PROFIT,
                    triggerPrice = "1e-4",
                    quantity = "10"
                ),
                ctx
            )
        )

        coVerify(exactly = 0) { sentinelRepo.upsertRule(any()) }
    }

    @Test
    fun `V1-9-1 LOW-1 toggleRuleArmed fails closed on cross-mode rule and EXECUTING rule`() = runTest(mainDispatcher) {
        val sentinelRepo = mockk<SentinelRepository>(relaxed = true) {
            every { observeRules() } returns MutableStateFlow(emptyList())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(com.schwabquant.app.data.remote.streamer.StreamerConnectionState.DISCONNECTED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val coordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { serviceStatus } returns MutableStateFlow(com.schwabquant.app.domain.model.SentinelServiceStatus())
            every { ruleTelemetry } returns MutableStateFlow(emptyMap())
        }
        val orderRepo = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
            every { observeRecentAuditLogs(any()) } returns MutableStateFlow(emptyList())
        }
        val portfolioRepo = mockk<PortfolioRepository>(relaxed = true) {
            every { observePositions(any()) } returns MutableStateFlow(emptyList())
        }

        val viewModel = SentinelViewModel(
            preferences = prefs,
            sentinelRepository = sentinelRepo,
            streamerClient = streamer,
            runtimeCoordinator = coordinator,
            marketSessionResolver = MarketSessionResolver(),
            alertBuilder = OvernightAlertBuilder(),
            orderRepository = orderRepo,
            portfolioRepository = portfolioRepo,
            stagedOrderHolder = StagedOrderHolder()
        )
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val ctx = mockk<Context>(relaxed = true)

        val liveEscalatedRule = SentinelRule(
            id = 77L,
            symbol = "GOOG",
            category = AssetCategory.EQUITY,
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("260.00"),
            quantity = 10,
            status = SentinelRuleStatus.UNFILLED_ESCALATED,
            executionMode = ExecutionMode.LIVE,
            lastSubmittedOrderId = "LIVE-ORD-991"
        )
        val shadowExecutingRule = liveEscalatedRule.copy(
            id = 78L,
            status = SentinelRuleStatus.EXECUTING,
            executionMode = ExecutionMode.SHADOW,
            lastSubmittedOrderId = "SHADOW-ORD-12"
        )

        viewModel.toggleRuleArmed(liveEscalatedRule, ctx)
        testScheduler.runCurrent()
        assertTrue(viewModel.uiState.value.isErrorFeedback)
        assertTrue(viewModel.uiState.value.lastFeedback?.contains("LIVE Mode", ignoreCase = true) == true)

        viewModel.toggleRuleArmed(shadowExecutingRule, ctx)
        testScheduler.runCurrent()
        assertTrue(viewModel.uiState.value.isErrorFeedback)
        assertTrue(viewModel.uiState.value.lastFeedback?.contains("in flight", ignoreCase = true) == true)

        coVerify(exactly = 0) { coordinator.clearTracker(any()) }
        coVerify(exactly = 0) { sentinelRepo.updateRuleStatusWithNote(any(), any(), any()) }
        assertTrue(liveEscalatedRule.lastSubmittedOrderId == "LIVE-ORD-991")
        collectJob.cancel()
    }

    @Test
    fun `LOW-1 MEDIUM-1 addRule sanitizes NaN and Infinity tolerances to finite defaults without throwing`() = runTest(mainDispatcher) {
        val capturedRules = mutableListOf<SentinelRule>()
        val sentinelRepo = mockk<SentinelRepository>(relaxed = true) {
            every { observeRules() } returns MutableStateFlow(emptyList())
            coEvery { upsertRule(capture(capturedRules)) } returns 101L
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(com.schwabquant.app.data.remote.streamer.StreamerConnectionState.DISCONNECTED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val coordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { serviceStatus } returns MutableStateFlow(
                com.schwabquant.app.domain.model.SentinelServiceStatus(isServiceRunning = true)
            )
            every { ruleTelemetry } returns MutableStateFlow(emptyMap())
        }
        val orderRepo = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
            every { observeRecentAuditLogs(any()) } returns MutableStateFlow(emptyList())
        }
        val portfolioRepo = mockk<PortfolioRepository>(relaxed = true) {
            every { observePositions(any()) } returns MutableStateFlow(emptyList())
        }

        val viewModel = SentinelViewModel(
            preferences = prefs,
            sentinelRepository = sentinelRepo,
            streamerClient = streamer,
            runtimeCoordinator = coordinator,
            marketSessionResolver = MarketSessionResolver(),
            alertBuilder = OvernightAlertBuilder(),
            orderRepository = orderRepo,
            portfolioRepository = portfolioRepo,
            stagedOrderHolder = StagedOrderHolder()
        )
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val ctx = mockk<Context>(relaxed = true)

        assertTrue(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "GOOG",
                    ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
                    triggerPrice = "250.00",
                    quantity = "5",
                    slippageCollarPct = "NaN",
                    maxSpreadPct = "NaN",
                    sweepBufferPct = "NaN",
                    antiKnifeBouncePct = "NaN"
                ),
                ctx
            )
        )
        assertTrue(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "AAPL",
                    ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
                    triggerPrice = "220.00",
                    quantity = "3",
                    slippageCollarPct = "Infinity",
                    maxSpreadPct = "-Infinity",
                    sweepBufferPct = "Infinity",
                    antiKnifeBouncePct = "Infinity"
                ),
                ctx
            )
        )
        testScheduler.runCurrent()

        assertEquals(2, capturedRules.size)
        capturedRules.forEach { saved ->
            assertEquals(0.35, saved.slippageCollarPct)
            assertEquals(1.5, saved.maxSpreadPct)
            assertEquals(0.0, saved.sweepBufferPct)
            assertEquals(0.25, saved.antiKnifeBouncePct)
            assertTrue(saved.slippageCollarPct.isFinite())
            assertTrue(saved.maxSpreadPct.isFinite())
            assertTrue(saved.sweepBufferPct.isFinite())
            assertTrue(saved.antiKnifeBouncePct.isFinite())
        }
        collectJob.cancel()
    }

    @Test
    fun `V2-5-2 ruleType defaults decouple Take-Profit hold and ticks while preserving Stop-Loss and Dip Buy`() {
        val takeProfitDefaults = SentinelRuleFormHelper.defaultsFor(SentinelRuleType.TAKE_PROFIT)
        assertEquals("0", takeProfitDefaults.holdSeconds)
        assertEquals("1", takeProfitDefaults.minConsecutiveTicks)
        assertEquals("1.5", takeProfitDefaults.maxSpreadPct)
        assertEquals("0.0", takeProfitDefaults.sweepBufferPct)
        assertEquals("Execution Guards", SentinelRuleFormHelper.guardSectionTitle(SentinelRuleType.TAKE_PROFIT))

        val stopLossDefaults = SentinelRuleFormHelper.defaultsFor(SentinelRuleType.LONG_STOP_LOSS)
        assertEquals("15", stopLossDefaults.holdSeconds)
        assertEquals("3", stopLossDefaults.minConsecutiveTicks)
        assertEquals("1.5", stopLossDefaults.maxSpreadPct)
        assertEquals("0.0", stopLossDefaults.sweepBufferPct)
        assertEquals(
            "Anti-Stop-Hunt Microstructure Guards",
            SentinelRuleFormHelper.guardSectionTitle(SentinelRuleType.LONG_STOP_LOSS)
        )

        val dipBuyDefaults = SentinelRuleFormHelper.defaultsFor(SentinelRuleType.DIP_BUY_ANTI_KNIFE)
        assertEquals("15", dipBuyDefaults.holdSeconds)
        assertEquals("3", dipBuyDefaults.minConsecutiveTicks)
    }

    @Test
    fun `V2-5-2 addRule forces sweepBufferPct to 0_0 and defaults hold 0 ticks 1 on Take-Profit`() = runTest(mainDispatcher) {
        val capturedRules = mutableListOf<SentinelRule>()
        val sentinelRepo = mockk<SentinelRepository>(relaxed = true) {
            every { observeRules() } returns MutableStateFlow(emptyList())
            coEvery { upsertRule(capture(capturedRules)) } returns 202L
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(com.schwabquant.app.data.remote.streamer.StreamerConnectionState.DISCONNECTED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val coordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { serviceStatus } returns MutableStateFlow(
                com.schwabquant.app.domain.model.SentinelServiceStatus(isServiceRunning = true)
            )
            every { ruleTelemetry } returns MutableStateFlow(emptyMap())
        }
        val orderRepo = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
            every { observeRecentAuditLogs(any()) } returns MutableStateFlow(emptyList())
        }
        val portfolioRepo = mockk<PortfolioRepository>(relaxed = true) {
            every { observePositions(any()) } returns MutableStateFlow(emptyList())
        }

        val viewModel = SentinelViewModel(
            preferences = prefs,
            sentinelRepository = sentinelRepo,
            streamerClient = streamer,
            runtimeCoordinator = coordinator,
            marketSessionResolver = MarketSessionResolver(),
            alertBuilder = OvernightAlertBuilder(),
            orderRepository = orderRepo,
            portfolioRepository = portfolioRepo,
            stagedOrderHolder = StagedOrderHolder()
        )
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val ctx = mockk<Context>(relaxed = true)

        assertTrue(
            viewModel.addRule(
                NewSentinelRuleInput(
                    symbol = "NVDA",
                    ruleType = SentinelRuleType.TAKE_PROFIT,
                    triggerPrice = "150.00",
                    quantity = "10",
                    slippageCollarPct = "0.35",
                    holdSeconds = "",
                    minConsecutiveTicks = "",
                    maxSpreadPct = "1.5",
                    sweepBufferPct = "2.5"
                ),
                ctx
            )
        )
        testScheduler.runCurrent()

        assertEquals(1, capturedRules.size)
        val saved = capturedRules.single()
        assertEquals(0, saved.holdSeconds)
        assertEquals(1, saved.minConsecutiveTicks)
        assertEquals(0.0, saved.sweepBufferPct)
        collectJob.cancel()
    }

    @Test
    fun `V2-5-2 computeSeamlessLimitPreview computes exact Rule 612 prices and collar-vs-spread warning`() {
        val longExit = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "3.16",
            collarPctText = "0.35",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.TAKE_PROFIT,
            isShortPosition = false
        )!!
        assertEquals(3.14, longExit.limitPrice, 1e-6)
        assertEquals("$3.14", longExit.formattedLimitPrice)
        assertEquals("Sell Limit", longExit.orderSideLabel)
        assertTrue(longExit.isCollarTighterThanSpread)

        val shortExit = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "3.16",
            collarPctText = "0.35",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.TAKE_PROFIT,
            isShortPosition = true
        )!!
        assertEquals(3.18, shortExit.limitPrice, 1e-6)
        assertEquals("$3.18", shortExit.formattedLimitPrice)
        assertEquals("Buy-to-Cover Limit", shortExit.orderSideLabel)
        assertTrue(shortExit.isCollarTighterThanSpread)

        val wideCollar = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "3.16",
            collarPctText = "2.0",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.TAKE_PROFIT,
            isShortPosition = false
        )!!
        assertFalse(wideCollar.isCollarTighterThanSpread)

        val subDollarLong = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "0.50",
            collarPctText = "0.35",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            isShortPosition = false
        )!!
        assertEquals(0.49, subDollarLong.limitPrice, 1e-6)
        assertEquals("$0.49", subDollarLong.formattedLimitPrice)
        assertEquals("Sell Limit", subDollarLong.orderSideLabel)
        assertEquals(
            SentinelExecutionStateMachine.computeCollarLimitPrice(0.50, 0.35, isBuyToCover = false).toDouble(),
            subDollarLong.limitPrice,
            1e-9
        )
        assertEquals(
            SentinelExecutionStateMachine.computeCollarLimitPrice(3.16, 0.35, isBuyToCover = false).toDouble(),
            longExit.limitPrice,
            1e-9
        )
        assertEquals(
            SentinelExecutionStateMachine.computeCollarLimitPrice(3.16, 0.35, isBuyToCover = true).toDouble(),
            shortExit.limitPrice,
            1e-9
        )
    }

    @Test
    fun `MEDIUM-1 and LOW-4 disarmAllRules and deleteRule are strictly mode-scoped, EXECUTING delete blocked, and OCC or space symbols rejected`() = runTest(mainDispatcher) {
        val rulesStore = linkedMapOf(
            1L to SentinelRule(
                id = 1L,
                symbol = "GOOG",
                ruleType = SentinelRuleType.LONG_STOP_LOSS,
                triggerPrice = BigDecimal("265.00"),
                quantity = 10,
                status = SentinelRuleStatus.ARMED,
                executionMode = ExecutionMode.LIVE
            ),
            2L to SentinelRule(
                id = 2L,
                symbol = "SPY",
                ruleType = SentinelRuleType.LONG_STOP_LOSS,
                triggerPrice = BigDecimal("540.00"),
                quantity = 5,
                status = SentinelRuleStatus.ARMED,
                executionMode = ExecutionMode.SHADOW
            ),
            3L to SentinelRule(
                id = 3L,
                symbol = "NVDA",
                ruleType = SentinelRuleType.LONG_STOP_LOSS,
                triggerPrice = BigDecimal("120.00"),
                quantity = 10,
                status = SentinelRuleStatus.EXECUTING,
                executionMode = ExecutionMode.SHADOW
            )
        )
        val rulesFlow = MutableStateFlow(rulesStore.values.toList())
        val sentinelRepo = object : SentinelRepository {
            override fun observeRules(): Flow<List<SentinelRule>> = rulesFlow
            override fun observeArmedRules(): Flow<List<SentinelRule>> = emptyFlow()
            override suspend fun getRuleById(ruleId: Long): SentinelRule? = rulesStore[ruleId]
            override suspend fun getArmedRulesOnce(): List<SentinelRule> =
                rulesStore.values.filter { it.status == SentinelRuleStatus.ARMED }
            override suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule> =
                rulesStore.values.filter { it.status == status }
            override suspend fun upsertRule(rule: SentinelRule): Long {
                val id = if (rule.id > 0L) rule.id else (rulesStore.keys.maxOrNull() ?: 0L) + 1L
                rulesStore[id] = rule.copy(id = id)
                rulesFlow.value = rulesStore.values.toList()
                return id
            }
            override suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus) {}
            override suspend fun updateRuleStatusWithNote(
                ruleId: Long,
                status: SentinelRuleStatus,
                note: String?,
                lastSubmittedOrderId: String?
            ) {}
            override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) {
                rulesStore.replaceAll { _, r ->
                    if (r.status == SentinelRuleStatus.ARMED && r.executionMode == executionMode) {
                        r.copy(status = SentinelRuleStatus.PAUSED, lastTriggerNote = note)
                    } else {
                        r
                    }
                }
                rulesFlow.value = rulesStore.values.toList()
            }
            override suspend fun deleteRule(ruleId: Long) {
                rulesStore.remove(ruleId)
                rulesFlow.value = rulesStore.values.toList()
            }
            override suspend fun recordAuditEvent(
                category: String,
                severity: String,
                symbol: String?,
                executionMode: String,
                message: String,
                metadataJson: String?
            ) {}
        }
        val modeFlow = MutableStateFlow(ExecutionMode.SHADOW)
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns modeFlow
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(com.schwabquant.app.data.remote.streamer.StreamerConnectionState.DISCONNECTED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val coordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { serviceStatus } returns MutableStateFlow(com.schwabquant.app.domain.model.SentinelServiceStatus())
            every { ruleTelemetry } returns MutableStateFlow(emptyMap())
            every { activeExecutionCount } returns MutableStateFlow(0)
        }
        val orderRepo = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
            every { observeRecentAuditLogs(any()) } returns MutableStateFlow(emptyList())
        }
        val portfolioRepo = mockk<PortfolioRepository>(relaxed = true) {
            every { observePositions(any()) } returns MutableStateFlow(emptyList())
        }
        val stagedOrderHolder = StagedOrderHolder()
        val viewModel = SentinelViewModel(
            preferences = prefs,
            sentinelRepository = sentinelRepo,
            streamerClient = streamer,
            runtimeCoordinator = coordinator,
            marketSessionResolver = MarketSessionResolver(),
            alertBuilder = OvernightAlertBuilder(),
            orderRepository = orderRepo,
            portfolioRepository = portfolioRepo,
            stagedOrderHolder = stagedOrderHolder
        )
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val ctx = mockk<Context>(relaxed = true)

        // In SHADOW mode, disarmAllRules() pauses SHADOW #2 while LIVE #1 remains ARMED
        viewModel.disarmAllRules(ctx)
        testScheduler.runCurrent()
        assertEquals(SentinelRuleStatus.PAUSED, rulesStore[2L]?.status)
        assertEquals(SentinelRuleStatus.ARMED, rulesStore[1L]?.status)

        // In SHADOW mode, deleteRule(liveRuleId=1) and deleteRule(executingRuleId=3) are both rejected
        viewModel.deleteRule(1L)
        testScheduler.runCurrent()
        assertNotNull(rulesStore[1L])

        viewModel.deleteRule(3L)
        testScheduler.runCurrent()
        assertNotNull(rulesStore[3L])

        // Deleting SHADOW paused rule #2 succeeds
        viewModel.deleteRule(2L)
        testScheduler.runCurrent()
        assertNull(rulesStore[2L])

        // LOW-4: Invalid equity symbols (spaces, commas, 21-char OCC) rejected by addRule
        assertFalse(
            viewModel.addRule(
                NewSentinelRuleInput("GOOG,SPY", SentinelRuleType.LONG_STOP_LOSS, "260.00", "10"),
                ctx
            )
        )
        assertFalse(
            viewModel.addRule(
                NewSentinelRuleInput("IWM   261218C00235000", SentinelRuleType.LONG_STOP_LOSS, "260.00", "10"),
                ctx
            )
        )

        // CRITICAL-1: stageEscalatedExitReprice looks up latest rule from repository (getting ORD-2 instead of stale ORD-1)
        rulesStore[4L] = SentinelRule(
            id = 4L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("210.00"),
            quantity = 10,
            status = SentinelRuleStatus.UNFILLED_ESCALATED,
            executionMode = ExecutionMode.SHADOW,
            lastSubmittedOrderId = "SHADOW-2"
        )
        val staleUiRule = rulesStore[4L]!!.copy(lastSubmittedOrderId = "SHADOW-1")
        viewModel.stageEscalatedExitReprice(staleUiRule)
        testScheduler.runCurrent()
        assertEquals("SHADOW-2", stagedOrderHolder.activeOrderDraft.value?.replacePriorOrderId)

        collectJob.cancel()
    }
}
