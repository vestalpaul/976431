package com.schwabquant.app.presentation.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.shortdte.DailyTrendBias
import com.schwabquant.app.core.quant.shortdte.MacroCatalyst
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.StopLayer
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.repository.ShortDteConfigRepositoryImpl
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.math.BigDecimal
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDteDeskViewModelTest {

    @TempDir
    lateinit var tempDir: Path

    private val testDispatcher = StandardTestDispatcher()
    private val occ = OccSymbolFormatter()

    private val dPrev = LocalDate.of(2026, 6, 9)
    private val dCur = LocalDate.of(2026, 6, 10)
    private val expThu = LocalDate.of(2026, 6, 11)
    private val asOfSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 0))

    private lateinit var executionModeFlow: MutableStateFlow<ExecutionMode>
    private lateinit var preferences: AppPreferencesDataStore
    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var portfolioRepository: PortfolioRepository
    private lateinit var credentialVault: CredentialVault
    private lateinit var stagedOrderHolder: StagedOrderHolder
    private lateinit var configRepository: ShortDteConfigRepositoryImpl
    private lateinit var viewModel: ShortDteDeskViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        executionModeFlow = MutableStateFlow(ExecutionMode.SHADOW)
        preferences = mockk(relaxed = true) {
            every { executionMode } returns executionModeFlow
        }
        marketDataRepository = mockk(relaxed = true)
        portfolioRepository = mockk(relaxed = true) {
            every { observeAccountSummary(any()) } returns flowOf(null)
        }
        credentialVault = mockk(relaxed = true) {
            every { getPrimaryAccountHash() } returns null
        }
        stagedOrderHolder = StagedOrderHolder()
        configRepository = ShortDteConfigRepositoryImpl(
            storageFile = File(tempDir.toFile(), "profiles.json"),
            ioDispatcher = testDispatcher,
            nowEpochMsProvider = { asOfSec * 1_000L }
        )
        viewModel = ShortDteDeskViewModel(
            preferences = preferences,
            shortDteConfigRepository = configRepository,
            marketDataRepository = marketDataRepository,
            portfolioRepository = portfolioRepository,
            evaluator = ShortDteStrategyEvaluator(),
            lifecycleEngine = ShortDtePositionLifecycleEngine(),
            orderDraftBuilder = ShortDteOrderDraftBuilder(),
            stagedOrderHolder = stagedOrderHolder,
            credentialVault = credentialVault
        ).apply {
            nowEpochMsProvider = { asOfSec * 1_000L }
            computeDispatcher = testDispatcher
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `SHADOW evaluation and 1-tap staging populates StagedOrderHolder`() = runTest(testDispatcher) {
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        stubMarketFeeds(origin = MarketDataOrigin.DEMO)
        advanceUntilIdle()

        viewModel.evaluateSelectedSymbol(forceRefresh = true)
        advanceUntilIdle()

        val state = viewModel.uiState.value
        val snapshot = state.snapshot
        assertNotNull(snapshot)
        assertEquals(ExecutionMode.SHADOW, snapshot!!.evaluatedMode)
        assertEquals(MarketDataOrigin.DEMO, snapshot.primaryCandlesOrigin)
        assertEquals(MarketDataOrigin.DEMO, snapshot.optionChainOrigin)
        assertNotNull(snapshot.evaluation.orderDraft, "Expected validated OrderDraft. Rejects=${snapshot.evaluation.rejectReasons}")
        assertNull(state.stagingBlockedReason)

        val staged = viewModel.stageEntryOrder()
        assertTrue(staged)
        assertNotNull(stagedOrderHolder.activeOrderDraft.value)
        assertEquals("SPY", stagedOrderHolder.activeOrderDraft.value!!.underlyingSymbol)
        collectJob.cancel()
    }

    @Test
    fun `SHADOW to LIVE mode flip immediately purges DEMO snapshot and open runner state`() = runTest(testDispatcher) {
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        stubMarketFeeds(origin = MarketDataOrigin.DEMO)
        advanceUntilIdle()

        viewModel.evaluateSelectedSymbol(forceRefresh = true)
        advanceUntilIdle()
        assertNotNull(viewModel.uiState.value.snapshot)

        viewModel.trackManualOpenPosition(sampleOpenPosition("SHADOW_POS_1"))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.openPositions.size)

        executionModeFlow.value = ExecutionMode.LIVE
        advanceUntilIdle()

        val liveState = viewModel.uiState.value
        assertEquals(ExecutionMode.LIVE, liveState.executionMode)
        assertNull(liveState.snapshot)
        assertTrue(liveState.openPositions.isEmpty())
        assertFalse(viewModel.stageEntryOrder())
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        collectJob.cancel()
    }

    @Test
    fun `LIVE mode fail-closed rejects DEMO candles or option chain and blocks staging`() = runTest(testDispatcher) {
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        executionModeFlow.value = ExecutionMode.LIVE
        every { credentialVault.getPrimaryAccountHash() } returns "LIVE_HASH_777"
        advanceUntilIdle()

        // Case 1: DEMO primary candles + LIVE chain
        stubMarketFeeds(
            primaryOrigin = MarketDataOrigin.DEMO,
            chainOrigin = MarketDataOrigin.LIVE,
            origin = MarketDataOrigin.LIVE
        )
        viewModel.evaluateSelectedSymbol(forceRefresh = true)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.snapshot)
        assertNotNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.stageEntryOrder())
        assertNull(stagedOrderHolder.activeOrderDraft.value)

        // Case 2: LIVE primary candles + DEMO option chain
        stubMarketFeeds(
            primaryOrigin = MarketDataOrigin.LIVE,
            chainOrigin = MarketDataOrigin.DEMO,
            origin = MarketDataOrigin.LIVE
        )
        viewModel.evaluateSelectedSymbol(forceRefresh = true)
        advanceUntilIdle()

        assertNull(viewModel.uiState.value.snapshot)
        assertNotNull(viewModel.uiState.value.errorMessage)
        assertFalse(viewModel.stageEntryOrder())
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        collectJob.cancel()
    }

    @Test
    fun `LIVE mode fail-closed rejects null blank or shadow vault hash and allows valid live hash`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            executionModeFlow.value = ExecutionMode.LIVE
            stubMarketFeeds(origin = MarketDataOrigin.LIVE)
            advanceUntilIdle()

            viewModel.evaluateSelectedSymbol(forceRefresh = true)
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.snapshot)
            assertNotNull(viewModel.uiState.value.snapshot!!.evaluation.orderDraft)

            for (badHash in listOf<String?>(null, "", "   ", "SHADOW_PAPER", "SHADOW")) {
                every { credentialVault.getPrimaryAccountHash() } returns badHash
                assertFalse(
                    viewModel.stageEntryOrder(),
                    "Expected LIVE staging blocked for vault hash='$badHash'"
                )
                advanceUntilIdle()
                assertNull(stagedOrderHolder.activeOrderDraft.value)
                assertNotNull(viewModel.uiState.value.errorMessage)
            }

            every { credentialVault.getPrimaryAccountHash() } returns "LIVE_HASH_777"
            assertTrue(viewModel.stageEntryOrder())
            assertNotNull(stagedOrderHolder.activeOrderDraft.value)
            assertEquals("SPY", stagedOrderHolder.activeOrderDraft.value!!.underlyingSymbol)
            collectJob.cancel()
        }

    @Test
    fun `built-in preset immutability auto-clones on guided save switches active and preserves unedited fields`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            val originalBuiltIn = configRepository.profiles.value.first {
                it.id == ShortDtePresetCatalog.CONFIG9_TIER13_ID
            }
            assertTrue(originalBuiltIn.isBuiltIn)
            assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, viewModel.uiState.value.activeProfile.id)

            viewModel.updateCustomProfileName("My Custom Config9")
            viewModel.updateGuidedForm { form ->
                form.copy(putAllocPct = "0.025")
            }
            viewModel.saveGuidedForm()
            advanceUntilIdle()

            val activeAfter = viewModel.uiState.value.activeProfile
            assertFalse(activeAfter.isBuiltIn)
            assertTrue(activeAfter.id != ShortDtePresetCatalog.CONFIG9_TIER13_ID)
            assertEquals("My Custom Config9", activeAfter.name)
            assertEquals(0.025, activeAfter.config.risk.putAllocPct, 1e-9)
            assertTrue(activeAfter.config.risk.putAllocMaxPct >= 0.025)
            // Lossless preservation of unedited nested fields
            assertEquals(originalBuiltIn.config.anchorPivots, activeAfter.config.anchorPivots)
            assertEquals(originalBuiltIn.config.macroCatalystsEt, activeAfter.config.macroCatalystsEt)
            assertEquals(originalBuiltIn.config.layer3.contractTiers, activeAfter.config.layer3.contractTiers)
            // Built-in preset remains untouched
            val builtInAfter = configRepository.profiles.value.first {
                it.id == ShortDtePresetCatalog.CONFIG9_TIER13_ID
            }
            assertEquals(originalBuiltIn.config, builtInAfter.config)
            collectJob.cancel()
        }

    @Test
    fun `raw JSON lab import export auto-clones and fails closed on invalid JSON or domain bounds`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            advanceUntilIdle()

            var exportedJson: String? = null
            viewModel.exportActiveProfileJson { exportedJson = it }
            advanceUntilIdle()
            assertNotNull(exportedJson)

            val rootMap = Json.parseToJsonElement(exportedJson!!).jsonObject.toMutableMap()
            rootMap["daily_trend_bias"] = JsonPrimitive("BULLISH")
            val riskObj = rootMap["risk"]!!.jsonObject.toMutableMap()
            riskObj["put_alloc_pct"] = JsonPrimitive(0.018)
            rootMap["risk"] = JsonObject(riskObj)
            val patchedJson = ShortDteJsonCodec.json.encodeToString(JsonObject.serializer(), JsonObject(rootMap))

            viewModel.updateCustomProfileName("Imported Bullish JSON")
            viewModel.updateRawJsonText(patchedJson)
            viewModel.importRawJson()
            advanceUntilIdle()

            val activeImported = viewModel.uiState.value.activeProfile
            assertFalse(activeImported.isBuiltIn)
            assertEquals("Imported Bullish JSON", activeImported.name)
            assertEquals(DailyTrendBias.BULLISH, activeImported.config.dailyTrendBias)
            assertEquals(0.018, activeImported.config.risk.putAllocPct, 1e-9)

            // Malformed JSON rejected without mutating activeProfile
            viewModel.updateRawJsonText("{not valid json")
            viewModel.importRawJson()
            advanceUntilIdle()
            assertEquals(activeImported.id, viewModel.uiState.value.activeProfile.id)
            assertTrue(viewModel.uiState.value.validationErrors.isNotEmpty())

            // Invalid domain bounds (min_vix_entry > max_vix_entry) rejected
            val badBoundsMap = rootMap.toMutableMap()
            val layer1Obj = badBoundsMap["layer1"]!!.jsonObject.toMutableMap()
            layer1Obj["min_vix_entry"] = JsonPrimitive(30.0)
            layer1Obj["max_vix_entry"] = JsonPrimitive(15.0)
            badBoundsMap["layer1"] = JsonObject(layer1Obj)
            val badBoundsJson =
                ShortDteJsonCodec.json.encodeToString(JsonObject.serializer(), JsonObject(badBoundsMap))

            viewModel.updateRawJsonText(badBoundsJson)
            viewModel.importRawJson()
            advanceUntilIdle()
            assertEquals(activeImported.id, viewModel.uiState.value.activeProfile.id)
            assertTrue(viewModel.uiState.value.validationErrors.isNotEmpty())
            collectJob.cancel()
        }

    @Test
    fun `vertical debit spread uses net mark for HARD_PREMIUM_STOP and VERTICAL NET_CREDIT flatten and falls back conservatively without shortQ`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            val spreadPos = OpenShortDtePosition(
                tradeId = "DEBIT_SPREAD_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = asOfSec - 600L,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0)),
                expiration = expThu,
                entryFillPrice = 2.20,
                initialContracts = 1,
                remainingContracts = 1,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0,
                shortStrike = 595.0,
                shortOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(595.0))
            )
            val fullSpreadChain = ParsedOptionChain(
                symbol = "SPY",
                underlyingPrice = 599.4,
                chainVolatility = 0.22,
                riskFreeRate = 0.045,
                contracts = listOf(
                    opt(isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 2.48, ask = 2.52, delta = -0.52),
                    opt(isCall = false, strike = 595.0, exp = expThu, dte = 1, bid = 1.38, ask = 1.42, delta = -0.32)
                ),
                atm30DayIv = 0.22,
                fetchedAtEpochMs = asOfSec * 1_000L
            )
            stubMarketFeeds(origin = MarketDataOrigin.DEMO, chainOverride = fullSpreadChain)
            advanceUntilIdle()

            viewModel.trackManualOpenPosition(spreadPos)
            viewModel.evaluateSelectedSymbol(forceRefresh = true)
            advanceUntilIdle()

            val tracked = viewModel.uiState.value.openPositions.single { it.position.tradeId == "DEBIT_SPREAD_1" }
            assertEquals(1.10, tracked.latestMarkMid!!, 1e-6)
            assertEquals(1.06, tracked.latestBid!!, 1e-6)
            assertNotNull(tracked.stopDecision)
            assertTrue(tracked.stopDecision!!.triggered)
            assertEquals(StopLayer.HARD_PREMIUM_STOP, tracked.stopDecision!!.layer)
            val flattenDraft = tracked.flattenDraft
            assertNotNull(flattenDraft)
            assertEquals(OrderStrategyCategory.VERTICAL, flattenDraft!!.strategyCategory)
            assertEquals(OrderType.NET_CREDIT, flattenDraft.orderType)
            assertEquals(2, flattenDraft.legs.size)
            assertEquals(0, BigDecimal("1.04").compareTo(flattenDraft.limitPrice))

            // Omit shortQ: must fall back conservatively to entryFillPrice (2.20 / 2.19), never gross longQ (2.50)
            val missingShortChain = fullSpreadChain.copy(
                contracts = listOf(
                    opt(isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 2.48, ask = 2.52, delta = -0.52)
                )
            )
            stubMarketFeeds(origin = MarketDataOrigin.DEMO, chainOverride = missingShortChain)
            viewModel.evaluateSelectedSymbol(forceRefresh = true)
            advanceUntilIdle()

            val trackedFallback = viewModel.uiState.value.openPositions.single { it.position.tradeId == "DEBIT_SPREAD_1" }
            assertEquals(2.20, trackedFallback.latestMarkMid!!, 1e-6)
            assertEquals(2.19, trackedFallback.latestBid!!, 1e-6)
            collectJob.cancel()
        }

    @Test
    fun `runner locked spread net mark and closeTrackedPosition default exit preserves lockedShortCreditPerShare and guards non triggered stop`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            val lockedPos = OpenShortDtePosition(
                tradeId = "RUNNER_LOCKED_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = asOfSec - 600L,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0)),
                expiration = expThu,
                entryFillPrice = 2.00,
                initialContracts = 2,
                remainingContracts = 2,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0,
                shortStrike = 595.0,
                shortOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(595.0)),
                runnerLockActive = true,
                lockedShortCreditPerShare = 2.10
            )
            val lockedChain = ParsedOptionChain(
                symbol = "SPY",
                underlyingPrice = 599.4,
                chainVolatility = 0.22,
                riskFreeRate = 0.045,
                contracts = listOf(
                    opt(isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 4.48, ask = 4.52, delta = -0.52),
                    opt(isCall = false, strike = 595.0, exp = expThu, dte = 1, bid = 2.10, ask = 2.14, delta = -0.32)
                ),
                atm30DayIv = 0.22,
                fetchedAtEpochMs = asOfSec * 1_000L
            )
            stubMarketFeeds(origin = MarketDataOrigin.DEMO, chainOverride = lockedChain)
            advanceUntilIdle()

            viewModel.trackManualOpenPosition(lockedPos)
            viewModel.evaluateSelectedSymbol(forceRefresh = true)
            advanceUntilIdle()

            val tracked = viewModel.uiState.value.openPositions.single { it.position.tradeId == "RUNNER_LOCKED_1" }
            assertEquals(2.38, tracked.latestMarkMid!!, 1e-6)
            assertEquals(2.34, tracked.latestBid!!, 1e-6)
            assertNotNull(tracked.stopDecision)
            assertFalse(tracked.stopDecision!!.triggered)
            assertEquals(0.0, tracked.stopDecision!!.exitLimitPrice, 1e-9)

            // Default exitPricePerShare = null must ignore non-triggered exitLimitPrice=0.0, use latestBid=2.34,
            // and include lockedShortCreditPerShare=2.10: (2.34 + 2.10 - 2.00) * 2 * 100 = 488.0
            assertTrue(viewModel.closeTrackedPosition("RUNNER_LOCKED_1"))
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.openPositions.isEmpty())
            assertEquals(488.0, viewModel.uiState.value.sessionRisk.dailyRealizedPnlUsd, 1e-6)
            collectJob.cancel()
        }

    @Test
    fun `pre catalyst 1546 ET forwards calendarGate and triggers PRE_CATALYST_FLATTEN with flattenDraft`() =
        runTest(testDispatcher) {
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
            val preCatSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(15, 46))
            viewModel.nowEpochMsProvider = { preCatSec * 1_000L }

            val baseConfig = ShortDtePresetCatalog.CONFIG9_TIER13
            val catalystProfile = ShortDteStrategyProfile(
                id = "custom_precatalyst_test",
                name = "Pre-Catalyst Test",
                isBuiltIn = false,
                updatedAtEpochMillis = preCatSec * 1_000L,
                config = baseConfig.copy(
                    macroCatalystsEt = listOf(
                        MacroCatalyst(
                            timestampEt = "2026-06-11 08:30:00",
                            name = "CPI Release",
                            blockOvernightHolds = true
                        )
                    )
                )
            )
            configRepository.upsertCustomProfile(catalystProfile).getOrThrow()
            configRepository.setActiveProfile(catalystProfile.id).getOrThrow()

            val spyBarsPreCat = listOf(
                ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 604.0, 605.0, 604.0, 604.5, 9000L),
                ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 602.0, 603.0, 601.5, 602.0, 1000L),
                ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(15, 40)), 600.0, 600.2, 599.2, 599.4, 1500L)
            )
            stubMarketFeeds(origin = MarketDataOrigin.DEMO, primaryBarsOverride = spyBarsPreCat)
            advanceUntilIdle()

            val overnightPos = OpenShortDtePosition(
                tradeId = "PRE_CAT_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 0)),
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0)),
                expiration = expThu,
                entryFillPrice = 4.00,
                initialContracts = 1,
                remainingContracts = 1,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0
            )
            viewModel.trackManualOpenPosition(overnightPos)
            viewModel.evaluateSelectedSymbol(forceRefresh = true)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertNotNull(state.snapshot)
            assertTrue(state.snapshot!!.evaluation.calendarGate.prohibitOvernight0To2Dte)

            val tracked = state.openPositions.single { it.position.tradeId == "PRE_CAT_1" }
            assertNotNull(tracked.stopDecision)
            assertTrue(tracked.stopDecision!!.triggered)
            assertEquals(StopLayer.PRE_CATALYST_FLATTEN, tracked.stopDecision!!.layer)
            assertNotNull(tracked.flattenDraft)
            collectJob.cancel()
        }

    private fun stubMarketFeeds(
        origin: MarketDataOrigin,
        primaryOrigin: MarketDataOrigin = origin,
        chainOrigin: MarketDataOrigin = origin,
        primaryBarsOverride: List<ChartCandle>? = null,
        chainOverride: ParsedOptionChain? = null
    ) {
        val spyBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 604.0, 605.0, 604.0, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(10, 0)), 604.5, 604.75, 604.25, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(11, 0)), 603.0, 603.5, 594.0, 601.0, 400L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 602.0, 603.0, 601.5, 602.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 35)), 598.5, 599.0, 597.5, 598.5, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 45)), 599.1, 600.3, 599.0, 600.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 600.0, 600.15, 599.20, 599.40, 1500L)
        )
        val qqqBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 520.0, 521.0, 519.0, 520.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 519.0, 519.5, 517.0, 517.5, 1200L)
        )
        val vixBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 18.2, 18.5, 18.0, 18.2, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), 18.5, 19.0, 18.4, 18.8, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 19.0, 19.8, 18.9, 19.5, 0L)
        )
        val tickBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), -150.0, -50.0, -250.0, -180.0, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), -180.0, -100.0, -350.0, -310.0, 0L)
        )
        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 599.4,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(isCall = false, strike = 595.0, exp = expThu, dte = 1, bid = 1.80, ask = 1.84, delta = -0.32, oi = 6000, gamma = 0.05),
                opt(isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = -0.52, oi = 4000, gamma = 0.05),
                opt(isCall = true, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = 0.48, oi = 1500, gamma = 0.05),
                opt(isCall = true, strike = 605.0, exp = expThu, dte = 1, bid = 1.20, ask = 1.24, delta = 0.25, oi = 1000, gamma = 0.03)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1_000L
        )

        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M5, primaryBarsOverride ?: spyBars, primaryOrigin))
        coEvery {
            marketDataRepository.getChartCandles("QQQ", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("QQQ", ChartTimeframe.M5, qqqBars, origin))
        coEvery {
            marketDataRepository.getChartCandles("\$VIX", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("\$VIX", ChartTimeframe.M5, vixBars, origin))
        coEvery {
            marketDataRepository.getChartCandles("\$TICK", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("\$TICK", ChartTimeframe.M5, tickBars, origin))
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("SPY", any(), any(), any(), any())
        } returns Result.success(OptionChainResult("SPY", chainOverride ?: chain, chainOrigin))
    }

    private fun opt(
        isCall: Boolean,
        strike: Double,
        exp: LocalDate,
        dte: Int,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int = 2000,
        iv: Double = 0.22,
        gamma: Double = 0.04
    ): ParsedOptionContract {
        val mid = 0.5 * (bid + ask)
        return ParsedOptionContract(
            symbol = occ.format("SPY", exp, isCall, BigDecimal.valueOf(strike)),
            isCall = isCall,
            strike = strike,
            expirationDate = exp,
            dte = dte,
            bid = bid,
            ask = ask,
            mid = mid,
            last = mid,
            openInterest = oi,
            volume = oi / 2,
            iv = iv,
            delta = delta,
            gamma = gamma,
            thetaPerDay = -0.18,
            vegaPer1Pct = 0.10,
            rhoPer1Pct = 0.01,
            intrinsicValue = 0.0,
            extrinsicValue = mid,
            spreadWidthPct = if (mid > 0.0) (ask - bid) / mid else 1.0,
            greeksFromBlackScholesFallback = false
        )
    }

    private fun sampleOpenPosition(tradeId: String): OpenShortDtePosition = OpenShortDtePosition(
        tradeId = tradeId,
        symbol = "SPY",
        vehicle = "SPY",
        direction = TradeDirection.PUT,
        entryTimestampEpochSeconds = asOfSec,
        dteAtEntry = 1,
        isCall = false,
        longStrike = 599.0,
        longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0)),
        expiration = expThu,
        entryFillPrice = 4.00,
        initialContracts = 2,
        remainingContracts = 2,
        chartInvalidationLevel = 600.5,
        t1Price = 597.5,
        t2Price = 595.0
    )
}
