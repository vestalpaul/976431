package com.schwabquant.app.presentation.scanner

import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.BearChecklistEvaluation
import com.schwabquant.app.domain.model.EarningsCheckStatus
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.LegAction
import com.schwabquant.app.domain.model.MarketRegime
import com.schwabquant.app.domain.model.OptionStrategyType
import com.schwabquant.app.domain.model.PortfolioDirective
import com.schwabquant.app.domain.model.QuantCardMetrics
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.StrategyCandidate
import com.schwabquant.app.domain.model.StrategyExplainer
import com.schwabquant.app.domain.model.StrategyLeg
import com.schwabquant.app.domain.model.Watchlist
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.usecase.EvaluateBearChecklistUseCase
import com.schwabquant.app.domain.usecase.ScanOptionsStrategiesUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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

@OptIn(ExperimentalCoroutinesApi::class)
class ScannerViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()
    private val executionModeFlow = MutableStateFlow(ExecutionMode.LIVE)
    private val authFlow = MutableStateFlow(
        authSnapshot(hasToken = false)
    )

    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var scanOptionsStrategiesUseCase: ScanOptionsStrategiesUseCase
    private lateinit var evaluateBearChecklistUseCase: EvaluateBearChecklistUseCase
    private lateinit var regimeStateHolder: RegimeStateHolder
    private lateinit var stagedOrderHolder: StagedOrderHolder
    private lateinit var credentialVault: CredentialVault
    private lateinit var geminiHandoffManager: GeminiHandoffManager
    private lateinit var preferences: AppPreferencesDataStore

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        marketDataRepository = mockk(relaxed = true)
        scanOptionsStrategiesUseCase = mockk(relaxed = true)
        evaluateBearChecklistUseCase = mockk(relaxed = true)
        regimeStateHolder = RegimeStateHolder()
        stagedOrderHolder = StagedOrderHolder()
        credentialVault = mockk(relaxed = true)
        geminiHandoffManager = mockk(relaxed = true)
        preferences = mockk(relaxed = true)

        every { marketDataRepository.observeWatchlists() } returns flowOf(emptyList())
        coEvery { marketDataRepository.ensureDefaultWatchlistsSeeded() } returns Unit
        every { evaluateBearChecklistUseCase.hasLiveAuth() } returns false
        every { credentialVault.authSnapshotFlow } returns authFlow
        every { preferences.executionMode } returns executionModeFlow
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `V2-2-1 HIGH-1 LIVE mode blocks setUseDemoChains, blocks demo candidate staging, and dismisses sheet`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        authFlow.value = authSnapshot(hasToken = true)

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setUseDemoChains(true)
        advanceUntilIdle()
        assertFalse(vm.uiState.value.useDemoChains)
        assertEquals(ScannerViewModel.LIVE_DEMO_CHAINS_BLOCKED_MSG, vm.uiState.value.errorMessage)

        val demoCandidate = sampleCandidate(isDemoData = true)
        vm.selectCandidate(demoCandidate)
        assertNotNull(vm.uiState.value.selectedCandidate)
        vm.stageOrder(demoCandidate)
        advanceUntilIdle()

        assertNull(stagedOrderHolder.stagedCandidate.value)
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertNull(vm.uiState.value.selectedCandidate)
        assertEquals(ScannerViewModel.LIVE_DEMO_STAGING_BLOCKED_MSG, vm.uiState.value.errorMessage)
    }

    @Test
    fun `V2-2-1 HIGH-1 stageOrder allows demo candidate in SHADOW mode and live scanned candidate in LIVE mode`() = runTest {
        executionModeFlow.value = ExecutionMode.SHADOW
        every { marketDataRepository.observeWatchlists() } returns flowOf(listOf(sampleWatchlist()))
        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setUseDemoChains(true)
        val demoCandidate = sampleCandidate(isDemoData = true)
        vm.stageOrder(demoCandidate)
        advanceUntilIdle()
        assertEquals(demoCandidate.id, stagedOrderHolder.stagedCandidate.value?.id)
        assertNotNull(stagedOrderHolder.activeOrderDraft.value)

        stagedOrderHolder.clear()
        executionModeFlow.value = ExecutionMode.LIVE
        authFlow.value = authSnapshot(hasToken = true)
        regimeStateHolder.update(liveRegimeEvaluation())
        val liveCandidate = sampleCandidate(isDemoData = false)
        coEvery {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = false,
                forceRefresh = any(),
                onProgress = any()
            )
        } returns listOf(liveCandidate)

        advanceUntilIdle()
        vm.runScan()
        advanceUntilIdle()
        assertEquals(listOf(liveCandidate.id), vm.uiState.value.candidates.map { it.id })

        vm.stageOrder(liveCandidate)
        advanceUntilIdle()
        assertEquals(liveCandidate.id, stagedOrderHolder.stagedCandidate.value?.id)
        assertNotNull(stagedOrderHolder.activeOrderDraft.value)
    }

    @Test
    fun `LIVE mode forces useDemoChains false when unauthenticated and fails closed on runScan`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        authFlow.value = authSnapshot(hasToken = false)
        every { marketDataRepository.observeWatchlists() } returns flowOf(listOf(sampleWatchlist()))

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertFalse(vm.uiState.value.useDemoChains)
        verify(exactly = 0) { evaluateBearChecklistUseCase.evaluateDemo(any()) }

        vm.runScan()
        advanceUntilIdle()

        assertEquals(ScannerViewModel.LIVE_AUTH_REQUIRED_MSG, vm.uiState.value.errorMessage)
        assertTrue(vm.uiState.value.candidates.isEmpty())
        coVerify(exactly = 0) {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = any(),
                forceRefresh = any(),
                onProgress = any()
            )
        }
    }

    @Test
    fun `LIVE runScan uses evaluateLive instead of evaluateDemo and fails closed when live regime unavailable`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        authFlow.value = authSnapshot(hasToken = true)
        every { marketDataRepository.observeWatchlists() } returns flowOf(listOf(sampleWatchlist()))
        coEvery { evaluateBearChecklistUseCase.evaluateLive(any()) } returns Result.failure(RuntimeException("network error"))

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.runScan()
        advanceUntilIdle()

        assertEquals(ScannerViewModel.LIVE_REGIME_UNAVAILABLE_MSG, vm.uiState.value.errorMessage)
        verify(exactly = 0) { evaluateBearChecklistUseCase.evaluateDemo(any()) }
        coVerify(exactly = 0) {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = any(),
                forceRefresh = any(),
                onProgress = any()
            )
        }

        coEvery { evaluateBearChecklistUseCase.evaluateLive(any()) } returns Result.success(liveRegimeEvaluation())
        val liveCandidate = sampleCandidate(isDemoData = false)
        coEvery {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = false,
                forceRefresh = any(),
                onProgress = any()
            )
        } returns listOf(liveCandidate)

        vm.runScan()
        advanceUntilIdle()
        assertEquals(1, vm.uiState.value.candidates.size)
        verify(exactly = 0) { evaluateBearChecklistUseCase.evaluateDemo(any()) }
    }

    @Test
    fun `SHADOW to LIVE cancels in-flight demo scan and purges demo candidates and selection`() = runTest {
        executionModeFlow.value = ExecutionMode.SHADOW
        authFlow.value = authSnapshot(hasToken = true)
        every { marketDataRepository.observeWatchlists() } returns flowOf(listOf(sampleWatchlist()))
        val scanGate = CompletableDeferred<List<StrategyCandidate>>()
        val demoCandidate = sampleCandidate(isDemoData = true)
        coEvery {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = true,
                forceRefresh = any(),
                onProgress = any()
            )
        } coAnswers { scanGate.await() }

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setUseDemoChains(true)
        advanceUntilIdle()
        vm.runScan()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isScanning)

        executionModeFlow.value = ExecutionMode.LIVE
        advanceUntilIdle()
        scanGate.complete(listOf(demoCandidate))
        advanceUntilIdle()

        assertFalse(vm.uiState.value.useDemoChains)
        assertFalse(vm.uiState.value.isScanning)
        assertTrue(vm.uiState.value.candidates.isEmpty())
        assertNull(vm.uiState.value.selectedCandidate)
    }

    @Test
    fun `SHADOW setUseDemoChains false cancels in-flight demo scan`() = runTest {
        executionModeFlow.value = ExecutionMode.SHADOW
        authFlow.value = authSnapshot(hasToken = true)
        every { marketDataRepository.observeWatchlists() } returns flowOf(listOf(sampleWatchlist()))
        val scanGate = CompletableDeferred<List<StrategyCandidate>>()
        val demoCandidate = sampleCandidate(isDemoData = true)
        coEvery {
            scanOptionsStrategiesUseCase.scanWatchlist(
                tickers = any(),
                regimeEvaluation = any(),
                maxCapitalDollars = any(),
                selectedFilters = any(),
                useDemoData = true,
                forceRefresh = any(),
                onProgress = any()
            )
        } coAnswers { scanGate.await() }

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.setUseDemoChains(true)
        advanceUntilIdle()
        vm.runScan()
        advanceUntilIdle()
        assertTrue(vm.uiState.value.isScanning)

        vm.setUseDemoChains(false)
        advanceUntilIdle()
        scanGate.complete(listOf(demoCandidate))
        advanceUntilIdle()

        assertFalse(vm.uiState.value.useDemoChains)
        assertFalse(vm.uiState.value.isScanning)
        assertTrue(vm.uiState.value.candidates.isEmpty())
    }

    @Test
    fun `LIVE stageOrder rejects stale live candidate not in current candidates list`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        authFlow.value = authSnapshot(hasToken = true)

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        val staleLiveCandidate = sampleCandidate(isDemoData = false)
        vm.selectCandidate(staleLiveCandidate)
        vm.stageOrder(staleLiveCandidate)
        advanceUntilIdle()

        assertNull(stagedOrderHolder.stagedCandidate.value)
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertNull(vm.uiState.value.selectedCandidate)
        assertEquals(ScannerViewModel.LIVE_STALE_CANDIDATE_BLOCKED_MSG, vm.uiState.value.errorMessage)
    }

    private fun sampleWatchlist() = Watchlist(
        id = 1L,
        name = "Test",
        tickers = listOf("NVDA"),
        isDefault = true,
        createdAtEpochMs = 1L,
        updatedAtEpochMs = 1L
    )

    private fun liveRegimeEvaluation() = BearChecklistEvaluation(
        regime = MarketRegime.RISK_ON_BULL,
        redCount = 0,
        amberCount = 0,
        weightedScore = 0.0,
        signals = emptyList(),
        directive = PortfolioDirective(
            headline = "Risk-On",
            cashReserveTarget = "15%",
            favoredStrategies = emptyList(),
            haltOrAvoidStrategies = emptyList(),
            shortDeltaGuidance = "0.20-0.30",
            actionBullets = emptyList()
        ),
        isDemoData = false
    )

    private fun authSnapshot(hasToken: Boolean): StoredAuthSnapshot = StoredAuthSnapshot(
        hasAppCredentials = true,
        hasAccessToken = hasToken,
        hasRefreshToken = hasToken,
        accessTokenExpiresAtEpochMs = if (hasToken) Long.MAX_VALUE else 0L,
        refreshTokenIssuedAtEpochMs = if (hasToken) 1L else 0L,
        primaryAccountHash = "LIVE_HASH_123",
        maskedAccountNumber = "••••1234",
        callbackUrl = CredentialVault.DEFAULT_CALLBACK_URL
    )

    private fun createViewModel(): ScannerViewModel = ScannerViewModel(
        marketDataRepository = marketDataRepository,
        scanOptionsStrategiesUseCase = scanOptionsStrategiesUseCase,
        evaluateBearChecklistUseCase = evaluateBearChecklistUseCase,
        regimeStateHolder = regimeStateHolder,
        stagedOrderHolder = stagedOrderHolder,
        credentialVault = credentialVault,
        geminiHandoffManager = geminiHandoffManager,
        preferences = preferences
    )

    private fun sampleCandidate(isDemoData: Boolean): StrategyCandidate = StrategyCandidate(
        id = if (isDemoData) "demo-1" else "live-1",
        underlyingSymbol = "NVDA",
        underlyingSpot = 144.94,
        strategyType = OptionStrategyType.VERTICAL_BULL_PUT,
        compositeScore = 82,
        regimeFitLabel = "Ideal",
        edgeTag = "TEST",
        legs = listOf(
            StrategyLeg(
                occSymbol = "NVDA  261218P00135000",
                action = LegAction.SELL_TO_OPEN,
                quantity = 1,
                isCall = false,
                strike = 135.0,
                expirationIsoDate = "2026-12-18",
                dte = 30,
                bid = 2.40,
                ask = 2.50,
                mid = 2.45,
                delta = -0.25,
                gamma = 0.02,
                thetaPerDay = -0.08,
                vegaPer1Pct = 0.12,
                impliedVolatility = 0.45,
                openInterest = 1200,
                volume = 350,
                spreadWidthPct = 4.08
            ),
            StrategyLeg(
                occSymbol = "NVDA  261218P00130000",
                action = LegAction.BUY_TO_OPEN,
                quantity = 1,
                isCall = false,
                strike = 130.0,
                expirationIsoDate = "2026-12-18",
                dte = 30,
                bid = 1.20,
                ask = 1.30,
                mid = 1.25,
                delta = -0.15,
                gamma = 0.015,
                thetaPerDay = -0.05,
                vegaPer1Pct = 0.09,
                impliedVolatility = 0.44,
                openInterest = 1100,
                volume = 280,
                spreadWidthPct = 8.0
            )
        ),
        metrics = QuantCardMetrics(
            netDebitOrCreditPerShare = 1.20,
            isNetCredit = true,
            buyingPowerRequirement = 380.0,
            maxProfit = 120.0,
            maxLoss = 380.0,
            breakevens = listOf(133.80),
            widthRatioPct = null,
            widthRatioLabel = null,
            popPct = 74.0,
            netDelta = 0.10,
            netThetaPerDay = 0.03,
            netGamma = -0.005,
            netVegaPer1Pct = -0.03,
            frontIv = 0.45,
            backIv = null,
            ivTermSpread = null,
            volRank52w = 48.0,
            annualizedRocPct = 38.0,
            distanceBelowSpotPct = 6.8,
            minOpenInterest = 1100,
            maxBidAskSpreadPct = 8.0,
            earningsStatus = EarningsCheckStatus.VERIFY_EARNINGS,
            earningsDetail = "Verify earnings"
        ),
        explainer = StrategyExplainer(
            whyItWorksNow = "Test",
            failureModesAndRules = emptyList(),
            warnings = emptyList(),
            geminiMarkdownPacket = "# Test"
        ),
        isDemoData = isDemoData
    )
}
