package com.schwabquant.app.presentation.dashboard

import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.HandoffResult
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.BetaSource
import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.core.quant.PortfolioStressCalculator
import com.schwabquant.app.core.quant.StressIvMode
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.OptionChainResponseDto
import com.schwabquant.app.data.remote.dto.OptionContractDto
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AggregatedGreeks
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.PmccLedgerSummary
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.UnderlyingPositionGroup
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.EvaluateExDivRadarUseCase
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.GeneratePortfolioAdviceUseCase
import com.schwabquant.app.domain.usecase.PortfolioAnalyticsEngine
import com.schwabquant.app.domain.usecase.TrackWashSalesUseCase
import com.schwabquant.app.presentation.components.PmccShortCallFinder
import com.schwabquant.app.service.ShortDteDaemonState
import com.schwabquant.app.service.ShortDteSentinelCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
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
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private val executionModeFlow = MutableStateFlow(ExecutionMode.SHADOW)
    private val selectedSourceFlow = MutableStateFlow(PortfolioDataSource.SHADOW_PAPER_LEDGER)
    private val shadowSnapshotFlow = MutableStateFlow<PortfolioSnapshot?>(null)
    private val liveSnapshotFlow = MutableStateFlow<PortfolioSnapshot?>(null)
    private val activeShortDteProfileFlow = MutableStateFlow(ShortDtePresetCatalog.defaultSeededProfiles().first())
    private val ledgerFlowsByHash = mutableMapOf<String, MutableStateFlow<PmccLedgerSummary>>()

    private fun emptyLedgerSummary(hash: String) = PmccLedgerSummary(
        accountHash = hash,
        lastSyncEpochMs = null,
        lastStatus = "IDLE",
        leapsLots = emptyList(),
        shortCycles = emptyList(),
        rollLinks = emptyList(),
        closedRollCreditsByLongSymbol = emptyMap(),
        seededPreHistorySymbols = emptySet()
    )

    private lateinit var preferences: AppPreferencesDataStore
    private lateinit var shortDteConfigRepository: ShortDteConfigRepository
    private lateinit var portfolioRepository: PortfolioRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var pmccLedgerRepository: PmccLedgerRepository
    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var geminiHandoffManager: GeminiHandoffManager
    private lateinit var trackWashSalesUseCase: TrackWashSalesUseCase
    private lateinit var stagedOrderHolder: StagedOrderHolder
    private val optionChainParser = OptionChainParser(BlackScholesEngine())
    private val evaluateOptimalShortCallsUseCase = EvaluateOptimalShortCallsUseCase()

    private val leaps85 = PmccOptionLeg(
        symbol = "NVDA  280121C00085000",
        underlying = "NVDA",
        strike = 85.0,
        dte = 422,
        quantity = 1.0,
        avgCost = 71.91,
        mark = 73.00,
        delta = 0.88,
        isCall = true,
        expirationIsoDate = "2028-01-21"
    )

    private val leaps165 = PmccOptionLeg(
        symbol = "NVDA  280121C00165000",
        underlying = "NVDA",
        strike = 165.0,
        dte = 422,
        quantity = 1.0,
        avgCost = 28.00,
        mark = 22.00,
        delta = 0.65,
        isCall = true,
        expirationIsoDate = "2028-01-21"
    )

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        preferences = mockk(relaxed = true)
        shortDteConfigRepository = mockk(relaxed = true)
        portfolioRepository = mockk(relaxed = true)
        orderRepository = mockk(relaxed = true)
        pmccLedgerRepository = mockk(relaxed = true)
        marketDataRepository = mockk(relaxed = true)
        geminiHandoffManager = mockk(relaxed = true)
        trackWashSalesUseCase = mockk(relaxed = true)
        stagedOrderHolder = StagedOrderHolder()

        ledgerFlowsByHash.clear()
        every { preferences.executionMode } returns executionModeFlow
        every { preferences.selectedPortfolioSource } returns selectedSourceFlow
        every { shortDteConfigRepository.activeProfile } returns activeShortDteProfileFlow
        every { portfolioRepository.observePortfolioSnapshot(PortfolioDataSource.SHADOW_PAPER_LEDGER) } returns shadowSnapshotFlow
        every { portfolioRepository.observePortfolioSnapshot(PortfolioDataSource.LIVE_SCHWAB_READ_ONLY) } returns liveSnapshotFlow
        every { orderRepository.observeWorkingOrders() } returns flowOf(emptyList())
        every { orderRepository.observeRecentAuditLogs(any()) } returns flowOf(emptyList())
        every { pmccLedgerRepository.observeLedgerSummary(any()) } answers {
            val hash = firstArg<String>()
            ledgerFlowsByHash.getOrPut(hash) { MutableStateFlow(emptyLedgerSummary(hash)) }
        }
        every { trackWashSalesUseCase.observeWashSaleFlags() } returns flowOf(emptyList())
        every { geminiHandoffManager.handoffPrompt(any(), any(), any()) } returns HandoffResult(
            copiedToClipboard = true,
            target = com.schwabquant.app.core.handoff.HandoffTarget.CLIPBOARD_ONLY,
            message = "Copied prompt"
        )

        shadowSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")
        liveSnapshotFlow.value = null
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        } answers {
            val mode = secondArg<ExecutionMode>()
            Result.success(
                buildNvdaChainResult(
                    origin = if (mode == ExecutionMode.LIVE) MarketDataOrigin.LIVE else MarketDataOrigin.DEMO
                )
            )
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `openOptimalShortCallFinder caches chain across two LEAPS on same underlying`() = runTest {
        val vm = createViewModel().apply {
            nowProvider = { 1_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        val firstResult = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(firstResult)
        assertTrue(firstResult!!.candidates.isNotEmpty())

        vm.openOptimalShortCallFinder(leaps165)
        advanceUntilIdle()
        val secondResult = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(secondResult)
        assertEquals(leaps165.symbol, vm.uiState.value.shortCallFinderState?.leapsLeg?.symbol)

        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        }
    }

    @Test
    fun `updateShortCallFilter reranks from cache with zero extra API calls`() = runTest {
        val vm = createViewModel().apply {
            nowProvider = { 2_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        val initialStrikes = vm.uiState.value.shortCallFinderState?.result?.candidates?.map { it.strike }
        assertNotNull(initialStrikes)

        vm.updateShortCallFilter(
            ShortCallFilterConfig(
                deltaPreset = ShortCallDeltaPreset.WIDE,
                strictBasisSafeOnly = false
            )
        )
        advanceUntilIdle()

        val updatedSheet = vm.uiState.value.shortCallFinderState
        assertNotNull(updatedSheet)
        assertEquals(ShortCallDeltaPreset.WIDE, updatedSheet?.filterConfig?.deltaPreset)
        assertFalse(updatedSheet?.filterConfig?.strictBasisSafeOnly ?: true)
        assertTrue(updatedSheet?.result?.candidates?.isNotEmpty() == true)

        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        }
    }

    @Test
    fun `active PmccLedgerSummary closed roll credits produce LEDGER_ADJUSTED basis`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        liveSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
        ledgerFlowsByHash["LIVE_HASH_999"] = MutableStateFlow(
            PmccLedgerSummary(
                accountHash = "LIVE_HASH_999",
                lastSyncEpochMs = 1_500_000L,
                lastStatus = "SYNCED",
                leapsLots = emptyList(),
                shortCycles = emptyList(),
                rollLinks = emptyList(),
                closedRollCreditsByLongSymbol = mapOf(leaps165.symbol to 6.50),
                seededPreHistorySymbols = emptySet()
            )
        )

        val vm = createViewModel().apply {
            nowProvider = { 3_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.pmccLedgerSummary)
        vm.openOptimalShortCallFinder(leaps165)
        advanceUntilIdle()

        val result = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(result)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, result?.basisMode)
        assertEquals(6.50, result!!.closedRollCreditsPerShare, 1e-6)
        assertEquals(21.50, result.effectiveLeapsDebit, 1e-6)
    }

    @Test
    fun `stageOptimalShortCall stages Shadow OrderDraft and never calls submitOrder`() = runTest {
        val vm = createViewModel().apply {
            nowProvider = { 4_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        val candidate = vm.uiState.value.shortCallFinderState?.result?.candidates?.firstOrNull()
        assertNotNull(candidate)

        vm.stageOptimalShortCall(candidate!!)
        advanceUntilIdle()

        val draft = stagedOrderHolder.activeOrderDraft.value
        assertNotNull(draft)
        assertEquals(OrderStrategyCategory.SINGLE_OPTION, draft!!.strategyCategory)
        assertEquals(candidate.occSymbol, draft.legs.first().symbol)
        assertEquals(OrderSide.SELL_TO_OPEN, draft.legs.first().side)
        assertTrue(draft.sourceLabel.contains("SHADOW"))
        assertNull(vm.uiState.value.shortCallFinderState)

        val safeHash = evaluateOptimalShortCallsUseCase.resolveSafeAccountHash(
            executionMode = ExecutionMode.SHADOW,
            accountHash = "LIVE_SHOULD_BE_REDACTED"
        )
        val ticket = draft.toOrderTicket(
            accountHash = safeHash,
            executionMode = ExecutionMode.SHADOW
        )
        assertEquals("SHADOW_PAPER", ticket.accountHash)
        assertEquals(ExecutionMode.SHADOW, ticket.executionMode)

        coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
    }

    @Test
    fun `V2-1-1 HIGH-3 LIVE mode viewing SHADOW_PAPER_LEDGER sets stagingBlockedReason and blocks stageOptimalShortCall`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.SHADOW_PAPER_LEDGER
        shadowSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")

        val vm = createViewModel().apply {
            nowProvider = { 5_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        val sheet = vm.uiState.value.shortCallFinderState
        assertNotNull(sheet)
        assertNotNull(sheet!!.stagingBlockedReason)
        val candidate = sheet.result?.candidates?.firstOrNull()
        assertNotNull(candidate)

        vm.stageOptimalShortCall(candidate!!)
        advanceUntilIdle()

        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertNotNull(vm.uiState.value.shortCallFinderState?.stagingBlockedReason)
        coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
    }

    @Test
    fun `V2-1-1 MEDIUM-2 SHADOW demo fallback chain is never served after switching to LIVE within 60 seconds`() = runTest {
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
        } returns Result.success(
            buildNvdaChainResult(origin = MarketDataOrigin.DEMO_FALLBACK, fetchedAtEpochMs = 1_000L)
        )
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, any(), any(), any())
        } returns Result.failure(RuntimeException("live fetch error"))

        val vm = createViewModel().apply {
            nowProvider = { 10_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 1. In SHADOW mode, fallback chain is served and cached under SHADOW
        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.shortCallFinderState?.result?.candidates?.isNotEmpty() == true)

        // 2. Flip to LIVE within 10s (< 60s TTL) -> must NOT serve Shadow demo cache, must attempt live fetch & fail closed
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        liveSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
        vm.nowProvider = { 20_000L }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        val liveSheet = vm.uiState.value.shortCallFinderState
        assertNotNull(liveSheet)
        assertNull(liveSheet!!.result)
        assertEquals("live fetch error", liveSheet.errorMessage)
        assertNotNull(liveSheet.stagingBlockedReason)
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
        }
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, any(), any(), any())
        }
    }

    @Test
    fun `V2-2 toggling STC_UNWIND and EXERCISE_AT_PARITY reranks from cache with zero extra API calls`() = runTest {
        val vm = createViewModel().apply {
            nowProvider = { 6_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps165)
        advanceUntilIdle()

        val initialResult = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(initialResult)
        assertEquals(PmccExitAssumption.STC_UNWIND, initialResult!!.exitAssumption)
        assertTrue(
            initialResult.minSafeUnwindStrikeAtZeroCredit < initialResult.minSafeParityStrikeAtZeroCredit,
            "STC Unwind safe strike should be lower than parity floor for 422DTE LEAPS"
        )

        vm.updateShortCallFilter(
            ShortCallFilterConfig(
                deltaPreset = ShortCallDeltaPreset.WIDE,
                exitAssumption = PmccExitAssumption.EXERCISE_AT_PARITY
            )
        )
        advanceUntilIdle()

        val parityResult = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(parityResult)
        assertEquals(PmccExitAssumption.EXERCISE_AT_PARITY, parityResult!!.exitAssumption)
        assertEquals(parityResult.minSafeParityStrikeAtZeroCredit, parityResult.minSafeStrikeAtZeroCredit, 1e-6)

        vm.updateShortCallFilter(
            ShortCallFilterConfig(
                deltaPreset = ShortCallDeltaPreset.WIDE,
                exitAssumption = PmccExitAssumption.STC_UNWIND
            )
        )
        advanceUntilIdle()

        val backToUnwind = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(backToUnwind)
        assertEquals(PmccExitAssumption.STC_UNWIND, backToUnwind!!.exitAssumption)
        assertEquals(backToUnwind.minSafeUnwindStrikeAtZeroCredit, backToUnwind.minSafeStrikeAtZeroCredit, 1e-6)

        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
        }
    }

    @Test
    fun `HIGH SHADOW to LIVE flip mid-fetch never commits demo chain into LIVE sheet`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            val chainGate = CompletableDeferred<Result<OptionChainResult>>()
            coEvery {
                marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
            } coAnswers { chainGate.await() }

            val vm = createViewModel(defaultDispatcher = standardDispatcher).apply {
                nowProvider = { 7_000_000L }
            }
            val collectJob = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.shortCallFinderState?.isLoading == true)

            // Flip SHADOW -> LIVE while chain fetch is still suspended
            executionModeFlow.value = ExecutionMode.LIVE
            selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            liveSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
            testScheduler.runCurrent()

            // Even if in-flight SHADOW call resolves with demo fallback chain, LIVE sheet must stay purged
            chainGate.complete(
                Result.success(buildNvdaChainResult(origin = MarketDataOrigin.DEMO_FALLBACK, fetchedAtEpochMs = 1_000L))
            )
            testScheduler.runCurrent()

            assertNull(vm.uiState.value.shortCallFinderState)
            collectJob.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `MEDIUM same-symbol race preserves newer updateShortCallFilter when older fetch resumes`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            val firstGate = CompletableDeferred<Result<OptionChainResult>>()
            val secondGate = CompletableDeferred<Result<OptionChainResult>>()
            var callCount = 0
            coEvery {
                marketDataRepository.getSingleTickerOptionChain("NVDA", any(), any(), any(), any())
            } coAnswers {
                callCount++
                if (callCount == 1) firstGate.await() else secondGate.await()
            }

            val vm = createViewModel(defaultDispatcher = standardDispatcher).apply {
                nowProvider = { 8_000_000L }
            }
            val collectJob = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            // Start fetch #1 (DEFAULT delta preset)
            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()

            // User updates filter to WIDE on same LEAPS while fetch #1 is suspended -> launches fetch #2
            val wideConfig = ShortCallFilterConfig(
                deltaPreset = ShortCallDeltaPreset.WIDE,
                strictBasisSafeOnly = false
            )
            vm.updateShortCallFilter(wideConfig)
            testScheduler.runCurrent()

            // Complete fetch #2 first, then resume stale fetch #1
            secondGate.complete(Result.success(buildNvdaChainResult(origin = MarketDataOrigin.DEMO)))
            testScheduler.runCurrent()
            firstGate.complete(Result.success(buildNvdaChainResult(origin = MarketDataOrigin.DEMO)))
            testScheduler.runCurrent()

            val finalSheet = vm.uiState.value.shortCallFinderState
            assertNotNull(finalSheet)
            assertEquals(ShortCallDeltaPreset.WIDE, finalSheet!!.filterConfig.deltaPreset)
            assertFalse(finalSheet.filterConfig.strictBasisSafeOnly)
            assertNotNull(finalSheet.result)
            assertTrue(finalSheet.result!!.candidates.any { it.strike == 170.0 })
            collectJob.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `MEDIUM concurrent refresh never leaks isRefreshing or lets older cancelled job clear newer flag`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            val firstRefresh = CompletableDeferred<Result<PortfolioSnapshot>>()
            val secondRefresh = CompletableDeferred<Result<PortfolioSnapshot>>()
            var callCount = 0
            coEvery { portfolioRepository.refreshShadowPortfolio() } coAnswers {
                callCount++
                if (callCount == 1) firstRefresh.await() else secondRefresh.await()
            }

            val vm = createViewModel(defaultDispatcher = standardDispatcher)
            val collectJob = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            vm.refresh(PortfolioDataSource.SHADOW_PAPER_LEDGER)
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.isRefreshing)

            // Second refresh cancels first; flag must stay true while second is still suspended
            vm.refresh(PortfolioDataSource.SHADOW_PAPER_LEDGER)
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.isRefreshing)

            // Failure in second refresh must still reset isRefreshing = false via finally
            secondRefresh.complete(Result.failure(RuntimeException("refresh boom")))
            testScheduler.runCurrent()
            assertFalse(vm.uiState.value.isRefreshing)
            assertEquals("refresh boom", vm.uiState.value.errorMessage)
            collectJob.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `MEDIUM syncPmccRolls uses fresh LIVE positions, clears flag on failure, and isolates cancelled sync`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            executionModeFlow.value = ExecutionMode.LIVE
            selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            val initialLive = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
            val updatedLive = initialLive.copy(
                positions = listOf(initialLive.positions.first())
            )
            liveSnapshotFlow.value = initialLive

            val firstSync = CompletableDeferred<Result<PmccLedgerSummary>>()
            val secondSync = CompletableDeferred<Result<PmccLedgerSummary>>()
            var syncCount = 0
            val capturedPositions = mutableListOf<List<Position>>()
            coEvery {
                pmccLedgerRepository.syncFromSchwab(
                    accountHash = "LIVE_HASH_999",
                    livePositions = capture(capturedPositions)
                )
            } coAnswers {
                syncCount++
                if (syncCount == 1) firstSync.await() else secondSync.await()
            }

            val vm = createViewModel(defaultDispatcher = standardDispatcher)
            val collectJob = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            vm.syncPmccRolls()
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.isSyncingRolls)

            // Update LIVE positions before launching second sync
            liveSnapshotFlow.value = updatedLive
            vm.syncPmccRolls()
            testScheduler.runCurrent()
            assertTrue(vm.uiState.value.isSyncingRolls)
            assertEquals(1, capturedPositions.last().size)

            secondSync.complete(Result.failure(RuntimeException("sync failed")))
            testScheduler.runCurrent()
            assertFalse(vm.uiState.value.isSyncingRolls)
            assertEquals("sync failed", vm.uiState.value.errorMessage)
            collectJob.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `ledgerSummaryFlow suppresses ledger summary to null in SHADOW mode even when hash exists`() = runTest {
        executionModeFlow.value = ExecutionMode.SHADOW
        selectedSourceFlow.value = PortfolioDataSource.SHADOW_PAPER_LEDGER
        shadowSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "LIVE_HASH_999")
        ledgerFlowsByHash["LIVE_HASH_999"] = MutableStateFlow(
            emptyLedgerSummary("LIVE_HASH_999").copy(
                lastStatus = "SYNCED",
                closedRollCreditsByLongSymbol = mapOf(leaps165.symbol to 5.0)
            )
        )

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertNull(vm.uiState.value.pmccLedgerSummary)
    }

    @Test
    fun `HIGH-1 WhileSubscribed timeout leaves stale uiState but SHADOW demo chain is never served after LIVE switch`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            coEvery {
                marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
            } returns Result.success(
                buildNvdaChainResult(origin = MarketDataOrigin.DEMO_FALLBACK, fetchedAtEpochMs = 1_000L)
            )
            coEvery {
                marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, any(), any(), any())
            } returns Result.failure(RuntimeException("live fetch error"))

            val vm = createViewModel(defaultDispatcher = standardDispatcher).apply {
                nowProvider = { 10_000L }
            }
            val collector1 = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()
            val shadowSheet = vm.uiState.value.shortCallFinderState
            assertNotNull(shadowSheet)
            assertTrue(shadowSheet!!.isDemoChain)
            assertTrue(shadowSheet.result?.candidates?.isNotEmpty() == true)

            // Stop collecting past SharingStarted.WhileSubscribed(5_000) so uiState.value freezes on SHADOW
            collector1.cancel()
            testScheduler.advanceTimeBy(6_000L)
            testScheduler.runCurrent()

            executionModeFlow.value = ExecutionMode.LIVE
            selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            liveSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
            vm.nowProvider = { 20_000L }
            testScheduler.runCurrent()
            assertEquals(ExecutionMode.SHADOW, vm.uiState.value.executionMode)

            // Open finder within 60s TTL while uiState is unsubscribed/stale
            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()

            val collector2 = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            val liveSheet = vm.uiState.value.shortCallFinderState
            assertNotNull(liveSheet)
            assertFalse(liveSheet!!.isDemoChain)
            assertNull(liveSheet.result)
            assertEquals("live fetch error", liveSheet.errorMessage)
            coVerify(exactly = 1) {
                marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
            }
            coVerify(exactly = 1) {
                marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, any(), any(), any())
            }
            collector2.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `HIGH-1 stageOptimalShortCall blocks staging when sheet isDemoChain is true in LIVE mode`() = runTest {
        stagedOrderHolder = spyk(StagedOrderHolder())
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, any(), any(), any())
        } returns Result.success(
            buildNvdaChainResult(origin = MarketDataOrigin.DEMO_FALLBACK, fetchedAtEpochMs = 1_000L)
        )

        val vm = createViewModel().apply {
            nowProvider = { 10_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        val demoSheet = vm.uiState.value.shortCallFinderState
        assertNotNull(demoSheet)
        assertTrue(demoSheet!!.isDemoChain)
        val candidate = demoSheet.result?.candidates?.firstOrNull()
        assertNotNull(candidate)

        // Simulate LIVE execution mode when stageOptimalShortCall suspends on preferences.executionMode.first()
        every { preferences.executionMode } returns flowOf(ExecutionMode.LIVE)
        vm.stageOptimalShortCall(candidate!!)
        advanceUntilIdle()

        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertTrue(vm.uiState.value.snackbarMessage?.contains("demo", ignoreCase = true) == true)
    }

    @Test
    fun `HIGH-1 stageOptimalShortCall rejects if sheet dismissed or replaced during executionMode suspension`() = runTest {
        val standardDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(standardDispatcher)
        try {
            stagedOrderHolder = spyk(StagedOrderHolder())
            val vm = createViewModel(defaultDispatcher = standardDispatcher).apply {
                nowProvider = { 10_000L }
            }
            val collector = backgroundScope.launch(standardDispatcher) { vm.uiState.collect {} }
            testScheduler.runCurrent()

            // Case 1: Dismissed while stageOptimalShortCall suspends
            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()
            val candidate1 = vm.uiState.value.shortCallFinderState?.result?.candidates?.firstOrNull()
            assertNotNull(candidate1)

            val dismissGate = CompletableDeferred<ExecutionMode>()
            every { preferences.executionMode } returns flow { emit(dismissGate.await()) }
            vm.stageOptimalShortCall(candidate1!!)
            testScheduler.runCurrent()

            vm.dismissOptimalShortCallFinder()
            dismissGate.complete(ExecutionMode.SHADOW)
            testScheduler.runCurrent()

            verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
            assertNull(stagedOrderHolder.activeOrderDraft.value)

            // Case 2: Replaced by a different LEAPS sheet while stageOptimalShortCall suspends
            every { preferences.executionMode } returns executionModeFlow
            vm.openOptimalShortCallFinder(leaps85)
            testScheduler.runCurrent()
            val candidate2 = vm.uiState.value.shortCallFinderState?.result?.candidates?.firstOrNull()
            assertNotNull(candidate2)

            val replaceGate = CompletableDeferred<ExecutionMode>()
            every { preferences.executionMode } returns flow { emit(replaceGate.await()) }
            vm.stageOptimalShortCall(candidate2!!)
            testScheduler.runCurrent()

            every { preferences.executionMode } returns executionModeFlow
            vm.openOptimalShortCallFinder(leaps165)
            testScheduler.runCurrent()

            replaceGate.complete(ExecutionMode.SHADOW)
            testScheduler.runCurrent()

            verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
            assertNull(stagedOrderHolder.activeOrderDraft.value)
            collector.cancel()
        } finally {
            Dispatchers.setMain(mainDispatcher)
        }
    }

    @Test
    fun `HIGH-2 stageAdviceOrder blocks SHADOW_PAPER_LEDGER advice drafts in LIVE mode`() = runTest {
        stagedOrderHolder = spyk(StagedOrderHolder())
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.SHADOW_PAPER_LEDGER
        shadowSnapshotFlow.value = null

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        val adviceDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("2.00"),
            legs = listOf(
                OrderLeg(
                    symbol = "NVDA  261225C00180000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_CLOSE,
                    quantity = 1,
                    underlyingSymbol = "NVDA",
                    estimatedUnitPrice = BigDecimal("2.00")
                )
            ),
            sourceLabel = "Advisor: BTC 50%"
        )

        vm.stageAdviceOrder(adviceDraft)
        advanceUntilIdle()

        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertTrue(vm.uiState.value.snackbarMessage?.contains("Live staging blocked") == true)

        vm.consumeSnackbar()
        shadowSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")
        advanceUntilIdle()

        vm.stageAdviceOrder(adviceDraft)
        advanceUntilIdle()

        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
        assertNull(stagedOrderHolder.activeOrderDraft.value)
        assertTrue(vm.uiState.value.snackbarMessage?.contains("Live staging blocked") == true)
    }

    @Test
    fun `MEDIUM-1 SHADOW mode viewing LIVE_SCHWAB_READ_ONLY aligns Room roll credits between PMCC Health and Short Call Finder`() = runTest {
        executionModeFlow.value = ExecutionMode.SHADOW
        selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        val shortCall180 = Position(
            symbol = "NVDA  261225C00180000",
            underlyingSymbol = "NVDA",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("-1"),
            averageCost = BigDecimal("2.50"),
            markPrice = BigDecimal("2.00"),
            marketValue = BigDecimal("-200.00"),
            unrealizedPnl = BigDecimal("50.00"),
            unrealizedPnlPercent = 20.0,
            delta = 0.25,
            isCall = true,
            strike = 180.0,
            expirationDate = "2026-12-25",
            daysToExpiration = 30,
            underlyingSpot = 150.0,
            betaToSpy = 1.65,
            betaSource = BetaSource.FUNDAMENTAL,
            isShadowPosition = false
        )
        liveSnapshotFlow.value = buildNvdaSnapshot(
            mode = ExecutionMode.LIVE,
            accountHash = "LIVE_HASH_999",
            extraPositions = listOf(shortCall180)
        )
        ledgerFlowsByHash["LIVE_HASH_999"] = MutableStateFlow(
            emptyLedgerSummary("LIVE_HASH_999").copy(
                lastStatus = "SYNCED",
                closedRollCreditsByLongSymbol = mapOf(leaps85.symbol to 6.50)
            )
        )

        val vm = createViewModel().apply {
            nowProvider = { 3_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        assertNotNull(vm.uiState.value.pmccLedgerSummary)
        val pair = vm.uiState.value.pmccReport?.pairs?.firstOrNull { it.longLeg.symbol == leaps85.symbol }
        assertNotNull(pair)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, pair!!.basisMode)
        assertEquals(6.50, pair.closedRollCredits, 1e-6)

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        val finderResult = vm.uiState.value.shortCallFinderState?.result
        assertNotNull(finderResult)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, finderResult!!.basisMode)
        assertEquals(6.50, finderResult.closedRollCreditsPerShare, 1e-6)

        // Fallback to snapshot closedRollCreditsByLongSymbol when Room ledger credit map is empty
        ledgerFlowsByHash["LIVE_HASH_999"]!!.value = emptyLedgerSummary("LIVE_HASH_999")
        liveSnapshotFlow.value = buildNvdaSnapshot(
            mode = ExecutionMode.LIVE,
            accountHash = "LIVE_HASH_999",
            extraPositions = listOf(shortCall180),
            closedRollCreditsByLongSymbol = mapOf(leaps85.symbol to 4.25)
        )
        advanceUntilIdle()

        val fallbackPair = vm.uiState.value.pmccReport?.pairs?.firstOrNull { it.longLeg.symbol == leaps85.symbol }
        assertNotNull(fallbackPair)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, fallbackPair!!.basisMode)
        assertEquals(4.25, fallbackPair.closedRollCredits, 1e-6)
    }

    @Test
    fun `LOW-2 openNewOrderTicket uses neutral GOOG default when LIVE mode views SHADOW_PAPER_LEDGER`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.SHADOW_PAPER_LEDGER
        shadowSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")

        val vm = createViewModel()
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openNewOrderTicket()
        advanceUntilIdle()

        val draft = stagedOrderHolder.activeOrderDraft.value
        assertNotNull(draft)
        assertEquals("GOOG", draft!!.underlyingSymbol)
        assertEquals(BigDecimal("270.00"), draft.limitPrice)
    }

    @Test
    fun `retryShortCallFinder forces refresh through PmccShortCallFinder`() = runTest {
        val vm = createViewModel().apply {
            nowProvider = { 9_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        assertNotNull(vm.uiState.value.shortCallFinderState?.result)

        vm.retryShortCallFinder()
        advanceUntilIdle()

        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, false, true, any())
        }
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, true, true, any())
        }
    }

    @Test
    fun `unrelated UI taps do not recompute heavy PMCC stress exDiv or advice calculations`() = runTest {
        val bs = BlackScholesEngine()
        val stressSpy = spyk(PortfolioStressCalculator(bs))
        val analyticsSpy = spyk(PortfolioAnalyticsEngine())
        val exDivSpy = spyk(EvaluateExDivRadarUseCase())
        val adviceSpy = spyk(GeneratePortfolioAdviceUseCase(analyticsSpy))

        val vm = createViewModel(
            portfolioStressCalculator = stressSpy,
            portfolioAnalyticsEngine = analyticsSpy,
            evaluateExDivRadarUseCase = exDivSpy,
            generatePortfolioAdviceUseCase = adviceSpy
        ).apply {
            nowProvider = { 10_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        verify(exactly = 1) { stressSpy.computeStressSummary(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { analyticsSpy.validatePortfolioPmcc(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { exDivSpy.invoke(any(), any()) }
        verify(exactly = 1) { adviceSpy.generateAdviceCards(any(), any(), any()) }

        // Unrelated UI interactions must NOT re-trigger heavy analytics
        vm.toggleGroupExpanded("NVDA")
        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        vm.updateShortCallFilter(ShortCallFilterConfig(deltaPreset = ShortCallDeltaPreset.WIDE))
        advanceUntilIdle()
        vm.copyShortCallAiPacket()
        vm.consumeSnackbar()
        vm.dismissOptimalShortCallFinder()
        advanceUntilIdle()

        verify(exactly = 1) { stressSpy.computeStressSummary(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { analyticsSpy.validatePortfolioPmcc(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { exDivSpy.invoke(any(), any()) }
        verify(exactly = 1) { adviceSpy.generateAdviceCards(any(), any(), any()) }

        // Stress UI controls ONLY re-run stress summary, never PMCC/exDiv/advice
        vm.toggleVolSkewShock(false)
        vm.selectStressIvMode(StressIvMode.PARALLEL)
        advanceUntilIdle()

        verify(exactly = 3) { stressSpy.computeStressSummary(any(), any(), any(), any(), any(), any(), any()) }
        verify(exactly = 1) { analyticsSpy.validatePortfolioPmcc(any(), any(), any(), any(), any()) }
        verify(exactly = 1) { exDivSpy.invoke(any(), any()) }
        verify(exactly = 1) { adviceSpy.generateAdviceCards(any(), any(), any()) }
    }

    @Test
    fun `copyShortCallAiPacket redacts accountHash and surfaces snackbar message`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        liveSnapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")

        val vm = createViewModel().apply {
            nowProvider = { 11_000_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        vm.copyShortCallAiPacket()
        advanceUntilIdle()

        verify(exactly = 1) {
            geminiHandoffManager.handoffPrompt(
                prompt = any(),
                subject = "SchwabQuant NVDA Optimal Short Call",
                sensitiveValuesToRedact = match { "LIVE_HASH_999" in it }
            )
        }
        assertEquals("Copied prompt", vm.uiState.value.snackbarMessage)
    }

    private fun createViewModel(
        defaultDispatcher: CoroutineDispatcher = mainDispatcher,
        portfolioStressCalculator: PortfolioStressCalculator = PortfolioStressCalculator(BlackScholesEngine()),
        portfolioAnalyticsEngine: PortfolioAnalyticsEngine = PortfolioAnalyticsEngine(),
        evaluateExDivRadarUseCase: EvaluateExDivRadarUseCase = EvaluateExDivRadarUseCase(),
        generatePortfolioAdviceUseCase: GeneratePortfolioAdviceUseCase = GeneratePortfolioAdviceUseCase(portfolioAnalyticsEngine)
    ): DashboardViewModel {
        val pmccShortCallFinder = PmccShortCallFinder(
            marketDataRepository = marketDataRepository,
            evaluateOptimalShortCallsUseCase = evaluateOptimalShortCallsUseCase,
            pmccShortCallHandoffFormatter = PmccShortCallHandoffFormatter(),
            geminiHandoffManager = geminiHandoffManager,
            stagedOrderHolder = stagedOrderHolder,
            defaultDispatcher = defaultDispatcher
        )
        return DashboardViewModel(
            preferences = preferences,
            portfolioRepository = portfolioRepository,
            orderRepository = orderRepository,
            pmccLedgerRepository = pmccLedgerRepository,
            portfolioStressCalculator = portfolioStressCalculator,
            portfolioAnalyticsEngine = portfolioAnalyticsEngine,
            pmccShortCallFinder = pmccShortCallFinder,
            trackWashSalesUseCase = trackWashSalesUseCase,
            evaluateExDivRadarUseCase = evaluateExDivRadarUseCase,
            generatePortfolioAdviceUseCase = generatePortfolioAdviceUseCase,
            geminiHandoffManager = geminiHandoffManager,
            regimeStateHolder = RegimeStateHolder(),
            stagedOrderHolder = stagedOrderHolder,
            shortDteConfigRepository = shortDteConfigRepository,
            shortDteCoordinator = mockk<ShortDteSentinelCoordinator>(relaxed = true) {
                every { daemonState } returns MutableStateFlow(ShortDteDaemonState())
                every { activeExecutionCount } returns MutableStateFlow(0)
            }
        )
    }

    private fun buildNvdaChainResult(
        origin: MarketDataOrigin = MarketDataOrigin.LIVE,
        fetchedAtEpochMs: Long = 1_000L
    ): OptionChainResult = OptionChainResult(
        symbol = "NVDA",
        chain = optionChainParser.parse(buildNvdaChainDto(), fetchedAtEpochMs = fetchedAtEpochMs),
        origin = origin
    )

    private fun buildNvdaSnapshot(
        mode: ExecutionMode,
        accountHash: String,
        extraPositions: List<Position> = emptyList(),
        closedRollCreditsByLongSymbol: Map<String, Double> = emptyMap()
    ): PortfolioSnapshot {
        val pos85 = Position(
            symbol = leaps85.symbol,
            underlyingSymbol = "NVDA",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("1"),
            averageCost = BigDecimal("71.91"),
            markPrice = BigDecimal("73.00"),
            marketValue = BigDecimal("7300.00"),
            unrealizedPnl = BigDecimal("109.00"),
            unrealizedPnlPercent = 1.5,
            delta = 0.88,
            isCall = true,
            strike = 85.0,
            expirationDate = "2028-01-21",
            daysToExpiration = 422,
            underlyingSpot = 150.0,
            betaToSpy = 1.65,
            betaSource = BetaSource.FUNDAMENTAL,
            isShadowPosition = mode == ExecutionMode.SHADOW
        )
        val pos165 = Position(
            symbol = leaps165.symbol,
            underlyingSymbol = "NVDA",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("1"),
            averageCost = BigDecimal("28.00"),
            markPrice = BigDecimal("22.00"),
            marketValue = BigDecimal("2200.00"),
            unrealizedPnl = BigDecimal("-600.00"),
            unrealizedPnlPercent = -21.4,
            delta = 0.65,
            isCall = true,
            strike = 165.0,
            expirationDate = "2028-01-21",
            daysToExpiration = 422,
            underlyingSpot = 150.0,
            betaToSpy = 1.65,
            betaSource = BetaSource.FUNDAMENTAL,
            isShadowPosition = mode == ExecutionMode.SHADOW
        )
        val group = UnderlyingPositionGroup(
            underlyingSymbol = "NVDA",
            underlyingSpot = 150.0,
            betaToSpy = 1.65,
            totalMarketValue = BigDecimal("9500.00"),
            weightPercent = 10.0,
            combinedOpenPnl = BigDecimal("-491.00"),
            combinedDayPnl = BigDecimal("0.00"),
            groupNetDelta = 1.53,
            groupNetTheta = -0.05,
            legs = listOf(pos85, pos165) + extraPositions
        )
        val summary = AccountSummary(
            accountHash = accountHash,
            maskedAccountNumber = "***1234",
            executionMode = mode,
            netLiquidationValue = BigDecimal("100000.00"),
            cashBalance = BigDecimal("50000.00"),
            buyingPower = BigDecimal("50000.00"),
            optionBuyingPower = BigDecimal("50000.00"),
            dayPnl = BigDecimal("125.00"),
            dayPnlPercent = 0.13,
            portfolioSpyBetaWeightedDelta = 10.0,
            updatedAtEpochMs = 1_000_000L
        )
        return PortfolioSnapshot(
            dataSource = if (mode == ExecutionMode.LIVE) {
                PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            } else {
                PortfolioDataSource.SHADOW_PAPER_LEDGER
            },
            accountSummary = summary,
            positions = listOf(pos85, pos165) + extraPositions,
            groups = listOf(group),
            aggregatedGreeks = AggregatedGreeks(),
            spySpot = 590.0,
            closedRollCreditsByLongSymbol = closedRollCreditsByLongSymbol
        )
    }

    private fun buildNvdaChainDto(): OptionChainResponseDto {
        val calls30Dte = mapOf(
            "160.0" to listOf(
                OptionContractDto(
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
            ),
            "170.0" to listOf(
                OptionContractDto(
                    putCall = "CALL",
                    symbol = "NVDA  261225C00170000",
                    bid = 2.40,
                    ask = 2.50,
                    mark = 2.45,
                    openInterest = 1200.0,
                    totalVolume = 280.0,
                    volatility = 41.0,
                    delta = 0.16,
                    gamma = 0.012,
                    theta = -0.09,
                    vega = 0.16,
                    strikePrice = 170.0,
                    daysToExpiration = 30.0
                )
            ),
            "148.0" to listOf(
                OptionContractDto(
                    putCall = "CALL",
                    symbol = "NVDA  261225C00148000",
                    bid = 8.90,
                    ask = 9.10,
                    mark = 9.00,
                    openInterest = 1800.0,
                    totalVolume = 410.0,
                    volatility = 43.0,
                    delta = 0.48,
                    gamma = 0.024,
                    theta = -0.18,
                    vega = 0.25,
                    strikePrice = 148.0,
                    daysToExpiration = 30.0
                )
            )
        )
        return OptionChainResponseDto(
            symbol = "NVDA",
            status = "SUCCESS",
            underlyingPrice = 150.0,
            volatility = 42.0,
            interestRate = 4.5,
            callExpDateMap = mapOf("2026-12-25:30" to calls30Dte)
        )
    }
}
