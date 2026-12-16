package com.schwabquant.app.service

import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MicrostructureEvalOutcome
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class ShadowReplaySimulatorTest {

    @Test
    fun `refuses all simulator actions in LIVE mode without mutating rules or staging drafts`() = runTest {
        val shadowRule = SentinelRule(
            id = 10L,
            symbol = "GOOG",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("270.00"),
            quantity = 10,
            status = SentinelRuleStatus.PAUSED,
            executionMode = ExecutionMode.SHADOW
        )
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val stagedOrderHolder = StagedOrderHolder()
        val simulator = createSimulator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(true),
            stagedOrderHolder = stagedOrderHolder
        )

        assertTrue(simulator.simulateStopHuntWick(shadowRule, this).isFailure)
        assertTrue(simulator.simulateSpreadBlowout(shadowRule, this).isFailure)
        assertTrue(simulator.simulateConfirmedPmBreak(shadowRule, this).isFailure)
        assertTrue(simulator.simulateOvernightAlert(shadowRule, this).isFailure)

        coVerify(exactly = 0) { sentinelRepository.updateRuleStatusWithNote(any(), any(), any(), any()) }
        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `refuses LIVE rules while in SHADOW mode without mutating status or wiping lastSubmittedOrderId`() = runTest {
        val liveEscalatedRule = SentinelRule(
            id = 99L,
            symbol = "GOOG",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("270.00"),
            quantity = 10,
            status = SentinelRuleStatus.UNFILLED_ESCALATED,
            lastSubmittedOrderId = "1002345678",
            executionMode = ExecutionMode.LIVE
        )
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val stagedOrderHolder = StagedOrderHolder()
        val simulator = createSimulator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(false),
            stagedOrderHolder = stagedOrderHolder
        )

        assertTrue(simulator.simulateStopHuntWick(liveEscalatedRule, this).isFailure)
        assertTrue(simulator.simulateSpreadBlowout(liveEscalatedRule, this).isFailure)
        assertTrue(simulator.simulateConfirmedPmBreak(liveEscalatedRule, this).isFailure)
        assertTrue(simulator.simulateOvernightAlert(liveEscalatedRule, this).isFailure)

        coVerify(exactly = 0) { sentinelRepository.updateRuleStatusWithNote(any(), any(), any(), any()) }
        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `mid-simulation LIVE mode flip aborts before tick execution or staging`() = runTest {
        val pausedShadowRule = SentinelRule(
            id = 401L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("200.00"),
            quantity = 2,
            holdSeconds = 0,
            minConsecutiveTicks = 2,
            maxSpreadPct = 1.5,
            status = SentinelRuleStatus.PAUSED,
            executionMode = ExecutionMode.SHADOW
        )
        val isLiveFlow = MutableStateFlow(false)
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true) {
            coEvery {
                updateRuleStatusWithNote(401L, SentinelRuleStatus.ARMED, null, null)
            } coAnswers {
                isLiveFlow.value = true
            }
        }
        val stagedOrderHolder = StagedOrderHolder()
        val simulator = createSimulator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = isLiveFlow,
            stagedOrderHolder = stagedOrderHolder
        )

        val abortedBreak = simulator.simulateConfirmedPmBreak(pausedShadowRule, this)
        assertTrue(abortedBreak.isFailure)

        isLiveFlow.value = false
        val abortedOvernight = simulator.simulateOvernightAlert(pausedShadowRule, this)
        assertTrue(abortedOvernight.isFailure)

        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `simulateStopHuntWick resets tracker to WATCHING with zero orders and logs audit`() = runTest {
        val shadowRule = SentinelRule(
            id = 201L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("140.00"),
            quantity = 5,
            holdSeconds = 10,
            minConsecutiveTicks = 3,
            executionMode = ExecutionMode.SHADOW
        )
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val runtimeCoordinator = createRuntimeCoordinator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(false)
        )
        val simulator = ShadowReplaySimulator(
            sentinelRepository = sentinelRepository,
            runtimeCoordinator = runtimeCoordinator,
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) { every { isLiveMode } returns flowOf(false) },
            stagedOrderHolder = StagedOrderHolder(),
            nowProvider = { 1_000_000L }
        )

        val res = simulator.simulateStopHuntWick(shadowRule, this)
        assertTrue(res.isSuccess)
        assertEquals(MicrostructureEvalOutcome.WATCHING, runtimeCoordinator.ruleTelemetry.value[201L]?.outcome)
        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            sentinelRepository.recordAuditEvent(
                category = "SHADOW_SIM_STOP_HUNT_WICK",
                severity = "INFO",
                symbol = "NVDA",
                executionMode = ExecutionMode.SHADOW.name,
                message = any(),
                metadataJson = any()
            )
        }
    }

    @Test
    fun `simulateSpreadBlowout clears prior tracker, suppresses wide spread, and logs audit`() = runTest {
        val shadowRule = SentinelRule(
            id = 301L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("200.00"),
            quantity = 2,
            holdSeconds = 0,
            minConsecutiveTicks = 2,
            maxSpreadPct = 1.5,
            executionMode = ExecutionMode.SHADOW
        )
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true) {
            coEvery { getArmedRulesOnce() } returns listOf(shadowRule)
        }
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val runtimeCoordinator = createRuntimeCoordinator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(false)
        )
        val simulator = ShadowReplaySimulator(
            sentinelRepository = sentinelRepository,
            runtimeCoordinator = runtimeCoordinator,
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) { every { isLiveMode } returns flowOf(false) },
            stagedOrderHolder = StagedOrderHolder(),
            nowProvider = { 5_000L }
        )

        // Seed 1 prior breach tick on tracker #301
        runtimeCoordinator.evaluateIncomingQuote(
            quote = com.schwabquant.app.data.remote.streamer.LiveEquityQuote(
                "AAPL",
                bidPrice = 199.00,
                askPrice = 199.10,
                securityStatus = "Normal"
            ),
            scope = this,
            sessionOverride = com.schwabquant.app.domain.usecase.MarketSessionWindow.REGULAR,
            nowEpochMs = 1_000L
        )
        runCurrent()
        assertEquals(1, runtimeCoordinator.ruleTelemetry.value[301L]?.consecutiveTicks)

        val spreadResult = simulator.simulateSpreadBlowout(shadowRule, this)
        assertTrue(spreadResult.isSuccess)
        assertEquals(0, runtimeCoordinator.ruleTelemetry.value[301L]?.consecutiveTicks)
        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            sentinelRepository.recordAuditEvent(
                category = "SHADOW_SIM_SPREAD_BLOWOUT",
                severity = "INFO",
                symbol = "AAPL",
                executionMode = ExecutionMode.SHADOW.name,
                message = any(),
                metadataJson = any()
            )
        }
    }

    @Test
    fun `simulateConfirmedPmBreak executes stop-loss synchronously and stages biometric buy for DIP_BUY_ANTI_KNIFE`() = runTest {
        val stopRule = SentinelRule(
            id = 402L,
            symbol = "SPY",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("580.00"),
            quantity = 4,
            holdSeconds = 1,
            minConsecutiveTicks = 3,
            executionMode = ExecutionMode.SHADOW
        )
        val dipRule = SentinelRule(
            id = 403L,
            symbol = "AMD",
            ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
            triggerPrice = BigDecimal("130.00"),
            quantity = 5,
            executionMode = ExecutionMode.SHADOW
        )
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true) {
            coEvery {
                executeTriggeredRule(
                    rule = stopRule,
                    quote = any(),
                    session = any(),
                    simulateImmediateShadowFill = any(),
                    allowSessionOverride = true,
                    bypassHoldTimer = any(),
                    triggerReasonTag = any()
                )
            } returns SentinelExecutionOutcome.Filled(
                ruleId = 402L,
                orderId = "SHADOW-402",
                fillPrice = BigDecimal("579.00"),
                executionMode = ExecutionMode.SHADOW,
                message = "Shadow stop filled SPY"
            )
        }
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val runtimeCoordinator = createRuntimeCoordinator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(false)
        )
        val stagedOrderHolder = StagedOrderHolder()
        val simulator = ShadowReplaySimulator(
            sentinelRepository = sentinelRepository,
            runtimeCoordinator = runtimeCoordinator,
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) { every { isLiveMode } returns flowOf(false) },
            stagedOrderHolder = stagedOrderHolder,
            nowProvider = { 10_000L }
        )

        val stopRes = simulator.simulateConfirmedPmBreak(stopRule, this)
        assertTrue(stopRes.isSuccess)
        assertEquals("Shadow stop filled SPY", stopRes.getOrNull())
        assertEquals(0, runtimeCoordinator.activeExecutionCount.value)

        val dipRes = simulator.simulateConfirmedPmBreak(dipRule, this)
        assertTrue(dipRes.isSuccess)
        val stagedDraft = stagedOrderHolder.activeOrderDraft.value
        assertNotNull(stagedDraft)
        assertEquals("AMD", stagedDraft?.underlyingSymbol)
        assertEquals(OrderSide.BUY, stagedDraft?.legs?.single()?.side)
        coVerify(exactly = 0) {
            executionStateMachine.executeTriggeredRule(rule = dipRule, quote = any(), session = any(), any(), any(), any(), any())
        }
    }

    @Test
    fun `simulateOvernightAlert fires EXTO alert with zero broker order and stages 7AM SEAMLESS LIMIT`() = runTest {
        val shadowRule = SentinelRule(
            id = 501L,
            symbol = "QQQ",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("500.00"),
            quantity = 3,
            holdSeconds = 0,
            minConsecutiveTicks = 1,
            executionMode = ExecutionMode.SHADOW
        )
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val stagedOrderHolder = StagedOrderHolder()
        val simulator = createSimulator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = MutableStateFlow(false),
            stagedOrderHolder = stagedOrderHolder
        )

        val res = simulator.simulateOvernightAlert(shadowRule, this)
        runCurrent()
        assertTrue(res.isSuccess)
        val draft = stagedOrderHolder.activeOrderDraft.value
        assertNotNull(draft)
        assertEquals("QQQ", draft?.underlyingSymbol)
        coVerify(exactly = 0) { executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any()) }
    }

    private fun createRuntimeCoordinator(
        sentinelRepository: SentinelRepository,
        executionStateMachine: SentinelExecutionStateMachine,
        isLiveFlow: MutableStateFlow<Boolean>
    ): SentinelRuntimeCoordinator = SentinelRuntimeCoordinator(
        sentinelRepository = sentinelRepository,
        antiStopHuntEvaluator = AntiStopHuntEvaluator(),
        marketSessionResolver = MarketSessionResolver(),
        executionStateMachine = executionStateMachine,
        alertBuilder = OvernightAlertBuilder(),
        preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns isLiveFlow
            every { executionMode } returns flowOf(if (isLiveFlow.value) ExecutionMode.LIVE else ExecutionMode.SHADOW)
        }
    )

    private fun createSimulator(
        sentinelRepository: SentinelRepository,
        executionStateMachine: SentinelExecutionStateMachine,
        isLiveFlow: MutableStateFlow<Boolean>,
        stagedOrderHolder: StagedOrderHolder
    ): ShadowReplaySimulator {
        val coordinator = createRuntimeCoordinator(
            sentinelRepository = sentinelRepository,
            executionStateMachine = executionStateMachine,
            isLiveFlow = isLiveFlow
        )
        return ShadowReplaySimulator(
            sentinelRepository = sentinelRepository,
            runtimeCoordinator = coordinator,
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
                every { isLiveMode } returns isLiveFlow
            },
            stagedOrderHolder = stagedOrderHolder,
            nowProvider = { 10_000L }
        )
    }
}
