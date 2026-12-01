package com.schwabquant.app.presentation.dashboard

import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.HandoffResult
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.BetaSource
import com.schwabquant.app.core.quant.BetaWeightingCalculator
import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.core.quant.PortfolioStressCalculator
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.OptionChainResponseDto
import com.schwabquant.app.data.remote.dto.OptionContractDto
import com.schwabquant.app.data.repository.DemoOptionChainProvider
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AggregatedGreeks
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.PmccBasisMode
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
import com.schwabquant.app.domain.usecase.EvaluateExDivRadarUseCase
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.GeneratePortfolioAdviceUseCase
import com.schwabquant.app.domain.usecase.TrackWashSalesUseCase
import com.schwabquant.app.domain.usecase.ValidatePmccStructureUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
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
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class DashboardViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    private val executionModeFlow = MutableStateFlow(ExecutionMode.SHADOW)
    private val selectedSourceFlow = MutableStateFlow(PortfolioDataSource.SHADOW_PAPER_LEDGER)
    private val snapshotFlow = MutableStateFlow<PortfolioSnapshot?>(null)
    private val ledgerSummaryFlow = MutableStateFlow(
        PmccLedgerSummary(
            accountHash = "SHADOW_PAPER",
            lastSyncEpochMs = null,
            lastStatus = "IDLE",
            leapsLots = emptyList(),
            shortCycles = emptyList(),
            rollLinks = emptyList(),
            closedRollCreditsByLongSymbol = emptyMap(),
            seededPreHistorySymbols = emptySet()
        )
    )

    private lateinit var preferences: AppPreferencesDataStore
    private lateinit var portfolioRepository: PortfolioRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var pmccLedgerRepository: PmccLedgerRepository
    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var demoOptionChainProvider: DemoOptionChainProvider
    private lateinit var geminiHandoffManager: GeminiHandoffManager
    private lateinit var trackWashSalesUseCase: TrackWashSalesUseCase
    private lateinit var stagedOrderHolder: StagedOrderHolder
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
        portfolioRepository = mockk(relaxed = true)
        orderRepository = mockk(relaxed = true)
        pmccLedgerRepository = mockk(relaxed = true)
        marketDataRepository = mockk(relaxed = true)
        demoOptionChainProvider = mockk(relaxed = true)
        geminiHandoffManager = mockk(relaxed = true)
        trackWashSalesUseCase = mockk(relaxed = true)
        stagedOrderHolder = StagedOrderHolder()

        every { preferences.executionMode } returns executionModeFlow
        every { preferences.selectedPortfolioSource } returns selectedSourceFlow
        every { portfolioRepository.observePortfolioSnapshot(any()) } returns snapshotFlow
        every { orderRepository.observeWorkingOrders() } returns flowOf(emptyList())
        every { orderRepository.observeRecentAuditLogs(any()) } returns flowOf(emptyList())
        every { pmccLedgerRepository.observeLedgerSummary(any()) } returns ledgerSummaryFlow
        every { trackWashSalesUseCase.observeWashSaleFlags() } returns flowOf(emptyList())
        every { geminiHandoffManager.handoffPrompt(any(), any(), any()) } returns HandoffResult(
            copiedToClipboard = true,
            target = com.schwabquant.app.core.handoff.HandoffTarget.CLIPBOARD_ONLY,
            message = "Copied prompt"
        )

        snapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")
        coEvery { marketDataRepository.getSingleTickerOptionChain("NVDA", any()) } returns Result.success(
            buildNvdaChainDto()
        )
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

        coVerify(exactly = 1) { marketDataRepository.getSingleTickerOptionChain("NVDA", any()) }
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

        coVerify(exactly = 1) { marketDataRepository.getSingleTickerOptionChain("NVDA", any()) }
    }

    @Test
    fun `active PmccLedgerSummary closed roll credits produce LEDGER_ADJUSTED basis`() = runTest {
        executionModeFlow.value = ExecutionMode.LIVE
        snapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
        ledgerSummaryFlow.value = PmccLedgerSummary(
            accountHash = "LIVE_HASH_999",
            lastSyncEpochMs = 1_500_000L,
            lastStatus = "SYNCED",
            leapsLots = emptyList(),
            shortCycles = emptyList(),
            rollLinks = emptyList(),
            closedRollCreditsByLongSymbol = mapOf(leaps165.symbol to 6.50),
            seededPreHistorySymbols = emptySet()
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
        snapshotFlow.value = buildNvdaSnapshot(ExecutionMode.SHADOW, "SHADOW_PAPER")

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
        coEvery { marketDataRepository.getSingleTickerOptionChain("NVDA", any()) } returnsMany listOf(
            Result.failure(RuntimeException("offline in shadow")),
            Result.failure(RuntimeException("live fetch error"))
        )
        val demoChain = OptionChainParser(BlackScholesEngine()).parse(buildNvdaChainDto(), fetchedAtEpochMs = 1_000L)
        every { demoOptionChainProvider.buildDemoData("NVDA", any(), any()) } returns com.schwabquant.app.data.repository.DemoSymbolData(
            chain = demoChain,
            volRank = mockk(relaxed = true),
            sma50 = 140.0
        )

        val vm = createViewModel().apply {
            nowProvider = { 10_000L }
        }
        backgroundScope.launch(mainDispatcher) { vm.uiState.collect {} }
        advanceUntilIdle()

        // 1. In SHADOW mode, failure falls back to demoOptionChainProvider and caches under SHADOW
        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()
        assertTrue(vm.uiState.value.shortCallFinderState?.result?.candidates?.isNotEmpty() == true)

        // 2. Flip to LIVE within 10s (< 60s TTL) -> must NOT serve Shadow demo cache, must attempt live fetch & fail closed
        executionModeFlow.value = ExecutionMode.LIVE
        selectedSourceFlow.value = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        snapshotFlow.value = buildNvdaSnapshot(ExecutionMode.LIVE, "LIVE_HASH_999")
        vm.nowProvider = { 20_000L }
        advanceUntilIdle()

        vm.openOptimalShortCallFinder(leaps85)
        advanceUntilIdle()

        val liveSheet = vm.uiState.value.shortCallFinderState
        assertNotNull(liveSheet)
        assertNull(liveSheet!!.result)
        assertEquals("live fetch error", liveSheet.errorMessage)
        coVerify(exactly = 2) { marketDataRepository.getSingleTickerOptionChain("NVDA", any()) }
    }

    private fun createViewModel(): DashboardViewModel {
        val bs = BlackScholesEngine()
        return DashboardViewModel(
            preferences = preferences,
            portfolioRepository = portfolioRepository,
            orderRepository = orderRepository,
            pmccLedgerRepository = pmccLedgerRepository,
            marketDataRepository = marketDataRepository,
            optionChainParser = OptionChainParser(bs),
            demoOptionChainProvider = demoOptionChainProvider,
            evaluateOptimalShortCallsUseCase = evaluateOptimalShortCallsUseCase,
            pmccShortCallHandoffFormatter = PmccShortCallHandoffFormatter(),
            betaWeightingCalculator = BetaWeightingCalculator(bs),
            portfolioStressCalculator = PortfolioStressCalculator(bs),
            validatePmccStructureUseCase = ValidatePmccStructureUseCase(),
            trackWashSalesUseCase = trackWashSalesUseCase,
            evaluateExDivRadarUseCase = EvaluateExDivRadarUseCase(),
            generatePortfolioAdviceUseCase = GeneratePortfolioAdviceUseCase(),
            geminiHandoffManager = geminiHandoffManager,
            regimeStateHolder = RegimeStateHolder(),
            stagedOrderHolder = stagedOrderHolder
        )
    }

    private fun buildNvdaSnapshot(
        mode: ExecutionMode,
        accountHash: String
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
            legs = listOf(pos85, pos165)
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
            positions = listOf(pos85, pos165),
            groups = listOf(group),
            aggregatedGreeks = AggregatedGreeks(),
            spySpot = 590.0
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
