package com.schwabquant.app.domain.usecase

import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AggregatedGreeks
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionAccount
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStatusSnapshot
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderSubmissionResult
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ReplaceOrderOutcome
import com.schwabquant.app.domain.model.RiskRuleCode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

@OptIn(ExperimentalCoroutinesApi::class)
class OrderSubmissionCoordinatorTest {

    private fun equityDraft(
        symbol: String = "SPY",
        side: OrderSide = OrderSide.SELL,
        quantity: Int = 5,
        limitPrice: BigDecimal = BigDecimal("500.00"),
        replacePriorOrderId: String? = null,
        isEscalatedReprice: Boolean = false,
        sentinelRuleId: Long? = null
    ): OrderDraft = OrderDraft(
        strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
        underlyingSymbol = symbol,
        orderType = OrderType.LIMIT,
        session = TradingSession.SEAMLESS,
        duration = OrderDuration.DAY,
        limitPrice = limitPrice,
        legs = listOf(
            OrderLeg(
                symbol = symbol,
                category = AssetCategory.EQUITY,
                side = side,
                quantity = quantity,
                underlyingSymbol = symbol,
                estimatedUnitPrice = limitPrice
            )
        ),
        replacePriorOrderId = replacePriorOrderId,
        isEscalatedReprice = isEscalatedReprice,
        sentinelRuleId = sentinelRuleId
    )

    private fun optionSpreadDraft(
        orderType: OrderType = OrderType.NET_DEBIT,
        limitPrice: BigDecimal = BigDecimal("4.50"),
        isEscalatedReprice: Boolean = false,
        replacePriorOrderId: String? = null
    ): OrderDraft = OrderDraft(
        strategyCategory = OrderStrategyCategory.VERTICAL,
        underlyingSymbol = "SPY",
        orderType = orderType,
        session = TradingSession.NORMAL,
        duration = OrderDuration.DAY,
        limitPrice = limitPrice,
        legs = listOf(
            OrderLeg(
                symbol = "SPY   260619C00550000",
                category = AssetCategory.OPTION,
                side = if (orderType == OrderType.NET_DEBIT) OrderSide.BUY_TO_OPEN else OrderSide.SELL_TO_OPEN,
                quantity = 1,
                underlyingSymbol = "SPY",
                strike = 550.0,
                isCall = true,
                dte = 30
            ),
            OrderLeg(
                symbol = "SPY   260619C00560000",
                category = AssetCategory.OPTION,
                side = if (orderType == OrderType.NET_DEBIT) OrderSide.SELL_TO_OPEN else OrderSide.BUY_TO_OPEN,
                quantity = 1,
                underlyingSymbol = "SPY",
                strike = 560.0,
                isCall = true,
                dte = 30
            )
        ),
        replacePriorOrderId = replacePriorOrderId,
        isEscalatedReprice = isEscalatedReprice
    )

    private fun healthySnapshot(
        mode: ExecutionMode = ExecutionMode.LIVE,
        settledCash: BigDecimal = BigDecimal("80000"),
        netLiq: BigDecimal = BigDecimal("100000")
    ): PortfolioSnapshot = PortfolioSnapshot(
        dataSource = if (mode == ExecutionMode.LIVE) {
            PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
        } else {
            PortfolioDataSource.SHADOW_PAPER_LEDGER
        },
        accountSummary = AccountSummary(
            accountHash = if (mode == ExecutionMode.LIVE) "LIVE_HASH_1" else "SHADOW_PAPER",
            maskedAccountNumber = "****1234",
            executionMode = mode,
            netLiquidationValue = netLiq,
            cashBalance = settledCash,
            buyingPower = settledCash,
            optionBuyingPower = settledCash,
            dayPnl = BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = 1_000L
        ),
        positions = emptyList(),
        groups = emptyList(),
        aggregatedGreeks = AggregatedGreeks(),
        spySpot = 580.0
    )

    private fun newCoordinator(
        orderRepo: FakeOrderRepository = FakeOrderRepository(),
        portfolioRepo: FakePortfolioRepository = FakePortfolioRepository(healthySnapshot()),
        sentinelRepo: FakeSentinelRepository = FakeSentinelRepository(),
        walkUpController: MidPriceWalkUpController = MidPriceWalkUpController(orderRepo, 0L)
    ): OrderSubmissionCoordinator = OrderSubmissionCoordinator(
        orderRepository = orderRepo,
        portfolioRepository = portfolioRepo,
        sentinelRepository = sentinelRepo,
        evaluatePreTradeRisksUseCase = EvaluatePreTradeRisksUseCase(),
        walkUpController = walkUpController
    )

    @Test
    fun `SealedOrderReview init rejects cross-mode domain combinations`() {
        val draft = equityDraft()
        assertThrows(IllegalArgumentException::class.java) {
            SealedOrderReview(
                draftRevision = 1L,
                draft = draft,
                executionMode = ExecutionMode.SHADOW,
                account = ExecutionAccount.LiveBrokerage("LIVE_HASH_1")
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            SealedOrderReview(
                draftRevision = 1L,
                draft = draft,
                executionMode = ExecutionMode.LIVE,
                account = ExecutionAccount.ShadowPaper
            )
        }

        val validShadow = SealedOrderReview(
            draftRevision = 1L,
            draft = draft,
            executionMode = ExecutionMode.SHADOW,
            account = ExecutionAccount.ShadowPaper
        )
        val validLive = SealedOrderReview(
            draftRevision = 2L,
            draft = draft,
            executionMode = ExecutionMode.LIVE,
            account = ExecutionAccount.LiveBrokerage("LIVE_HASH_1")
        )
        assertTrue(validShadow.account.isShadow)
        assertFalse(validLive.account.isShadow)
    }

    @Test
    fun `unreviewed Editing and AwaitingRiskAck states block authorizeAndSubmit with zero repository calls`() = runTest {
        val orderRepo = FakeOrderRepository()
        // Low cash snapshot triggers MARGIN_BORROW_WARNING + LOW_CASH_RESERVE for a large BUY
        val lowCashSnap = healthySnapshot(
            mode = ExecutionMode.SHADOW,
            settledCash = BigDecimal("100"),
            netLiq = BigDecimal("10000")
        )
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(lowCashSnap)
        )
        val authorizer = FakeBiometricAuthorizer(canAuth = true)

        // State 1: Editing (never reviewed)
        val editingOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = authorizer,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.SHADOW },
            rawLiveAccountHashProvider = { null },
            walkUpScope = this
        )
        assertTrue(editingOutcome is OrderSubmissionOutcome.Blocked)
        assertEquals(0, orderRepo.submittedTickets.size)
        assertEquals(0, authorizer.authorizeCalls)

        // State 2: AwaitingRiskAck (warnings not acknowledged)
        val buyDraft = equityDraft(symbol = "SPY", side = OrderSide.BUY, quantity = 10, limitPrice = BigDecimal("500.00"))
        val reviewRes = coordinator.beginReview(
            draft = buyDraft,
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.SHADOW },
            rawLiveAccountHashProvider = { null }
        )
        assertTrue(reviewRes is ReviewTransitionResult.NeedsRiskAcknowledgement)
        assertTrue(coordinator.reviewState.value is OrderReviewState.AwaitingRiskAck)

        val unackedOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = authorizer,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.SHADOW },
            rawLiveAccountHashProvider = { null },
            walkUpScope = this
        )
        assertTrue(unackedOutcome is OrderSubmissionOutcome.Blocked)
        assertEquals(0, orderRepo.submittedTickets.size)
        assertEquals(0, authorizer.authorizeCalls)
    }

    @Test
    fun `stale draft mutations during beginReview, before acknowledgeRisks, before biometric, and mid-biometric abort with zero submits`() = runTest {
        val orderRepo = FakeOrderRepository()
        val lowCashSnap = healthySnapshot(
            mode = ExecutionMode.LIVE,
            settledCash = BigDecimal("100"),
            netLiq = BigDecimal("10000")
        )
        val portfolioRepo = FakePortfolioRepository(lowCashSnap)
        val coordinator = newCoordinator(orderRepo = orderRepo, portfolioRepo = portfolioRepo)

        // Case A: Draft mutated during beginReview
        portfolioRepo.onObserveSnapshot = { coordinator.onDraftMutated() }
        val staleBegin = coordinator.beginReview(
            draft = equityDraft(side = OrderSide.SELL),
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertEquals(ReviewTransitionResult.DiscardedStale, staleBegin)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)
        portfolioRepo.onObserveSnapshot = null

        // Case B: Draft mutated after AwaitingRiskAck before acknowledgeRisks
        val buyDraft = equityDraft(side = OrderSide.BUY, quantity = 10, limitPrice = BigDecimal("500.00"))
        val needsAck = coordinator.beginReview(
            draft = buyDraft,
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertTrue(needsAck is ReviewTransitionResult.NeedsRiskAcknowledgement)
        coordinator.onDraftMutated()
        val staleAck = coordinator.acknowledgeRisks()
        assertTrue(staleAck is ReviewTransitionResult.Blocked)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)

        // Case C: Draft mutated after ReadyToAuthorize before biometric
        val ready = coordinator.beginReview(
            draft = equityDraft(side = OrderSide.SELL),
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertTrue(ready is ReviewTransitionResult.Ready)
        coordinator.onDraftMutated()
        val preAuthMutated = coordinator.authorizeAndSubmit(
            biometricAuthorizer = FakeBiometricAuthorizer(canAuth = true),
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(preAuthMutated is OrderSubmissionOutcome.Blocked)

        // Case D: Draft mutated DURING biometric suspend
        val ready2 = coordinator.beginReview(
            draft = equityDraft(side = OrderSide.SELL),
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertTrue(ready2 is ReviewTransitionResult.Ready)
        val mutatingAuth = FakeBiometricAuthorizer(
            canAuth = true,
            onAuthorize = {
                coordinator.onDraftMutated()
                BiometricAuthorizationResult.Authorized
            }
        )
        val midAuthMutated = coordinator.authorizeAndSubmit(
            biometricAuthorizer = mutatingAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(midAuthMutated is OrderSubmissionOutcome.Blocked)
        assertTrue((midAuthMutated as OrderSubmissionOutcome.Blocked).invalidateReview)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)
        assertEquals(0, orderRepo.submittedTickets.size)
    }

    @Test
    fun `mode flip or account hash flip mid-biometric aborts cleanly with zero submitOrder calls`() = runTest {
        val orderRepo = FakeOrderRepository()
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )

        // Case 1: Execution mode flips LIVE -> SHADOW during biometric
        var activeMode = ExecutionMode.LIVE
        var liveHash: String? = "LIVE_HASH_A"
        assertTrue(
            coordinator.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { activeMode },
                rawLiveAccountHashProvider = { liveHash }
            ) is ReviewTransitionResult.Ready
        )
        val modeFlipAuth = FakeBiometricAuthorizer(
            canAuth = true,
            onAuthorize = {
                activeMode = ExecutionMode.SHADOW
                BiometricAuthorizationResult.Authorized
            }
        )
        val modeFlipOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = modeFlipAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { activeMode },
            rawLiveAccountHashProvider = { liveHash },
            walkUpScope = this
        )
        assertTrue(modeFlipOutcome is OrderSubmissionOutcome.Blocked)
        assertTrue((modeFlipOutcome as OrderSubmissionOutcome.Blocked).invalidateReview)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)

        // Case 2: Live account hash changes LIVE_HASH_A -> LIVE_HASH_B during biometric
        activeMode = ExecutionMode.LIVE
        liveHash = "LIVE_HASH_A"
        assertTrue(
            coordinator.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { activeMode },
                rawLiveAccountHashProvider = { liveHash }
            ) is ReviewTransitionResult.Ready
        )
        val accountFlipAuth = FakeBiometricAuthorizer(
            canAuth = true,
            onAuthorize = {
                liveHash = "LIVE_HASH_B"
                BiometricAuthorizationResult.Authorized
            }
        )
        val accountFlipOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = accountFlipAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { activeMode },
            rawLiveAccountHashProvider = { liveHash },
            walkUpScope = this
        )
        assertTrue(accountFlipOutcome is OrderSubmissionOutcome.Blocked)
        assertTrue((accountFlipOutcome as OrderSubmissionOutcome.Blocked).invalidateReview)
        assertEquals(0, orderRepo.submittedTickets.size)
    }

    @Test
    fun `LIVE mode fails closed at beginReview when account hash is SHADOW_PAPER, SHADOW, blank, or null`() = runTest {
        val orderRepo = FakeOrderRepository()
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )

        for (badHash in listOf("SHADOW_PAPER", "shadow_paper", "SHADOW", "shadow", "", "   ", null)) {
            val res = coordinator.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { badHash }
            )
            assertTrue(res is ReviewTransitionResult.Blocked, "Expected Blocked for hash=$badHash, got $res")
            assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)
        }
        assertEquals(0, orderRepo.submittedTickets.size)
    }

    @Test
    fun `LIVE mode without enrolled biometrics blocks submission while SHADOW mode proceeds`() = runTest {
        val orderRepo = FakeOrderRepository()
        val noBioAuth = FakeBiometricAuthorizer(canAuth = false)

        // LIVE without biometrics -> Blocked
        val liveCoord = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )
        assertTrue(
            liveCoord.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val liveOutcome = liveCoord.authorizeAndSubmit(
            biometricAuthorizer = noBioAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(liveOutcome is OrderSubmissionOutcome.Blocked)
        assertEquals(0, orderRepo.submittedTickets.size)

        // SHADOW without biometrics -> Proceeds
        val shadowCoord = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.SHADOW))
        )
        assertTrue(
            shadowCoord.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = true,
                activeModeProvider = { ExecutionMode.SHADOW },
                rawLiveAccountHashProvider = { "LIVE_HASH_IGNORED_IN_SHADOW" }
            ) is ReviewTransitionResult.Ready
        )
        val shadowOutcome = shadowCoord.authorizeAndSubmit(
            biometricAuthorizer = noBioAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.SHADOW },
            rawLiveAccountHashProvider = { "LIVE_HASH_IGNORED_IN_SHADOW" },
            walkUpScope = this
        )
        assertTrue(shadowOutcome is OrderSubmissionOutcome.Submitted)
        assertEquals(1, orderRepo.submittedTickets.size)
        assertEquals(ExecutionDomainFirewall.SHADOW_ACCOUNT_HASH, orderRepo.submittedTickets.single().accountHash)
        assertEquals(ExecutionMode.SHADOW, orderRepo.submittedTickets.single().executionMode)
    }

    @Test
    fun `double-swipe race returns IgnoredAlreadySubmitting on second concurrent call and submits strictly once`() = runTest {
        val orderRepo = FakeOrderRepository()
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )
        assertTrue(
            coordinator.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )

        val authEntered = CompletableDeferred<Unit>()
        val authRelease = CompletableDeferred<BiometricAuthorizationResult>()
        val gatingAuth = FakeBiometricAuthorizer(
            canAuth = true,
            onAuthorize = {
                authEntered.complete(Unit)
                authRelease.await()
            }
        )

        val first = async {
            coordinator.authorizeAndSubmit(
                biometricAuthorizer = gatingAuth,
                promptSubtitle = "SPY",
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" },
                walkUpScope = this
            )
        }
        authEntered.await()

        val second = coordinator.authorizeAndSubmit(
            biometricAuthorizer = gatingAuth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertEquals(OrderSubmissionOutcome.IgnoredAlreadySubmitting, second)

        authRelease.complete(BiometricAuthorizationResult.Authorized)
        val firstOutcome = first.await()
        assertTrue(firstOutcome is OrderSubmissionOutcome.Submitted)
        assertEquals(1, orderRepo.submittedTickets.size)
        assertEquals(1, gatingAuth.authorizeCalls)
    }

    @Test
    fun `C-4 replace-first routing calls replaceOrder never submitOrder or Walk-Up and reconciles Sentinel rule`() = runTest {
        val orderRepo = FakeOrderRepository()
        val sentinelRepo = FakeSentinelRepository()
        sentinelRepo.upsertRule(
            SentinelRule(
                id = 77L,
                symbol = "SPY",
                ruleType = SentinelRuleType.LONG_STOP_LOSS,
                triggerPrice = BigDecimal("495.00"),
                quantity = 5,
                status = SentinelRuleStatus.UNFILLED_ESCALATED,
                executionMode = ExecutionMode.LIVE
            )
        )
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE)),
            sentinelRepo = sentinelRepo
        )
        val auth = FakeBiometricAuthorizer(canAuth = true)

        // Subcase 1: AbortedNotCanceled keeps ReadyToAuthorize and closeSheet = false
        orderRepo.replaceOutcome = ReplaceOrderOutcome.AbortedNotCanceled("OLD-10", "WORKING")
        val replaceDraft = equityDraft(
            replacePriorOrderId = "OLD-10",
            isEscalatedReprice = true,
            sentinelRuleId = 77L
        )
        assertTrue(
            coordinator.beginReview(
                draft = replaceDraft,
                // Even with walkUp enabled, C-4 replace-first MUST call replaceOrder and never start Walk-Up!
                walkUpConfig = WalkUpSubmissionConfig(enabled = true, hardCeiling = BigDecimal("490.00")),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val notCanceled = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        ) as OrderSubmissionOutcome.Replaced
        assertFalse(notCanceled.closeSheet)
        assertTrue(coordinator.reviewState.value is OrderReviewState.ReadyToAuthorize)
        assertEquals(0, orderRepo.submittedTickets.size)
        assertEquals(1, orderRepo.replaceCalls.size)

        // Subcase 2: Replaced + FILLED marks Sentinel rule TRIGGERED_FILLED and invalidates review
        orderRepo.replaceOutcome = ReplaceOrderOutcome.Replaced(
            OrderSubmissionResult(
                orderId = "NEW-20",
                executionMode = ExecutionMode.LIVE,
                status = "FILLED",
                message = "Filled",
                submittedAtEpochMs = 2_000L
            )
        )
        val replaced = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        ) as OrderSubmissionOutcome.Replaced
        assertTrue(replaced.closeSheet)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)
        assertEquals(SentinelRuleStatus.TRIGGERED_FILLED, sentinelRepo.getRuleById(77L)?.status)
        assertEquals("NEW-20", sentinelRepo.getRuleById(77L)?.lastSubmittedOrderId)
        assertEquals(0, orderRepo.submittedTickets.size)

        // Subcase 3: AbortedAlreadyFilled with remainingQuantity == 0 reconciles rule to TRIGGERED_FILLED
        sentinelRepo.updateRuleStatus(77L, SentinelRuleStatus.UNFILLED_ESCALATED)
        orderRepo.replaceOutcome = ReplaceOrderOutcome.AbortedAlreadyFilled(
            priorOrderId = "OLD-10",
            priorStatus = "FILLED",
            filledQuantity = 5.0,
            remainingQuantity = 0.0
        )
        assertTrue(
            coordinator.beginReview(
                draft = replaceDraft,
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val alreadyFilled = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        ) as OrderSubmissionOutcome.Replaced
        assertTrue(alreadyFilled.closeSheet)
        assertEquals(SentinelRuleStatus.TRIGGERED_FILLED, sentinelRepo.getRuleById(77L)?.status)
        assertEquals("OLD-10", sentinelRepo.getRuleById(77L)?.lastSubmittedOrderId)

        // Subcase 4: Escalated bare submitOrder (UNTRACKED) clears trackable lastSubmittedOrderId
        sentinelRepo.updateRuleStatusWithNote(77L, SentinelRuleStatus.UNFILLED_ESCALATED, "prior", "OLD-10")
        orderRepo.workingOrders = emptyList()
        orderRepo.submitStatus = "UNTRACKED"
        val bareEscalated = equityDraft(
            replacePriorOrderId = null,
            isEscalatedReprice = true,
            sentinelRuleId = 77L
        )
        assertTrue(
            coordinator.beginReview(
                draft = bareEscalated,
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val untrackedOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(untrackedOutcome is OrderSubmissionOutcome.Submitted)
        assertEquals(SentinelRuleStatus.UNFILLED_ESCALATED, sentinelRepo.getRuleById(77L)?.status)
        assertNull(sentinelRepo.getRuleById(77L)?.lastSubmittedOrderId)

        // Subcase 5: Escalated bare submitOrder (FILLED) marks Sentinel rule TRIGGERED_FILLED
        orderRepo.submitStatus = "FILLED"
        assertTrue(
            coordinator.beginReview(
                draft = bareEscalated,
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val bareOutcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(bareOutcome is OrderSubmissionOutcome.Submitted)
        assertEquals(SentinelRuleStatus.TRIGGERED_FILLED, sentinelRepo.getRuleById(77L)?.status)
        assertEquals("ORD-100", sentinelRepo.getRuleById(77L)?.lastSubmittedOrderId)
    }

    @Test
    fun `HIGH-1 escalated reprice with null priorOrderId blocks equity and multi-leg option conflicts and fails closed on network error`() = runTest {
        val orderRepo = FakeOrderRepository()
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )
        val auth = FakeBiometricAuthorizer(canAuth = true)

        // Case 1: Active equity conflict blocks bare escalated equity re-price
        orderRepo.workingOrders = listOf(
            WorkingOrder(
                orderId = "EQ-CONFLICT-1",
                executionMode = ExecutionMode.LIVE,
                symbol = "SPY",
                underlyingSymbol = "SPY",
                strategyType = "SINGLE",
                orderType = "LIMIT",
                session = "NORMAL",
                duration = "DAY",
                status = "WORKING",
                limitPrice = "505.00",
                stopPrice = null,
                fillPrice = null,
                quantity = 5,
                legsSummary = "SELL 5x SPY",
                submittedAtEpochMs = 1_000L,
                filledAtEpochMs = null,
                assetType = "EQUITY"
            )
        )
        assertTrue(
            coordinator.beginReview(
                draft = equityDraft(isEscalatedReprice = true, replacePriorOrderId = null),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val eqBlocked = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(eqBlocked is OrderSubmissionOutcome.Blocked)
        assertTrue((eqBlocked as OrderSubmissionOutcome.Blocked).message.contains("EQ-CONFLICT-1"))
        assertEquals(0, orderRepo.submittedTickets.size)

        // Case 2: Active multi-leg option conflict blocks bare escalated option spread re-price
        orderRepo.workingOrders = listOf(
            WorkingOrder(
                orderId = "OPT-MULTI-99",
                executionMode = ExecutionMode.LIVE,
                symbol = "SPY",
                underlyingSymbol = "SPY",
                strategyType = "VERTICAL",
                orderType = "NET_DEBIT",
                session = "NORMAL",
                duration = "DAY",
                status = "WORKING",
                limitPrice = "4.40",
                stopPrice = null,
                fillPrice = null,
                quantity = 1,
                legsSummary = "VERTICAL SPY",
                submittedAtEpochMs = 1_000L,
                filledAtEpochMs = null,
                assetType = "OPTION",
                legSymbols = setOf("SPY   260619C00550000", "SPY   260619C00560000"),
                hasOptionLegs = true,
                hasEquityLegs = false
            )
        )
        coordinator.onDraftMutated()
        assertTrue(
            coordinator.beginReview(
                draft = optionSpreadDraft(isEscalatedReprice = true, replacePriorOrderId = null),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val optBlocked = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY Vertical",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(optBlocked is OrderSubmissionOutcome.Blocked)
        assertTrue((optBlocked as OrderSubmissionOutcome.Blocked).message.contains("OPT-MULTI-99"))
        assertEquals(0, orderRepo.submittedTickets.size)

        // Case 3: getWorkingOrders failure fails closed
        orderRepo.failGetWorkingOrders = true
        val netBlocked = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY Vertical",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(netBlocked is OrderSubmissionOutcome.Blocked)
        assertTrue((netBlocked as OrderSubmissionOutcome.Blocked).message.contains("unable to verify open working orders"))
        assertEquals(0, orderRepo.submittedTickets.size)
    }

    @Test
    fun `M-4 auto-fetches live portfolio when cached snapshot is null and Walk-Up enforces directional ceiling`() = runTest {
        val orderRepo = FakeOrderRepository()
        val liveSnap = healthySnapshot(ExecutionMode.LIVE)
        val portfolioRepo = FakePortfolioRepository(initialSnapshot = null, refreshResult = Result.success(liveSnap))
        val coordinator = newCoordinator(orderRepo = orderRepo, portfolioRepo = portfolioRepo)
        val auth = FakeBiometricAuthorizer(canAuth = true)

        // M-4: null cached snapshot triggers refreshLivePortfolio() and clears cleanly
        val reviewRes = coordinator.beginReview(
            draft = optionSpreadDraft(orderType = OrderType.NET_DEBIT, limitPrice = BigDecimal("4.50")),
            walkUpConfig = WalkUpSubmissionConfig(enabled = true, hardCeiling = BigDecimal("4.20")),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertEquals(1, portfolioRepo.liveRefreshCalls)
        assertTrue(reviewRes is ReviewTransitionResult.Ready)

        // Debit Walk-Up with ceiling ($4.20) < limit ($4.50) -> Blocked + invalidated
        val debitBlocked = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY Vertical",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(debitBlocked is OrderSubmissionOutcome.Blocked)
        assertTrue((debitBlocked as OrderSubmissionOutcome.Blocked).invalidateReview)
        assertTrue(debitBlocked.message.contains("Hard Max Walk-Up ceiling"))
        assertEquals(0, orderRepo.submittedTickets.size)

        // Credit Walk-Up with floor ($4.80) > limit ($4.50) -> Blocked + invalidated
        assertTrue(
            coordinator.beginReview(
                draft = optionSpreadDraft(orderType = OrderType.NET_CREDIT, limitPrice = BigDecimal("4.50")),
                walkUpConfig = WalkUpSubmissionConfig(enabled = true, hardCeiling = BigDecimal("4.80")),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )
        val creditBlocked = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY Vertical",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = this
        )
        assertTrue(creditBlocked is OrderSubmissionOutcome.Blocked)
        assertTrue((creditBlocked as OrderSubmissionOutcome.Blocked).invalidateReview)
        assertTrue(creditBlocked.message.contains("Hard Min Walk-Down floor"))
        assertEquals(0, orderRepo.submittedTickets.size)

        // M-4 fallback: when refreshLivePortfolio() ALSO fails, emits PORTFOLIO_TELEMETRY_UNAVAILABLE warning
        val failRefreshRepo = FakePortfolioRepository(
            initialSnapshot = null,
            refreshResult = Result.failure(IllegalStateException("HTTP 503"))
        )
        val failCoord = newCoordinator(orderRepo = orderRepo, portfolioRepo = failRefreshRepo)
        val telemetryWarn = failCoord.beginReview(
            draft = equityDraft(),
            walkUpConfig = WalkUpSubmissionConfig(),
            simulateImmediateMidFill = false,
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" }
        )
        assertTrue(telemetryWarn is ReviewTransitionResult.NeedsRiskAcknowledgement)
        val codes = (telemetryWarn as ReviewTransitionResult.NeedsRiskAcknowledgement).assessment.warnings.map { it.code }
        assertTrue(RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE in codes)
    }

    @Test
    fun `valid debit Walk-Up arms controller and invalidates sealed review`() = runTest {
        val orderRepo = FakeOrderRepository().apply { submitStatus = "FILLED" }
        val walkUpController = MidPriceWalkUpController(orderRepo, 0L)
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE)),
            walkUpController = walkUpController
        )
        val auth = FakeBiometricAuthorizer(canAuth = true)

        assertTrue(
            coordinator.beginReview(
                draft = optionSpreadDraft(orderType = OrderType.NET_DEBIT, limitPrice = BigDecimal("4.50")),
                walkUpConfig = WalkUpSubmissionConfig(enabled = true, hardCeiling = BigDecimal("4.75"), intervalSeconds = 30),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )

        val outcome = coordinator.authorizeAndSubmit(
            biometricAuthorizer = auth,
            promptSubtitle = "SPY Vertical",
            activeModeProvider = { ExecutionMode.LIVE },
            rawLiveAccountHashProvider = { "LIVE_HASH_1" },
            walkUpScope = backgroundScope
        )
        assertTrue(outcome is OrderSubmissionOutcome.WalkUpArmed)
        val armed = outcome as OrderSubmissionOutcome.WalkUpArmed
        assertEquals(BigDecimal("4.50"), armed.limitPrice)
        assertEquals(BigDecimal("4.75"), armed.ceiling)
        assertTrue(coordinator.reviewState.value is OrderReviewState.Editing)
        advanceUntilIdle()
        walkUpController.cancelWalkUpAndAwait(cancelWorkingOrder = false)
    }

    @Test
    fun `biometric Cancelled, Failed, and Unavailable preserve ReadyToAuthorize with zero submitOrder calls`() = runTest {
        val orderRepo = FakeOrderRepository()
        val coordinator = newCoordinator(
            orderRepo = orderRepo,
            portfolioRepo = FakePortfolioRepository(healthySnapshot(ExecutionMode.LIVE))
        )
        assertTrue(
            coordinator.beginReview(
                draft = equityDraft(),
                walkUpConfig = WalkUpSubmissionConfig(),
                simulateImmediateMidFill = false,
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" }
            ) is ReviewTransitionResult.Ready
        )

        val nonAuthResults = listOf(
            BiometricAuthorizationResult.Cancelled,
            BiometricAuthorizationResult.Failed("Lockout"),
            BiometricAuthorizationResult.Unavailable("No FragmentActivity")
        )
        for (bioResult in nonAuthResults) {
            val outcome = coordinator.authorizeAndSubmit(
                biometricAuthorizer = FakeBiometricAuthorizer(canAuth = true, onAuthorize = { bioResult }),
                promptSubtitle = "SPY",
                activeModeProvider = { ExecutionMode.LIVE },
                rawLiveAccountHashProvider = { "LIVE_HASH_1" },
                walkUpScope = this
            )
            assertTrue(outcome is OrderSubmissionOutcome.Blocked)
            assertFalse((outcome as OrderSubmissionOutcome.Blocked).invalidateReview)
            assertTrue(coordinator.reviewState.value is OrderReviewState.ReadyToAuthorize)
        }
        assertEquals(0, orderRepo.submittedTickets.size)
    }

    // --- Pure-JVM Fakes ---

    private class FakeBiometricAuthorizer(
        private val canAuth: Boolean,
        private val onAuthorize: suspend () -> BiometricAuthorizationResult = { BiometricAuthorizationResult.Authorized }
    ) : BiometricAuthorizer {
        var authorizeCalls = 0
            private set

        override fun canAuthenticate(): Boolean = canAuth

        override suspend fun authorize(title: String, subtitle: String): BiometricAuthorizationResult {
            authorizeCalls++
            return onAuthorize()
        }
    }

    private class FakeOrderRepository : OrderRepository {
        var workingOrders: List<WorkingOrder> = emptyList()
        var failGetWorkingOrders: Boolean = false
        var submitStatus: String = "WORKING"
        var replaceOutcome: ReplaceOrderOutcome = ReplaceOrderOutcome.Replaced(
            OrderSubmissionResult("REP-1", ExecutionMode.LIVE, "WORKING", "Replaced", 1_000L)
        )
        val submittedTickets = mutableListOf<OrderTicket>()
        val replaceCalls = mutableListOf<Pair<String, OrderTicket>>()

        override fun observeRecentOrders(mode: ExecutionMode): Flow<List<OrderSubmissionResult>> = emptyFlow()
        override fun observeWorkingOrders(): Flow<List<WorkingOrder>> = emptyFlow()
        override fun observeRecentAuditLogs(limit: Int): Flow<List<AuditLogEntity>> = emptyFlow()
        override suspend fun getWorkingOrders(forceRefresh: Boolean): Result<List<WorkingOrder>> =
            if (failGetWorkingOrders) Result.failure(IllegalStateException("Network timeout"))
            else Result.success(workingOrders)

        override suspend fun getOrderStatus(accountHash: String, orderId: String): Result<OrderStatusSnapshot> =
            Result.success(OrderStatusSnapshot(orderId, "WORKING", 0.0, 1.0))

        override suspend fun submitOrder(
            ticket: OrderTicket,
            risksAcknowledged: Boolean,
            overriddenRiskCodes: List<String>,
            simulateImmediateMidFill: Boolean
        ): Result<OrderSubmissionResult> {
            submittedTickets += ticket
            return Result.success(
                OrderSubmissionResult(
                    orderId = "ORD-100",
                    executionMode = ticket.executionMode,
                    status = submitStatus,
                    message = "Submitted",
                    submittedAtEpochMs = 1_000L,
                    fillPrice = ticket.limitPrice
                )
            )
        }

        override suspend fun cancelOrder(accountHash: String, orderId: String, mode: ExecutionMode): Result<Unit> =
            Result.success(Unit)

        override suspend fun replaceOrder(
            accountHash: String,
            oldOrderId: String,
            replacementTicket: OrderTicket,
            risksAcknowledged: Boolean,
            overriddenRiskCodes: List<String>,
            cancelToReplaceDelayMs: Long,
            allowTerminalOrPartialReprice: Boolean
        ): Result<ReplaceOrderOutcome> {
            replaceCalls += oldOrderId to replacementTicket
            return Result.success(replaceOutcome)
        }

        override suspend fun simulateShadowFill(orderId: String): Result<OrderSubmissionResult> = error("Unused")
    }

    private class FakePortfolioRepository(
        initialSnapshot: PortfolioSnapshot?,
        private val refreshResult: Result<PortfolioSnapshot>? = null
    ) : PortfolioRepository {
        private val flow = MutableStateFlow(initialSnapshot)
        var onObserveSnapshot: (() -> Unit)? = null
        var liveRefreshCalls = 0
            private set

        override fun observePortfolioSnapshot(source: PortfolioDataSource): Flow<PortfolioSnapshot?> {
            onObserveSnapshot?.invoke()
            return flow
        }

        override fun observeAccountSummary(mode: ExecutionMode): Flow<AccountSummary?> = emptyFlow()
        override fun observePositions(mode: ExecutionMode): Flow<List<Position>> = emptyFlow()
        override suspend fun fetchAccountHashes(): Result<List<String>> = Result.success(listOf("LIVE_HASH_1"))
        override suspend fun refreshLivePortfolio(accountHash: String?): Result<PortfolioSnapshot> {
            liveRefreshCalls++
            return refreshResult ?: flow.value?.let { Result.success(it) }
                ?: Result.failure(IllegalStateException("No snapshot"))
        }

        override suspend fun refreshShadowPortfolio(): Result<PortfolioSnapshot> =
            flow.value?.let { Result.success(it) } ?: Result.failure(IllegalStateException("No shadow snapshot"))

        override suspend fun seedDemoPortfolio(): Result<Unit> = Result.success(Unit)
    }

    private class FakeSentinelRepository : SentinelRepository {
        private val store = linkedMapOf<Long, SentinelRule>()

        override fun observeRules(): Flow<List<SentinelRule>> = MutableStateFlow(store.values.toList())
        override fun observeArmedRules(): Flow<List<SentinelRule>> = emptyFlow()
        override suspend fun getRuleById(ruleId: Long): SentinelRule? = store[ruleId]
        override suspend fun getArmedRulesOnce(): List<SentinelRule> = emptyList()
        override suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule> = emptyList()
        override suspend fun upsertRule(rule: SentinelRule): Long {
            store[rule.id] = rule
            return rule.id
        }

        override suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus) {
            store[ruleId]?.let { store[ruleId] = it.copy(status = status) }
        }

        override suspend fun updateRuleStatusWithNote(
            ruleId: Long,
            status: SentinelRuleStatus,
            note: String?,
            lastSubmittedOrderId: String?
        ) {
            store[ruleId]?.let {
                store[ruleId] = it.copy(
                    status = status,
                    lastTriggerNote = note,
                    lastSubmittedOrderId = lastSubmittedOrderId
                )
            }
        }

        override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) = Unit
        override suspend fun deleteRule(ruleId: Long) {
            store.remove(ruleId)
        }

        override suspend fun recordAuditEvent(
            category: String,
            severity: String,
            symbol: String?,
            executionMode: String,
            message: String,
            metadataJson: String?
        ) = Unit
    }
}
