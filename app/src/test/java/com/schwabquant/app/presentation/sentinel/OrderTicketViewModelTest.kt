package com.schwabquant.app.presentation.sentinel

import androidx.fragment.app.FragmentActivity
import com.schwabquant.app.core.security.BiometricAuthResult
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.QuoteDetailDto
import com.schwabquant.app.data.remote.dto.QuoteEntryDto
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AggregatedGreeks
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderSubmissionResult
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.ReplaceOrderOutcome
import com.schwabquant.app.domain.model.RiskRuleCode
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.EvaluatePreTradeRisksUseCase
import com.schwabquant.app.domain.usecase.MidPriceWalkUpController
import com.schwabquant.app.domain.usecase.OrderSubmissionCoordinator
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class OrderTicketViewModelTest {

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
    fun `C-4 re-price ticket locks out Walk-Up and routes biometric swipe through replaceOrder first`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
                underlyingSymbol = "AAPL",
                orderType = OrderType.LIMIT,
                session = TradingSession.SEAMLESS,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("210.00"),
                legs = listOf(
                    OrderLeg(
                        symbol = "AAPL",
                        category = AssetCategory.EQUITY,
                        side = OrderSide.SELL,
                        quantity = 2,
                        underlyingSymbol = "AAPL",
                        estimatedUnitPrice = BigDecimal("210.00")
                    )
                ),
                replacePriorOrderId = "ORD-PRIOR-99"
            )
        )
        advanceUntilIdle()

        assertEquals("ORD-PRIOR-99", harness.viewModel.uiState.value.replacePriorOrderId)

        // Attempt to turn on Walk-Up while replacePriorOrderId is active -> must stay disabled
        harness.viewModel.setWalkUpEnabled(true)
        assertFalse(harness.viewModel.uiState.value.walkUpEnabled)

        coEvery {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "ORD-PRIOR-99",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = any()
            )
        } returns Result.success(
            ReplaceOrderOutcome.Replaced(
                OrderSubmissionResult(
                    orderId = "ORD-NEW-100",
                    executionMode = ExecutionMode.SHADOW,
                    status = "WORKING",
                    message = "Replaced",
                    submittedAtEpochMs = 1_000L
                )
            )
        )

        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        harness.viewModel.onBiometricSwipeCompleted(null)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "ORD-PRIOR-99",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = false
            )
        }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `C-1 Guard 1 Live review fails closed when vault returns SHADOW_PAPER, SHADOW, or null and seals LiveBrokerage when valid`() = runTest(mainDispatcher) {
        val activity = mockk<FragmentActivity>(relaxed = true)

        for (badHash in listOf("SHADOW_PAPER", "SHADOW", "  shadow  ", null)) {
            val harness = createHarness(isLive = true, vaultAccountHash = badHash)
            val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

            harness.livePortfolioFlow.value = healthyLiveSnapshot()
            every { harness.biometricGate.canAuthenticate() } returns true
            coEvery { harness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded

            harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
            advanceUntilIdle()

            harness.viewModel.reviewAndSubmit()
            advanceUntilIdle()
            assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
            assertEquals(null, harness.viewModel.uiState.value.pendingRiskAssessment)
            assertTrue(harness.viewModel.uiState.value.globalMessage.orEmpty().contains("Live Mode blocked", ignoreCase = true))

            harness.viewModel.onBiometricSwipeCompleted(activity)
            advanceUntilIdle()
            coVerify(exactly = 0) { harness.biometricGate.authenticate(any(), any(), any()) }
            coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
            collectJob.cancel()
        }

        // Valid live brokerage hash seals LiveBrokerage and submits cleanly
        val liveHarness = createHarness(isLive = true, vaultAccountHash = "LIVE_HASH_VALID")
        val collectJob = backgroundScope.launch { liveHarness.viewModel.uiState.collect {} }
        liveHarness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { liveHarness.biometricGate.canAuthenticate() } returns true
        coEvery { liveHarness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded

        val ticketSlot = slot<OrderTicket>()
        coEvery {
            liveHarness.orderRepository.submitOrder(
                ticket = capture(ticketSlot),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                simulateImmediateMidFill = any()
            )
        } returns Result.success(
            OrderSubmissionResult(
                orderId = "LIVE-1",
                executionMode = ExecutionMode.LIVE,
                status = "WORKING",
                message = "Submitted",
                submittedAtEpochMs = 1_000L
            )
        )

        liveHarness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        advanceUntilIdle()
        liveHarness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (liveHarness.viewModel.uiState.value.pendingRiskAssessment != null) {
            liveHarness.viewModel.acknowledgeRisksAndContinue()
        }
        liveHarness.viewModel.onBiometricSwipeCompleted(activity)
        advanceUntilIdle()

        assertEquals(ExecutionMode.LIVE, ticketSlot.captured.executionMode)
        assertEquals("LIVE_HASH_VALID", ticketSlot.captured.accountHash)
        collectJob.cancel()
    }

    @Test
    fun `H-2 Guard 5 bidirectional SINGLE_EQUITY and SINGLE_OPTION switching plus MARKET DAY lock and trimming`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "  brk.b ", spotPrice = 445.0)
        advanceUntilIdle()

        assertEquals("BRK.B", harness.viewModel.uiState.value.underlyingSymbol)
        assertEquals(OrderSide.SELL, harness.viewModel.uiState.value.legs.single().side)

        // EQUITY -> OPTION
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_OPTION)
        val optionState = harness.viewModel.uiState.value
        assertEquals(AssetCategory.OPTION, optionState.legs.single().category)
        assertEquals(OrderSide.SELL_TO_OPEN, optionState.legs.single().side)
        assertEquals("", optionState.legs.single().symbol)
        assertEquals("BRK.B", optionState.legs.single().underlyingSymbol)

        harness.viewModel.updateSingleOptionOccSymbol("BRK/B 260619C00450000")

        // OPTION -> EQUITY
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        val equityState = harness.viewModel.uiState.value
        assertEquals(AssetCategory.EQUITY, equityState.legs.single().category)
        assertEquals("BRK.B", equityState.legs.single().symbol)
        assertEquals(OrderSide.SELL, equityState.legs.single().side)

        // GTC + MARKET must force DAY
        harness.viewModel.updateSession(TradingSession.NORMAL)
        harness.viewModel.updateDuration(OrderDuration.GOOD_TILL_CANCEL)
        assertEquals(OrderDuration.GOOD_TILL_CANCEL, harness.viewModel.uiState.value.duration)

        harness.viewModel.updateOrderType(OrderType.MARKET)
        assertEquals(OrderDuration.DAY, harness.viewModel.uiState.value.duration)
        collectJob.cancel()
    }

    @Test
    fun `M-4 Live reviewAndSubmit auto-refreshes null portfolio and emits PORTFOLIO_TELEMETRY_UNAVAILABLE warning on failure`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = true)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.livePortfolioFlow.value = null
        coEvery { harness.portfolioRepository.refreshLivePortfolio(null) } returns
            Result.failure(IllegalStateException("503 Service Unavailable"))

        harness.stagedOrderHolder.stageBlankOrder(symbol = "QQQ", spotPrice = 480.0)
        advanceUntilIdle()

        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()

        coVerify(exactly = 1) { harness.portfolioRepository.refreshLivePortfolio(null) }
        val assessment = harness.viewModel.uiState.value.pendingRiskAssessment
        assertTrue(assessment?.warnings?.any { it.code == RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE } == true)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        collectJob.cancel()
    }

    @Test
    fun `H-2 H-3 rejects blank or non-positive price and forwards allowTerminalOrPartialReprice for escalated reprice`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        advanceUntilIdle()

        harness.viewModel.updateLimitPrice("")
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertTrue(harness.viewModel.uiState.value.globalMessage?.contains("positive limit price", ignoreCase = true) == true)
        harness.viewModel.consumeGlobalMessage()

        harness.viewModel.updateLimitPrice("268.00")
        harness.viewModel.setWalkUpEnabled(true)
        harness.viewModel.updateWalkUpCeiling("0.00")
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertTrue(harness.viewModel.uiState.value.globalMessage?.contains("ceiling", ignoreCase = true) == true)

        // Escalated Sentinel reprice must forward allowTerminalOrPartialReprice = true
        coEvery {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "ORD-ESC-55",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = true
            )
        } returns Result.success(
            ReplaceOrderOutcome.Replaced(
                OrderSubmissionResult(
                    orderId = "ORD-ESC-56",
                    executionMode = ExecutionMode.SHADOW,
                    status = "WORKING",
                    message = "Replaced",
                    submittedAtEpochMs = 2_000L
                )
            )
        )

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
                underlyingSymbol = "GOOG",
                orderType = OrderType.LIMIT,
                session = TradingSession.SEAMLESS,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("265.00"),
                legs = listOf(OrderLeg("GOOG", AssetCategory.EQUITY, OrderSide.SELL, 5)),
                replacePriorOrderId = "ORD-ESC-55",
                isEscalatedReprice = true
            )
        )
        advanceUntilIdle()
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        harness.viewModel.onBiometricSwipeCompleted(null)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "ORD-ESC-55",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = true
            )
        }
        collectJob.cancel()
    }

    @Test
    fun `M-2 switching away from OCO_BRACKET to option, spread, or equity categories resets duration to DAY`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        advanceUntilIdle()

        // Selecting OCO_BRACKET sets GOOD_TILL_CANCEL
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.OCO_BRACKET)
        assertEquals(OrderDuration.GOOD_TILL_CANCEL, harness.viewModel.uiState.value.duration)

        // Switching from OCO_BRACKET -> every option/spread category and SINGLE_EQUITY resets duration to DAY
        listOf(
            OrderStrategyCategory.SINGLE_OPTION,
            OrderStrategyCategory.VERTICAL,
            OrderStrategyCategory.DIAGONAL,
            OrderStrategyCategory.CALENDAR,
            OrderStrategyCategory.IRON_CONDOR
        ).forEach { cat ->
            harness.viewModel.selectStrategyCategory(OrderStrategyCategory.OCO_BRACKET)
            assertEquals(OrderDuration.GOOD_TILL_CANCEL, harness.viewModel.uiState.value.duration)
            harness.viewModel.selectStrategyCategory(cat)
            assertEquals(OrderDuration.DAY, harness.viewModel.uiState.value.duration, "Switching OCO -> $cat must reset duration to DAY")
        }

        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.OCO_BRACKET)
        assertEquals(OrderDuration.GOOD_TILL_CANCEL, harness.viewModel.uiState.value.duration)
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        assertEquals(OrderDuration.DAY, harness.viewModel.uiState.value.duration, "Switching OCO -> SINGLE_EQUITY must reset duration to DAY")

        // Even starting with GTC on SINGLE_EQUITY, switching to SINGLE_OPTION/VERTICAL/DIAGONAL resets to DAY
        harness.viewModel.updateSession(TradingSession.NORMAL)
        harness.viewModel.updateDuration(OrderDuration.GOOD_TILL_CANCEL)
        assertEquals(OrderDuration.GOOD_TILL_CANCEL, harness.viewModel.uiState.value.duration)
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_OPTION)
        assertEquals(OrderDuration.DAY, harness.viewModel.uiState.value.duration)

        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-2 mutating ticket while reviewAndSubmit is suspended discards stale review and blocks biometric swipe`() = runTest {
        val refreshGate = kotlinx.coroutines.CompletableDeferred<Result<PortfolioSnapshot>>()
        val harness = createHarness(isLive = true)
        io.mockk.coEvery { harness.portfolioRepository.refreshLivePortfolio(any()) } coAnswers { refreshGate.await() }
        val collectJob = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            harness.viewModel.uiState.collect {}
        }

        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        harness.viewModel.updateQuantity("5")
        harness.viewModel.updateLimitPrice("270.00")
        testScheduler.runCurrent()

        // Start async reviewAndSubmit; it suspends on refreshLivePortfolio
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()

        // User mutates quantity mid-flight -> increments draftRevision & invalidates in-flight review
        harness.viewModel.updateQuantity("100")
        testScheduler.runCurrent()

        refreshGate.complete(Result.success(healthyLiveSnapshot()))
        testScheduler.runCurrent()

        val staleState = harness.viewModel.uiState.value
        assertEquals("100", staleState.quantityInput)
        assertFalse(staleState.readyForBiometricSwipe, "Stale risk review must never arm biometric swipe")
        org.junit.jupiter.api.Assertions.assertNull(staleState.pendingRiskAssessment)

        // Calling acknowledgeRisksAndContinue or swipe completed on stale state must warn & submit nothing
        harness.viewModel.acknowledgeRisksAndContinue()
        testScheduler.runCurrent()
        org.junit.jupiter.api.Assertions.assertNotNull(harness.viewModel.uiState.value.globalMessage)
        harness.viewModel.onBiometricSwipeCompleted(null)
        testScheduler.runCurrent()
        io.mockk.coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }

        // Now perform a clean un-interrupted review, then mutate limit price AFTER review armed biometric swipe
        io.mockk.coEvery { harness.portfolioRepository.refreshLivePortfolio(any()) } returns Result.success(healthyLiveSnapshot())
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
            testScheduler.runCurrent()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        harness.viewModel.updateLimitPrice("275.00")
        testScheduler.runCurrent()
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe, "Post-review edit must disarm biometric swipe")
        harness.viewModel.onBiometricSwipeCompleted(null)
        testScheduler.runCurrent()
        io.mockk.coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }

        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-2 rejects scientific notation DoS price input on reviewAndSubmit`() = runTest {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            harness.viewModel.uiState.collect {}
        }

        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        harness.viewModel.updateQuantity("1")
        harness.viewModel.updateLimitPrice("1e1000000")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()

        val state = harness.viewModel.uiState.value
        assertFalse(state.readyForBiometricSwipe)
        org.junit.jupiter.api.Assertions.assertNull(state.pendingRiskAssessment)
        org.junit.jupiter.api.Assertions.assertNotNull(state.globalMessage)
        io.mockk.coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }

        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-1 structural ticket edits clear replacePriorOrderId and isEscalatedReprice while keeping Walk-Up available`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        coEvery {
            harness.orderRepository.submitOrder(any(), risksAcknowledged = true, any(), any())
        } returns Result.success(
            OrderSubmissionResult(
                orderId = "SHADOW-FRESH-1",
                executionMode = ExecutionMode.SHADOW,
                status = "FILLED",
                message = "Filled",
                submittedAtEpochMs = 1_000L
            )
        )

        fun stagePriorReprice() {
            harness.stagedOrderHolder.stageDraft(
                OrderDraft(
                    strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
                    underlyingSymbol = "GOOG",
                    orderType = OrderType.LIMIT,
                    session = TradingSession.SEAMLESS,
                    duration = OrderDuration.DAY,
                    limitPrice = BigDecimal("268.00"),
                    legs = listOf(OrderLeg("GOOG", AssetCategory.EQUITY, OrderSide.SELL, 5)),
                    replacePriorOrderId = "SHADOW-OLD-77",
                    isEscalatedReprice = true
                )
            )
            advanceUntilIdle()
        }

        // 1. Editing underlying symbol clears replace metadata and unlocks Walk-Up
        stagePriorReprice()
        assertEquals("SHADOW-OLD-77", harness.viewModel.uiState.value.replacePriorOrderId)
        assertTrue(harness.viewModel.uiState.value.isEscalatedReprice)
        harness.viewModel.updateUnderlyingSymbol("AAPL")
        org.junit.jupiter.api.Assertions.assertNull(harness.viewModel.uiState.value.replacePriorOrderId)
        assertFalse(harness.viewModel.uiState.value.isEscalatedReprice)
        harness.viewModel.setWalkUpEnabled(true)
        assertTrue(harness.viewModel.uiState.value.walkUpEnabled)

        // 2. Switching side clears replace metadata
        stagePriorReprice()
        harness.viewModel.selectSingleLegSide(OrderSide.BUY)
        org.junit.jupiter.api.Assertions.assertNull(harness.viewModel.uiState.value.replacePriorOrderId)
        assertFalse(harness.viewModel.uiState.value.isEscalatedReprice)

        // 3. Switching strategy category + setting OCC symbol clears replace metadata & routes as fresh submitOrder
        stagePriorReprice()
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_OPTION)
        org.junit.jupiter.api.Assertions.assertNull(harness.viewModel.uiState.value.replacePriorOrderId)
        assertFalse(harness.viewModel.uiState.value.isEscalatedReprice)

        // 4. Editing OCC option symbol on a staged option reprice clears replace metadata
        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
                underlyingSymbol = "GOOG",
                orderType = OrderType.LIMIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("4.20"),
                legs = listOf(OrderLeg("GOOG  261218C00270000", AssetCategory.OPTION, OrderSide.SELL_TO_CLOSE, 2)),
                replacePriorOrderId = "SHADOW-OPT-88",
                isEscalatedReprice = true
            )
        )
        advanceUntilIdle()
        assertEquals("SHADOW-OPT-88", harness.viewModel.uiState.value.replacePriorOrderId)
        harness.viewModel.updateSingleOptionOccSymbol("GOOG  270115C00275000")
        org.junit.jupiter.api.Assertions.assertNull(harness.viewModel.uiState.value.replacePriorOrderId)
        assertFalse(harness.viewModel.uiState.value.isEscalatedReprice)

        stagePriorReprice()
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        harness.viewModel.updateUnderlyingSymbol("SPY")
        harness.viewModel.updateLimitPrice("580.00")
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        harness.viewModel.onBiometricSwipeCompleted(null)
        advanceUntilIdle()

        coVerify(exactly = 0) { harness.orderRepository.replaceOrder(any(), any(), any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) { harness.orderRepository.submitOrder(any(), risksAcknowledged = true, any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-2 executionMode flip invalidates review and concurrent double-swipe submits only once`() = runTest {
        val harness = createHarness(isLive = true)
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        val authGate = kotlinx.coroutines.CompletableDeferred<BiometricAuthResult>()
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } coAnswers { authGate.await() }
        coEvery {
            harness.orderRepository.submitOrder(any(), risksAcknowledged = true, any(), any())
        } returns Result.success(
            OrderSubmissionResult(
                orderId = "LIVE-ONCE-1",
                executionMode = ExecutionMode.LIVE,
                status = "SUBMITTED",
                message = "Submitted",
                submittedAtEpochMs = 1_000L
            )
        )

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        harness.viewModel.updateLimitPrice("550.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        // Flip execution mode -> review must be disarmed immediately
        harness.isLiveFlow.value = false
        harness.modeFlow.value = ExecutionMode.SHADOW
        testScheduler.runCurrent()
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        coVerify(exactly = 0) { harness.biometricGate.authenticate(any(), any(), any()) }

        // Flip back to LIVE, re-review cleanly, and fire two back-to-back swipes while BiometricPrompt is in flight
        harness.isLiveFlow.value = true
        harness.modeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        harness.viewModel.onBiometricSwipeCompleted(activity)
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()

        coVerify(exactly = 1) { harness.biometricGate.authenticate(any(), any(), any()) }
        authGate.complete(BiometricAuthResult.Succeeded)
        testScheduler.runCurrent()

        coVerify(exactly = 1) { harness.orderRepository.submitOrder(any(), risksAcknowledged = true, any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-2 mode flip during BiometricPrompt aborts live submission fail-closed`() = runTest {
        val harness = createHarness(isLive = true)
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        val authGate = kotlinx.coroutines.CompletableDeferred<BiometricAuthResult>()
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } coAnswers { authGate.await() }

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        harness.viewModel.updateLimitPrice("550.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }

        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()

        // Flip mode while biometric sheet is open
        harness.isLiveFlow.value = false
        harness.modeFlow.value = ExecutionMode.SHADOW
        authGate.complete(BiometricAuthResult.Succeeded)
        testScheduler.runCurrent()

        assertFalse(harness.viewModel.uiState.value.isSubmitting)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-6 rejects inverted or equal OCO bracket prices pre-review`() = runTest {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.OCO_BRACKET)
        harness.viewModel.updateOcoTakeProfit("255.00")
        harness.viewModel.updateOcoStopPrice("260.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()

        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertTrue(harness.viewModel.uiState.value.globalMessage?.contains("strictly greater", ignoreCase = true) == true)
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `V1-8-2 switching between option and equity clears stale quote and BPR`() = runTest {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
                underlyingSymbol = "GOOG",
                orderType = OrderType.LIMIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("2.50"),
                legs = listOf(
                    OrderLeg(
                        symbol = "GOOG  261218C00280000",
                        category = AssetCategory.OPTION,
                        side = OrderSide.SELL_TO_OPEN,
                        quantity = 1,
                        underlyingSymbol = "GOOG",
                        estimatedUnitPrice = BigDecimal("2.50")
                    )
                ),
                estimatedBid = 2.40,
                estimatedMid = 2.50,
                estimatedAsk = 2.60,
                estimatedBpr = 250.0,
                sourceLabel = "Test Option Draft"
            )
        )
        testScheduler.runCurrent()

        assertEquals(2.40, harness.viewModel.uiState.value.quoteBid)
        assertEquals(2.50, harness.viewModel.uiState.value.quoteMid)
        assertEquals(2.60, harness.viewModel.uiState.value.quoteAsk)
        assertEquals(250.0, harness.viewModel.uiState.value.estimatedBpr)

        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        testScheduler.runCurrent()

        val afterSwitch = harness.viewModel.uiState.value
        assertEquals(OrderStrategyCategory.SINGLE_EQUITY, afterSwitch.strategyCategory)
        assertEquals(null, afterSwitch.quoteBid)
        assertEquals(null, afterSwitch.quoteMid)
        assertEquals(null, afterSwitch.quoteAsk)
        assertEquals(null, afterSwitch.estimatedBpr)
        collectJob.cancel()
    }

    @Test
    fun `V1-9-1 HIGH-2 switching zero negative or overflow limitPrice to MARKET or OCO scrubs draft and keeps risk outlay math`() = runTest {
        val harness = createHarness(isLive = true)
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded
        val capturedTicket = slot<OrderTicket>()
        coEvery {
            harness.orderRepository.submitOrder(
                ticket = capture(capturedTicket),
                risksAcknowledged = any(),
                overriddenRiskCodes = any(),
                simulateImmediateMidFill = any()
            )
        } returns Result.success(
            OrderSubmissionResult(
                orderId = "LIVE_OK",
                executionMode = ExecutionMode.LIVE,
                status = "WORKING",
                message = "OK",
                submittedAtEpochMs = 1_000L
            )
        )

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        // 1. Zero limitPrice + switch to MARKET must drop limitPrice=null and still fire risk warnings from estimatedMid ($550 x 100 = $55k)
        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        harness.viewModel.selectSingleLegSide(OrderSide.BUY)
        harness.viewModel.updateQuantity("100")
        harness.viewModel.updateLimitPrice("0.00")
        harness.viewModel.updateOrderType(OrderType.MARKET)
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()

        val warnings = harness.viewModel.uiState.value.pendingRiskAssessment?.warnings.orEmpty().map { it.code }.toSet()
        assertTrue(RiskRuleCode.MARGIN_BORROW_WARNING in warnings)
        assertTrue(RiskRuleCode.CONCENTRATION_BREACH in warnings)
        assertTrue(RiskRuleCode.LOW_CASH_RESERVE in warnings)

        harness.viewModel.acknowledgeRisksAndContinue()
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        assertEquals(null, capturedTicket.captured.limitPrice)

        // 2. Scientific notation DoS ("1e1000000") + switch to MARKET or OCO_BRACKET must never throw/hang
        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        harness.viewModel.updateLimitPrice("1e1000000")
        harness.viewModel.updateOrderType(OrderType.MARKET)
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe || harness.viewModel.uiState.value.pendingRiskAssessment != null)

        harness.viewModel.updateLimitPrice("1e1000000")
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.OCO_BRACKET)
        harness.viewModel.updateOcoTakeProfit("600.00")
        harness.viewModel.updateOcoStopPrice("500.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe || harness.viewModel.uiState.value.pendingRiskAssessment != null)

        // 3. Negative input "-10" then switching to MARKET must yield empty limitPriceInput and null limitPrice
        harness.viewModel.selectStrategyCategory(OrderStrategyCategory.SINGLE_EQUITY)
        harness.viewModel.updateLimitPrice("-10")
        harness.viewModel.updateOrderType(OrderType.MARKET)
        assertEquals("", harness.viewModel.uiState.value.limitPriceInput)

        collectJob.cancel()
    }

    private data class Harness(
        val viewModel: OrderTicketViewModel,
        val stagedOrderHolder: StagedOrderHolder,
        val orderRepository: OrderRepository,
        val portfolioRepository: PortfolioRepository,
        val marketDataRepository: MarketDataRepository,
        val biometricGate: BiometricGate,
        val walkUpController: MidPriceWalkUpController,
        val sentinelRepository: SentinelRepository,
        val livePortfolioFlow: MutableStateFlow<PortfolioSnapshot?>,
        val isLiveFlow: MutableStateFlow<Boolean>,
        val modeFlow: MutableStateFlow<ExecutionMode>
    )

    private fun createHarness(
        isLive: Boolean,
        vaultAccountHash: String? = "LIVE_HASH_1",
        accessToken: String? = null,
        walkUpControllerOverride: MidPriceWalkUpController? = null
    ): Harness {
        val stagedOrderHolder = StagedOrderHolder()
        val isLiveFlow = MutableStateFlow(isLive)
        val modeFlow = MutableStateFlow(if (isLive) ExecutionMode.LIVE else ExecutionMode.SHADOW)
        val livePortfolioFlow = MutableStateFlow<PortfolioSnapshot?>(null)
        val shadowPortfolioFlow = MutableStateFlow<PortfolioSnapshot?>(null)

        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { isLiveMode } returns isLiveFlow
            every { executionMode } returns modeFlow
        }
        val portfolioRepository = mockk<PortfolioRepository>(relaxed = true) {
            every { observePortfolioSnapshot(PortfolioDataSource.LIVE_SCHWAB_READ_ONLY) } returns livePortfolioFlow
            every { observePortfolioSnapshot(PortfolioDataSource.SHADOW_PAPER_LEDGER) } returns shadowPortfolioFlow
            coEvery { refreshShadowPortfolio() } returns Result.success(healthyLiveSnapshot())
        }
        val marketDataRepository = mockk<MarketDataRepository>(relaxed = true)
        val orderRepository = mockk<OrderRepository>(relaxed = true)
        val biometricGate = mockk<BiometricGate>(relaxed = true) {
            every { canAuthenticate() } returns false
        }
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            every { getAccessToken() } returns accessToken
            every { getPrimaryAccountHash() } returns vaultAccountHash
        }
        val evaluatePreTradeRisksUseCase = EvaluatePreTradeRisksUseCase()
        val walkUpController = walkUpControllerOverride ?: MidPriceWalkUpController(orderRepository)
        val sentinelRepository = mockk<SentinelRepository>(relaxed = true)
        val orderSubmissionCoordinator = OrderSubmissionCoordinator(
            orderRepository = orderRepository,
            portfolioRepository = portfolioRepository,
            sentinelRepository = sentinelRepository,
            evaluatePreTradeRisksUseCase = evaluatePreTradeRisksUseCase,
            walkUpController = walkUpController
        )

        val viewModel = OrderTicketViewModel(
            stagedOrderHolder = stagedOrderHolder,
            preferences = preferences,
            portfolioRepository = portfolioRepository,
            marketDataRepository = marketDataRepository,
            biometricGate = biometricGate,
            credentialVault = credentialVault,
            walkUpController = walkUpController,
            orderSubmissionCoordinator = orderSubmissionCoordinator
        )
        return Harness(
            viewModel = viewModel,
            stagedOrderHolder = stagedOrderHolder,
            orderRepository = orderRepository,
            portfolioRepository = portfolioRepository,
            marketDataRepository = marketDataRepository,
            biometricGate = biometricGate,
            walkUpController = walkUpController,
            sentinelRepository = sentinelRepository,
            livePortfolioFlow = livePortfolioFlow,
            isLiveFlow = isLiveFlow,
            modeFlow = modeFlow
        )
    }

    private fun healthyLiveSnapshot(): PortfolioSnapshot = PortfolioSnapshot(
        dataSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
        accountSummary = AccountSummary(
            accountHash = "LIVE_HASH_1",
            maskedAccountNumber = "1234",
            executionMode = ExecutionMode.LIVE,
            netLiquidationValue = BigDecimal("100000.00"),
            cashBalance = BigDecimal("40000.00"),
            settledCash = BigDecimal("40000.00"),
            cashBufferPercent = 40.0,
            buyingPower = BigDecimal("80000.00"),
            optionBuyingPower = BigDecimal("40000.00"),
            dayPnl = BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 10.0,
            updatedAtEpochMs = 1_000L
        ),
        positions = emptyList(),
        groups = emptyList(),
        aggregatedGreeks = AggregatedGreeks(),
        spySpot = 550.0
    )

    @Test
    fun `V2-1-1 MEDIUM-1 SINGLE_OPTION SELL_TO_OPEN leaves estimatedBpr null so concentration checks strike notional`() = runTest {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
                underlyingSymbol = "NVDA",
                orderType = OrderType.LIMIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("2.50"),
                legs = listOf(
                    OrderLeg(
                        symbol = "NVDA  261218C00160000",
                        category = AssetCategory.OPTION,
                        side = OrderSide.SELL_TO_OPEN,
                        quantity = 1,
                        underlyingSymbol = "NVDA",
                        estimatedUnitPrice = BigDecimal("2.50"),
                        strike = 160.0,
                        isCall = true,
                        dte = 30
                    )
                ),
                estimatedBid = 2.40,
                estimatedMid = 2.50,
                estimatedAsk = 2.60,
                estimatedBpr = null,
                sourceLabel = "Test Short Call"
            )
        )
        testScheduler.runCurrent()

        val draft = harness.viewModel.buildCurrentDraft()
        assertEquals(null, draft.estimatedBpr)

        val smallPortfolio = healthyLiveSnapshot().copy(
            accountSummary = healthyLiveSnapshot().accountSummary.copy(
                netLiquidationValue = BigDecimal("15000.00"),
                cashBalance = BigDecimal("15000.00"),
                settledCash = BigDecimal("15000.00"),
                cashBufferPercent = 100.0
            )
        )
        val assessment = EvaluatePreTradeRisksUseCase().evaluate(draft, smallPortfolio, emptyList())
        assertTrue(
            assessment.warnings.any { it.code == RiskRuleCode.CONCENTRATION_BREACH },
            "160C x 100 ($16,000) vs $15,000 portfolio must trigger CONCENTRATION_BREACH: ${assessment.warnings}"
        )
        collectJob.cancel()
    }

    @Test
    fun `HIGH refreshQuoteContext discards stale revision and changed symbol quotes while applying matching quotes atomically`() = runTest {
        val harness = createHarness(isLive = false, accessToken = "ACCESS_TOKEN_OK")
        val googGate = CompletableDeferred<Result<Map<String, QuoteEntryDto>>>()
        val aaplQuote = QuoteEntryDto(
            symbol = "AAPL",
            quote = QuoteDetailDto(bidPrice = 220.00, askPrice = 220.20, mark = 220.10)
        )
        coEvery { harness.marketDataRepository.getQuotes(listOf("GOOG"), any()) } coAnswers { googGate.await() }
        coEvery { harness.marketDataRepository.getQuotes(listOf("AAPL"), any()) } returns Result.success(mapOf("AAPL" to aaplQuote))

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        // 1. Stage GOOG (starts suspended quote fetch), then immediately re-stage AAPL
        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        testScheduler.runCurrent()
        harness.stagedOrderHolder.stageBlankOrder(symbol = "AAPL", spotPrice = 220.0)
        testScheduler.runCurrent()

        assertEquals(220.10, harness.viewModel.uiState.value.quoteMid)

        // Complete late GOOG response -> must be discarded and never overwrite AAPL quotes
        googGate.complete(
            Result.success(
                mapOf(
                    "GOOG" to QuoteEntryDto(
                        symbol = "GOOG",
                        quote = QuoteDetailDto(bidPrice = 999.00, askPrice = 999.50, mark = 999.25)
                    )
                )
            )
        )
        testScheduler.runCurrent()
        assertEquals("AAPL", harness.viewModel.uiState.value.underlyingSymbol)
        assertEquals(220.10, harness.viewModel.uiState.value.quoteMid)

        // 2. Edit limit price while a new quote fetch is in flight -> stale revision response must be discarded
        val spyGate = CompletableDeferred<Result<Map<String, QuoteEntryDto>>>()
        coEvery { harness.marketDataRepository.getQuotes(listOf("SPY"), any()) } coAnswers { spyGate.await() }
        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        testScheduler.runCurrent()
        harness.viewModel.updateLimitPrice("551.00")
        spyGate.complete(
            Result.success(
                mapOf(
                    "SPY" to QuoteEntryDto(
                        symbol = "SPY",
                        quote = QuoteDetailDto(bidPrice = 555.00, askPrice = 555.20, mark = 555.10)
                    )
                )
            )
        )
        testScheduler.runCurrent()
        assertEquals(550.0, harness.viewModel.uiState.value.quoteMid)

        collectJob.cancel()
    }

    @Test
    fun `HIGH refreshQuoteContext changing quoteMid after review invalidates review and blocks swipe`() = runTest {
        val harness = createHarness(isLive = false, accessToken = "ACCESS_TOKEN_OK")
        val msftGate = CompletableDeferred<Result<Map<String, QuoteEntryDto>>>()
        coEvery { harness.marketDataRepository.getQuotes(listOf("MSFT"), any()) } coAnswers { msftGate.await() }

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        harness.stagedOrderHolder.stageBlankOrder(symbol = "MSFT", spotPrice = 400.0)
        testScheduler.runCurrent()

        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        // Quote fetch arrives later with a changed quoteMid -> must invalidate prior review
        msftGate.complete(
            Result.success(
                mapOf(
                    "MSFT" to QuoteEntryDto(
                        symbol = "MSFT",
                        quote = QuoteDetailDto(bidPrice = 412.00, askPrice = 412.40, mark = 412.20)
                    )
                )
            )
        )
        testScheduler.runCurrent()

        assertEquals(412.20, harness.viewModel.uiState.value.quoteMid)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)

        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM soft-gate blocks swipe while pendingRiskAssessment is active and after dismissRiskDialog`() = runTest {
        val harness = createHarness(isLive = true)
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded

        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        harness.viewModel.selectSingleLegSide(OrderSide.BUY)
        harness.viewModel.updateQuantity("100")
        harness.viewModel.updateLimitPrice("550.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()

        assertTrue(harness.viewModel.uiState.value.pendingRiskAssessment?.hasWarnings == true)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)

        // Swiping while pendingRiskAssessment is open must fail closed
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        coVerify(exactly = 0) { harness.biometricGate.authenticate(any(), any(), any()) }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }

        // Dismissing risk dialog clears reviewed state; swiping must still fail closed
        harness.viewModel.dismissRiskDialog()
        testScheduler.runCurrent()
        assertEquals(null, harness.viewModel.uiState.value.pendingRiskAssessment)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)

        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        coVerify(exactly = 0) { harness.biometricGate.authenticate(any(), any(), any()) }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM Walk-Up start clears review state and mode flip or dismissSheet cancels Walk-Up`() = runTest {
        val walkUpSpy = mockk<MidPriceWalkUpController>(relaxed = true) {
            every { state } returns MutableStateFlow(com.schwabquant.app.domain.model.WalkUpState())
        }
        val harness = createHarness(isLive = false, walkUpControllerOverride = walkUpSpy)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        val activity = mockk<FragmentActivity>(relaxed = true)

        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        harness.viewModel.selectSingleLegSide(OrderSide.BUY)
        harness.viewModel.updateLimitPrice("269.50")
        harness.viewModel.setWalkUpEnabled(true)
        harness.viewModel.updateWalkUpCeiling("271.00")
        harness.viewModel.reviewAndSubmit()
        testScheduler.runCurrent()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        // Starting Walk-Up clears readyForBiometricSwipe and lastReviewed*
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        verify(exactly = 1) {
            walkUpSpy.startWalkUp(
                scope = any(),
                initialTicket = any(),
                hardMaxCeiling = any(),
                intervalSeconds = any(),
                stepAmount = any(),
                autoStep = any(),
                overriddenRiskCodes = any(),
                onTerminalEvent = any()
            )
        }
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)

        // Immediate second swipe cannot re-trigger Walk-Up without re-review
        harness.viewModel.onBiometricSwipeCompleted(activity)
        testScheduler.runCurrent()
        verify(exactly = 1) {
            walkUpSpy.startWalkUp(any(), any(), any(), any(), any(), any(), any(), any())
        }

        // Mode flip must cancel Walk-Up
        harness.isLiveFlow.value = true
        harness.modeFlow.value = ExecutionMode.LIVE
        testScheduler.runCurrent()
        verify(exactly = 1) { walkUpSpy.cancelWalkUp(any()) }

        // dismissSheet must cancel Walk-Up
        harness.viewModel.dismissSheet()
        testScheduler.runCurrent()
        verify(exactly = 2) { walkUpSpy.cancelWalkUp(any()) }

        collectJob.cancel()
    }

    @Test
    fun `CRITICAL-1 consecutive escalated re-price reconciles sentinelRuleId to ORD-2 then transitions to TRIGGERED_FILLED`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        val ruleDraft1 = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "GOOG",
            orderType = OrderType.LIMIT,
            session = TradingSession.SEAMLESS,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("268.00"),
            legs = listOf(OrderLeg("GOOG", AssetCategory.EQUITY, OrderSide.SELL, 5)),
            replacePriorOrderId = "SHADOW-1",
            isEscalatedReprice = true,
            sentinelRuleId = 88L
        )
        coEvery {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "SHADOW-1",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = true
            )
        } returns Result.success(
            ReplaceOrderOutcome.Replaced(
                OrderSubmissionResult(
                    orderId = "SHADOW-2",
                    executionMode = ExecutionMode.SHADOW,
                    status = "WORKING",
                    message = "Replaced",
                    submittedAtEpochMs = 1_000L
                )
            )
        )

        harness.stagedOrderHolder.stageDraft(ruleDraft1)
        advanceUntilIdle()
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        harness.viewModel.onBiometricSwipeCompleted(null)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            harness.sentinelRepository.updateRuleStatusWithNote(
                ruleId = 88L,
                status = SentinelRuleStatus.UNFILLED_ESCALATED,
                note = match { it.contains("SHADOW-2") },
                lastSubmittedOrderId = "SHADOW-2"
            )
        }

        // Second re-price targets SHADOW-2 (never SHADOW-1) and marks TRIGGERED_FILLED when filled
        coEvery {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "SHADOW-2",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = true
            )
        } returns Result.success(
            ReplaceOrderOutcome.Replaced(
                OrderSubmissionResult(
                    orderId = "SHADOW-3",
                    executionMode = ExecutionMode.SHADOW,
                    status = "FILLED",
                    message = "Filled",
                    submittedAtEpochMs = 2_000L
                )
            )
        )

        harness.stagedOrderHolder.stageDraft(ruleDraft1.copy(replacePriorOrderId = "SHADOW-2", limitPrice = BigDecimal("267.00")))
        advanceUntilIdle()
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        harness.viewModel.onBiometricSwipeCompleted(null)
        advanceUntilIdle()

        coVerify(exactly = 1) {
            harness.orderRepository.replaceOrder(
                accountHash = "SHADOW_PAPER",
                oldOrderId = "SHADOW-2",
                replacementTicket = any(),
                risksAcknowledged = true,
                overriddenRiskCodes = any(),
                cancelToReplaceDelayMs = any(),
                allowTerminalOrPartialReprice = true
            )
        }
        coVerify(exactly = 1) {
            harness.sentinelRepository.updateRuleStatusWithNote(
                ruleId = 88L,
                status = SentinelRuleStatus.TRIGGERED_FILLED,
                note = any(),
                lastSubmittedOrderId = "SHADOW-3"
            )
        }
        collectJob.cancel()
    }

    @Test
    fun `HIGH-1 escalated reprice with null replacePriorOrderId fails closed when live working order exists`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = true)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded

        coEvery { harness.orderRepository.getWorkingOrders(forceRefresh = true) } returns Result.success(
            listOf(
                WorkingOrder(
                    orderId = "LIVE-999",
                    executionMode = ExecutionMode.LIVE,
                    symbol = "SPY",
                    underlyingSymbol = "SPY",
                    strategyType = "SINGLE",
                    orderType = "LIMIT",
                    session = "SEAMLESS",
                    duration = "DAY",
                    status = "WORKING",
                    limitPrice = "548.00",
                    stopPrice = null,
                    fillPrice = null,
                    quantity = 10,
                    legsSummary = "SELL 10x SPY",
                    submittedAtEpochMs = 1_000L,
                    filledAtEpochMs = null,
                    assetType = "EQUITY",
                    legSymbols = setOf("SPY"),
                    hasOptionLegs = false,
                    hasEquityLegs = true
                )
            )
        )

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
                underlyingSymbol = "SPY",
                orderType = OrderType.LIMIT,
                session = TradingSession.SEAMLESS,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("547.00"),
                legs = listOf(OrderLeg("SPY", AssetCategory.EQUITY, OrderSide.SELL, 10)),
                replacePriorOrderId = null,
                isEscalatedReprice = true,
                sentinelRuleId = 91L
            )
        )
        advanceUntilIdle()

        val activity = mockk<FragmentActivity>(relaxed = true)
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        harness.viewModel.onBiometricSwipeCompleted(activity)
        advanceUntilIdle()

        coVerify(exactly = 1) { harness.orderRepository.getWorkingOrders(forceRefresh = true) }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        assertTrue(harness.viewModel.uiState.value.globalMessage.orEmpty().contains("LIVE-999"))
        collectJob.cancel()
    }

    @Test
    fun `MEDIUM-2 validateOrderPrices rejects Walk-Up BUY below limit and SELL above limit`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = false)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }

        // BUY with hardMaxCeiling < limitPrice -> rejected before review
        harness.stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
        advanceUntilIdle()
        harness.viewModel.selectSingleLegSide(OrderSide.BUY)
        harness.viewModel.updateLimitPrice("270.00")
        harness.viewModel.setWalkUpEnabled(true)
        harness.viewModel.updateWalkUpCeiling("269.00")
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()

        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertTrue(harness.viewModel.uiState.value.globalMessage.orEmpty().contains(">="))

        // SELL with hardMinFloor > limitPrice -> rejected before review
        harness.viewModel.consumeGlobalMessage()
        harness.viewModel.selectSingleLegSide(OrderSide.SELL)
        harness.viewModel.updateLimitPrice("270.00")
        harness.viewModel.setWalkUpEnabled(true)
        harness.viewModel.updateWalkUpCeiling("271.00")
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()

        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertTrue(harness.viewModel.uiState.value.globalMessage.orEmpty().contains("<="))
        collectJob.cancel()
    }

    @Test
    fun `Phase 3 sealed review aborts submission on mode flip mid-biometric and double-swipe invokes submitOrder once`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = true)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.livePortfolioFlow.value = healthyLiveSnapshot()

        val bioGate1 = CompletableDeferred<BiometricAuthResult>()
        every { harness.biometricGate.canAuthenticate() } returns true
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } coAnswers { bioGate1.await() }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        advanceUntilIdle()
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        assertTrue(harness.viewModel.uiState.value.readyForBiometricSwipe)

        val activity = mockk<FragmentActivity>(relaxed = true)
        harness.viewModel.onBiometricSwipeCompleted(activity)
        // Double-swipe while first is suspended in biometric prompt must be ignored
        assertTrue(harness.viewModel.uiState.value.isSubmitting)
        harness.viewModel.onBiometricSwipeCompleted(activity)

        // Flip mode LIVE -> SHADOW while biometric prompt is open
        harness.isLiveFlow.value = false
        harness.modeFlow.value = ExecutionMode.SHADOW
        bioGate1.complete(BiometricAuthResult.Succeeded)
        advanceUntilIdle()

        assertFalse(harness.viewModel.uiState.value.isSubmitting)
        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        coVerify(exactly = 1) { harness.biometricGate.authenticate(any(), any(), any()) }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        collectJob.cancel()
    }

    @Test
    fun `Phase 3 edit during suspended beginReview discards stale review and leaves swipe locked`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = true)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.livePortfolioFlow.value = null

        val refreshGate = CompletableDeferred<Result<PortfolioSnapshot>>()
        coEvery { harness.portfolioRepository.refreshLivePortfolio(null) } coAnswers { refreshGate.await() }

        harness.stagedOrderHolder.stageBlankOrder(symbol = "SPY", spotPrice = 550.0)
        advanceUntilIdle()
        harness.viewModel.reviewAndSubmit()
        // Edit limit price while M-4 portfolio refresh is suspended
        harness.viewModel.updateLimitPrice("549.00")
        refreshGate.complete(Result.success(healthyLiveSnapshot()))
        advanceUntilIdle()

        assertFalse(harness.viewModel.uiState.value.readyForBiometricSwipe)
        assertEquals(null, harness.viewModel.uiState.value.pendingRiskAssessment)
        collectJob.cancel()
    }

    @Test
    fun `Phase 3 escalated multi-leg option reprice with null replacePriorOrderId blocks on conflicting working option leg`() = runTest(mainDispatcher) {
        val harness = createHarness(isLive = true)
        val collectJob = backgroundScope.launch { harness.viewModel.uiState.collect {} }
        harness.livePortfolioFlow.value = healthyLiveSnapshot()
        every { harness.biometricGate.canAuthenticate() } returns true
        coEvery { harness.biometricGate.authenticate(any(), any(), any()) } returns BiometricAuthResult.Succeeded

        val shortCallOcc = "NVDA  260619C00160000"
        val longCallOcc = "NVDA  270115C00120000"

        coEvery { harness.orderRepository.getWorkingOrders(forceRefresh = true) } returns Result.success(
            listOf(
                WorkingOrder(
                    orderId = "LIVE-DIAG-77",
                    executionMode = ExecutionMode.LIVE,
                    symbol = shortCallOcc,
                    underlyingSymbol = "NVDA",
                    strategyType = "DIAGONAL",
                    orderType = "NET_DEBIT",
                    session = "NORMAL",
                    duration = "DAY",
                    status = "WORKING",
                    limitPrice = "25.00",
                    stopPrice = null,
                    fillPrice = null,
                    quantity = 1,
                    legsSummary = "DIAGONAL NVDA",
                    submittedAtEpochMs = 1_000L,
                    filledAtEpochMs = null,
                    assetType = "OPTION",
                    legSymbols = setOf(shortCallOcc, longCallOcc),
                    hasOptionLegs = true,
                    hasEquityLegs = false
                )
            )
        )

        harness.stagedOrderHolder.stageDraft(
            OrderDraft(
                strategyCategory = OrderStrategyCategory.DIAGONAL,
                underlyingSymbol = "NVDA",
                orderType = OrderType.NET_DEBIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("24.80"),
                legs = listOf(
                    OrderLeg(longCallOcc, AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, "NVDA"),
                    OrderLeg(shortCallOcc, AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1, "NVDA")
                ),
                replacePriorOrderId = null,
                isEscalatedReprice = true,
                sentinelRuleId = 99L
            )
        )
        advanceUntilIdle()

        val activity = mockk<FragmentActivity>(relaxed = true)
        harness.viewModel.reviewAndSubmit()
        advanceUntilIdle()
        if (harness.viewModel.uiState.value.pendingRiskAssessment != null) {
            harness.viewModel.acknowledgeRisksAndContinue()
        }
        harness.viewModel.onBiometricSwipeCompleted(activity)
        advanceUntilIdle()

        coVerify(exactly = 1) { harness.orderRepository.getWorkingOrders(forceRefresh = true) }
        coVerify(exactly = 0) { harness.orderRepository.submitOrder(any(), any(), any(), any()) }
        assertTrue(harness.viewModel.uiState.value.globalMessage.orEmpty().contains("LIVE-DIAG-77"))
        collectJob.cancel()
    }
}
