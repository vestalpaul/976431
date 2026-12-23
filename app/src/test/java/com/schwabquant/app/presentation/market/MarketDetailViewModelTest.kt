package com.schwabquant.app.presentation.market

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.OptimizerDeepAnalysisFormatter
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.core.quant.OptionsChainBoardBuilder
import com.schwabquant.app.core.quant.SpreadDraftAssembler
import com.schwabquant.app.core.quant.VolRankCalculator
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.QuoteDetailDto
import com.schwabquant.app.data.remote.dto.QuoteEntryDto
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.data.repository.DemoChartCandleProvider
import com.schwabquant.app.data.repository.DemoOptionChainProvider
import com.schwabquant.app.core.quant.analyzer.ActiveLadderType
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.LadderOddsProvider
import com.schwabquant.app.core.quant.analyzer.LadderOddsTable
import com.schwabquant.app.core.quant.analyzer.LadderStateMachine
import com.schwabquant.app.core.quant.analyzer.SectorOddsGroup
import com.schwabquant.app.core.quant.analyzer.StockAnalyzerEngine
import com.schwabquant.app.core.quant.analyzer.SupportResistanceZoneDetector
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptTemplates
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.MarketNewsFeedResult
import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OptimizerRiskProfile
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.TwoYearBarsResult
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.AuthSessionState
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.MarketNewsRepository
import com.schwabquant.app.domain.repository.OAuthStatus
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AnalyzeSingleTickerStrategiesUseCase
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.LoadStockAnalyzerSignalsUseCase
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.PortfolioAnalyticsEngine
import com.schwabquant.app.presentation.components.PmccShortCallFinder
import com.schwabquant.app.presentation.market.chart.ChartDataPayload
import com.schwabquant.app.presentation.market.chart.ChartRenderPipeline
import com.schwabquant.app.presentation.market.chart.ChartStudiesBridgePayload
import com.schwabquant.app.presentation.market.chart.CrosshairTelemetry
import com.schwabquant.app.presentation.market.chart.JsPriceLine
import com.schwabquant.app.presentation.market.chart.StudyWorkspaceAction
import com.schwabquant.app.presentation.market.chart.sanitizeJsonForJsLiteral
import com.schwabquant.app.presentation.navigation.NavRoutes
import kotlinx.serialization.json.Json
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class MarketDetailViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val nyZone = ZoneId.of("America/New_York")
    private val createdViewModels = mutableListOf<MarketDetailViewModel>()
    private val bridgeTestJson = Json { ignoreUnknownKeys = true; isLenient = true }

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterEach
    fun tearDown() {
        createdViewModels.forEach { vm ->
            runBlocking {
                vm.viewModelScope.coroutineContext[Job]?.children?.toList()?.forEach { child ->
                    child.cancelAndJoin()
                }
                vm.viewModelScope.cancel()
            }
        }
        createdViewModels.clear()
        Dispatchers.resetMain()
    }

    @Test
    fun `V1-8-2 live quote in newer bucket appends new bar without mutating prior candle`() = runTest {
        val day1Sec = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val day2Sec = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond()
        val day3TickMs = ZonedDateTime.of(2026, 11, 20, 10, 15, 0, 0, nyZone).toInstant().toEpochMilli()

        val initialCandles = listOf(
            ChartCandle(day1Sec, open = 545.0, high = 547.0, low = 544.0, close = 546.0, volume = 800L),
            ChartCandle(day2Sec, open = 549.0, high = 552.0, low = 548.0, close = 550.0, volume = 1_000L)
        )
        val quotesMap = mapOf(
            "SPY" to QuoteEntryDto(
                symbol = "SPY",
                quote = QuoteDetailDto(
                    lastPrice = 550.0,
                    netChange = 4.0,
                    netPercentChange = 0.73
                )
            )
        )

        val harness = createHarness(
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = initialCandles,
            liveQuotes = quotesMap
        )
        awaitInitialLoad(harness.viewModel)

        assertEquals(2, harness.viewModel.uiState.value.candles.size)

        harness.equityQuotesFlow.emit(
            LiveEquityQuote(
                symbol = "SPY",
                lastPrice = 562.50,
                lastSize = 100L,
                tradeTimeMs = day3TickMs
            )
        )
        testScheduler.runCurrent()

        val candles = harness.viewModel.uiState.value.candles
        assertEquals(3, candles.size)
        // Prior session bar must remain completely intact (no stretched high/low/close)
        assertEquals(549.0, candles[1].open)
        assertEquals(552.0, candles[1].high)
        assertEquals(548.0, candles[1].low)
        assertEquals(550.0, candles[1].close)
        assertEquals(1_000L, candles[1].volume)
        // New bucket bar has O=H=L=C=livePrice
        assertEquals(562.50, candles[2].open)
        assertEquals(562.50, candles[2].high)
        assertEquals(562.50, candles[2].low)
        assertEquals(562.50, candles[2].close)
        assertEquals(100L, candles[2].volume)
        assertEquals(562.50, harness.viewModel.uiState.value.spotPrice)
    }

    @Test
    fun `V1-8-2 live quote in same bucket updates rightmost bar high low and close`() = runTest {
        val day1Sec = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val day2Sec = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond()
        val day2LaterMs = ZonedDateTime.of(2026, 11, 19, 14, 0, 0, 0, nyZone).toInstant().toEpochMilli()

        val initialCandles = listOf(
            ChartCandle(day1Sec, open = 545.0, high = 547.0, low = 544.0, close = 546.0, volume = 800L),
            ChartCandle(day2Sec, open = 549.0, high = 552.0, low = 548.0, close = 550.0, volume = 1_000L)
        )
        val quotesMap = mapOf(
            "SPY" to QuoteEntryDto(
                symbol = "SPY",
                quote = QuoteDetailDto(lastPrice = 550.0, netChange = 4.0, netPercentChange = 0.73)
            )
        )

        val harness = createHarness(
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = initialCandles,
            liveQuotes = quotesMap
        )
        awaitInitialLoad(harness.viewModel)

        harness.equityQuotesFlow.emit(
            LiveEquityQuote(
                symbol = "SPY",
                lastPrice = 554.25,
                lastSize = 250L,
                tradeTimeMs = day2LaterMs
            )
        )
        testScheduler.runCurrent()

        val candles = harness.viewModel.uiState.value.candles
        assertEquals(2, candles.size)
        assertEquals(549.0, candles[1].open)
        assertEquals(554.25, candles[1].high)
        assertEquals(548.0, candles[1].low)
        assertEquals(554.25, candles[1].close)
        assertEquals(1_250L, candles[1].volume)
    }

    @Test
    fun `V1-8-2 day change comes strictly from live quote and stays null when offline`() = runTest {
        val day1Sec = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val day2Sec = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond()
        val gappedCandles = listOf(
            ChartCandle(day1Sec, open = 500.0, high = 502.0, low = 499.0, close = 500.0, volume = 500L),
            ChartCandle(day2Sec, open = 548.0, high = 552.0, low = 547.0, close = 550.0, volume = 900L)
        )

        // Offline: demo candles have non-zero candle-to-candle moves, yet dayChange must stay null (never faked)
        val offlineHarness = createHarness(
            authStatus = OAuthStatus.NOT_CONFIGURED
        )
        awaitInitialLoad(offlineHarness.viewModel)
        assertTrue(offlineHarness.viewModel.uiState.value.candles.size >= 2)
        assertNull(offlineHarness.viewModel.uiState.value.dayChangeDollar)
        assertNull(offlineHarness.viewModel.uiState.value.dayChangePct)

        // Online: must use exact quote.netChange / quote.netPercentChange rather than +50 candle diff
        val liveHarness = createHarness(
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = gappedCandles,
            liveQuotes = mapOf(
                "SPY" to QuoteEntryDto(
                    symbol = "SPY",
                    quote = QuoteDetailDto(
                        lastPrice = 546.75,
                        netChange = -3.25,
                        netPercentChange = -0.59
                    )
                )
            )
        )
        awaitInitialLoad(liveHarness.viewModel)
        assertEquals(-3.25, liveHarness.viewModel.uiState.value.dayChangeDollar)
        assertEquals(-0.59, liveHarness.viewModel.uiState.value.dayChangePct)
    }

    @Test
    fun `V1-9-1 HIGH-1 addQuickSentinelRule records SENTINEL_RULE_ARMED and warns if service launch blocked`() = runTest {
        val harness = createHarness(authStatus = OAuthStatus.NOT_CONFIGURED)
        awaitInitialLoad(harness.viewModel)

        var starterCalls = 0
        var starterResult = true
        harness.viewModel.sentinelServiceStarter = {
            starterCalls++
            starterResult
        }

        val ctx = mockk<android.content.Context>(relaxed = true)
        harness.viewModel.addQuickSentinelRule(
            ruleType = com.schwabquant.app.domain.model.SentinelRuleType.LONG_STOP_LOSS,
            triggerPriceText = "540.00",
            quantityText = "10",
            context = ctx
        )
        testScheduler.runCurrent()

        assertEquals(1, starterCalls)
        io.mockk.coVerify(exactly = 1) { harness.sentinelRepository.upsertRule(any()) }
        io.mockk.coVerify(exactly = 1) {
            harness.sentinelRepository.recordAuditEvent(
                category = "SENTINEL_RULE_ARMED",
                severity = "INFO",
                symbol = "SPY",
                executionMode = any(),
                message = any()
            )
        }
        assertEquals(true, harness.viewModel.uiState.value.snackbarMessage?.contains("started Sentinel"))

        // When FGS start is blocked on Android 14+, surface explicit manual monitoring warning
        starterResult = false
        harness.viewModel.consumeSnackbar()
        harness.viewModel.addQuickSentinelRule(
            ruleType = com.schwabquant.app.domain.model.SentinelRuleType.TAKE_PROFIT,
            triggerPriceText = "565.00",
            quantityText = "10",
            context = ctx
        )
        testScheduler.runCurrent()

        assertEquals(2, starterCalls)
        val blockedMsg = harness.viewModel.uiState.value.snackbarMessage.orEmpty()
        assertTrue(blockedMsg.contains("Open the Sentinel tab", ignoreCase = true))
    }

    @Test
    fun `V2-1-1 HIGH-2 covered LEAPS opens finder in roll mode and stages 2-leg roll draft`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val shortPos = nvdaOptionPos(
            symbol = "NVDA  261211C00150000",
            qty = "-1",
            strike = 150.0,
            dte = 16,
            avgCost = "4.00",
            mark = "3.20",
            delta = -0.48,
            exp = "2026-12-11"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos, shortPos),
            chainResult = Result.success(nvdaChainDto())
        )
        awaitInitialLoad(harness.viewModel)

        assertEquals(false, harness.viewModel.uiState.value.hasUnhedgedLeapsForSymbol)
        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.runCurrent()

        val sheet = harness.viewModel.uiState.value.shortCallFinderState
        assertTrue(sheet != null)
        assertEquals("NVDA  261211C00150000", sheet?.currentShortLeg?.symbol)
        assertEquals(1, sheet?.availableUncoveredLots)
        val candidate = sheet?.result?.candidates?.firstOrNull()
        assertTrue(candidate != null)

        harness.viewModel.stageOptimalShortCall(candidate!!)
        testScheduler.runCurrent()

        val draft = harness.stagedOrderHolder.activeOrderDraft.value
        assertTrue(draft != null)
        assertEquals(2, draft?.legs?.size)
        assertEquals(com.schwabquant.app.domain.model.OrderSide.BUY_TO_CLOSE, draft?.legs?.get(0)?.side)
        assertEquals(com.schwabquant.app.domain.model.OrderSide.SELL_TO_OPEN, draft?.legs?.get(1)?.side)
    }

    @Test
    fun `V2-1-1 HIGH-2 partially covered LEAPS caps establish-mode uncoveredLots to 1`() = runTest {
        val leaps2Pos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "2",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val short1Pos = nvdaOptionPos(
            symbol = "NVDA  261211C00150000",
            qty = "-1",
            strike = 150.0,
            dte = 16,
            avgCost = "4.00",
            mark = "3.20",
            delta = -0.48,
            exp = "2026-12-11"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leaps2Pos, short1Pos),
            chainResult = Result.success(nvdaChainDto())
        )
        awaitInitialLoad(harness.viewModel)

        assertTrue(harness.viewModel.uiState.value.hasUnhedgedLeapsForSymbol)
        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.runCurrent()

        val sheet = harness.viewModel.uiState.value.shortCallFinderState
        assertTrue(sheet != null)
        assertNull(sheet?.currentShortLeg)
        assertEquals(1, sheet?.availableUncoveredLots)
        val candidate = sheet?.result?.candidates?.firstOrNull()
        assertTrue(candidate != null)

        harness.viewModel.stageOptimalShortCall(candidate!!)
        testScheduler.runCurrent()

        val draft = harness.stagedOrderHolder.activeOrderDraft.value
        assertTrue(draft != null)
        assertEquals(1, draft?.legs?.size)
        assertEquals(com.schwabquant.app.domain.model.OrderSide.SELL_TO_OPEN, draft?.legs?.single()?.side)
        assertEquals(1, draft?.legs?.single()?.quantity)
    }

    @Test
    fun `V2-2-1 HIGH-1 LIVE mode fails closed when chain fetch fails and blocks all option staging entry points`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.failure(RuntimeException("503 Service Unavailable")),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(harness.viewModel)

        val state = harness.viewModel.uiState.value
        assertFalse(state.isLiveMarketData)
        assertNull(state.chainBoard)
        assertNull(state.optimizationReport)
        assertNotEquals(138.0, state.spotPrice, 0.01)
        assertEquals(0.0, state.spotPrice, 1e-6)
        assertNotNull(state.chainErrorMessage)

        val demoArtifacts = DemoOptionChainProvider().buildDemoData("NVDA")
        val demoContract = demoArtifacts.chain.calls.first()
        val demoOptCandidate = AnalyzeSingleTickerStrategiesUseCase()
            .analyze(
                chain = demoArtifacts.chain,
                activeRegime = com.schwabquant.app.domain.model.MarketRegime.CAUTION_ELEVATED_VOL,
                isDemoData = true
            )
            .rankedStrategies
            .firstNotNullOf { it.optimalCandidate }

        harness.viewModel.onChainQuoteTapped(demoContract, OrderSide.SELL_TO_OPEN)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)

        harness.viewModel.stageAssembledSpread()
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)

        harness.viewModel.stageOptimizerCandidate(demoOptCandidate)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.runCurrent()
        val sheet = harness.viewModel.uiState.value.shortCallFinderState
        assertNotNull(sheet)
        assertNull(sheet!!.result)
        assertNotNull(sheet.stagingBlockedReason)
    }

    @Test
    fun `V2-2-1 HIGH-1 switching SHADOW demo chain to LIVE clears demo state and blocks staging`() = runTest {
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            chainResult = Result.failure(RuntimeException("offline")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val demoState = harness.viewModel.uiState.value
        assertFalse(demoState.isLiveMarketData)
        assertNotNull(demoState.chainBoard)
        assertNotNull(demoState.optimizationReport)
        assertEquals(true, demoState.optimizationReport?.isDemoData)

        val demoContract = demoState.chainBoard!!.sections.first().rows.firstNotNullOf { it.call }
        val demoOptCandidate = demoState.optimizationReport!!.rankedStrategies.firstNotNullOf { it.optimalCandidate }

        harness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        awaitInitialLoad(harness.viewModel)

        val liveState = harness.viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, liveState.executionMode)
        assertFalse(liveState.isLiveMarketData)
        assertNull(liveState.chainBoard)
        assertNull(liveState.optimizationReport)
        assertNull(liveState.shortCallFinderState)

        harness.viewModel.stageOptimizerCandidate(demoOptCandidate)
        harness.viewModel.onChainQuoteTapped(demoContract, OrderSide.SELL_TO_OPEN)
        harness.viewModel.stageAssembledSpread()
        testScheduler.runCurrent()

        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
        assertTrue(
            harness.viewModel.uiState.value.snackbarMessage?.contains("demo", ignoreCase = true) == true ||
                harness.viewModel.uiState.value.snackbarMessage?.contains("unavailable", ignoreCase = true) == true ||
                harness.viewModel.uiState.value.snackbarMessage?.contains("out of sync", ignoreCase = true) == true
        )
    }

    @Test
    fun `SHADOW to LIVE purges open demo shortCallFinderState and blocks demo chain reuse on reopen and filter update`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.failure(RuntimeException("503 live chain unavailable")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.advanceUntilIdle()
        val shadowSheet = harness.viewModel.uiState.value.shortCallFinderState
        assertNotNull(shadowSheet)
        assertTrue(shadowSheet!!.isDemoChain)
        val demoCandidate = shadowSheet.result?.candidates?.firstOrNull()
        assertNotNull(demoCandidate)

        harness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.advanceUntilIdle()
        awaitInitialLoad(harness.viewModel)

        val liveState = harness.viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, liveState.executionMode)
        assertNull(liveState.shortCallFinderState)
        assertFalse(liveState.isShowingDemoData)

        harness.viewModel.stageOptimalShortCall(demoCandidate!!)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.advanceUntilIdle()
        val liveSheet = harness.viewModel.uiState.value.shortCallFinderState
        assertNotNull(liveSheet)
        assertFalse(liveSheet!!.isDemoChain)
        assertNull(liveSheet.result)
        assertNotNull(liveSheet.errorMessage)
        assertNotNull(liveSheet.stagingBlockedReason)

        harness.viewModel.updateShortCallFilter(ShortCallFilterConfig())
        testScheduler.advanceUntilIdle()
        val filteredSheet = harness.viewModel.uiState.value.shortCallFinderState
        assertNotNull(filteredSheet)
        assertFalse(filteredSheet!!.isDemoChain)
        assertNull(filteredSheet.result)
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `V2-2-1 MEDIUM-1 switchTicker clears prior chain state and prevents cross-ticker chain reuse`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.success(nvdaChainDto()),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(harness.viewModel)

        assertTrue(harness.viewModel.uiState.value.isLiveMarketData)
        assertNotNull(harness.viewModel.uiState.value.chainBoard)
        assertNotNull(harness.viewModel.uiState.value.optimizationReport)
        assertEquals("NVDA", harness.viewModel.uiState.value.optimizationReport?.symbol)

        coEvery {
            harness.marketDataRepository.getSingleTickerOptionChain("AAPL", any(), any(), any(), any())
        } returns Result.failure(RuntimeException("AAPL fetch failed"))

        harness.viewModel.switchTicker("AAPL")
        val immediate = harness.viewModel.uiState.value
        assertEquals("AAPL", immediate.symbol)
        assertFalse(immediate.isLiveMarketData)
        assertNull(immediate.chainBoard)
        assertNull(immediate.optimizationReport)
        assertTrue(immediate.selectedSpreadLegs.isEmpty())

        awaitInitialLoad(harness.viewModel)
        val settled = harness.viewModel.uiState.value
        assertEquals("AAPL", settled.symbol)
        assertFalse(settled.isLiveMarketData)
        assertNull(settled.chainBoard)
        assertNull(settled.optimizationReport)

        harness.viewModel.selectStrikeWindow(com.schwabquant.app.core.quant.StrikeWindowFilter.ALL)
        harness.viewModel.selectRiskProfile(OptimizerRiskProfile.AGGRESSIVE)
        harness.viewModel.updateShortCallFilter(ShortCallFilterConfig())
        testScheduler.runCurrent()

        assertNull(harness.viewModel.uiState.value.chainBoard)
        assertNull(harness.viewModel.uiState.value.optimizationReport)
    }

    @Test
    fun `LIVE initial load and switchTicker survive async overlay emissions with StandardTestDispatcher`() = runTest {
        val stdDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(stdDispatcher)
        try {
            val leapsPos = nvdaOptionPos(
                symbol = "NVDA  280121C00085000",
                qty = "1",
                strike = 85.0,
                dte = 422,
                avgCost = "71.91",
                mark = "73.00",
                delta = 0.88,
                exp = "2028-01-21"
            )
            val ledgerRepo = mockk<PmccLedgerRepository>(relaxed = true) {
                coEvery { getClosedRollCreditsByLongSymbol("LIVE_HASH_123") } coAnswers {
                    yield()
                    mapOf("NVDA  280121C00085000" to 1.25)
                }
            }
            val liveAccount = com.schwabquant.app.domain.model.AccountSummary(
                accountHash = "LIVE_HASH_123",
                maskedAccountNumber = "••••1234",
                executionMode = ExecutionMode.LIVE,
                netLiquidationValue = java.math.BigDecimal("50000"),
                cashBalance = java.math.BigDecimal("20000"),
                buyingPower = java.math.BigDecimal("20000"),
                optionBuyingPower = java.math.BigDecimal("20000"),
                dayPnl = java.math.BigDecimal.ZERO,
                dayPnlPercent = 0.0,
                portfolioSpyBetaWeightedDelta = 0.0,
                updatedAtEpochMs = 1L
            )
            val aaplChainDto = com.schwabquant.app.data.remote.dto.OptionChainResponseDto(
                symbol = "AAPL",
                status = "SUCCESS",
                underlyingPrice = 225.0,
                volatility = 28.0,
                interestRate = 4.5,
                callExpDateMap = mapOf(
                    "2026-12-25:30" to mapOf(
                        "230.0" to listOf(
                            com.schwabquant.app.data.remote.dto.OptionContractDto(
                                putCall = "CALL",
                                symbol = "AAPL  261225C00230000",
                                bid = 4.10,
                                ask = 4.30,
                                mark = 4.20,
                                openInterest = 1800.0,
                                totalVolume = 400.0,
                                volatility = 28.0,
                                delta = 0.31,
                                gamma = 0.02,
                                theta = -0.11,
                                vega = 0.25,
                                strikePrice = 230.0,
                                daysToExpiration = 30.0
                            )
                        )
                    )
                )
            )
            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                positions = listOf(leapsPos),
                accountSummary = liveAccount,
                chainResult = Result.success(nvdaChainDto()),
                initialExecutionMode = ExecutionMode.LIVE,
                pmccLedgerRepository = ledgerRepo,
                defaultDispatcher = stdDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            val nvdaSettled = harness.viewModel.uiState.value
            assertEquals("NVDA", nvdaSettled.symbol)
            assertEquals(MarketDataOrigin.LIVE, nvdaSettled.chainDataOrigin)
            assertTrue(nvdaSettled.isLiveMarketData)
            assertNotNull(nvdaSettled.chainBoard)
            assertNotNull(nvdaSettled.optimizationReport)
            assertFalse(nvdaSettled.isLoadingChain)
            assertFalse(nvdaSettled.isComputingOptimizer)

            coEvery {
                harness.marketDataRepository.getSingleTickerOptionChain("AAPL", any(), any(), any(), any())
            } returns Result.success(
                OptionChainResult(
                    symbol = "AAPL",
                    chain = OptionChainParser().parse(aaplChainDto),
                    origin = MarketDataOrigin.LIVE
                )
            )

            harness.viewModel.switchTicker("AAPL")
            awaitInitialLoad(harness.viewModel)

            val aaplSettled = harness.viewModel.uiState.value
            assertEquals("AAPL", aaplSettled.symbol)
            assertEquals(MarketDataOrigin.LIVE, aaplSettled.chainDataOrigin)
            assertTrue(aaplSettled.isLiveMarketData)
            assertFalse(aaplSettled.isLoadingChain)
            assertFalse(aaplSettled.isComputingOptimizer)
            assertNotNull(aaplSettled.chainBoard)
            assertEquals("AAPL", aaplSettled.optimizationReport?.symbol)
            assertFalse(aaplSettled.isShowingDemoData)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `openHeldLeapsShortCallFinderFor rebuilds stale demo chainBoard and stages canonical live pricing`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.failure(RuntimeException("transient failure")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val demoState = harness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, demoState.chainDataOrigin)
        assertTrue(demoState.isShowingDemoData)
        val staleDemoContract = demoState.chainBoard!!.sections.first().rows.firstNotNullOf { it.call }

        val liveChainMatchingSymbol = com.schwabquant.app.data.remote.dto.OptionChainResponseDto(
            symbol = "NVDA",
            status = "SUCCESS",
            underlyingPrice = 152.0,
            volatility = 40.0,
            interestRate = 4.5,
            callExpDateMap = mapOf(
                "${staleDemoContract.expirationDate}:${staleDemoContract.dte}" to mapOf(
                    "${staleDemoContract.strike}" to listOf(
                        com.schwabquant.app.data.remote.dto.OptionContractDto(
                            putCall = "CALL",
                            symbol = staleDemoContract.symbol,
                            bid = 9.80,
                            ask = 10.20,
                            mark = 10.00,
                            openInterest = 2500.0,
                            totalVolume = 900.0,
                            volatility = 40.0,
                            delta = 0.30,
                            gamma = 0.02,
                            theta = -0.10,
                            vega = 0.20,
                            strikePrice = staleDemoContract.strike,
                            daysToExpiration = staleDemoContract.dte.toDouble()
                        )
                    )
                )
            )
        )
        coEvery {
            harness.marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        } returns Result.success(
            OptionChainResult(
                symbol = "NVDA",
                chain = OptionChainParser().parse(
                    liveChainMatchingSymbol,
                    fetchedAtEpochMs = staleDemoContract.expirationDate
                        .minusDays(staleDemoContract.dte.toLong().coerceAtLeast(1L))
                        .atTime(10, 0)
                        .atZone(java.time.ZoneId.of("America/New_York"))
                        .toInstant()
                        .toEpochMilli()
                ),
                origin = MarketDataOrigin.LIVE
            )
        )

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.advanceUntilIdle()
        val finderAfterLoad = harness.viewModel.uiState.value
        assertNotNull(finderAfterLoad.shortCallFinderState)
        assertFalse(finderAfterLoad.shortCallFinderState!!.isLoading)
        assertNotNull(finderAfterLoad.optimizationReport)
        assertFalse(finderAfterLoad.isComputingOptimizer)

        val refreshed = harness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.LIVE, refreshed.chainDataOrigin)
        assertTrue(refreshed.isLiveMarketData)
        assertEquals(false, refreshed.optimizationReport?.isDemoData)
        assertEquals(
            9.80,
            refreshed.chainBoard?.sections?.single()?.rows?.single()?.call?.bid ?: 0.0,
            1e-6
        )

        // Tapping stale demo contract object must resolve canonical live contract from latestParsedChain
        harness.viewModel.onChainQuoteTapped(staleDemoContract, OrderSide.SELL_TO_OPEN)
        testScheduler.runCurrent()

        val staged = harness.stagedOrderHolder.activeOrderDraft.value
        assertNotNull(staged)
        assertEquals(10.00, staged!!.limitPrice!!.toDouble(), 1e-4)
    }

    @Test
    fun `SHADOW to LIVE TOCTOU during suspended chain fetch fails closed without demo leak`() = runTest {
        val gate = CompletableDeferred<Result<com.schwabquant.app.data.remote.dto.OptionChainResponseDto>>()
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            initialExecutionMode = ExecutionMode.SHADOW,
            chainFetcher = { _, _ -> gate.await() }
        )
        testScheduler.runCurrent()

        harness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        gate.complete(Result.failure(RuntimeException("timeout")))
        testScheduler.runCurrent()
        awaitInitialLoad(harness.viewModel)

        val state = harness.viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, state.executionMode)
        assertEquals(MarketDataOrigin.NONE, state.chainDataOrigin)
        assertEquals(MarketDataOrigin.NONE, state.chartDataOrigin)
        assertFalse(state.isLiveMarketData)
        assertFalse(state.isShowingDemoData)
        assertNull(state.chainBoard)
        assertNull(state.optimizationReport)
        assertTrue(state.candles.isEmpty())
        assertEquals(0.0, state.spotPrice, 1e-6)
    }

    @Test
    fun `chart fails closed in LIVE mode and SHADOW to LIVE purges demo chart and header telemetry`() = runTest {
        val liveFailHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = emptyList(),
            chainResult = Result.failure(RuntimeException("offline")),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(liveFailHarness.viewModel)

        val liveFailState = liveFailHarness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.NONE, liveFailState.chartDataOrigin)
        assertEquals(MarketDataOrigin.NONE, liveFailState.chainDataOrigin)
        assertTrue(liveFailState.candles.isEmpty())
        assertFalse(liveFailState.isShowingDemoData)

        val shadowHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.NOT_CONFIGURED,
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(shadowHarness.viewModel)

        val demoState = shadowHarness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.DEMO, demoState.chartDataOrigin)
        assertEquals(MarketDataOrigin.DEMO, demoState.chainDataOrigin)
        assertTrue(demoState.candles.isNotEmpty())
        assertTrue(demoState.spotPrice > 0.0)
        assertNotNull(demoState.volRank52w)
        assertNotNull(demoState.sma50)
        assertTrue(demoState.isShowingDemoData)

        shadowHarness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        awaitInitialLoad(shadowHarness.viewModel)

        val purged = shadowHarness.viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, purged.executionMode)
        assertEquals(MarketDataOrigin.NONE, purged.chartDataOrigin)
        assertEquals(MarketDataOrigin.NONE, purged.chainDataOrigin)
        assertTrue(purged.candles.isEmpty())
        assertEquals(0.0, purged.spotPrice, 1e-6)
        assertNull(purged.volRank52w)
        assertNull(purged.sma50)
        assertFalse(purged.isShowingDemoData)
    }

    @Test
    fun `staging guards reject stale optimizer and short-call candidates not in active chain or report`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.success(nvdaChainDto()),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(harness.viewModel)

        val demoArtifacts = DemoOptionChainProvider().buildDemoData("NVDA")
        val foreignOptCandidate = AnalyzeSingleTickerStrategiesUseCase()
            .analyze(
                chain = demoArtifacts.chain,
                activeRegime = com.schwabquant.app.domain.model.MarketRegime.CAUTION_ELEVATED_VOL,
                isDemoData = false
            )
            .rankedStrategies
            .firstNotNullOf { it.optimalCandidate }

        harness.viewModel.stageOptimizerCandidate(foreignOptCandidate)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
        assertTrue(harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true)

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.runCurrent()
        val sheetCandidate = harness.viewModel.uiState.value.shortCallFinderState?.result?.candidates?.firstOrNull()
        assertNotNull(sheetCandidate)
        val bogusShortCall = sheetCandidate!!.copy(occSymbol = "NVDA  261225C00999000")
        harness.viewModel.stageOptimalShortCall(bogusShortCall)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `signals loads lazily on Signals tab selection and respects RTH provisional intraday bar`() = runTest {
        val rthNoonMs = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val twoYearCandles = buildRecoveryTwoYearCandles(endDate = java.time.LocalDate.of(2026, 11, 19))
        val liveQuotes = mapOf(
            "AAPL" to QuoteEntryDto(
                symbol = "AAPL",
                quote = QuoteDetailDto(
                    openPrice = 104.0,
                    highPrice = 105.0,
                    lowPrice = 92.0,
                    lastPrice = 93.0, // > pullbackLow (90.0) so ladder stays active, < EMA8/SMA10/SMA20 -> intradayConflict!
                    totalVolume = 3_500_000.0
                )
            )
        )
        val harness = createHarness(
            symbol = "AAPL",
            authStatus = OAuthStatus.AUTHENTICATED,
            initialExecutionMode = ExecutionMode.LIVE,
            liveQuotes = liveQuotes,
            nowEpochMs = rthNoonMs,
            twoYearFetcher = { sym, _, _, _ ->
                Result.success(
                    TwoYearBarsResult(
                        symbol = sym,
                        bars = twoYearCandles,
                        origin = MarketDataOrigin.LIVE,
                        tradingDateIso = "2026-11-20"
                    )
                )
            },
            fundamentalsResult = Result.success(
                FundamentalSummary(
                    marketCap = 3_100_000.0,
                    peRatio = 30.2,
                    divYieldPct = 0.48,
                    week52High = 140.0,
                    week52Low = 85.0,
                    sector = "Technology"
                )
            )
        )
        awaitInitialLoad(harness.viewModel)

        // Lazy: still on Chart tab -> Signals has not fetched 2Y bars yet
        io.mockk.coVerify(exactly = 0) {
            harness.marketDataRepository.getTwoYearDailyBars(any(), any(), any(), any())
        }
        assertNull(harness.viewModel.uiState.value.signalsReport)

        // Select Signals tab -> triggers lazy fetch and merges RTH provisional bar
        harness.viewModel.selectTab(MarketDetailTab.SIGNALS)
        testScheduler.advanceUntilIdle()
        assertFalse(harness.viewModel.uiState.value.isLoadingSignals)
        assertNotNull(harness.viewModel.uiState.value.signalsReport)

        val state = harness.viewModel.uiState.value
        val report = state.signalsReport
        assertNotNull(report)
        assertEquals(MarketDataOrigin.LIVE, state.signalsDataOrigin)
        assertTrue(report!!.isProvisionalIntraday)
        assertEquals("2026-11-20", report.asOfDate)
        assertEquals(93.0, report.currentClose, 1e-6)
        assertEquals(twoYearCandles.size + 1, report.ladder.rawRows.size)
        val anyIntradayConflict = report.ladder.bottomLadder?.steps?.any { it.intradayConflict } == true ||
            report.ladder.topLadder?.steps?.any { it.intradayConflict } == true
        assertTrue(anyIntradayConflict)
    }

    @Test
    fun `signals Your Position invalidation isolates SHADOW_PAPER in LIVE mode`() = runTest {
        val afterHoursMs = ZonedDateTime.of(2026, 11, 19, 17, 30, 0, 0, nyZone).toInstant().toEpochMilli()
        val twoYearCandles = buildRecoveryTwoYearCandles(endDate = java.time.LocalDate.of(2026, 11, 19))
        val shadowPos = Position(
            symbol = "AAPL",
            underlyingSymbol = "AAPL",
            category = AssetCategory.EQUITY,
            quantity = java.math.BigDecimal("50"),
            averageCost = java.math.BigDecimal("110.00"),
            markPrice = java.math.BigDecimal("94.00"),
            marketValue = java.math.BigDecimal("4700.00"),
            unrealizedPnl = java.math.BigDecimal("-800.00"),
            unrealizedPnlPercent = -14.5,
            isShadowPosition = true
        )
        val shadowAccount = com.schwabquant.app.domain.model.AccountSummary(
            accountHash = "SHADOW_PAPER",
            maskedAccountNumber = "SHADOW",
            executionMode = ExecutionMode.SHADOW,
            netLiquidationValue = java.math.BigDecimal("25000"),
            cashBalance = java.math.BigDecimal("20000"),
            buyingPower = java.math.BigDecimal("20000"),
            optionBuyingPower = java.math.BigDecimal("20000"),
            dayPnl = java.math.BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = afterHoursMs
        )

        val shadowHarness = createHarness(
            symbol = "AAPL",
            authStatus = OAuthStatus.NOT_CONFIGURED,
            positions = listOf(shadowPos),
            accountSummary = shadowAccount,
            initialExecutionMode = ExecutionMode.SHADOW,
            nowEpochMs = afterHoursMs,
            twoYearFetcher = { sym, _, _, _ ->
                Result.success(
                    TwoYearBarsResult(
                        symbol = sym,
                        bars = twoYearCandles,
                        origin = MarketDataOrigin.DEMO,
                        tradingDateIso = "2026-11-19"
                    )
                )
            }
        )
        awaitInitialLoad(shadowHarness.viewModel)
        shadowHarness.viewModel.selectTab(MarketDetailTab.SIGNALS)
        testScheduler.advanceUntilIdle()
        assertFalse(shadowHarness.viewModel.uiState.value.isLoadingSignals)
        val shadowReport = shadowHarness.viewModel.uiState.value.signalsReport!!
        assertEquals(ActiveLadderType.BOTTOM, shadowReport.ladder.activeLadder)
        assertNotNull(shadowReport.positionInvalidation)
        assertEquals(50.0, shadowReport.positionInvalidation!!.shares, 1e-6)

        // In LIVE mode with SHADOW_PAPER account or shadow position, positionInvalidation must remain null
        val liveWithShadowHarness = createHarness(
            symbol = "AAPL",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(shadowPos.copy(isShadowPosition = false)),
            accountSummary = shadowAccount.copy(executionMode = ExecutionMode.LIVE),
            initialExecutionMode = ExecutionMode.LIVE,
            nowEpochMs = afterHoursMs,
            twoYearFetcher = { sym, _, _, _ ->
                Result.success(
                    TwoYearBarsResult(
                        symbol = sym,
                        bars = twoYearCandles,
                        origin = MarketDataOrigin.LIVE,
                        tradingDateIso = "2026-11-19"
                    )
                )
            }
        )
        awaitInitialLoad(liveWithShadowHarness.viewModel)
        liveWithShadowHarness.viewModel.selectTab(MarketDetailTab.SIGNALS)
        testScheduler.advanceUntilIdle()
        assertFalse(liveWithShadowHarness.viewModel.uiState.value.isLoadingSignals)
        assertNull(liveWithShadowHarness.viewModel.uiState.value.signalsReport!!.positionInvalidation)
    }

    @Test
    fun `signals fails closed in LIVE mode and SHADOW to LIVE purges demo signals without cancelling LIVE load`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val afterHoursMs = ZonedDateTime.of(2026, 11, 19, 17, 30, 0, 0, nyZone).toInstant().toEpochMilli()
            val liveBars = buildRecoveryTwoYearCandles(endDate = java.time.LocalDate.of(2026, 11, 19))
            val liveGate = CompletableDeferred<Result<TwoYearBarsResult>>()

            // 1. LIVE fail-closed check
            val liveFailHarness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.LIVE,
                nowEpochMs = afterHoursMs,
                twoYearFetcher = { _, _, _, _ -> Result.failure(RuntimeException("offline")) },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(liveFailHarness.viewModel)
            liveFailHarness.viewModel.selectTab(MarketDetailTab.SIGNALS)
            testScheduler.advanceUntilIdle()
            val liveFailState = liveFailHarness.viewModel.uiState.value
            assertEquals(MarketDataOrigin.NONE, liveFailState.signalsDataOrigin)
            assertNull(liveFailState.signalsReport)
            assertFalse(liveFailState.isShowingDemoData)
            assertEquals(MarketDetailViewModel.LIVE_SIGNALS_UNAVAILABLE_MSG, liveFailState.signalsErrorMessage)

            // 2. SHADOW loads DEMO signals -> switch to LIVE purges DEMO signals -> reload uses LIVE gate without cancellation
            var useGate = false
            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = afterHoursMs,
                twoYearFetcher = { sym, mode, _, _ ->
                    if (useGate && mode == ExecutionMode.LIVE) {
                        liveGate.await()
                    } else {
                        Result.success(
                            TwoYearBarsResult(
                                symbol = sym,
                                bars = liveBars,
                                origin = if (mode == ExecutionMode.LIVE) MarketDataOrigin.LIVE else MarketDataOrigin.DEMO,
                                tradingDateIso = "2026-11-19"
                            )
                        )
                    }
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            harness.viewModel.selectTab(MarketDetailTab.SIGNALS)
            testScheduler.advanceUntilIdle()
            assertEquals(MarketDataOrigin.DEMO, harness.viewModel.uiState.value.signalsDataOrigin)
            assertTrue(harness.viewModel.uiState.value.isShowingDemoData)

            // Flip to LIVE with gated live fetch: demo signals must purge immediately while LIVE load stays active
            useGate = true
            harness.executionModeFlow.value = ExecutionMode.LIVE
            testScheduler.runCurrent()

            assertNull(harness.viewModel.uiState.value.signalsReport)
            assertEquals(MarketDataOrigin.NONE, harness.viewModel.uiState.value.signalsDataOrigin)
            assertTrue(harness.viewModel.uiState.value.isLoadingSignals)

            // Emit another overlay snapshot while LIVE signals load is in-flight -> must NOT cancel LIVE load!
            harness.executionModeFlow.value = ExecutionMode.LIVE
            testScheduler.runCurrent()
            assertTrue(harness.viewModel.uiState.value.isLoadingSignals)

            liveGate.complete(
                Result.success(
                    TwoYearBarsResult(
                        symbol = "NVDA",
                        bars = liveBars,
                        origin = MarketDataOrigin.LIVE,
                        tradingDateIso = "2026-11-19"
                    )
                )
            )
            testScheduler.advanceUntilIdle()
            assertFalse(harness.viewModel.uiState.value.isLoadingSignals)
            assertEquals(MarketDataOrigin.LIVE, harness.viewModel.uiState.value.signalsDataOrigin)
            assertNotNull(harness.viewModel.uiState.value.signalsReport)
            assertFalse(harness.viewModel.uiState.value.isShowingDemoData)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `switchTicker cancels in-flight signals load and drops stale ticker commit`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val afterHoursMs = ZonedDateTime.of(2026, 11, 19, 17, 30, 0, 0, nyZone).toInstant().toEpochMilli()
            val nvdaGate = CompletableDeferred<Result<TwoYearBarsResult>>()
            val aaplBars = buildRecoveryTwoYearCandles(endDate = java.time.LocalDate.of(2026, 11, 19))

            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.LIVE,
                nowEpochMs = afterHoursMs,
                twoYearFetcher = { sym, _, _, _ ->
                    if (sym == "NVDA") {
                        nvdaGate.await()
                    } else {
                        Result.success(
                            TwoYearBarsResult(
                                symbol = sym,
                                bars = aaplBars,
                                origin = MarketDataOrigin.LIVE,
                                tradingDateIso = "2026-11-19"
                            )
                        )
                    }
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            harness.viewModel.selectTab(MarketDetailTab.SIGNALS)
            testScheduler.runCurrent()
            assertTrue(harness.viewModel.uiState.value.isLoadingSignals)

            harness.viewModel.switchTicker("AAPL")
            testScheduler.advanceUntilIdle()

            val aaplState = harness.viewModel.uiState.value
            assertEquals("AAPL", aaplState.symbol)
            assertEquals("AAPL", aaplState.signalsReport?.symbol)
            assertFalse(aaplState.isLoadingSignals)

            // Even if NVDA deferred resolves late, stale commit must be ignored
            nvdaGate.complete(
                Result.success(
                    TwoYearBarsResult(
                        symbol = "NVDA",
                        bars = aaplBars,
                        origin = MarketDataOrigin.LIVE,
                        tradingDateIso = "2026-11-19"
                    )
                )
            )
            testScheduler.advanceUntilIdle()
            assertEquals("AAPL", harness.viewModel.uiState.value.symbol)
            assertEquals("AAPL", harness.viewModel.uiState.value.signalsReport?.symbol)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `signalsRefreshJob cancels cleanly on switchTicker after onScreenResumed`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val rthNoonMs = ZonedDateTime.of(2026, 11, 20, 12, 0, 0, 0, nyZone).toInstant().toEpochMilli()
            val bars = buildRecoveryTwoYearCandles(endDate = java.time.LocalDate.of(2026, 11, 19))
            val fetchCounts = mutableMapOf("NVDA" to 0, "AAPL" to 0)
            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.LIVE,
                nowEpochMs = rthNoonMs,
                twoYearFetcher = { sym, _, _, _ ->
                    fetchCounts[sym] = (fetchCounts[sym] ?: 0) + 1
                    Result.success(
                        TwoYearBarsResult(
                            symbol = sym,
                            bars = bars,
                            origin = MarketDataOrigin.LIVE,
                            tradingDateIso = "2026-11-20"
                        )
                    )
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            harness.viewModel.selectTab(MarketDetailTab.SIGNALS)
            testScheduler.advanceUntilIdle()
            assertEquals(1, fetchCounts["NVDA"])
            assertEquals(0, fetchCounts["AAPL"])

            // Screen resumes during RTH (starts polling/refresh loops — do NOT call advanceUntilIdle while visible).
            harness.viewModel.onScreenResumed()
            testScheduler.runCurrent()

            // Switch ticker to AAPL -> cancels prior signalsRefreshJob and starts AAPL refresh loop.
            harness.viewModel.switchTicker("AAPL")
            testScheduler.runCurrent()
            assertEquals("AAPL", harness.viewModel.uiState.value.symbol)
            assertEquals("AAPL", harness.viewModel.uiState.value.signalsReport?.symbol)
            assertEquals(1, fetchCounts["NVDA"])
            assertEquals(1, fetchCounts["AAPL"])

            // Advance virtual time 15m + 1s -> only AAPL's RTH refresh fires; NVDA never refreshes again.
            advanceTimeBy(15 * 60_000L + 1_000L)
            runCurrent()
            assertEquals(1, fetchCounts["NVDA"])
            assertEquals(2, fetchCounts["AAPL"])

            // Pause screen -> stops refresh loop cleanly.
            harness.viewModel.onScreenPaused()
            advanceTimeBy(16 * 60_000L)
            runCurrent()
            assertEquals(1, fetchCounts["NVDA"])
            assertEquals(2, fetchCounts["AAPL"])
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 chart timezone preference updates uiState and persists via AppPreferencesDataStore`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val harness = createHarness(
                authStatus = OAuthStatus.NOT_CONFIGURED,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            assertTrue(harness.viewModel.uiState.value.chartTimezone.isSystemDefault)

            harness.viewModel.setChartTimezone("America/New_York")
            testScheduler.advanceUntilIdle()
            assertEquals("America/New_York", harness.chartTimezoneFlow.value)
            assertFalse(harness.viewModel.uiState.value.chartTimezone.isSystemDefault)
            assertEquals("America/New_York", harness.viewModel.uiState.value.chartTimezone.ianaId)

            harness.viewModel.setChartTimezone("")
            testScheduler.advanceUntilIdle()
            assertEquals("", harness.chartTimezoneFlow.value)
            assertTrue(harness.viewModel.uiState.value.chartTimezone.isSystemDefault)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 analyzer overlay toggles lazy-load 2Y signals adapt intraday vs daily AVWAP purge DEMO on SHADOW to LIVE and clear on switchTicker`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val recoveryBars = buildRecoveryTwoYearCandles(endDate)
            val fetchCounts = mutableMapOf<String, Int>()
            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.NOT_CONFIGURED,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                twoYearFetcher = { sym, mode, _, _ ->
                    fetchCounts[sym] = (fetchCounts[sym] ?: 0) + 1
                    if (mode == ExecutionMode.LIVE) {
                        Result.failure(RuntimeException("live 2y unavailable"))
                    } else {
                        Result.success(
                            TwoYearBarsResult(
                                symbol = sym,
                                bars = recoveryBars,
                                origin = MarketDataOrigin.DEMO,
                                tradingDateIso = endDate.toString()
                            )
                        )
                    }
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            assertEquals(0, fetchCounts["NVDA"] ?: 0)
            assertNull(harness.viewModel.uiState.value.analyzerChartOverlays)

            // Enabling S/R Zones lazily fetches 2Y signals and surfaces DEMO overlay provenance
            harness.viewModel.toggleAnalyzerZones()
            testScheduler.advanceUntilIdle()
            assertEquals(1, fetchCounts["NVDA"] ?: 0)
            val zonesOnly = harness.viewModel.uiState.value.analyzerChartOverlays
            assertNotNull(zonesOnly)
            assertEquals(MarketDataOrigin.DEMO, harness.viewModel.uiState.value.analyzerOverlayOrigin)
            assertTrue(harness.viewModel.uiState.value.isShowingDemoData)

            // Enabling AVWAP on D1 emits daily curves without re-fetching 2Y bars
            harness.viewModel.toggleAnalyzerAvwap()
            testScheduler.advanceUntilIdle()
            assertEquals(1, fetchCounts["NVDA"] ?: 0)
            val dailyOverlays = harness.viewModel.uiState.value.analyzerChartOverlays
            assertNotNull(dailyOverlays)
            assertFalse(dailyOverlays!!.isIntradayTimeframe)
            assertTrue(dailyOverlays.avwapCurves.isNotEmpty())
            assertTrue(dailyOverlays.keyLevels.none { it.style == AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF })

            // Switching to M5 suppresses multi-day curves and emits AVWAP_REF lines instead
            harness.viewModel.selectTimeframe(ChartTimeframe.M5)
            testScheduler.advanceUntilIdle()
            val intradayOverlays = harness.viewModel.uiState.value.analyzerChartOverlays
            assertNotNull(intradayOverlays)
            assertTrue(intradayOverlays!!.isIntradayTimeframe)
            assertTrue(intradayOverlays.avwapCurves.isEmpty())
            assertTrue(intradayOverlays.keyLevels.any { it.style == AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF })

            // SHADOW -> LIVE transition purges DEMO overlays fail-closed
            harness.executionModeFlow.value = ExecutionMode.LIVE
            testScheduler.advanceUntilIdle()
            assertNull(harness.viewModel.uiState.value.analyzerChartOverlays)
            assertEquals(MarketDataOrigin.NONE, harness.viewModel.uiState.value.analyzerOverlayOrigin)
            assertFalse(harness.viewModel.uiState.value.isShowingDemoData)

            // Switching back to SHADOW and switching ticker clears stale overlays before reloading
            harness.executionModeFlow.value = ExecutionMode.SHADOW
            testScheduler.advanceUntilIdle()
            harness.viewModel.switchTicker("AAPL")
            testScheduler.runCurrent()
            assertEquals("AAPL", harness.viewModel.uiState.value.symbol)
            testScheduler.advanceUntilIdle()
            assertEquals("AAPL", harness.viewModel.uiState.value.analyzerChartOverlays?.symbol)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 LIVE mode with SHADOW_PAPER account or shadow equity position strictly blocks POSITION_COST and AVG lines`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val recoveryBars = buildRecoveryTwoYearCandles(endDate)
            val shadowPosition = Position(
                symbol = "NVDA",
                underlyingSymbol = "NVDA",
                category = AssetCategory.EQUITY,
                quantity = java.math.BigDecimal("25"),
                averageCost = java.math.BigDecimal("98.50"),
                markPrice = java.math.BigDecimal("101.00"),
                marketValue = java.math.BigDecimal("2525.00"),
                unrealizedPnl = java.math.BigDecimal("62.50"),
                unrealizedPnlPercent = 2.54,
                isShadowPosition = true
            )
            val liveHarness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = recoveryBars,
                positions = listOf(shadowPosition),
                accountSummary = com.schwabquant.app.domain.model.AccountSummary(
                    accountHash = "SHADOW_PAPER",
                    maskedAccountNumber = "SHADOW",
                    executionMode = ExecutionMode.LIVE,
                    netLiquidationValue = java.math.BigDecimal("12525"),
                    cashBalance = java.math.BigDecimal("10000"),
                    buyingPower = java.math.BigDecimal("10000"),
                    optionBuyingPower = java.math.BigDecimal("10000"),
                    dayPnl = java.math.BigDecimal.ZERO,
                    dayPnlPercent = 0.0,
                    portfolioSpyBetaWeightedDelta = 0.0,
                    updatedAtEpochMs = 1L
                ),
                initialExecutionMode = ExecutionMode.LIVE,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                twoYearFetcher = { sym, _, _, _ ->
                    Result.success(
                        TwoYearBarsResult(
                            symbol = sym,
                            bars = recoveryBars,
                            origin = MarketDataOrigin.LIVE,
                            tradingDateIso = endDate.toString()
                        )
                    )
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(liveHarness.viewModel)
            liveHarness.viewModel.toggleAnalyzerLevels()
            testScheduler.advanceUntilIdle()

            val state = liveHarness.viewModel.uiState.value
            val overlays = state.analyzerChartOverlays
            assertNotNull(overlays)
            assertTrue(
                overlays!!.keyLevels.any { it.style == AnalyzerChartOverlayBuilder.STYLE_WRONG_IF },
                "Expected WRONG_IF line from active LIVE bottom ladder"
            )
            assertTrue(
                overlays.keyLevels.none { it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST },
                "LIVE mode must never render SHADOW_PAPER position cost line"
            )
            assertTrue(
                state.baseOverlayPriceLines.none { it.title == "AVG" },
                "LIVE mode must never render SHADOW_PAPER AVG base price line"
            )
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 LIVE non-shadow equity position deduplicates AVG when Levels is ON and restores AVG when OFF`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val recoveryBars = buildRecoveryTwoYearCandles(endDate)
            val liveEquityPosition = Position(
                symbol = "NVDA",
                underlyingSymbol = "NVDA",
                category = AssetCategory.EQUITY,
                quantity = java.math.BigDecimal("25"),
                averageCost = java.math.BigDecimal("98.50"),
                markPrice = java.math.BigDecimal("101.00"),
                marketValue = java.math.BigDecimal("2525.00"),
                unrealizedPnl = java.math.BigDecimal("62.50"),
                unrealizedPnlPercent = 2.54,
                isShadowPosition = false
            )
            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = recoveryBars,
                positions = listOf(liveEquityPosition),
                accountSummary = com.schwabquant.app.domain.model.AccountSummary(
                    accountHash = "LIVE_HASH_01",
                    maskedAccountNumber = "...4321",
                    executionMode = ExecutionMode.LIVE,
                    netLiquidationValue = java.math.BigDecimal("25000"),
                    cashBalance = java.math.BigDecimal("20000"),
                    buyingPower = java.math.BigDecimal("20000"),
                    optionBuyingPower = java.math.BigDecimal("20000"),
                    dayPnl = java.math.BigDecimal.ZERO,
                    dayPnlPercent = 0.0,
                    portfolioSpyBetaWeightedDelta = 0.0,
                    updatedAtEpochMs = 1L
                ),
                initialExecutionMode = ExecutionMode.LIVE,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                twoYearFetcher = { sym, _, _, _ ->
                    Result.success(
                        TwoYearBarsResult(
                            symbol = sym,
                            bars = recoveryBars,
                            origin = MarketDataOrigin.LIVE,
                            tradingDateIso = endDate.toString()
                        )
                    )
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            // Levels OFF initially: base AVG line is preserved
            val initialState = harness.viewModel.uiState.value
            assertTrue(initialState.baseOverlayPriceLines.any { it.title == "AVG" })
            val baseWithTrigger = initialState.baseOverlayPriceLines + JsPriceLine(
                price = 95.0,
                color = "#FF5252",
                lineWidth = 2,
                dashed = true,
                title = "SL"
            )
            assertTrue(
                ChartRenderPipeline.resolveEffectiveBasePriceLines(baseWithTrigger, initialState.analyzerChartOverlays)
                    .any { it.title == "AVG" }
            )

            // Toggle Levels ON: analyzer emits POSITION_COST ("AVG COST") and base "AVG" is stripped
            harness.viewModel.toggleAnalyzerLevels()
            testScheduler.advanceUntilIdle()

            val stateLevelsOn = harness.viewModel.uiState.value
            val overlaysOn = stateLevelsOn.analyzerChartOverlays
            assertNotNull(overlaysOn)
            assertTrue(
                overlaysOn!!.keyLevels.any {
                    it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST && it.label == "AVG COST"
                }
            )
            val filteredWithTrigger = ChartRenderPipeline.resolveEffectiveBasePriceLines(
                baseLines = stateLevelsOn.baseOverlayPriceLines + JsPriceLine(
                    price = 95.0,
                    color = "#FF5252",
                    lineWidth = 2,
                    dashed = true,
                    title = "SL"
                ),
                analyzerOverlays = overlaysOn
            )
            assertTrue(filteredWithTrigger.none { it.title == "AVG" })
            assertTrue(filteredWithTrigger.any { it.title == "SL" })

            // Toggle Levels back OFF: base "AVG" is restored
            harness.viewModel.toggleAnalyzerLevels()
            testScheduler.advanceUntilIdle()

            val stateLevelsOff = harness.viewModel.uiState.value
            assertTrue(
                ChartRenderPipeline.resolveEffectiveBasePriceLines(
                    baseLines = stateLevelsOff.baseOverlayPriceLines,
                    analyzerOverlays = stateLevelsOff.analyzerChartOverlays
                ).any { it.title == "AVG" }
            )
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 gated switchTicker clears candles chartDataOrigin and analyzerChartOverlays before new fetch completes`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val recoveryBars = buildRecoveryTwoYearCandles(endDate)
            val aaplCandlesGate = CompletableDeferred<Result<List<ChartCandle>>>()
            val aaplSignalsGate = CompletableDeferred<Result<TwoYearBarsResult>>()

            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = recoveryBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                candlesFetcher = { sym, _, _ ->
                    if (sym == "AAPL") {
                        aaplCandlesGate.await()
                    } else {
                        Result.success(recoveryBars)
                    }
                },
                twoYearFetcher = { sym, _, _, _ ->
                    if (sym == "AAPL") {
                        aaplSignalsGate.await()
                    } else {
                        Result.success(
                            TwoYearBarsResult(
                                symbol = sym,
                                bars = recoveryBars,
                                origin = MarketDataOrigin.DEMO,
                                tradingDateIso = endDate.toString()
                            )
                        )
                    }
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            harness.viewModel.toggleAnalyzerZones()
            testScheduler.advanceUntilIdle()

            val nvdaState = harness.viewModel.uiState.value
            assertTrue(nvdaState.candles.isNotEmpty())
            assertEquals(MarketDataOrigin.LIVE, nvdaState.chartDataOrigin)
            assertEquals("NVDA", nvdaState.analyzerChartOverlays?.symbol)

            // Switch ticker while AAPL candle and signal fetches are suspended
            harness.viewModel.switchTicker("AAPL")
            testScheduler.runCurrent()

            val pendingAaplState = harness.viewModel.uiState.value
            assertEquals("AAPL", pendingAaplState.symbol)
            assertTrue(pendingAaplState.candles.isEmpty())
            assertEquals(MarketDataOrigin.NONE, pendingAaplState.chartDataOrigin)
            assertNull(pendingAaplState.analyzerChartOverlays)
            assertEquals(MarketDataOrigin.NONE, pendingAaplState.analyzerOverlayOrigin)

            // Release gates and verify AAPL populates cleanly
            aaplCandlesGate.complete(Result.success(recoveryBars))
            aaplSignalsGate.complete(
                Result.success(
                    TwoYearBarsResult(
                        symbol = "AAPL",
                        bars = recoveryBars,
                        origin = MarketDataOrigin.DEMO,
                        tradingDateIso = endDate.toString()
                    )
                )
            )
            testScheduler.advanceUntilIdle()

            val loadedAaplState = harness.viewModel.uiState.value
            assertEquals("AAPL", loadedAaplState.symbol)
            assertTrue(loadedAaplState.candles.isNotEmpty())
            assertEquals(MarketDataOrigin.LIVE, loadedAaplState.chartDataOrigin)
            assertEquals("AAPL", loadedAaplState.analyzerChartOverlays?.symbol)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4 SHADOW to LIVE DEMO purge with failing LIVE candle fetch clears candles origin and overlays for empty canvas reset`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val recoveryBars = buildRecoveryTwoYearCandles(endDate)

            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                candlesFetcher = { _, _, _ ->
                    Result.failure(RuntimeException("live candles unavailable"))
                },
                twoYearFetcher = { sym, mode, _, _ ->
                    if (mode == ExecutionMode.LIVE) {
                        Result.failure(RuntimeException("live 2y unavailable"))
                    } else {
                        Result.success(
                            TwoYearBarsResult(
                                symbol = sym,
                                bars = recoveryBars,
                                origin = MarketDataOrigin.DEMO,
                                tradingDateIso = endDate.toString()
                            )
                        )
                    }
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            harness.viewModel.toggleAnalyzerZones()
            testScheduler.advanceUntilIdle()

            val shadowState = harness.viewModel.uiState.value
            assertTrue(shadowState.candles.isNotEmpty())
            assertEquals(MarketDataOrigin.DEMO_FALLBACK, shadowState.chartDataOrigin)
            assertTrue(shadowState.isShowingDemoData)
            assertNotNull(shadowState.analyzerChartOverlays)

            // Transition SHADOW -> LIVE while LIVE candle & 2Y fetches fail
            harness.executionModeFlow.value = ExecutionMode.LIVE
            testScheduler.advanceUntilIdle()

            val liveState = harness.viewModel.uiState.value
            assertTrue(liveState.candles.isEmpty())
            assertEquals(MarketDataOrigin.NONE, liveState.chartDataOrigin)
            assertFalse(liveState.isShowingDemoData)
            assertNull(liveState.analyzerChartOverlays)
            assertEquals(MarketDataOrigin.NONE, liveState.analyzerOverlayOrigin)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4-1 switchTicker while showAnalyzerZones is true triggers SPY signals load and populates S R zones`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val nvdaBars = buildRecoveryTwoYearCandles(endDate)
            val spyBars = buildSpyMultiTouchTwoYearCandles(endDate)
            val fetchedSymbols = mutableListOf<String>()

            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = spyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                twoYearFetcher = { sym, _, _, _ ->
                    fetchedSymbols.add(sym)
                    val bars = if (sym == "SPY") spyBars else nvdaBars
                    Result.success(
                        TwoYearBarsResult(
                            symbol = sym,
                            bars = bars,
                            origin = MarketDataOrigin.LIVE,
                            tradingDateIso = endDate.toString()
                        )
                    )
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.toggleAnalyzerZones()
            testScheduler.advanceUntilIdle()
            assertEquals(listOf("NVDA"), fetchedSymbols)
            assertEquals("NVDA", harness.viewModel.uiState.value.analyzerChartOverlays?.symbol)

            // Switch NVDA -> SPY while S/R Zones toggle stays ON
            harness.viewModel.switchTicker("SPY")
            testScheduler.advanceUntilIdle()

            assertTrue(fetchedSymbols.contains("SPY"), "Expected SPY 2Y fetch on switchTicker")
            val spyOverlays = harness.viewModel.uiState.value.analyzerChartOverlays
            assertNotNull(spyOverlays)
            assertEquals("SPY", spyOverlays!!.symbol)
            assertTrue(spyOverlays.zones.isNotEmpty(), "Expected SPY S/R zones to populate after switchTicker")
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4-1 chartLegend shows all enabled indicators on latest bar and switches on crosshair hover`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate) // 250+ bars so SMA200 is populated

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                nowEpochMs = endDate.atTime(20, 0).atZone(nyZone).toInstant().toEpochMilli(),
                twoYearFetcher = { sym, _, _, _ ->
                    Result.success(
                        TwoYearBarsResult(
                            symbol = sym,
                            bars = dailyBars,
                            origin = MarketDataOrigin.LIVE,
                            tradingDateIso = endDate.toString()
                        )
                    )
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.uiState.value.activeStudies
                .filter { it.type == StudyType.EMA || it.type == StudyType.RSI }
                .forEach { harness.viewModel.toggleStudyEnabled(it.instanceId) }

            harness.viewModel.toggleSma50()
            harness.viewModel.toggleSma200()
            harness.viewModel.toggleRma()
            harness.viewModel.toggleAnalyzerAvwap()
            harness.viewModel.toggleAnalyzerLevels()
            testScheduler.advanceUntilIdle()

            val latestLegend = harness.viewModel.uiState.value.chartLegend
            assertFalse(latestLegend.isHovering)
            val labels = latestLegend.items.map { it.label }
            assertTrue(labels.contains("EMA9"), "Missing EMA9 in $labels")
            assertTrue(labels.contains("EMA21"), "Missing EMA21 in $labels")
            assertTrue(labels.contains("SMA50"), "Missing SMA50 in $labels")
            assertTrue(labels.contains("SMA200"), "Missing SMA200 in $labels")
            assertTrue(labels.contains("RMA9"), "Missing RMA9 in $labels")
            assertTrue(labels.contains("RMA21"), "Missing RMA21 in $labels")
            assertTrue(labels.contains("RSI(14)"), "Missing RSI(14) in $labels")
            assertFalse(labels.contains("VWAP"), "Daily chart legend must omit intraday VWAP")
            assertTrue(labels.any { it.startsWith("AVWAP") }, "Expected AVWAP in $labels")

            // Hover an earlier settled bar and verify legend switches to hovered bar values & AVWAP
            val targetIdx = dailyBars.size - 10
            val targetBar = dailyBars[targetIdx]
            val targetRsi = harness.viewModel.uiState.value.computedStudies
                .first { it.type == StudyType.RSI && !it.intradayOnlySkipped }
                .series.first { it.plotKey == "rsi" }
                .points.first { it.time == targetBar.epochSeconds }
                .value
            harness.viewModel.updateCrosshair(
                CrosshairTelemetry(
                    epochSeconds = targetBar.epochSeconds,
                    open = targetBar.open,
                    high = targetBar.high,
                    low = targetBar.low,
                    close = targetBar.close,
                    volume = targetBar.volume,
                    active = true
                )
            )
            testScheduler.runCurrent()

            val hoveredLegend = harness.viewModel.uiState.value.chartLegend
            assertTrue(hoveredLegend.isHovering)
            assertEquals(targetBar.close, hoveredLegend.close)
            val hoveredRsiItem = hoveredLegend.items.first { it.key == "rsi" }
            assertEquals(String.format(java.util.Locale.US, "%.1f", targetRsi), hoveredRsiItem.formattedValue)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-4-1 intraday sanitizer clamps SPY Form-T wick before repository ChartCandlesResult reaches ViewModel without duplicate sanitization`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val baseSec = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond()
            val badWickBars = (0 until 10).map { idx ->
                val lowPx = if (idx == 5) 685.0 else 735.80
                ChartCandle(
                    epochSeconds = baseSec + idx * 300L,
                    open = 736.0,
                    high = 736.5,
                    low = lowPx,
                    close = 736.2,
                    volume = if (idx == 5) 5_000_000L else 100_000L
                )
            }
            val repoSanitizedBars = IntradayCandleSanitizer.sanitizeChartCandles(badWickBars).candles

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = repoSanitizedBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.selectTimeframe(ChartTimeframe.M5)
            testScheduler.advanceUntilIdle()

            val state = harness.viewModel.uiState.value
            assertEquals(repoSanitizedBars, state.candles)
            val sanitizedBar5 = state.candles[5]
            assertTrue(
                sanitizedBar5.low in 734.0..736.0,
                "Expected Form-T low wick 685.0 to be clamped near 735-736, got ${sanitizedBar5.low}"
            )
            val latestVwap = state.computedStudies
                .first { it.type == StudyType.VWAP_BANDS && !it.intradayOnlySkipped }
                .series.first { it.plotKey == "vwap" }
                .points.last()
                .value
            assertTrue(
                latestVwap in 735.0..737.0,
                "Expected intraday VWAP unaffected by 685.0 wick, got $latestVwap"
            )

            // Verify MarketDetailViewModel consumes ChartCandlesResult directly without re-running IntradayCandleSanitizer
            val passThroughHarness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = badWickBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(passThroughHarness.viewModel)
            passThroughHarness.viewModel.selectTimeframe(ChartTimeframe.M5)
            testScheduler.advanceUntilIdle()
            assertEquals(685.0, passThroughHarness.viewModel.uiState.value.candles[5].low, 1e-6)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 study set switching and parameter updates recompute studies and update chart legend`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate)

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.selectStudySet(ToSStudyCatalog.TREND_STRUCTURE_SET_ID)
            testScheduler.advanceUntilIdle()

            val state = harness.viewModel.uiState.value
            assertEquals(ToSStudyCatalog.TREND_STRUCTURE_SET_ID, state.activeStudySetId)
            assertTrue(state.computedStudies.any { it.type == StudyType.SUPERTREND })
            assertTrue(state.computedStudies.any { it.type == StudyType.VOLUME_PROFILE && it.volumeProfile != null })
            assertTrue(state.chartLegend.items.any { it.label == "VPOC" })

            harness.viewModel.addStudy(StudyType.CCI)
            testScheduler.advanceUntilIdle()
            val cciStudy = harness.viewModel.uiState.value.activeStudies.first { it.type == StudyType.CCI }
            harness.viewModel.updateStudyInstance(
                cciStudy.copy(intParams = mapOf("period" to 14))
            )
            testScheduler.advanceUntilIdle()
            val updatedCci = harness.viewModel.uiState.value.computedStudies.first { it.type == StudyType.CCI }
            assertEquals("CCI(14)", updatedCci.title)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 enforces max 3 lower subgraph panes when adding a 4th lower study`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate)
            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.addStudy(StudyType.CCI)
            testScheduler.advanceUntilIdle()
            assertEquals(
                3,
                harness.viewModel.uiState.value.activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
            )

            harness.viewModel.addStudy(StudyType.MFI)
            testScheduler.advanceUntilIdle()
            assertEquals(
                3,
                harness.viewModel.uiState.value.activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
            )
            assertTrue(harness.viewModel.uiState.value.snackbarMessage.orEmpty().contains("Maximum 3 lower"))
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 switchTicker cancels in-flight newsLoadJob and clears stale studies and news`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val spyGate = CompletableDeferred<MarketNewsFeedResult>()
            var spyNewsCancelled = false

            val newsRepo = object : MarketNewsRepository {
                override suspend fun getNewsForSymbol(symbol: String, forceRefresh: Boolean): MarketNewsFeedResult {
                    if (symbol == "SPY") {
                        try {
                            return spyGate.await()
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            spyNewsCancelled = true
                            throw ce
                        }
                    }
                    return MarketNewsFeedResult(
                        symbol = symbol,
                        items = listOf(
                            MarketNewsItem(
                                id = "n1",
                                symbol = symbol,
                                headline = "$symbol Q4 filing",
                                summary = null,
                                sourceName = "SEC EDGAR",
                                category = NewsSourceCategory.SEC_EDGAR,
                                publishedEpochMillis = 1_795_120_000_000L,
                                url = "https://www.sec.gov/Archives/edgar/data/1/a/doc.htm",
                                isTickerSpecific = true,
                                filingFormType = "8-K"
                            )
                        ),
                        finnhubConfigured = false,
                        fetchedAtEpochMillis = 1_795_120_000_000L
                    )
                }
            }

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.NOT_CONFIGURED,
                marketNewsRepository = newsRepo,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            val spyStudies = harness.viewModel.uiState.value.computedStudies
            assertTrue(spyStudies.isNotEmpty())

            harness.viewModel.loadNewsForCurrentSymbol(forceRefresh = true)
            testScheduler.runCurrent()
            assertTrue(harness.viewModel.uiState.value.isLoadingNews)

            harness.viewModel.switchTicker("NVDA")
            assertTrue(harness.viewModel.uiState.value.computedStudies.isEmpty())
            testScheduler.runCurrent()
            assertTrue(spyNewsCancelled, "Expected in-flight SPY newsLoadJob to cancel on switchTicker")
            assertNull(harness.viewModel.uiState.value.newsFeed)
            assertFalse(harness.viewModel.uiState.value.isLoadingNews)

            testScheduler.advanceUntilIdle()
            assertNotEquals(spyStudies, harness.viewModel.uiState.value.computedStudies)
            harness.viewModel.loadNewsForCurrentSymbol(forceRefresh = false)
            testScheduler.advanceUntilIdle()
            assertEquals("NVDA", harness.viewModel.uiState.value.newsFeed?.symbol)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 SHADOW to LIVE transition purges demo computedStudies`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.NOT_CONFIGURED,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)
            assertEquals(MarketDataOrigin.DEMO, harness.viewModel.uiState.value.chartDataOrigin)
            assertTrue(harness.viewModel.uiState.value.computedStudies.isNotEmpty())

            harness.executionModeFlow.value = ExecutionMode.LIVE
            testScheduler.advanceUntilIdle()

            assertEquals(MarketDataOrigin.NONE, harness.viewModel.uiState.value.chartDataOrigin)
            assertTrue(harness.viewModel.uiState.value.candles.isEmpty())
            assertTrue(harness.viewModel.uiState.value.computedStudies.isEmpty())
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 ORB and VWAP_BANDS stay pinned to America_New_York regardless of display timezone`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val prevPostSec = ZonedDateTime.of(2026, 11, 18, 19, 30, 0, 0, nyZone).toEpochSecond()
            val ny0930Sec = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond()
            val ny0945Sec = ZonedDateTime.of(2026, 11, 19, 9, 45, 0, 0, nyZone).toEpochSecond()
            val ny1000Sec = ZonedDateTime.of(2026, 11, 19, 10, 0, 0, 0, nyZone).toEpochSecond()
            val ny1015Sec = ZonedDateTime.of(2026, 11, 19, 10, 15, 0, 0, nyZone).toEpochSecond()
            val ny1030Sec = ZonedDateTime.of(2026, 11, 19, 10, 30, 0, 0, nyZone).toEpochSecond()
            val ny1045Sec = ZonedDateTime.of(2026, 11, 19, 10, 45, 0, 0, nyZone).toEpochSecond()
            val ny1230Sec = ZonedDateTime.of(2026, 11, 19, 12, 30, 0, 0, nyZone).toEpochSecond()
            val ny1245Sec = ZonedDateTime.of(2026, 11, 19, 12, 45, 0, 0, nyZone).toEpochSecond()

            val intradayBars = listOf(
                ChartCandle(prevPostSec, open = 500.0, high = 501.0, low = 499.0, close = 500.0, volume = 10_000L),
                ChartCandle(ny0930Sec, open = 502.0, high = 504.0, low = 501.0, close = 504.0, volume = 1_000L),
                ChartCandle(ny0945Sec, open = 504.0, high = 506.0, low = 502.0, close = 504.0, volume = 1_000L),
                ChartCandle(ny1000Sec, open = 504.0, high = 507.0, low = 503.0, close = 505.0, volume = 1_000L),
                ChartCandle(ny1015Sec, open = 505.0, high = 508.0, low = 504.0, close = 506.0, volume = 1_000L),
                ChartCandle(ny1030Sec, open = 508.0, high = 511.0, low = 507.0, close = 509.0, volume = 1_000L),
                ChartCandle(ny1045Sec, open = 509.0, high = 512.0, low = 508.0, close = 510.0, volume = 1_000L),
                ChartCandle(ny1230Sec, open = 514.0, high = 517.0, low = 513.0, close = 515.0, volume = 1_000L),
                ChartCandle(ny1245Sec, open = 515.0, high = 518.0, low = 514.0, close = 516.0, volume = 1_000L)
            )

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = intradayBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            fun assertNySessionStudies(label: String) {
                val computed = harness.viewModel.uiState.value.computedStudies
                val orb = computed.first { it.type == StudyType.OPENING_RANGE_BREAKOUT }
                val orbHigh = orb.priceLines.first { it.id.endsWith("_high") }.price
                val orbLow = orb.priceLines.first { it.id.endsWith("_low") }.price
                assertEquals(506.0, orbHigh, 1e-6, "[$label] ORB High must use 09:30-10:00 ET window")
                assertEquals(501.0, orbLow, 1e-6, "[$label] ORB Low must use 09:30-10:00 ET window")

                val vwapStudy = computed.first { it.type == StudyType.VWAP_BANDS }
                val vwapSeries = vwapStudy.series.first { it.plotKey == "vwap" }.points
                val openVwap = vwapSeries.first { it.time == ny0930Sec }.value
                val finalVwap = vwapSeries.first { it.time == ny1245Sec }.value
                assertEquals(503.0, openVwap, 1e-6, "[$label] VWAP must reset at NY midnight before 09:30 ET")
                assertEquals(508.5, finalVwap, 1e-6, "[$label] VWAP at 12:45 ET must average NY RTH bars only")
            }

            // 1) America/Los_Angeles via loadCandles() + recomputeActiveStudies()
            harness.chartTimezoneFlow.value = "America/Los_Angeles"
            harness.viewModel.selectTimeframe(ChartTimeframe.M15)
            testScheduler.advanceUntilIdle()
            harness.viewModel.selectStudySet(ToSStudyCatalog.INTRADAY_SCALPER_SET_ID)
            testScheduler.advanceUntilIdle()
            assertNySessionStudies("America/Los_Angeles")

            // 2) America/Chicago via recomputeActiveStudies()
            harness.chartTimezoneFlow.value = "America/Chicago"
            testScheduler.advanceUntilIdle()
            harness.viewModel.selectStudySet(ToSStudyCatalog.INTRADAY_SCALPER_SET_ID)
            testScheduler.advanceUntilIdle()
            assertNySessionStudies("America/Chicago")

            // 3) UTC via loadCandles() (ensures 2026-11-18 19:30 ET == 2026-11-19 00:30 UTC does not pollute NY VWAP)
            harness.chartTimezoneFlow.value = "UTC"
            harness.viewModel.selectTimeframe(ChartTimeframe.M5)
            testScheduler.advanceUntilIdle()
            assertNySessionStudies("UTC")
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5 buildChartLegend deduplicates legacy EMA and RSI chips when Default Swing ToS studies are active`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate)

            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.toggleSma50()
            testScheduler.advanceUntilIdle()

            val swingItems = harness.viewModel.uiState.value.chartLegend.items
            val swingKeys = swingItems.map { it.key }
            val swingLabels = swingItems.map { it.label }
            assertTrue(swingKeys.any { it.startsWith("study_builtin_swing_ema_9_") })
            assertTrue(swingKeys.any { it.startsWith("study_builtin_swing_ema_21_") })
            assertTrue(swingKeys.any { it.startsWith("study_builtin_swing_rsi_14_") })
            assertFalse("ema9" in swingKeys, "Expected legacy ema9 suppressed when ToS EMA active: $swingItems")
            assertFalse("ema21" in swingKeys, "Expected legacy ema21 suppressed when ToS EMA active: $swingItems")
            assertFalse("rsi" in swingKeys, "Expected legacy rsi suppressed when ToS RSI active: $swingItems")
            assertFalse("EMA9" in swingLabels)
            assertFalse("EMA21" in swingLabels)
            assertFalse("RSI(14)" in swingLabels)
            assertTrue("sma50" in swingKeys, "Non-overlapping legacy SMA50 must remain visible")
            assertTrue("SMA50" in swingLabels)

            harness.viewModel.selectStudySet(ToSStudyCatalog.TREND_STRUCTURE_SET_ID)
            testScheduler.advanceUntilIdle()

            val trendKeys = harness.viewModel.uiState.value.chartLegend.items.map { it.key }
            assertTrue("ema9" in trendKeys, "Legacy ema9 should restore when ToS EMA is inactive")
            assertTrue("ema21" in trendKeys, "Legacy ema21 should restore when ToS EMA is inactive")
            assertTrue("sma50" in trendKeys)
            assertTrue("rsi" in trendKeys, "Legacy rsi should restore when ToS RSI is inactive")
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `V2-5-1 40k bar 1m NVDA stress fixture slices bridge window, preserves NY VWAP warm-up, prevents double-encoding, preserves zoom, and keeps 5k daily full`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        val codec = Json { ignoreUnknownKeys = true; isLenient = true }
        try {
            // Build 40,000 synthetic 1m NVDA bars across multiple NY RTH sessions (390 bars/day)
            val total1m = 40_000
            val startDay = java.time.LocalDate.of(2026, 6, 1)
            val bars1m = ArrayList<ChartCandle>(total1m)
            var curDay = startDay
            var minuteInDay = 0
            for (i in 0 until total1m) {
                if (minuteInDay >= 390) {
                    minuteInDay = 0
                    curDay = curDay.plusDays(1)
                    while (curDay.dayOfWeek == java.time.DayOfWeek.SATURDAY || curDay.dayOfWeek == java.time.DayOfWeek.SUNDAY) {
                        curDay = curDay.plusDays(1)
                    }
                }
                val epoch = curDay.atTime(9, 30).plusMinutes(minuteInDay.toLong()).atZone(nyZone).toEpochSecond()
                val px = 120.0 + kotlin.math.sin(i * 0.02) * 3.0 + (minuteInDay * 0.01)
                bars1m.add(
                    ChartCandle(
                        epochSeconds = epoch,
                        open = px - 0.15,
                        high = px + 0.35,
                        low = px - 0.35,
                        close = px,
                        volume = 10_000L + (i % 50) * 200L
                    )
                )
                minuteInDay++
            }

            // Build 5,000 synthetic 1D bars (multi-decade daily history must NEVER be truncated)
            val bars1d = ArrayList<ChartCandle>(5_000)
            var dCur = java.time.LocalDate.of(2005, 1, 3)
            for (i in 0 until 5_000) {
                while (dCur.dayOfWeek == java.time.DayOfWeek.SATURDAY || dCur.dayOfWeek == java.time.DayOfWeek.SUNDAY) {
                    dCur = dCur.plusDays(1)
                }
                val px = 15.0 + i * 0.03
                bars1d.add(
                    ChartCandle(
                        epochSeconds = dCur.atTime(16, 0).atZone(nyZone).toEpochSecond(),
                        open = px - 0.2,
                        high = px + 0.5,
                        low = px - 0.5,
                        close = px,
                        volume = 5_000_000L
                    )
                )
                dCur = dCur.plusDays(1)
            }

            val harness = createHarness(
                symbol = "NVDA",
                authStatus = OAuthStatus.AUTHENTICATED,
                initialExecutionMode = ExecutionMode.SHADOW,
                candlesFetcher = { _, tf, _ ->
                    Result.success(if (tf == ChartTimeframe.M1) bars1m else bars1d)
                },
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            // Verify 5,000-bar 1D dataset is NOT truncated
            val dailyJson = harness.viewModel.uiState.value.chartDataJson
            assertNotNull(dailyJson)
            val decodedDaily = codec.decodeFromString(ChartDataPayload.serializer(), dailyJson!!)
            assertEquals(5_000, decodedDaily.candles.size)

            // Activate Intraday Scalper (VWAP_BANDS, ORB, EMA_CLOUD, TTM_SQUEEZE, RVOL) and switch to 1m (40,000 bars)
            harness.viewModel.selectStudySet(ToSStudyCatalog.INTRADAY_SCALPER_SET_ID)
            harness.viewModel.selectTimeframe(ChartTimeframe.M1)
            testScheduler.advanceUntilIdle()

            val state = harness.viewModel.uiState.value
            val chartJson = state.chartDataJson
            val studiesJson = state.studiesPayloadJson
            assertNotNull(chartJson)
            assertNotNull(studiesJson)
            requireNotNull(chartJson)
            requireNotNull(studiesJson)

            assertTrue(chartJson.length < 3_000_000)
            assertTrue(studiesJson.length < 3_000_000)
            assertFalse(chartJson.contains("NaN"))
            assertFalse(chartJson.contains("Infinity"))
            assertFalse(studiesJson.contains("NaN"))
            assertFalse(studiesJson.contains("Infinity"))

            val decoded1m = codec.decodeFromString(ChartDataPayload.serializer(), chartJson)
            assertTrue(decoded1m.candles.size <= 2_500, "Expected <= 2500 sliced 1m bars, got ${decoded1m.candles.size}")
            assertEquals(bars1m.last().epochSeconds, decoded1m.candles.last().time)

            val decodedStudies = codec.decodeFromString(ChartStudiesBridgePayload.serializer(), studiesJson)
            assertTrue(decodedStudies.lowerPanes.any { it.paneId == "builtin_scalp_squeeze" })
            assertTrue(decodedStudies.lowerPanes.any { it.paneId == "builtin_scalp_rvol" })

            // Verify NY-pinned VWAP_BANDS on the final session matches full-bar warm-up calculation
            val lastSessionDate = java.time.Instant.ofEpochSecond(bars1m.last().epochSeconds)
                .atZone(nyZone).toLocalDate()
            val lastSessionBars = bars1m.filter {
                java.time.Instant.ofEpochSecond(it.epochSeconds).atZone(nyZone).toLocalDate() == lastSessionDate
            }
            var cumPv = 0.0
            var cumVol = 0.0
            for (b in lastSessionBars) {
                val tp = (b.high + b.low + b.close) / 3.0
                cumPv += tp * b.volume
                cumVol += b.volume
            }
            val expectedLastVwap = cumPv / cumVol
            val bridgeVwap = decodedStudies.upperSeries.first { it.plotKey == "vwap" }.points.last().value
            assertEquals(expectedLastVwap, bridgeVwap, 1e-3)

            // Verify sanitizeJsonForJsLiteral does NOT double-quote JSON and only escapes U+2028/U+2029
            val rawWithSeparators = chartJson.replaceFirst("}", ",\"note\":\"a\u2028b\u2029c\"}")
            val safeLiteral = sanitizeJsonForJsLiteral(rawWithSeparators)
            assertTrue(safeLiteral.startsWith("{"))
            assertTrue(safeLiteral.endsWith("}"))
            assertFalse(safeLiteral.startsWith("\""))
            assertTrue(safeLiteral.contains("\\u2028"))
            assertTrue(safeLiteral.contains("\\u2029"))

            // Verify LOW-3 zoom preservation: toggling analyzer zones must NOT mutate chartDataJson
            harness.viewModel.toggleAnalyzerZones()
            testScheduler.advanceUntilIdle()
            assertEquals(chartJson, harness.viewModel.uiState.value.chartDataJson)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    private fun buildSpyMultiTouchTwoYearCandles(endDate: java.time.LocalDate): List<ChartCandle> {
        val total = 260
        val dates = mutableListOf<java.time.LocalDate>()
        var cur = endDate
        repeat(total) {
            dates.add(cur)
            cur = cur.minusDays(1)
            while (cur.dayOfWeek == java.time.DayOfWeek.SATURDAY || cur.dayOfWeek == java.time.DayOfWeek.SUNDAY) {
                cur = cur.minusDays(1)
            }
        }
        dates.reverse()
        // Oscillate between 726 support and 744 resistance, dipping to 685 at bar 220 then rebounding to 736
        return dates.mapIndexed { idx, d ->
            val close = when {
                idx in 215..222 -> 726.0 - (idx - 214) * 5.0
                idx in 223..235 -> 686.0 + (idx - 222) * 3.8
                else -> 735.0 + kotlin.math.sin(idx * 0.35) * 9.0
            }
            val low = if (idx == 222) 685.0 else close - 1.5
            val high = close + 1.5
            ChartCandle(
                epochSeconds = d.atTime(16, 0).atZone(nyZone).toEpochSecond(),
                open = close - 0.3,
                high = high,
                low = low,
                close = close,
                volume = 40_000_000L
            )
        }
    }

    private fun buildRecoveryTwoYearCandles(endDate: java.time.LocalDate): List<ChartCandle> {
        val closes = buildList {
            repeat(28) { add(120.0 + (it % 3) * 0.4) }
            addAll(listOf(116.0, 112.0, 108.0, 104.0, 100.0, 96.0, 93.0, 90.0))
            addAll(listOf(92.0, 95.0, 101.0)) // Above EMA8/SMA10/SMA20 on settled close
        }
        val dates = mutableListOf<java.time.LocalDate>()
        var cur = endDate
        repeat(closes.size) {
            dates.add(cur)
            cur = cur.minusDays(1)
            while (cur.dayOfWeek == java.time.DayOfWeek.SATURDAY || cur.dayOfWeek == java.time.DayOfWeek.SUNDAY) {
                cur = cur.minusDays(1)
            }
        }
        dates.reverse()
        return closes.mapIndexed { idx, c ->
            val epoch = dates[idx].atTime(16, 0).atZone(nyZone).toEpochSecond()
            ChartCandle(
                epochSeconds = epoch,
                open = c - 0.5,
                high = c + 1.0,
                low = c - 1.0,
                close = c,
                volume = 2_000_000L + idx * 10_000L
            )
        }
    }

    private fun buildDailyTestCandles(
        closes: List<Double>,
        endDate: java.time.LocalDate = java.time.LocalDate.of(2026, 11, 20)
    ): List<ChartCandle> {
        val dates = mutableListOf<java.time.LocalDate>()
        var cur = endDate
        repeat(closes.size) {
            dates.add(cur)
            cur = cur.minusDays(1)
            while (cur.dayOfWeek == java.time.DayOfWeek.SATURDAY || cur.dayOfWeek == java.time.DayOfWeek.SUNDAY) {
                cur = cur.minusDays(1)
            }
        }
        dates.reverse()
        return closes.mapIndexed { idx, c ->
            val epoch = dates[idx].atTime(16, 0).atZone(nyZone).toEpochSecond()
            ChartCandle(
                epochSeconds = epoch,
                open = c - 0.5,
                high = c + 1.0,
                low = c - 1.0,
                close = c,
                volume = 2_000_000L + idx * 10_000L
            )
        }
    }

    @Test
    fun `V2-5-2 ChandelierTelemetryUiModel populates deterministically for POSITION and PREVIEW anchors`() = runTest {
        val closes = (0 until 40).map { idx -> 100.0 + idx * 1.5 }
        val candles = buildDailyTestCandles(closes)

        val flatHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = candles,
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(flatHarness.viewModel)

        val previewTelemetry = flatHarness.viewModel.uiState.value.chandelierTelemetry
        assertNotNull(previewTelemetry)
        assertFalse(previewTelemetry!!.isPositionAnchored)
        assertTrue(previewTelemetry.atrReady)
        assertEquals(22, previewTelemetry.atrPeriod)
        assertTrue(previewTelemetry.activeStop.isFinite() && previewTelemetry.activeStop > 0.0)
        assertEquals(ChandelierAnchorMode.HIGHEST_CLOSE, previewTelemetry.anchorMode)

        val heldPos = Position(
            symbol = "NVDA",
            underlyingSymbol = "NVDA",
            category = AssetCategory.EQUITY,
            quantity = java.math.BigDecimal("50"),
            averageCost = java.math.BigDecimal("112.00"),
            markPrice = java.math.BigDecimal("158.50"),
            marketValue = java.math.BigDecimal("7925.00"),
            unrealizedPnl = java.math.BigDecimal("2325.00"),
            unrealizedPnlPercent = 41.5,
            underlyingSpot = 158.50,
            isShadowPosition = true
        )
        val posHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = candles,
            positions = listOf(heldPos),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(posHarness.viewModel)

        val posTelemetry = posHarness.viewModel.uiState.value.chandelierTelemetry
        assertNotNull(posTelemetry)
        assertTrue(posTelemetry!!.isPositionAnchored)
        assertEquals(PositionSide.LONG, posTelemetry.side)
        assertEquals(112.0, posTelemetry.entryReferencePrice, 1e-6)
        assertTrue(posTelemetry.activeStop.isFinite() && posTelemetry.activeStop > 0.0)
    }

    @Test
    fun `V2-5-2 Shadow-Mode Firewall blocks SHADOW_PAPER positions in LIVE mode and purges demo Chandelier on SHADOW-to-LIVE`() = runTest {
        val closes = (0 until 35).map { idx -> 200.0 + idx * 1.0 }
        val liveCandles = buildDailyTestCandles(closes)
        val shadowPos = Position(
            symbol = "SPY",
            underlyingSymbol = "SPY",
            category = AssetCategory.EQUITY,
            quantity = java.math.BigDecimal("25"),
            averageCost = java.math.BigDecimal("185.00"),
            markPrice = java.math.BigDecimal("234.00"),
            marketValue = java.math.BigDecimal("5850.00"),
            unrealizedPnl = java.math.BigDecimal("1225.00"),
            unrealizedPnlPercent = 26.5,
            underlyingSpot = 234.00,
            isShadowPosition = true
        )
        val shadowAccount = AccountSummary(
            accountHash = "SHADOW_PAPER",
            maskedAccountNumber = "SHADOW",
            executionMode = ExecutionMode.SHADOW,
            netLiquidationValue = java.math.BigDecimal("100000"),
            cashBalance = java.math.BigDecimal("50000"),
            buyingPower = java.math.BigDecimal("100000"),
            optionBuyingPower = java.math.BigDecimal("100000"),
            dayPnl = java.math.BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = 1_795_120_000_000L
        )

        val liveHarness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = liveCandles,
            positions = listOf(shadowPos),
            accountSummary = shadowAccount,
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(liveHarness.viewModel)

        val liveTelemetry = liveHarness.viewModel.uiState.value.chandelierTelemetry
        assertNotNull(liveTelemetry)
        assertFalse(liveTelemetry!!.isPositionAnchored)
        assertNotEquals(185.0, liveTelemetry.entryReferencePrice, 1e-6)

        val transitionHarness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.UNAUTHENTICATED,
            positions = listOf(shadowPos),
            accountSummary = shadowAccount,
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(transitionHarness.viewModel)
        assertEquals(com.schwabquant.app.domain.model.MarketDataOrigin.DEMO, transitionHarness.viewModel.uiState.value.chartDataOrigin)
        assertNotNull(transitionHarness.viewModel.uiState.value.chandelierTelemetry)

        transitionHarness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.advanceUntilIdle()

        assertEquals(ExecutionMode.LIVE, transitionHarness.viewModel.uiState.value.executionMode)
        assertEquals(com.schwabquant.app.domain.model.MarketDataOrigin.NONE, transitionHarness.viewModel.uiState.value.chartDataOrigin)
        assertNull(transitionHarness.viewModel.uiState.value.chandelierTelemetry)
    }

    @Test
    fun `V2-5-2 setChandelierAnchorMode toggles HIGHEST_CLOSE vs HIGHEST_HIGH and reflects upper wick`() = runTest {
        val baseCandles = buildDailyTestCandles((0 until 35).map { idx -> 100.0 + idx * 0.8 })
        val wickIdx = baseCandles.lastIndex - 1
        val candlesWithWick = baseCandles.mapIndexed { idx, bar ->
            if (idx == wickIdx) {
                bar.copy(high = bar.close + 25.0)
            } else {
                bar
            }
        }
        val heldPos = Position(
            symbol = "AAPL",
            underlyingSymbol = "AAPL",
            category = AssetCategory.EQUITY,
            quantity = java.math.BigDecimal("10"),
            averageCost = java.math.BigDecimal("102.00"),
            markPrice = java.math.BigDecimal("127.00"),
            marketValue = java.math.BigDecimal("1270.00"),
            unrealizedPnl = java.math.BigDecimal("250.00"),
            unrealizedPnlPercent = 24.5,
            underlyingSpot = 127.00,
            isShadowPosition = true
        )

        val harness = createHarness(
            symbol = "AAPL",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = candlesWithWick,
            positions = listOf(heldPos),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val closeStop = harness.viewModel.uiState.value.chandelierTelemetry!!.activeStop
        assertEquals(ChandelierAnchorMode.HIGHEST_CLOSE, harness.viewModel.uiState.value.chandelierTelemetry!!.anchorMode)

        harness.viewModel.setChandelierAnchorMode(ChandelierAnchorMode.HIGHEST_HIGH)
        testScheduler.advanceUntilIdle()

        val highTelemetry = harness.viewModel.uiState.value.chandelierTelemetry!!
        assertEquals(ChandelierAnchorMode.HIGHEST_HIGH, highTelemetry.anchorMode)
        assertTrue(highTelemetry.activeStop > closeStop)
    }

    @Test
    fun `V2-5-2 toggleChandelierStop emits finite CHANDELIER STOP JsPriceLine when enabled and omits when off`() = runTest {
        val candles = buildDailyTestCandles((0 until 35).map { idx -> 150.0 + idx * 1.0 })
        val harness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = candles,
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        assertFalse(harness.viewModel.uiState.value.overlayToggles.showChandelierStop)
        val initialStop = harness.viewModel.uiState.value.chandelierTelemetry?.activeStop
        assertNotNull(initialStop)
        assertNull(
            ChartRenderPipeline.buildChandelierStopPriceLine(
                activeStop = initialStop,
                enabled = harness.viewModel.uiState.value.overlayToggles.showChandelierStop
            )
        )

        harness.viewModel.toggleChandelierStop()
        testScheduler.runCurrent()

        val snap = harness.viewModel.uiState.value
        assertTrue(snap.overlayToggles.showChandelierStop)
        val chandelierLine = ChartRenderPipeline.buildChandelierStopPriceLine(
            activeStop = snap.chandelierTelemetry?.activeStop,
            enabled = snap.overlayToggles.showChandelierStop
        )
        assertNotNull(chandelierLine)
        assertEquals("CHANDELIER STOP", chandelierLine!!.title)
        assertTrue(chandelierLine.price.isFinite() && chandelierLine.price > 0.0)
        assertTrue(snap.combinedPriceLines.any { it.title == "CHANDELIER STOP" && it.price == chandelierLine.price })

        val combined = ChartRenderPipeline.resolveEffectiveBasePriceLines(
            baseLines = snap.baseOverlayPriceLines,
            analyzerOverlays = snap.analyzerChartOverlays,
            chandelierStopLine = chandelierLine
        )
        assertTrue(combined.any { it.title == "CHANDELIER STOP" && it.price == chandelierLine.price })

        harness.viewModel.toggleChandelierStop()
        testScheduler.runCurrent()
        assertFalse(harness.viewModel.uiState.value.overlayToggles.showChandelierStop)
        assertFalse(harness.viewModel.uiState.value.combinedPriceLines.any { it.title == "CHANDELIER STOP" })
        val offLine = ChartRenderPipeline.buildChandelierStopPriceLine(
            activeStop = harness.viewModel.uiState.value.chandelierTelemetry?.activeStop,
            enabled = harness.viewModel.uiState.value.overlayToggles.showChandelierStop
        )
        assertNull(offLine)
        val combinedOff = ChartRenderPipeline.resolveEffectiveBasePriceLines(
            baseLines = harness.viewModel.uiState.value.baseOverlayPriceLines,
            analyzerOverlays = harness.viewModel.uiState.value.analyzerChartOverlays,
            chandelierStopLine = offLine
        )
        assertFalse(combinedOff.any { it.title == "CHANDELIER STOP" })
    }

    private fun nvdaOptionPos(
        symbol: String,
        qty: String,
        strike: Double,
        dte: Int,
        avgCost: String,
        mark: String,
        delta: Double,
        exp: String
    ) = com.schwabquant.app.domain.model.Position(
        symbol = symbol,
        underlyingSymbol = "NVDA",
        category = com.schwabquant.app.domain.model.AssetCategory.OPTION,
        quantity = java.math.BigDecimal(qty),
        averageCost = java.math.BigDecimal(avgCost),
        markPrice = java.math.BigDecimal(mark),
        marketValue = java.math.BigDecimal(mark).multiply(java.math.BigDecimal(qty)).multiply(java.math.BigDecimal(100)),
        unrealizedPnl = java.math.BigDecimal.ZERO,
        unrealizedPnlPercent = 0.0,
        delta = delta,
        isCall = true,
        strike = strike,
        expirationDate = exp,
        daysToExpiration = dte,
        underlyingSpot = 150.0
    )

    private fun nvdaChainDto() = com.schwabquant.app.data.remote.dto.OptionChainResponseDto(
        symbol = "NVDA",
        status = "SUCCESS",
        underlyingPrice = 150.0,
        volatility = 42.0,
        interestRate = 4.5,
        callExpDateMap = mapOf(
            "2026-12-25:30" to mapOf(
                "160.0" to listOf(
                    com.schwabquant.app.data.remote.dto.OptionContractDto(
                        putCall = "CALL",
                        symbol = "NVDA  261225C00160000",
                        bid = 5.40,
                        ask = 5.60,
                        mark = 5.50,
                        openInterest = 1400.0,
                        totalVolume = 350.0,
                        volatility = 42.0,
                        delta = 0.27,
                        gamma = 0.018,
                        theta = -0.14,
                        vega = 0.22,
                        strikePrice = 160.0,
                        daysToExpiration = 30.0
                    )
                )
            )
        )
    )

    @Test
    fun `V2-7 custom UPPER and LOWER thinkScript studies evaluate on defaultDispatcher and enforce combined 3-lower-pane cap`() = runTest {
        val customFlow = MutableStateFlow(
            listOf(
                CustomThinkScriptStudy(
                    id = "custom_upper_1",
                    name = "EMA Ribbon",
                    sourceCode = ThinkScriptTemplates.ALL[0].sourceCode,
                    isEnabled = true
                ),
                CustomThinkScriptStudy(
                    id = "custom_lower_1",
                    name = "Mom Hist 1",
                    sourceCode = ThinkScriptTemplates.ALL[1].sourceCode,
                    isEnabled = true
                ),
                CustomThinkScriptStudy(
                    id = "custom_lower_2",
                    name = "Mom Hist 2",
                    sourceCode = ThinkScriptTemplates.ALL[1].sourceCode,
                    isEnabled = true
                ),
                CustomThinkScriptStudy(
                    id = "custom_lower_3",
                    name = "Mom Hist 3 Overflow",
                    sourceCode = ThinkScriptTemplates.ALL[1].sourceCode,
                    isEnabled = true
                )
            )
        )
        val customRepo = mockk<CustomThinkScriptRepository>(relaxed = true) {
            every { studies } returns customFlow
        }
        val harness = createHarness(
            authStatus = OAuthStatus.NOT_CONFIGURED,
            customThinkScriptRepository = customRepo
        )
        awaitInitialLoad(harness.viewModel)

        val state = harness.viewModel.uiState.value
        assertEquals(4, state.computedCustomStudies.size)
        assertNotNull(state.studiesPayloadJson)
        val studiesJson = requireNotNull(state.studiesPayloadJson)
        assertFalse(studiesJson.contains("\"volumeProfile\":null"))
        assertFalse(studiesJson.contains("NaN"))
        assertFalse(studiesJson.contains("Infinity"))

        val decoded = bridgeTestJson.decodeFromString(
            ChartStudiesBridgePayload.serializer(),
            studiesJson
        )
        // Default Swing study set has 1 ToS LOWER study (RSI) + 2 custom LOWER fits = 3 max
        assertEquals(3, decoded.lowerPanes.size)
        assertTrue(decoded.upperClouds.any { it.id.startsWith("custom_custom_upper_1") })
        assertTrue(decoded.customLabels.isNotEmpty())
        assertTrue(state.customLowerPaneCapWarning?.contains("Mom Hist 3 Overflow") == true)
    }

    @Test
    fun `V2-7 SHADOW to LIVE transition purges demo custom thinkScript outputs and studiesPayloadJson`() = runTest {
        val customFlow = MutableStateFlow(
            listOf(
                CustomThinkScriptStudy(
                    id = "custom_upper_1",
                    name = "EMA Ribbon",
                    sourceCode = ThinkScriptTemplates.ALL[0].sourceCode,
                    isEnabled = true
                )
            )
        )
        val customRepo = mockk<CustomThinkScriptRepository>(relaxed = true) {
            every { studies } returns customFlow
        }
        val harness = createHarness(
            authStatus = OAuthStatus.NOT_CONFIGURED,
            initialExecutionMode = ExecutionMode.SHADOW,
            customThinkScriptRepository = customRepo
        )
        awaitInitialLoad(harness.viewModel)
        assertTrue(harness.viewModel.uiState.value.computedCustomStudies.isNotEmpty())
        assertNotNull(harness.viewModel.uiState.value.studiesPayloadJson)

        harness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.advanceUntilIdle()

        val afterState = harness.viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, afterState.executionMode)
        assertTrue(afterState.computedCustomStudies.isEmpty())
        assertNull(afterState.studiesPayloadJson)
        assertNull(afterState.customLowerPaneCapWarning)
        assertFalse(afterState.baseOverlayPriceLines.any { it.title == "AVG" })
    }

    @Test
    fun `V2-7 switchTicker clears custom thinkScript outputs and studiesPayloadJson before new fetch completes`() = runTest {
        val customFlow = MutableStateFlow(
            listOf(
                CustomThinkScriptStudy(
                    id = "custom_upper_1",
                    name = "EMA Ribbon",
                    sourceCode = ThinkScriptTemplates.ALL[0].sourceCode,
                    isEnabled = true
                )
            )
        )
        val customRepo = mockk<CustomThinkScriptRepository>(relaxed = true) {
            every { studies } returns customFlow
        }
        val gate = CompletableDeferred<Unit>()
        val day1Sec = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val liveBars = List(30) { idx ->
            ChartCandle(day1Sec + idx * 86400L, 100.0 + idx, 102.0 + idx, 99.0 + idx, 101.0 + idx, 1_000L)
        }
        val harness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.AUTHENTICATED,
            customThinkScriptRepository = customRepo,
            candlesFetcher = { sym, _, _ ->
                if (sym == "QQQ") gate.await()
                Result.success(liveBars)
            }
        )
        awaitInitialLoad(harness.viewModel)
        assertTrue(harness.viewModel.uiState.value.computedCustomStudies.isNotEmpty())

        harness.viewModel.switchTicker("QQQ")
        testScheduler.runCurrent()

        val midState = harness.viewModel.uiState.value
        assertEquals("QQQ", midState.symbol)
        assertTrue(midState.computedCustomStudies.isEmpty())
        assertNull(midState.studiesPayloadJson)

        gate.complete(Unit)
        testScheduler.advanceUntilIdle()
        assertTrue(harness.viewModel.uiState.value.computedCustomStudies.isNotEmpty())
    }

    @Test
    fun `addStudy enforces combined 3-lower-pane cap across built-in and custom studies`() = runTest {
        val customLowerFlow = MutableStateFlow(
            listOf(
                CustomThinkScriptStudy(
                    id = "custom_lower_cap",
                    name = "Custom Lower",
                    sourceCode = """
                        declare lower;
                        plot x = close;
                    """.trimIndent(),
                    isEnabled = true
                )
            )
        )
        val customRepo = mockk<CustomThinkScriptRepository>(relaxed = true) {
            every { studies } returns customLowerFlow
        }
        val harness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.UNAUTHENTICATED,
            customThinkScriptRepository = customRepo
        )
        awaitInitialLoad(harness.viewModel)

        // Default study set has 1 lower study (RSI) + 1 custom lower = 2 lower panes.
        // Adding a 2nd built-in lower study (MACD) succeeds (total 3/3).
        harness.viewModel.addStudy(StudyType.MACD)
        testScheduler.advanceUntilIdle()
        assertTrue(harness.viewModel.uiState.value.activeStudies.any { it.type == StudyType.MACD && it.enabled })

        // Adding a 3rd built-in lower study (ATR) exceeds combined cap 3/3 and must be blocked.
        harness.viewModel.addStudy(StudyType.ATR)
        testScheduler.advanceUntilIdle()
        assertFalse(harness.viewModel.uiState.value.activeStudies.any { it.type == StudyType.ATR })
    }

    @Test
    fun `custom study legend skips hideTitle plots and clamps index on live bar rollover`() = runTest {
        val customFlow = MutableStateFlow(
            listOf(
                CustomThinkScriptStudy(
                    id = "custom_legend_test",
                    name = "Legend Test",
                    sourceCode = """
                        declare upper;
                        plot VisiblePlot = close;
                        plot HiddenTitlePlot = open;
                        HiddenTitlePlot.HideTitle();
                    """.trimIndent(),
                    isEnabled = true
                )
            )
        )
        val customRepo = mockk<CustomThinkScriptRepository>(relaxed = true) {
            every { studies } returns customFlow
        }
        val harness = createHarness(
            symbol = "SPY",
            authStatus = OAuthStatus.UNAUTHENTICATED,
            customThinkScriptRepository = customRepo
        )
        awaitInitialLoad(harness.viewModel)

        val legendBefore = harness.viewModel.uiState.value.chartLegend.items
        assertTrue(legendBefore.any { it.key == "custom_custom_legend_test_VisiblePlot" })
        assertFalse(legendBefore.any { it.key == "custom_custom_legend_test_HiddenTitlePlot" })

        val candlesBeforeCount = harness.viewModel.uiState.value.candles.size
        val lastCandle = harness.viewModel.uiState.value.candles.last()
        harness.equityQuotesFlow.emit(
            LiveEquityQuote(
                symbol = "SPY",
                lastPrice = lastCandle.close + 1.0,
                bidPrice = lastCandle.close + 0.99,
                askPrice = lastCandle.close + 1.01,
                totalVolume = 1_000_000L,
                quoteTimeMs = (lastCandle.epochSeconds + 86_400L) * 1_000L
            )
        )
        testScheduler.runCurrent()

        val legendAfterRollover = harness.viewModel.uiState.value.chartLegend.items
        assertTrue(legendAfterRollover.any { it.key == "custom_custom_legend_test_VisiblePlot" })
        assertEquals(candlesBeforeCount + 1, harness.viewModel.uiState.value.candles.size)
    }

    @Test
    fun `retryShortCallFinder recovers after transient failure and refreshes chainBoard`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            chainResult = Result.failure(RuntimeException("transient 503")),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(harness.viewModel)

        harness.viewModel.openHeldLeapsShortCallFinder()
        testScheduler.runCurrent()
        val failedSheet = harness.viewModel.uiState.value.shortCallFinderState
        assertNotNull(failedSheet)
        assertNull(failedSheet!!.result)
        assertNotNull(failedSheet.errorMessage)
        assertNotNull(failedSheet.stagingBlockedReason)

        coEvery {
            harness.marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        } returns Result.success(
            OptionChainResult(
                symbol = "NVDA",
                chain = OptionChainParser().parse(nvdaChainDto()),
                origin = MarketDataOrigin.LIVE
            )
        )

        harness.viewModel.retryShortCallFinder()
        testScheduler.advanceUntilIdle()

        val recovered = harness.viewModel.uiState.value
        assertNotNull(recovered.shortCallFinderState?.result)
        assertNull(recovered.shortCallFinderState?.errorMessage)
        assertNull(recovered.shortCallFinderState?.stagingBlockedReason)
        assertEquals(MarketDataOrigin.LIVE, recovered.chainDataOrigin)
        assertNotNull(recovered.chainBoard)
        assertNotNull(recovered.optimizationReport)
    }

    @Test
    fun `loadChainAndOptimizer uses demo volRank and sma50 directly on DEMO_FALLBACK and computes from D1 on LIVE`() = runTest {
        val demoHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            chainResult = Result.failure(RuntimeException("offline")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(demoHarness.viewModel)

        val expectedDemo = DemoOptionChainProvider().buildDemoData("NVDA", nowEpochMs = 1_795_120_000_000L)
        val demoState = demoHarness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, demoState.chainDataOrigin)
        assertTrue(demoState.isShowingDemoData)
        assertEquals(expectedDemo.volRank.volRank, demoState.volRank52w!!, 1e-6)
        assertEquals(expectedDemo.sma50, demoState.sma50!!, 1e-6)

        val closes60 = (1..60).map { 100.0 + it * 2.0 }
        val dailyCandles = buildDailyTestCandles(closes60)
        // Last 50 closes are 11..60 -> 100 + 2*k for k=11..60 -> average = 100 + 2 * 35.5 = 171.0
        val expectedSma50 = 171.0
        val liveHarness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            liveCandles = dailyCandles,
            chainResult = Result.success(nvdaChainDto()),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(liveHarness.viewModel)

        val liveState = liveHarness.viewModel.uiState.value
        assertEquals(MarketDataOrigin.LIVE, liveState.chainDataOrigin)
        assertFalse(liveState.isShowingDemoData)
        assertEquals(expectedSma50, liveState.sma50!!, 1e-6)
        assertNotNull(liveState.volRank52w)
    }

    @Test
    fun `observeRuntimeOverlays delegates equity spot fallback and PMCC detection to PortfolioAnalyticsEngine`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        ).copy(underlyingSpot = null)
        val equityPos = Position(
            symbol = "NVDA",
            underlyingSymbol = "NVDA",
            category = AssetCategory.EQUITY,
            quantity = java.math.BigDecimal("100"),
            averageCost = java.math.BigDecimal("140.00"),
            markPrice = java.math.BigDecimal("152.50"),
            marketValue = java.math.BigDecimal("15250.00"),
            unrealizedPnl = java.math.BigDecimal("1250.00"),
            unrealizedPnlPercent = 8.93,
            isShadowPosition = true
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.NOT_CONFIGURED,
            positions = listOf(equityPos, leapsPos),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val state = harness.viewModel.uiState.value
        assertEquals(1, state.heldLeapsForSymbol.size)
        assertTrue(state.hasUnhedgedLeapsForSymbol)
        assertEquals(100, state.suggestedStopQty)
    }

    @Test
    fun `crosshair fast-path updates chartLegend from computedStudies without mutating chartDataJson or studiesPayloadJson`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate)
            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.toggleSma50()
            testScheduler.advanceUntilIdle()

            val chartJsonBefore = harness.viewModel.uiState.value.chartDataJson
            val studiesJsonBefore = harness.viewModel.uiState.value.studiesPayloadJson
            assertNotNull(chartJsonBefore)
            assertNotNull(studiesJsonBefore)

            val targetIdx = dailyBars.size - 15
            val targetBar = dailyBars[targetIdx]
            val expectedSma50 = dailyBars.subList(targetIdx - 49, targetIdx + 1).sumOf { it.close } / 50.0

            harness.viewModel.updateCrosshair(
                CrosshairTelemetry(
                    epochSeconds = targetBar.epochSeconds,
                    open = targetBar.open,
                    high = targetBar.high,
                    low = targetBar.low,
                    close = targetBar.close,
                    volume = targetBar.volume,
                    active = true
                )
            )
            testScheduler.runCurrent()

            val hoveredState = harness.viewModel.uiState.value
            assertEquals(chartJsonBefore, hoveredState.chartDataJson)
            assertEquals(studiesJsonBefore, hoveredState.studiesPayloadJson)
            assertTrue(hoveredState.chartLegend.isHovering)
            assertEquals(targetBar.close, hoveredState.chartLegend.close)
            val hoveredSma50 = hoveredState.chartLegend.items.first { it.key == "sma50" }
            assertEquals(String.format(java.util.Locale.US, "%.2f", expectedSma50), hoveredSma50.formattedValue)

            harness.viewModel.updateCrosshair(CrosshairTelemetry(active = false))
            testScheduler.runCurrent()
            assertFalse(harness.viewModel.uiState.value.chartLegend.isHovering)
            assertEquals(chartJsonBefore, harness.viewModel.uiState.value.chartDataJson)
            assertEquals(studiesJsonBefore, harness.viewModel.uiState.value.studiesPayloadJson)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `quick-toggles route through ToSStudyEngine into computedStudies and preserve chartDataJson zoom`() = runTest {
        val testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        try {
            val endDate = java.time.LocalDate.of(2026, 11, 19)
            val dailyBars = buildSpyMultiTouchTwoYearCandles(endDate)
            val harness = createHarness(
                symbol = "SPY",
                authStatus = OAuthStatus.AUTHENTICATED,
                liveCandles = dailyBars,
                initialExecutionMode = ExecutionMode.SHADOW,
                defaultDispatcher = testDispatcher
            )
            awaitInitialLoad(harness.viewModel)

            harness.viewModel.selectStudySet(ToSStudyCatalog.TREND_STRUCTURE_SET_ID)
            testScheduler.advanceUntilIdle()

            val chartJsonBefore = harness.viewModel.uiState.value.chartDataJson
            assertNotNull(chartJsonBefore)

            harness.viewModel.toggleSma50()
            harness.viewModel.toggleSma200()
            harness.viewModel.toggleRma()
            testScheduler.advanceUntilIdle()

            val state = harness.viewModel.uiState.value
            assertEquals(chartJsonBefore, state.chartDataJson)
            assertEquals(2, state.computedStudies.count { it.type == StudyType.EMA })
            assertEquals(2, state.computedStudies.count { it.type == StudyType.SMA })
            assertEquals(2, state.computedStudies.count { it.type == StudyType.RMA })
            assertEquals(1, state.computedStudies.count { it.type == StudyType.RSI })

            val expectedSma50 = dailyBars.takeLast(50).sumOf { it.close } / 50.0
            val expectedSma200 = dailyBars.takeLast(200).sumOf { it.close } / 200.0
            val sma50Computed = state.computedStudies
                .first { it.type == StudyType.SMA && it.title.contains("50") }
                .series.first().points.last().value
            val sma200Computed = state.computedStudies
                .first { it.type == StudyType.SMA && it.title.contains("200") }
                .series.first().points.last().value
            assertEquals(expectedSma50, sma50Computed, 1e-6)
            assertEquals(expectedSma200, sma200Computed, 1e-6)

            harness.viewModel.onStudyWorkspaceAction(StudyWorkspaceAction.AddStudy(StudyType.ATR))
            testScheduler.advanceUntilIdle()
            val wsModel = harness.viewModel.uiState.value.toStudyWorkspaceUiModel()
            assertTrue(wsModel.activeStudies.any { it.type == StudyType.ATR })
            assertEquals(3, wsModel.activeLowerPaneCount)
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `observeRuntimeOverlays never queries PmccLedgerRepository for legacy SHADOW hash in LIVE mode`() = runTest {
        val leapsPos = nvdaOptionPos(
            symbol = "NVDA  280121C00085000",
            qty = "1",
            strike = 85.0,
            dte = 422,
            avgCost = "71.91",
            mark = "73.00",
            delta = 0.88,
            exp = "2028-01-21"
        )
        val ledgerRepo = mockk<PmccLedgerRepository>(relaxed = true)
        val legacyShadowAccount = AccountSummary(
            accountHash = "SHADOW",
            maskedAccountNumber = "PAPER-SIM",
            executionMode = ExecutionMode.LIVE,
            netLiquidationValue = java.math.BigDecimal("50000"),
            cashBalance = java.math.BigDecimal("20000"),
            buyingPower = java.math.BigDecimal("20000"),
            optionBuyingPower = java.math.BigDecimal("20000"),
            dayPnl = java.math.BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = 1L
        )
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            positions = listOf(leapsPos),
            accountSummary = legacyShadowAccount,
            chainResult = Result.success(nvdaChainDto()),
            initialExecutionMode = ExecutionMode.LIVE,
            pmccLedgerRepository = ledgerRepo
        )
        awaitInitialLoad(harness.viewModel)

        io.mockk.coVerify(exactly = 0) { ledgerRepo.getClosedRollCreditsByLongSymbol(any()) }
    }

    @Test
    fun `L-1 SHADOW runner-up optimizer variants Alt 2 and Alt 3 stage clean order drafts`() = runTest {
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.NOT_CONFIGURED,
            chainResult = Result.failure(RuntimeException("offline")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val report = harness.viewModel.uiState.value.optimizationReport
        assertNotNull(report)
        val strategyWithRunnerUps = report!!.rankedStrategies.firstOrNull { it.runnerUpCandidates.isNotEmpty() }
        assertNotNull(strategyWithRunnerUps, "Expected NVDA demo chain to produce at least one strategy with runnerUpCandidates")

        strategyWithRunnerUps!!.runnerUpCandidates.forEach { alt ->
            harness.stagedOrderHolder.clear()
            harness.viewModel.stageOptimizerCandidate(alt)
            testScheduler.runCurrent()

            val draft = harness.stagedOrderHolder.activeOrderDraft.value
            assertNotNull(draft, "Expected runner-up ${alt.id} to stage an OrderDraft")
            assertEquals(
                alt.legs.map { it.occSymbol },
                draft!!.legs.map { it.symbol }
            )
            assertEquals(
                alt.legs.map { it.toOrderLeg(alt.underlyingSymbol).side },
                draft.legs.map { it.side }
            )
            assertEquals(alt.strategyType.orderStrategyCategory, draft.strategyCategory)
            assertEquals(alt.orderType, draft.orderType)
            assertNotNull(draft.limitPrice)
            assertEquals(2, draft.limitPrice!!.scale())
            assertTrue(draft.limitPrice!! > java.math.BigDecimal.ZERO)
            assertFalse(
                harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true,
                "Did not expect Stale snackbar for valid runner-up ${alt.id}"
            )
        }
    }

    @Test
    fun `L-1 LIVE runner-up optimizer variant stages cleanly when authenticated with live chain`() = runTest {
        val liveAccount = AccountSummary(
            accountHash = "LIVE_HASH_123",
            maskedAccountNumber = "••••1234",
            executionMode = ExecutionMode.LIVE,
            netLiquidationValue = java.math.BigDecimal("100000"),
            cashBalance = java.math.BigDecimal("50000"),
            buyingPower = java.math.BigDecimal("50000"),
            optionBuyingPower = java.math.BigDecimal("50000"),
            dayPnl = java.math.BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = 1L
        )
        val liveMultiStrikeChain = multiStrikeLiveNvdaChainDto()
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            accountSummary = liveAccount,
            chainResult = Result.success(liveMultiStrikeChain),
            initialExecutionMode = ExecutionMode.LIVE
        )
        awaitInitialLoad(harness.viewModel)

        val state = harness.viewModel.uiState.value
        assertTrue(state.isLiveMarketData)
        val report = state.optimizationReport
        assertNotNull(report)
        assertFalse(report!!.isDemoData)
        val strategyWithRunnerUps = report.rankedStrategies.firstOrNull {
            it.optimalCandidate != null && it.runnerUpCandidates.isNotEmpty()
        }
        assertNotNull(strategyWithRunnerUps, "Expected live multi-strike chain to produce optimal + runner-up candidates")

        val alt = strategyWithRunnerUps!!.runnerUpCandidates.first()
        harness.viewModel.stageOptimizerCandidate(alt)
        testScheduler.runCurrent()

        val draft = harness.stagedOrderHolder.activeOrderDraft.value
        assertNotNull(draft, "Expected LIVE runner-up ${alt.id} to stage an OrderDraft")
        assertEquals(alt.legs.map { it.occSymbol }, draft!!.legs.map { it.symbol })
        assertEquals(alt.legs.map { it.toOrderLeg(alt.underlyingSymbol).side }, draft.legs.map { it.side })
        assertEquals(alt.strategyType.orderStrategyCategory, draft.strategyCategory)
        assertEquals(alt.orderType, draft.orderType)
        assertNotNull(draft.limitPrice)
        assertEquals(2, draft.limitPrice!!.scale())
        assertTrue(draft.limitPrice!! > java.math.BigDecimal.ZERO)
        assertFalse(
            harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true
        )
    }

    @Test
    fun `L-1 fail-closed runner-up guards reject tampered, stale-profile, and SHADOW-to-LIVE candidates`() = runTest {
        val harness = createHarness(
            symbol = "NVDA",
            authStatus = OAuthStatus.AUTHENTICATED,
            chainResult = Result.failure(RuntimeException("offline")),
            initialExecutionMode = ExecutionMode.SHADOW
        )
        awaitInitialLoad(harness.viewModel)

        val initialReport = harness.viewModel.uiState.value.optimizationReport!!
        val alt = initialReport.rankedStrategies
            .first { it.runnerUpCandidates.isNotEmpty() }
            .runnerUpCandidates
            .first()

        // 1. Tampered runner-up (modified OCC symbol and netDebitOrCreditPerShare)
        val tamperedOcc = alt.copy(
            legs = alt.legs.mapIndexed { idx, leg ->
                if (idx == 0) leg.copy(occSymbol = "NVDA  261225C00999000") else leg
            }
        )
        harness.viewModel.stageOptimizerCandidate(tamperedOcc)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
        assertTrue(harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true)

        harness.viewModel.consumeSnackbar()
        val tamperedPrice = alt.copy(netDebitOrCreditPerShare = alt.netDebitOrCreditPerShare + 0.50)
        harness.viewModel.stageOptimizerCandidate(tamperedPrice)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
        assertTrue(harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true)

        // 2. Stale runner-up captured before switchTicker(...) changes the report
        harness.viewModel.consumeSnackbar()
        harness.viewModel.switchTicker("AAPL")
        awaitInitialLoad(harness.viewModel)
        harness.viewModel.stageOptimizerCandidate(alt)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
        assertTrue(harness.viewModel.uiState.value.snackbarMessage?.contains("Stale", ignoreCase = true) == true)

        // 3. Demo runner-up captured in SHADOW is rejected after switching to LIVE
        harness.viewModel.consumeSnackbar()
        val aaplAlt = harness.viewModel.uiState.value.optimizationReport!!
            .rankedStrategies
            .first { it.runnerUpCandidates.isNotEmpty() }
            .runnerUpCandidates
            .first()
        harness.executionModeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        awaitInitialLoad(harness.viewModel)
        harness.viewModel.stageOptimizerCandidate(aaplAlt)
        testScheduler.runCurrent()
        assertNull(harness.stagedOrderHolder.activeOrderDraft.value)
    }

    private fun multiStrikeLiveNvdaChainDto(): com.schwabquant.app.data.remote.dto.OptionChainResponseDto {
        fun callDto(exp: String, dte: Double, strike: Double, bid: Double, ask: Double, delta: Double, occ: String) =
            com.schwabquant.app.data.remote.dto.OptionContractDto(
                putCall = "CALL",
                symbol = occ,
                bid = bid,
                ask = ask,
                mark = (bid + ask) / 2.0,
                openInterest = 1800.0,
                totalVolume = 420.0,
                volatility = 40.0,
                delta = delta,
                gamma = 0.02,
                theta = -0.12,
                vega = 0.20,
                strikePrice = strike,
                daysToExpiration = dte
            )
        fun putDto(exp: String, dte: Double, strike: Double, bid: Double, ask: Double, delta: Double, occ: String) =
            com.schwabquant.app.data.remote.dto.OptionContractDto(
                putCall = "PUT",
                symbol = occ,
                bid = bid,
                ask = ask,
                mark = (bid + ask) / 2.0,
                openInterest = 1800.0,
                totalVolume = 420.0,
                volatility = 40.0,
                delta = delta,
                gamma = 0.02,
                theta = -0.12,
                vega = 0.20,
                strikePrice = strike,
                daysToExpiration = dte
            )
        return com.schwabquant.app.data.remote.dto.OptionChainResponseDto(
            symbol = "NVDA",
            status = "SUCCESS",
            underlyingPrice = 150.0,
            volatility = 40.0,
            interestRate = 4.5,
            callExpDateMap = mapOf(
                "2026-12-25:30" to mapOf(
                    "155.0" to listOf(callDto("2026-12-25", 30.0, 155.0, 6.20, 6.40, 0.42, "NVDA  261225C00155000")),
                    "160.0" to listOf(callDto("2026-12-25", 30.0, 160.0, 4.30, 4.50, 0.30, "NVDA  261225C00160000")),
                    "165.0" to listOf(callDto("2026-12-25", 30.0, 165.0, 2.90, 3.10, 0.22, "NVDA  261225C00165000")),
                    "170.0" to listOf(callDto("2026-12-25", 30.0, 170.0, 1.85, 2.05, 0.16, "NVDA  261225C00170000"))
                ),
                "2027-01-15:51" to mapOf(
                    "155.0" to listOf(callDto("2027-01-15", 51.0, 155.0, 8.10, 8.30, 0.44, "NVDA  270115C00155000")),
                    "160.0" to listOf(callDto("2027-01-15", 51.0, 160.0, 5.90, 6.10, 0.33, "NVDA  270115C00160000")),
                    "165.0" to listOf(callDto("2027-01-15", 51.0, 165.0, 4.20, 4.40, 0.25, "NVDA  270115C00165000"))
                )
            ),
            putExpDateMap = mapOf(
                "2026-12-25:30" to mapOf(
                    "130.0" to listOf(putDto("2026-12-25", 30.0, 130.0, 1.90, 2.10, -0.17, "NVDA  261225P00130000")),
                    "135.0" to listOf(putDto("2026-12-25", 30.0, 135.0, 2.90, 3.10, -0.23, "NVDA  261225P00135000")),
                    "140.0" to listOf(putDto("2026-12-25", 30.0, 140.0, 4.30, 4.50, -0.31, "NVDA  261225P00140000")),
                    "145.0" to listOf(putDto("2026-12-25", 30.0, 145.0, 6.10, 6.30, -0.41, "NVDA  261225P00145000"))
                ),
                "2027-01-15:51" to mapOf(
                    "135.0" to listOf(putDto("2027-01-15", 51.0, 135.0, 4.10, 4.30, -0.24, "NVDA  270115P00135000")),
                    "140.0" to listOf(putDto("2027-01-15", 51.0, 140.0, 5.80, 6.00, -0.32, "NVDA  270115P00140000")),
                    "145.0" to listOf(putDto("2027-01-15", 51.0, 145.0, 7.90, 8.10, -0.42, "NVDA  270115P00145000"))
                )
            )
        )
    }

    private fun TestScope.awaitInitialLoad(viewModel: MarketDetailViewModel) {
        testScheduler.advanceUntilIdle()
        val state = viewModel.uiState.value
        assertFalse(state.isLoadingChart, "Expected chart load to complete")
        assertFalse(state.isLoadingChain, "Expected chain load to complete")
        assertFalse(state.isComputingOptimizer, "Expected optimizer compute to complete")
    }

    private data class Harness(
        val viewModel: MarketDetailViewModel,
        val equityQuotesFlow: MutableSharedFlow<LiveEquityQuote>,
        val sentinelRepository: SentinelRepository,
        val stagedOrderHolder: StagedOrderHolder,
        val marketDataRepository: MarketDataRepository,
        val executionModeFlow: MutableStateFlow<ExecutionMode>,
        val chartTimezoneFlow: MutableStateFlow<String>
    )

    private fun createHarness(
        symbol: String = "SPY",
        authStatus: OAuthStatus,
        liveCandles: List<ChartCandle> = emptyList(),
        liveQuotes: Map<String, QuoteEntryDto> = emptyMap(),
        positions: List<com.schwabquant.app.domain.model.Position> = emptyList(),
        accountSummary: com.schwabquant.app.domain.model.AccountSummary? = null,
        chainResult: Result<com.schwabquant.app.data.remote.dto.OptionChainResponseDto> = Result.failure(RuntimeException("skip")),
        initialExecutionMode: ExecutionMode = ExecutionMode.SHADOW,
        pmccLedgerRepository: PmccLedgerRepository? = null,
        chainFetcher: (suspend (String, Boolean) -> Result<com.schwabquant.app.data.remote.dto.OptionChainResponseDto>)? = null,
        nowEpochMs: Long = 1_795_120_000_000L,
        candlesFetcher: (suspend (String, ChartTimeframe, Boolean) -> Result<List<ChartCandle>>)? = null,
        twoYearFetcher: (suspend (String, ExecutionMode, Boolean, Boolean) -> Result<TwoYearBarsResult>)? = null,
        fundamentalsResult: Result<FundamentalSummary?> = Result.success(null),
        marketNewsRepository: MarketNewsRepository? = null,
        customThinkScriptRepository: CustomThinkScriptRepository? = null,
        defaultDispatcher: CoroutineDispatcher = mainDispatcher
    ): Harness {
        val equityQuotesFlow = MutableSharedFlow<LiveEquityQuote>(extraBufferCapacity = 16)
        val executionModeFlow = MutableStateFlow(initialExecutionMode)
        val chartTimezoneFlow = MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
        val demoChartCandleProvider = DemoChartCandleProvider()
        val demoOptionChainProvider = DemoOptionChainProvider()
        val optionChainParser = OptionChainParser()
        val marketDataRepository = mockk<MarketDataRepository>(relaxed = true) {
            coEvery {
                getChartCandles(any(), any(), any(), any(), any(), any(), any())
            } coAnswers {
                val sym = arg<String>(0)
                val tf = arg<ChartTimeframe>(1)
                val mode = arg<ExecutionMode>(2)
                val force = arg<Boolean>(3)
                val allowLive = arg<Boolean>(4)
                val liveRes = if (allowLive) {
                    if (candlesFetcher != null) {
                        candlesFetcher.invoke(sym, tf, force)
                    } else if (liveCandles.isNotEmpty()) {
                        Result.success(liveCandles)
                    } else {
                        Result.failure(RuntimeException("no live candles"))
                    }
                } else {
                    Result.failure(RuntimeException("live network disabled"))
                }
                val liveList = liveRes.getOrNull()
                if (!liveList.isNullOrEmpty()) {
                    Result.success(
                        ChartCandlesResult(
                            symbol = sym,
                            timeframe = tf,
                            candles = liveList,
                            origin = MarketDataOrigin.LIVE
                        )
                    )
                } else if (mode == ExecutionMode.LIVE) {
                    Result.failure(liveRes.exceptionOrNull() ?: RuntimeException("live candles unavailable"))
                } else {
                    val demoOrigin = if (allowLive) MarketDataOrigin.DEMO_FALLBACK else MarketDataOrigin.DEMO
                    Result.success(
                        ChartCandlesResult(
                            symbol = sym,
                            timeframe = tf,
                            candles = demoChartCandleProvider.buildDemoCandles(sym, tf),
                            origin = demoOrigin
                        )
                    )
                }
            }
            coEvery { getQuotes(any(), any()) } returns Result.success(liveQuotes)
            coEvery { getFundamentalSummary(any(), any()) } returns fundamentalsResult
            if (twoYearFetcher != null) {
                coEvery { getTwoYearDailyBars(any(), any(), any(), any()) } coAnswers {
                    twoYearFetcher.invoke(firstArg(), secondArg(), thirdArg(), arg(3))
                }
            } else {
                coEvery { getTwoYearDailyBars(any(), any(), any(), any()) } returns
                    Result.failure(RuntimeException("no 2y bars"))
            }
            coEvery {
                getSingleTickerOptionChain(any(), any(), any(), any(), any())
            } coAnswers {
                val sym = arg<String>(0)
                val mode = arg<ExecutionMode>(1)
                val force = arg<Boolean>(2)
                val allowLive = arg<Boolean>(3)
                val divYield = arg<Double>(4)
                val dtoRes = if (allowLive) {
                    if (chainFetcher != null) {
                        chainFetcher.invoke(sym, force)
                    } else {
                        chainResult
                    }
                } else {
                    Result.failure(RuntimeException("live network disabled"))
                }
                val parsedLive = dtoRes.getOrNull()?.let { dto ->
                    optionChainParser.parse(dto, divYield = divYield, fetchedAtEpochMs = nowEpochMs)
                }?.takeIf { it.underlyingPrice > 0.0 && it.contracts.isNotEmpty() }
                if (parsedLive != null) {
                    Result.success(
                        OptionChainResult(
                            symbol = sym,
                            chain = parsedLive,
                            origin = MarketDataOrigin.LIVE
                        )
                    )
                } else if (mode == ExecutionMode.LIVE) {
                    Result.failure(dtoRes.exceptionOrNull() ?: RuntimeException("live chain unavailable"))
                } else {
                    val demoData = demoOptionChainProvider.buildDemoData(sym, nowEpochMs = nowEpochMs)
                    val demoOrigin = if (allowLive) MarketDataOrigin.DEMO_FALLBACK else MarketDataOrigin.DEMO
                    Result.success(
                        OptionChainResult(
                            symbol = sym,
                            chain = demoData.chain,
                            origin = demoOrigin,
                            volRank = demoData.volRank,
                            sma50 = demoData.sma50
                        )
                    )
                }
            }
        }
        val streamerClient = mockk<SchwabStreamerClient>(relaxed = true) {
            every { equityQuotes } returns equityQuotesFlow
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.DISCONNECTED)
        }
        val portfolioRepository = mockk<PortfolioRepository>(relaxed = true) {
            every { observeAccountSummary(any()) } returns MutableStateFlow(accountSummary)
            every { observePositions(any()) } returns MutableStateFlow(positions)
        }
        val orderRepository = mockk<OrderRepository>(relaxed = true) {
            every { observeWorkingOrders() } returns MutableStateFlow(emptyList())
        }
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true) {
            every { observeActiveRules() } returns MutableStateFlow(emptyList())
            coEvery { upsertRule(any()) } returns 42L
        }
        val authRepository = mockk<AuthRepository>(relaxed = true) {
            every { observeAuthState() } returns MutableStateFlow(AuthSessionState(status = authStatus))
        }
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns executionModeFlow
            every { chartTimezoneId } returns chartTimezoneFlow
            coEvery { setChartTimezoneId(any()) } coAnswers {
                chartTimezoneFlow.value = firstArg<String>().trim()
            }
        }
        val stagedOrderHolder = StagedOrderHolder()
        val geminiHandoffManager = mockk<GeminiHandoffManager>(relaxed = true)
        val pmccShortCallFinder = PmccShortCallFinder(
            marketDataRepository = marketDataRepository,
            evaluateOptimalShortCallsUseCase = EvaluateOptimalShortCallsUseCase(),
            pmccShortCallHandoffFormatter = PmccShortCallHandoffFormatter(),
            geminiHandoffManager = geminiHandoffManager,
            stagedOrderHolder = stagedOrderHolder,
            defaultDispatcher = defaultDispatcher
        )
        val portfolioAnalyticsEngine = PortfolioAnalyticsEngine()
        val stockAnalyzerEngine = StockAnalyzerEngine(
            zoneDetector = SupportResistanceZoneDetector(),
            ladderStateMachine = LadderStateMachine()
        )
        val oddsProvider = object : LadderOddsProvider {
            override suspend fun load(): LadderOddsTable = LadderOddsTable(
                schemaVersion = 1,
                methodology = "Unit test table",
                groups = listOf(
                    SectorOddsGroup(groupId = "ALL_STOCKS", displayName = "All Stocks", rows = emptyList())
                )
            )
        }
        val loadSignalsUseCase = LoadStockAnalyzerSignalsUseCase(
            marketDataRepository = marketDataRepository,
            authRepository = authRepository,
            stockAnalyzerEngine = stockAnalyzerEngine,
            ladderOddsProvider = oddsProvider,
            marketSessionResolver = MarketSessionResolver(),
            nowEpochMsProvider = { nowEpochMs },
            defaultDispatcher = defaultDispatcher
        )

        val viewModel = MarketDetailViewModel(
            savedStateHandle = SavedStateHandle(mapOf(NavRoutes.MARKET_DETAIL_ARG_SYMBOL to symbol)),
            marketDataRepository = marketDataRepository,
            volRankCalculator = VolRankCalculator(),
            chainBoardBuilder = OptionsChainBoardBuilder(),
            spreadDraftAssembler = SpreadDraftAssembler(),
            analyzeStrategiesUseCase = AnalyzeSingleTickerStrategiesUseCase(),
            deepAnalysisFormatter = OptimizerDeepAnalysisFormatter(),
            geminiHandoffManager = geminiHandoffManager,
            streamerClient = streamerClient,
            portfolioRepository = portfolioRepository,
            orderRepository = orderRepository,
            sentinelRepository = sentinelRepository,
            authRepository = authRepository,
            regimeStateHolder = RegimeStateHolder(),
            stagedOrderHolder = stagedOrderHolder,
            preferences = preferences,
            portfolioAnalyticsEngine = portfolioAnalyticsEngine,
            pmccShortCallFinder = pmccShortCallFinder,
            pmccLedgerRepository = pmccLedgerRepository,
            loadStockAnalyzerSignalsUseCase = loadSignalsUseCase,
            stockAnalyzerEngine = stockAnalyzerEngine,
            toSStudyEngine = ToSStudyEngine(),
            marketNewsRepository = marketNewsRepository,
            customThinkScriptRepository = customThinkScriptRepository,
            thinkScriptEvaluator = ThinkScriptEvaluator(),
            nowEpochMsProvider = { nowEpochMs },
            defaultDispatcher = defaultDispatcher
        )
        createdViewModels += viewModel
        return Harness(
            viewModel = viewModel,
            equityQuotesFlow = equityQuotesFlow,
            sentinelRepository = sentinelRepository,
            stagedOrderHolder = stagedOrderHolder,
            marketDataRepository = marketDataRepository,
            executionModeFlow = executionModeFlow,
            chartTimezoneFlow = chartTimezoneFlow
        )
    }
}
