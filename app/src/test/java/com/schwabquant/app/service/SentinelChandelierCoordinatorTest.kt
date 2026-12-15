package com.schwabquant.app.service

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierKTier
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierState
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.MicrostructureEvalOutcome
import com.schwabquant.app.domain.model.RuleRuntimeTelemetry
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class SentinelChandelierCoordinatorTest {

    @Test
    fun `warms up ATR from pre-entry bars, catches up missed settled bars without double-stepping, and applies 0_10x ATR hysteresis`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0)),
            extensionEmaPeriod = 3
        )
        // Entry at 10:00 ET (bar starts at 09:45 = 1770303900L -> settled by 10:00)
        val t0930 = ZonedDateTime.of(2026, 2, 5, 9, 30, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t0945 = t0930 + 900L
        val t1000 = t0945 + 900L
        val t1015 = t1000 + 900L
        val t1030 = t1015 + 900L
        val t1045 = t1030 + 900L // unsettled at now = 10:50 ET

        // Pre-entry warmup bars: 09:30 (TR=2.0), 09:45 (TR=2.0) -> ATR = 2.0
        // Entry = 100.0, initialStop = 94.0 at entryEpochSeconds = t1000 (10:00 ET)
        val initialState = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = 100.0,
            initialStop = 94.0,
            entryEpochSeconds = t1000,
            atrSeed = null
        )
        val rule = SentinelRule(
            id = 11L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("94.00"),
            quantity = 10,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = initialState,
            chandelierLastProcessedBarEpochSeconds = null,
            chandelierLastSyncedTriggerPrice = 94.0
        )
        val repo = FakeSentinelRepository(rule)

        val candles = listOf(
            ChartCandle(t0930, 99.0, 100.0, 98.0, 99.0, 1000L), // pre-entry TR=2
            ChartCandle(t0945, 99.0, 101.0, 99.0, 100.0, 1000L), // <= entryEpoch -> skipped on step, wait: < entryEpoch for warmup!
            // Bar 10:00: close=101 -> TR=2, ATR=2.0, cand=101-4=97.0 > 94 -> CHANDELIER_ACTIVE -> immediate sync to 97.00
            ChartCandle(t1000, 100.0, 101.0, 99.0, 101.0, 1000L),
            // Bar 10:15: close=101.10 -> TR=2, ATR=2.0, cand=101.10-4=97.10 -> delta=0.10 < 0.20 (0.10*2.0) -> NO sync (trigger stays 97.00!)
            ChartCandle(t1015, 101.0, 102.0, 100.0, 101.10, 1000L),
            // Bar 10:30: close=101.30 -> TR=2, ATR=2.0, cand=101.30-4=97.30 -> delta=0.30 >= 0.20 -> SYNC to 97.30!
            ChartCandle(t1030, 101.10, 102.0, 100.0, 101.30, 1000L),
            // Bar 10:45: unsettled at 10:50 ET -> MUST be ignored
            ChartCandle(t1045, 101.30, 120.0, 80.0, 85.0, 1000L)
        )

        val marketDataRepo = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "NVDA",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("NVDA", ChartTimeframe.M15, candles, MarketDataOrigin.DEMO)
            )
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }
        val nowAt1050 = ZonedDateTime.of(2026, 2, 5, 10, 50, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()

        val coordinator = SentinelChandelierCoordinator(
            sentinelRepository = repo,
            marketDataRepository = marketDataRepo,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowAt1050), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )

        val syncCallbacks = mutableListOf<Long>()
        var exitDispatches = 0
        var overnightDispatches = 0

        coordinator.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowAt1050,
            onTriggerSynced = { syncCallbacks += it },
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> exitDispatches++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> overnightDispatches++; true }
        )

        val updated = repo.getRuleById(11L)!!
        assertEquals(0, exitDispatches)
        assertEquals(0, overnightDispatches)
        assertEquals(2, syncCallbacks.size, "Must sync at 10:00 transition (97.00) and 10:30 >= 0.10*ATR (97.30), skipping 10:15")
        assertEquals(t1030, updated.chandelierLastProcessedBarEpochSeconds)
        assertEquals(3, updated.chandelierState!!.barsProcessed)
        assertEquals(97.30, updated.chandelierState!!.activeStop, 1e-9)
        assertEquals(BigDecimal("97.30"), updated.triggerPrice)
        assertEquals(97.30, updated.chandelierLastSyncedTriggerPrice!!, 1e-9)

        // Second pass at same timestamp must NOT double-step t1000..t1030
        coordinator.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowAt1050,
            onTriggerSynced = { syncCallbacks += it },
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> exitDispatches++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> overnightDispatches++; true }
        )
        assertEquals(3, repo.getRuleById(11L)!!.chandelierState!!.barsProcessed)
        assertEquals(2, syncCallbacks.size)
    }

    @Test
    fun `GAP_OPEN and BAR_CLOSE_BREACH persist TRIGGERED, honor OVERNIGHT_EXTO alert-only block, and suppress spread blowouts`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val state = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = t0945)

        val rule = SentinelRule(
            id = 21L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 4,
            maxSpreadPct = 1.5,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = state
        )

        // 1. Spread blowout suppresses trigger WITHOUT persisting TRIGGERED or dispatching
        val wideRepo = FakeSentinelRepository(rule)
        val wideStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(
                mapOf("AAPL" to LiveEquityQuote("AAPL", bidPrice = 93.0, askPrice = 98.0, securityStatus = "Normal"))
            )
        }
        val gapBar = listOf(ChartCandle(t1000, open = 94.0, high = 95.0, low = 93.0, close = 93.5, volume = 500L))
        val marketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "AAPL",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("AAPL", ChartTimeframe.M15, gapBar, MarketDataOrigin.DEMO)
            )
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }
        val nowRth = t1000 + 905L
        val telemetryMap = mutableMapOf<Long, RuleRuntimeTelemetry>()
        var rthExits = 0

        val wideCoord = SentinelChandelierCoordinator(
            sentinelRepository = wideRepo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = wideStreamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        wideCoord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowRth,
            onTelemetryUpdate = { id, t -> telemetryMap[id] = t },
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> rthExits++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        assertEquals(0, rthExits)
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, wideRepo.getRuleById(21L)!!.chandelierState!!.phase)
        assertEquals(MicrostructureEvalOutcome.SPREAD_BLOWOUT_SUPPRESSED, telemetryMap[21L]?.outcome)

        // 2. Normal spread during RTH persists TRIGGERED and dispatches GAP_OPEN
        val okStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(
                mapOf("AAPL" to LiveEquityQuote("AAPL", bidPrice = 93.90, askPrice = 94.10, securityStatus = "Normal"))
            )
        }
        val okCoord = SentinelChandelierCoordinator(
            sentinelRepository = wideRepo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = okStreamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var capturedReason: String? = null
        okCoord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, reason, _ ->
                rthExits++
                capturedReason = reason
                true
            },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        assertEquals(1, rthExits)
        assertEquals("GAP_OPEN", capturedReason)
        assertEquals(ChandelierPhase.TRIGGERED, wideRepo.getRuleById(21L)!!.chandelierState!!.phase)

        // 3. Overnight EXTO session routes BAR_CLOSE_BREACH strictly to alert-only (zero broker exit)
        val t1945 = ZonedDateTime.of(2026, 2, 5, 19, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val nowExto = ZonedDateTime.of(2026, 2, 5, 20, 5, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val extoRule = rule.copy(
            id = 22L,
            chandelierState = ChandelierExitEngine.initialize(config, 100.0, 95.0, entryEpochSeconds = t0945)
        )
        val extoRepo = FakeSentinelRepository(extoRule)
        val barCloseBreach = listOf(ChartCandle(t1945, open = 96.0, high = 97.0, low = 94.0, close = 94.5, volume = 500L))
        val extoMarketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "AAPL",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("AAPL", ChartTimeframe.M15, barCloseBreach, MarketDataOrigin.DEMO)
            )
        }
        val extoCoord = SentinelChandelierCoordinator(
            sentinelRepository = extoRepo,
            marketDataRepository = extoMarketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowExto), MarketSessionResolver.NY_ZONE)),
            streamerClient = okStreamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var extoExits = 0
        var extoAlerts = 0
        var alertReason: String? = null
        extoCoord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowExto,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> extoExits++; true },
            onDispatchOvernightAlert = { _, _, _, reason ->
                extoAlerts++
                alertReason = reason
                true
            }
        )
        assertEquals(0, extoExits)
        assertEquals(1, extoAlerts)
        assertEquals("BAR_CLOSE_BREACH", alertReason)
        assertEquals(ChandelierPhase.TRIGGERED, extoRepo.getRuleById(22L)!!.chandelierState!!.phase)
    }

    @Test
    fun `SentinelRuntimeCoordinator ignores live ticks for BAR_CLOSE Chandelier rules while honoring Shadow Mode isolation`() = runTest {
        val barCloseConfig = ChandelierConfig(
            side = PositionSide.LONG,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE
        )
        val barCloseRule = SentinelRule(
            id = 31L,
            symbol = "GOOG",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("270.00"),
            quantity = 5,
            holdSeconds = 0,
            minConsecutiveTicks = 1,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.D1,
            chandelierState = ChandelierExitEngine.initialize(barCloseConfig, 280.0, 270.0, 1_000L)
        )
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true)
        val runtimeCoord = SentinelRuntimeCoordinator(
            sentinelRepository = FakeSentinelRepository(barCloseRule),
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(),
            executionStateMachine = executionStateMachine,
            alertBuilder = OvernightAlertBuilder(),
            streamerClient = mockk(relaxed = true),
            preferences = mockk(relaxed = true) {
                every { isLiveMode } returns flowOf(false)
            },
            stagedOrderHolder = StagedOrderHolder()
        )

        // Even with bid well below trigger, BAR_CLOSE rule does NOT trigger on live Streamer tick
        runtimeCoord.evaluateIncomingQuote(
            quote = LiveEquityQuote("GOOG", bidPrice = 260.0, askPrice = 260.10, securityStatus = "Normal"),
            scope = this,
            sessionOverride = MarketSessionWindow.REGULAR,
            nowEpochMs = 2_000L
        )
        runCurrent()
        coVerify(exactly = 0) {
            executionStateMachine.executeTriggeredRule(any(), any(), any(), any(), any(), any(), any())
        }
        assertEquals(MicrostructureEvalOutcome.WATCHING, runtimeCoord.ruleTelemetry.value[31L]?.outcome)
    }

    @Test
    fun `computeNextPollDelayMs pins to America New_York session boundaries`() {
        // 10:02:00 ET weekday -> next 5m close + 5s buffer = 10:05:05 ET = 185s
        val t1002 = ZonedDateTime.of(2026, 2, 5, 10, 2, 0, 0, MarketSessionResolver.NY_ZONE).toInstant()
        assertEquals(
            185_000L,
            SentinelChandelierCoordinator.computeNextPollDelayMs(setOf(ChandelierBarTimeframe.M5), t1002)
        )

        // 15:58:00 ET weekday for D1 -> 16:00:05 ET = 125s
        val t1558 = ZonedDateTime.of(2026, 2, 5, 15, 58, 0, 0, MarketSessionResolver.NY_ZONE).toInstant()
        assertEquals(
            125_000L,
            SentinelChandelierCoordinator.computeNextPollDelayMs(setOf(ChandelierBarTimeframe.D1), t1558)
        )
    }

    @Test
    fun `HIGH-1 runtime coordinator rolls back TRIGGERED phase on spread suppression so rule recovers once spread normalizes`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0930 = ZonedDateTime.of(2026, 2, 5, 9, 30, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t0945 = t0930 + 900L
        val t1000 = t0945 + 900L
        val t1015 = t1000 + 900L
        val nowRth = t1015 + 300L

        val initialState = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = 100.0,
            initialStop = 95.0,
            entryEpochSeconds = t0945
        )
        val rule = SentinelRule(
            id = 41L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 10,
            maxSpreadPct = 1.5,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = initialState,
            chandelierLastProcessedBarEpochSeconds = t0945,
            chandelierLastSyncedTriggerPrice = 95.0
        )
        val repo = FakeSentinelRepository(rule)
        val breachBar = listOf(ChartCandle(t1000, open = 96.0, high = 97.0, low = 94.0, close = 94.2, volume = 1000L))
        val marketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "NVDA",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("NVDA", ChartTimeframe.M15, breachBar, MarketDataOrigin.DEMO)
            )
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }
        val rthResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE))
        val chandelierCoord = SentinelChandelierCoordinator(
            sentinelRepository = repo,
            marketDataRepository = marketData,
            marketSessionResolver = rthResolver,
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher,
            clock = Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)
        )

        var callCount = 0
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true) {
            every { getActiveRuleIds() } returns emptySet()
            coEvery {
                executeTriggeredRule(any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                callCount++
                val r = firstArg<SentinelRule>()
                if (callCount == 1) {
                    // Defense-in-depth spread suppression exits early leaving status == ARMED
                    SentinelExecutionOutcome.Failed(r.id, "Spread blowout suppressed")
                } else {
                    repo.updateRuleStatusWithNote(r.id, SentinelRuleStatus.TRIGGERED_FILLED, "Filled")
                    SentinelExecutionOutcome.Filled(
                        ruleId = r.id,
                        orderId = "SHADOW-41",
                        fillPrice = BigDecimal("94.10"),
                        executionMode = ExecutionMode.SHADOW,
                        message = "Filled"
                    )
                }
            }
        }
        val runtimeCoord = SentinelRuntimeCoordinator(
            sentinelRepository = repo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = rthResolver,
            executionStateMachine = executionStateMachine,
            alertBuilder = OvernightAlertBuilder(),
            streamerClient = streamer,
            preferences = prefs,
            stagedOrderHolder = StagedOrderHolder(),
            chandelierCoordinator = chandelierCoord
        )

        // Pass 1: Spread suppression aborts non-terminally -> runtime coordinator MUST roll back phase & lastProcessed
        runtimeCoord.syncChandelierPollingLoop(this, listOf(rule), ExecutionMode.SHADOW)
        runCurrent()
        runtimeCoord.stopChandelierPolling()

        val afterSuppression = repo.getRuleById(41L)!!
        assertEquals(1, callCount)
        assertEquals(SentinelRuleStatus.ARMED, afterSuppression.status)
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, afterSuppression.chandelierState!!.phase)
        assertEquals(t0945, afterSuppression.chandelierLastProcessedBarEpochSeconds)

        // Pass 2: Spread normalizes -> rule re-evaluates t1000 and fills cleanly
        runtimeCoord.syncChandelierPollingLoop(this, listOf(afterSuppression), ExecutionMode.SHADOW)
        runCurrent()
        runtimeCoord.stopChandelierPolling()

        val afterFill = repo.getRuleById(41L)!!
        assertEquals(2, callCount)
        assertEquals(SentinelRuleStatus.TRIGGERED_FILLED, afterFill.status)
        assertEquals(ChandelierPhase.TRIGGERED, afterFill.chandelierState!!.phase)
        assertEquals(t1000, afterFill.chandelierLastProcessedBarEpochSeconds)
    }

    @Test
    fun `HIGH-1 rejected RTH exit or overnight alert dispatch rolls back TRIGGERED phase and lastProcessed`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val nowRth = t1000 + 905L
        val state = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = t0945)

        val rthRule = SentinelRule(
            id = 42L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 4,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = state,
            chandelierLastProcessedBarEpochSeconds = t0945
        )
        val rthRepo = FakeSentinelRepository(rthRule)
        val breachBar = listOf(ChartCandle(t1000, open = 96.0, high = 97.0, low = 94.0, close = 94.5, volume = 500L))
        val marketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "AAPL",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("AAPL", ChartTimeframe.M15, breachBar, MarketDataOrigin.DEMO)
            )
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }
        val rthCoord = SentinelChandelierCoordinator(
            sentinelRepository = rthRepo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        val cancelledScope = CoroutineScope(SupervisorJob()).apply { cancel() }
        rthCoord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = cancelledScope,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> false },
            onDispatchOvernightAlert = { _, _, _, _ -> false }
        )
        val rolledBackRth = rthRepo.getRuleById(42L)!!
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, rolledBackRth.chandelierState!!.phase)
        assertEquals(t0945, rolledBackRth.chandelierLastProcessedBarEpochSeconds)

        // Overnight EXTO rejection (e.g. !scope.isActive returning false) also rolls back
        val t1945 = ZonedDateTime.of(2026, 2, 5, 19, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val nowExto = ZonedDateTime.of(2026, 2, 5, 20, 5, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val extoRule = rthRule.copy(id = 43L, chandelierLastProcessedBarEpochSeconds = t0945)
        val extoRepo = FakeSentinelRepository(extoRule)
        val extoMarketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "AAPL",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult(
                    "AAPL",
                    ChartTimeframe.M15,
                    listOf(ChartCandle(t1945, open = 96.0, high = 97.0, low = 94.0, close = 94.5, volume = 500L)),
                    MarketDataOrigin.DEMO
                )
            )
        }
        val extoCoord = SentinelChandelierCoordinator(
            sentinelRepository = extoRepo,
            marketDataRepository = extoMarketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowExto), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        extoCoord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = cancelledScope,
            nowEpochSeconds = nowExto,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> false },
            onDispatchOvernightAlert = { _, _, _, _ -> false }
        )
        val rolledBackExto = extoRepo.getRuleById(43L)!!
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, rolledBackExto.chandelierState!!.phase)
        assertEquals(t0945, rolledBackExto.chandelierLastProcessedBarEpochSeconds)
    }

    @Test
    fun `HIGH-1 self-healing guard repairs ARMED zombie TRIGGERED row while preserving lastProcessed`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val t1015 = t1000 + 900L
        val nowRth = t1015 + 905L

        // Zombie 1: ARMED with TRIGGERED phase and activeStop (97.50) > initialStop (94.0) -> CHANDELIER_ACTIVE
        val zombieActiveState = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = 100.0,
            initialStop = 94.0,
            entryEpochSeconds = t0945
        ).copy(
            atr = 2.0,
            atrReady = true,
            trWarmupCount = 2,
            prevSettledClose = 101.0,
            anchorExtreme = 101.5,
            activeStop = 97.50,
            phase = ChandelierPhase.TRIGGERED,
            barsProcessed = 2
        )
        // Zombie 2: ARMED with TRIGGERED phase and activeStop == initialStop (94.0) -> INITIAL_STRUCTURAL
        val zombieInitialState = zombieActiveState.copy(activeStop = 94.0, phase = ChandelierPhase.TRIGGERED)

        val rule1 = SentinelRule(
            id = 51L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("97.50"),
            quantity = 10,
            status = SentinelRuleStatus.ARMED,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = zombieActiveState,
            chandelierLastProcessedBarEpochSeconds = t1000,
            chandelierLastSyncedTriggerPrice = 97.50
        )
        val rule2 = rule1.copy(
            id = 52L,
            symbol = "AMD",
            triggerPrice = BigDecimal("94.00"),
            chandelierState = zombieInitialState,
            chandelierLastProcessedBarEpochSeconds = t1015,
            chandelierLastSyncedTriggerPrice = 94.00
        )
        val repo = FakeSentinelRepository(rule1).apply { upsertRuleBlocking(rule2) }
        val nvdaBars = listOf(
            ChartCandle(t1000, open = 97.0, high = 97.5, low = 96.0, close = 96.5, volume = 500L), // prior trigger bar -> skipped via lastProcessed
            ChartCandle(t1015, open = 98.0, high = 104.0, low = 98.0, close = 103.5, volume = 500L) // rally bar steps cleanly
        )
        val amdBars = listOf(
            ChartCandle(t1015, open = 98.0, high = 100.0, low = 97.0, close = 99.0, volume = 500L)
        )
        val marketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "NVDA",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("NVDA", ChartTimeframe.M15, nvdaBars, MarketDataOrigin.DEMO)
            )
            coEvery {
                getChartCandles(
                    symbol = "AMD",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("AMD", ChartTimeframe.M15, amdBars, MarketDataOrigin.DEMO)
            )
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }
        val coord = SentinelChandelierCoordinator(
            sentinelRepository = repo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var exitDispatches = 0
        coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> exitDispatches++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )

        assertEquals(0, exitDispatches, "Self-healed rule must not re-fire prior triggering bar t1000")
        val repaired1 = repo.getRuleById(51L)!!
        assertEquals(ChandelierPhase.CHANDELIER_ACTIVE, repaired1.chandelierState!!.phase)
        assertEquals(t1015, repaired1.chandelierLastProcessedBarEpochSeconds)
        assertEquals(3, repaired1.chandelierState!!.barsProcessed)

        val repaired2 = repo.getRuleById(52L)!!
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, repaired2.chandelierState!!.phase)
        assertEquals(t1015, repaired2.chandelierLastProcessedBarEpochSeconds)
    }

    @Test
    fun `MEDIUM-1 includes settled entry bar t0 for 1D mid-session and 15m mid-bar entries without look-ahead exit`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(false)
        }

        // 1. 1D mid-session entry: armed Tuesday 10:30 ET; Tuesday daily bar settles at 16:00 ET
        val monDailyStart = ZonedDateTime.of(2026, 2, 2, 0, 0, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val tueEntryEpoch = ZonedDateTime.of(2026, 2, 3, 10, 30, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val tueDailyStart = ZonedDateTime.of(2026, 2, 3, 0, 0, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val tueEval1605 = ZonedDateTime.of(2026, 2, 3, 16, 5, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()

        val d1Rule = SentinelRule(
            id = 61L,
            symbol = "AAPL",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 10,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.D1,
            chandelierState = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = tueEntryEpoch),
            chandelierLastSyncedTriggerPrice = 95.0
        )
        val d1Repo = FakeSentinelRepository(d1Rule)
        val d1Candles = listOf(
            ChartCandle(monDailyStart, open = 98.0, high = 102.0, low = 98.0, close = 100.0, volume = 1000L), // pre-entry TR = 4.0
            // t0 open=94.0 <= initialStop 95.0 proves entry-bar exit isolation; TR = max(11, 4, 7) = 11.0 -> ATR = (4+11)/2 = 7.5
            ChartCandle(tueDailyStart, open = 94.0, high = 104.0, low = 93.0, close = 103.0, volume = 1000L)
        )
        val d1MarketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "AAPL",
                    timeframe = ChartTimeframe.D1,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("AAPL", ChartTimeframe.D1, d1Candles, MarketDataOrigin.DEMO)
            )
        }
        val d1Coord = SentinelChandelierCoordinator(
            sentinelRepository = d1Repo,
            marketDataRepository = d1MarketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(tueEval1605), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var d1Exits = 0
        d1Coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = tueEval1605,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> d1Exits++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        val d1Updated = d1Repo.getRuleById(61L)!!
        assertEquals(0, d1Exits, "Entry bar t0 must never trigger exit")
        assertEquals(1, d1Updated.chandelierState!!.barsProcessed)
        assertEquals(tueDailyStart, d1Updated.chandelierLastProcessedBarEpochSeconds)
        assertEquals(103.0, d1Updated.chandelierState!!.anchorExtreme, 1e-9)
        assertEquals(103.0, d1Updated.chandelierState!!.prevSettledClose!!, 1e-9)
        assertTrue(d1Updated.chandelierState!!.atrReady)
        assertEquals(7.5, d1Updated.chandelierState!!.atr!!, 1e-9)

        // 2. 15m mid-bar entry: armed 10:03 ET; 10:00–10:15 bar settles at 10:15 ET
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val t1003 = t1000 + 180L
        val eval101505 = t1000 + 905L

        val m15Rule = SentinelRule(
            id = 62L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 10,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = t1003),
            chandelierLastSyncedTriggerPrice = 95.0
        )
        val m15Repo = FakeSentinelRepository(m15Rule)
        val m15Candles = listOf(
            ChartCandle(t0945, open = 99.0, high = 101.0, low = 97.0, close = 100.0, volume = 1000L), // pre-entry TR = 4.0
            // t0 open=94.0 <= initialStop 95.0; TR = max(9, 3, 6) = 9.0 -> ATR = (4+9)/2 = 6.5
            ChartCandle(t1000, open = 94.0, high = 103.0, low = 94.0, close = 102.0, volume = 1000L)
        )
        val m15MarketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "NVDA",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("NVDA", ChartTimeframe.M15, m15Candles, MarketDataOrigin.DEMO)
            )
        }
        val m15Coord = SentinelChandelierCoordinator(
            sentinelRepository = m15Repo,
            marketDataRepository = m15MarketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(eval101505), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var m15Exits = 0
        m15Coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = eval101505,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> m15Exits++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        val m15Updated = m15Repo.getRuleById(62L)!!
        assertEquals(0, m15Exits, "15m entry bar t0 must never trigger exit")
        assertEquals(1, m15Updated.chandelierState!!.barsProcessed)
        assertEquals(t1000, m15Updated.chandelierLastProcessedBarEpochSeconds)
        assertEquals(102.0, m15Updated.chandelierState!!.anchorExtreme, 1e-9)
        assertEquals(102.0, m15Updated.chandelierState!!.prevSettledClose!!, 1e-9)
        assertTrue(m15Updated.chandelierState!!.atrReady)
        assertEquals(6.5, m15Updated.chandelierState!!.atr!!, 1e-9)
    }

    @Test
    fun `LOW-3 cross-mode isolation skips LIVE rules in SHADOW and aborts cleanly on mid-loop mode flip`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val nowRth = t1000 + 905L

        val shadowRule = SentinelRule(
            id = 71L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("95.00"),
            quantity = 10,
            executionMode = ExecutionMode.SHADOW,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = ChandelierExitEngine.initialize(config, 100.0, 95.0, entryEpochSeconds = t0945)
        )
        val liveRule = shadowRule.copy(
            id = 72L,
            executionMode = ExecutionMode.LIVE,
            chandelierState = ChandelierExitEngine.initialize(config, 100.0, 95.0, entryEpochSeconds = t0945)
        )
        val repo = FakeSentinelRepository(shadowRule).apply { upsertRuleBlocking(liveRule) }
        val isLiveFlow = MutableStateFlow(false)
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns isLiveFlow
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val bar = listOf(ChartCandle(t1000, open = 100.0, high = 103.0, low = 99.0, close = 102.0, volume = 500L))
        val marketData = mockk<MarketDataRepository> {
            coEvery {
                getChartCandles(
                    symbol = "NVDA",
                    timeframe = ChartTimeframe.M15,
                    executionMode = ExecutionMode.SHADOW,
                    forceRefresh = true,
                    allowLiveNetwork = true,
                    anchorEndEpochSeconds = null,
                    minDemoBars = 0
                )
            } returns Result.success(
                ChartCandlesResult("NVDA", ChartTimeframe.M15, bar, MarketDataOrigin.DEMO)
            )
        }
        val coord = SentinelChandelierCoordinator(
            sentinelRepository = repo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        assertEquals(1, repo.getRuleById(71L)!!.chandelierState!!.barsProcessed)
        assertEquals(0, repo.getRuleById(72L)!!.chandelierState!!.barsProcessed, "LIVE rule must be ignored in SHADOW mode")

        // Mid-loop mode flip during candle fetch must abort before stepping or dispatching
        val t1015 = t1000 + 900L
        val nowLater = t1015 + 905L
        val breachBar = listOf(ChartCandle(t1015, open = 94.0, high = 95.0, low = 93.0, close = 93.5, volume = 500L))
        coEvery {
            marketData.getChartCandles(
                symbol = "NVDA",
                timeframe = ChartTimeframe.M15,
                executionMode = ExecutionMode.SHADOW,
                forceRefresh = true,
                allowLiveNetwork = true,
                anchorEndEpochSeconds = null,
                minDemoBars = 0
            )
        } coAnswers {
            isLiveFlow.value = true
            Result.success(ChartCandlesResult("NVDA", ChartTimeframe.M15, breachBar, MarketDataOrigin.DEMO))
        }
        var dispatchesOnFlip = 0
        coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.SHADOW,
            scope = this,
            nowEpochSeconds = nowLater,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> dispatchesOnFlip++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> dispatchesOnFlip++; true }
        )
        assertEquals(0, dispatchesOnFlip)
        assertEquals(1, repo.getRuleById(71L)!!.chandelierState!!.barsProcessed)
        assertEquals(t1000, repo.getRuleById(71L)!!.chandelierLastProcessedBarEpochSeconds)
    }

    @Test
    fun `LIVE mode uses 7-arg mode-isolated getChartCandles with ExecutionMode_LIVE and skips stepping on failure`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 2,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        val t0945 = ZonedDateTime.of(2026, 2, 5, 9, 45, 0, 0, MarketSessionResolver.NY_ZONE).toEpochSecond()
        val t1000 = t0945 + 900L
        val nowRth = t1000 + 905L
        val liveRule = SentinelRule(
            id = 81L,
            symbol = "SPY",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            triggerPrice = BigDecimal("540.00"),
            quantity = 5,
            executionMode = ExecutionMode.LIVE,
            trailingMode = SentinelTrailingMode.CHANDELIER,
            chandelierTimeframe = ChandelierBarTimeframe.M15,
            chandelierState = ChandelierExitEngine.initialize(config, 550.0, 540.0, entryEpochSeconds = t0945)
        )
        val repo = FakeSentinelRepository(liveRule)
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns flowOf(true)
        }
        val streamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { liveQuotesSnapshot } returns MutableStateFlow(emptyMap())
        }
        val marketData = mockk<MarketDataRepository>()
        coEvery {
            marketData.getChartCandles(
                symbol = "SPY",
                timeframe = ChartTimeframe.M15,
                executionMode = ExecutionMode.LIVE,
                forceRefresh = true,
                allowLiveNetwork = true,
                anchorEndEpochSeconds = null,
                minDemoBars = 0
            )
        } returns Result.failure(IllegalStateException("Live Schwab unavailable"))

        val coord = SentinelChandelierCoordinator(
            sentinelRepository = repo,
            marketDataRepository = marketData,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.ofEpochSecond(nowRth), MarketSessionResolver.NY_ZONE)),
            streamerClient = streamer,
            preferences = prefs,
            defaultDispatcher = dispatcher,
            ioDispatcher = dispatcher
        )
        var exitDispatches = 0
        coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.LIVE,
            scope = this,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> exitDispatches++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        assertEquals(0, exitDispatches)
        assertEquals(0, repo.getRuleById(81L)!!.chandelierState!!.barsProcessed)
        coVerify(exactly = 1) {
            marketData.getChartCandles(
                symbol = "SPY",
                timeframe = ChartTimeframe.M15,
                executionMode = ExecutionMode.LIVE,
                forceRefresh = true,
                allowLiveNetwork = true,
                anchorEndEpochSeconds = null,
                minDemoBars = 0
            )
        }

        val breachBar = listOf(ChartCandle(t1000, open = 539.0, high = 541.0, low = 537.0, close = 538.0, volume = 1_000L))
        coEvery {
            marketData.getChartCandles(
                symbol = "SPY",
                timeframe = ChartTimeframe.M15,
                executionMode = ExecutionMode.LIVE,
                forceRefresh = true,
                allowLiveNetwork = true,
                anchorEndEpochSeconds = null,
                minDemoBars = 0
            )
        } returns Result.success(
            ChartCandlesResult("SPY", ChartTimeframe.M15, breachBar, MarketDataOrigin.LIVE)
        )
        coord.evaluateArmedChandelierRulesOnce(
            activeMode = ExecutionMode.LIVE,
            scope = this,
            nowEpochSeconds = nowRth,
            onDispatchTriggeredExit = { _, _, _, _, _, _ -> exitDispatches++; true },
            onDispatchOvernightAlert = { _, _, _, _ -> true }
        )
        assertEquals(1, exitDispatches)
        assertEquals(ChandelierPhase.TRIGGERED, repo.getRuleById(81L)!!.chandelierState!!.phase)
    }

    private class FakeSentinelRepository(initialRule: SentinelRule) : SentinelRepository {
        private val store = linkedMapOf(initialRule.id to initialRule)
        private val flow = MutableStateFlow(store.values.toList())

        fun upsertRuleBlocking(rule: SentinelRule) {
            store[rule.id] = rule
            flow.value = store.values.toList()
        }

        override fun observeRules(): Flow<List<SentinelRule>> = flow
        override fun observeArmedRules(): Flow<List<SentinelRule>> = flow
        override suspend fun getRuleById(ruleId: Long): SentinelRule? = store[ruleId]
        override suspend fun getArmedRulesOnce(): List<SentinelRule> = store.values.filter { it.status == SentinelRuleStatus.ARMED }
        override suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule> = store.values.filter { it.status == status }
        override suspend fun upsertRule(rule: SentinelRule): Long {
            store[rule.id] = rule
            flow.value = store.values.toList()
            return rule.id
        }
        override suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus) {}
        override suspend fun updateRuleStatusWithNote(ruleId: Long, status: SentinelRuleStatus, note: String?, lastSubmittedOrderId: String?) {
            store[ruleId]?.let {
                store[ruleId] = it.copy(status = status, lastTriggerNote = note)
                flow.value = store.values.toList()
            }
        }
        override suspend fun updateChandelierStateAndTrigger(
            ruleId: Long,
            state: ChandelierState,
            lastProcessedBarEpochSeconds: Long?,
            lastSyncedTriggerPrice: Double?,
            newTriggerPrice: BigDecimal?
        ): Int {
            val existing = store[ruleId] ?: return 0
            if (existing.status != SentinelRuleStatus.ARMED) return 0
            store[ruleId] = existing.copy(
                chandelierState = state,
                chandelierLastProcessedBarEpochSeconds = lastProcessedBarEpochSeconds,
                chandelierLastSyncedTriggerPrice = lastSyncedTriggerPrice,
                triggerPrice = newTriggerPrice ?: existing.triggerPrice
            )
            flow.value = store.values.toList()
            return 1
        }
        override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) {}
        override suspend fun deleteRule(ruleId: Long) { store.remove(ruleId) }
        override suspend fun recordAuditEvent(category: String, severity: String, symbol: String?, executionMode: String, message: String, metadataJson: String?) {}
    }
}
