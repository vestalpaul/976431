package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.ExecutionAccount
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderSubmissionResult
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.PreTradeRiskAssessment
import com.schwabquant.app.domain.model.ReplaceOrderOutcome
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

sealed interface BiometricAuthorizationResult {
    data object Authorized : BiometricAuthorizationResult
    data object Cancelled : BiometricAuthorizationResult
    data class Failed(val message: String) : BiometricAuthorizationResult
    data class Unavailable(val reason: String) : BiometricAuthorizationResult
}

interface BiometricAuthorizer {
    fun canAuthenticate(): Boolean
    suspend fun authorize(title: String, subtitle: String): BiometricAuthorizationResult
}

data class WalkUpSubmissionConfig(
    val enabled: Boolean = false,
    val hardCeiling: BigDecimal? = null,
    val intervalSeconds: Int = MidPriceWalkUpController.DEFAULT_INTERVAL_SECONDS,
    val autoStep: Boolean = true
)

data class SealedOrderReview(
    val draftRevision: Long,
    val draft: OrderDraft,
    val executionMode: ExecutionMode,
    val account: ExecutionAccount,
    val overriddenRiskCodes: List<String> = emptyList(),
    val walkUpConfig: WalkUpSubmissionConfig = WalkUpSubmissionConfig(),
    val simulateImmediateMidFill: Boolean = false
) {
    init {
        require(account.isShadow == (executionMode == ExecutionMode.SHADOW)) {
            "ExecutionAccount domain mismatch: mode=${executionMode.name}, accountIsShadow=${account.isShadow}."
        }
    }
}

sealed interface OrderReviewState {
    val revision: Long

    data class Editing(
        override val revision: Long
    ) : OrderReviewState

    data class EvaluatingRisks(
        override val revision: Long,
        val draft: OrderDraft,
        val executionMode: ExecutionMode
    ) : OrderReviewState

    data class AwaitingRiskAck(
        override val revision: Long,
        val draft: OrderDraft,
        val executionMode: ExecutionMode,
        val account: ExecutionAccount,
        val assessment: PreTradeRiskAssessment,
        val walkUpConfig: WalkUpSubmissionConfig,
        val simulateImmediateMidFill: Boolean
    ) : OrderReviewState

    data class ReadyToAuthorize(
        val review: SealedOrderReview
    ) : OrderReviewState {
        override val revision: Long get() = review.draftRevision
    }

    data class Submitting(
        val review: SealedOrderReview
    ) : OrderReviewState {
        override val revision: Long get() = review.draftRevision
    }
}

sealed interface ReviewTransitionResult {
    data class NeedsRiskAcknowledgement(val assessment: PreTradeRiskAssessment) : ReviewTransitionResult
    data class Ready(val review: SealedOrderReview) : ReviewTransitionResult
    data class Blocked(val message: String) : ReviewTransitionResult
    data object DiscardedStale : ReviewTransitionResult
}

sealed interface OrderSubmissionOutcome {
    data class Submitted(
        val result: OrderSubmissionResult,
        val globalMessage: String,
        val closeSheet: Boolean = true
    ) : OrderSubmissionOutcome

    data class Replaced(
        val priorOrderId: String,
        val outcome: ReplaceOrderOutcome,
        val globalMessage: String,
        val closeSheet: Boolean
    ) : OrderSubmissionOutcome

    data class WalkUpArmed(
        val limitPrice: BigDecimal,
        val ceiling: BigDecimal,
        val globalMessage: String
    ) : OrderSubmissionOutcome

    data class Blocked(
        val message: String,
        val invalidateReview: Boolean = false,
        val resetSwipe: Boolean = true
    ) : OrderSubmissionOutcome

    data class Failed(
        val message: String,
        val invalidateReview: Boolean = false,
        val resetSwipe: Boolean = true
    ) : OrderSubmissionOutcome

    data object IgnoredAlreadySubmitting : OrderSubmissionOutcome
}

/**
 * Pure-JVM, ViewModel-scoped (unscoped Hilt) order review and submission state machine:
 * - Seals reviewed drafts against an atomic `draftRevision` + `ExecutionMode` + `ExecutionAccount`.
 * - Enforces fail-closed `ExecutionDomainFirewall` account separation before and after biometrics.
 * - Eliminates double-swipe races via synchronous CAS into `OrderReviewState.Submitting`.
 * - Preserves C-4 replace-first routing, HIGH-1 fail-closed conflict checks (equity + option),
 *   M-4 live snapshot auto-fetch, Walk-Up directional validation, and `NonCancellable` Sentinel reconciliation.
 */
class OrderSubmissionCoordinator @Inject constructor(
    private val orderRepository: OrderRepository,
    private val portfolioRepository: PortfolioRepository,
    private val sentinelRepository: SentinelRepository,
    private val evaluatePreTradeRisksUseCase: EvaluatePreTradeRisksUseCase,
    private val walkUpController: MidPriceWalkUpController
) {

    private val revisionCounter = AtomicLong(0L)
    private val _reviewState = MutableStateFlow<OrderReviewState>(OrderReviewState.Editing(0L))

    val reviewState: StateFlow<OrderReviewState> = _reviewState.asStateFlow()
    val currentRevision: Long get() = revisionCounter.get()

    fun onDraftMutated(): Long {
        val newRev = revisionCounter.incrementAndGet()
        while (true) {
            val current = _reviewState.value
            if (current is OrderReviewState.Submitting) break
            if (_reviewState.compareAndSet(current, OrderReviewState.Editing(newRev))) break
        }
        return newRev
    }

    fun dismissRiskDialog() {
        while (true) {
            val current = _reviewState.value
            if (current is OrderReviewState.Submitting) return
            if (_reviewState.compareAndSet(current, OrderReviewState.Editing(currentRevision))) return
        }
    }

    suspend fun beginReview(
        draft: OrderDraft,
        walkUpConfig: WalkUpSubmissionConfig = WalkUpSubmissionConfig(),
        simulateImmediateMidFill: Boolean = false,
        activeModeProvider: suspend () -> ExecutionMode,
        rawLiveAccountHashProvider: () -> String?,
        snapshotOverride: PortfolioSnapshot? = null
    ): ReviewTransitionResult {
        if (_reviewState.value is OrderReviewState.Submitting) {
            return ReviewTransitionResult.Blocked("Order submission already in progress.")
        }

        val revisionAtStart = currentRevision
        val modeAtStart = activeModeProvider()
        val evaluatingState = OrderReviewState.EvaluatingRisks(
            revision = revisionAtStart,
            draft = draft,
            executionMode = modeAtStart
        )

        while (true) {
            val current = _reviewState.value
            if (current is OrderReviewState.Submitting) {
                return ReviewTransitionResult.Blocked("Order submission already in progress.")
            }
            if (currentRevision != revisionAtStart) {
                return ReviewTransitionResult.DiscardedStale
            }
            if (_reviewState.compareAndSet(current, evaluatingState)) break
        }

        try {
            val source = if (modeAtStart == ExecutionMode.LIVE) {
                PortfolioDataSource.LIVE_SCHWAB_READ_ONLY
            } else {
                PortfolioDataSource.SHADOW_PAPER_LEDGER
            }
            var snapshot = snapshotOverride ?: portfolioRepository.observePortfolioSnapshot(source).first()
            // M-4 Safeguard: Auto-fetch live portfolio telemetry before claiming 0 risk warnings
            if (modeAtStart == ExecutionMode.LIVE && snapshot == null) {
                snapshot = portfolioRepository.refreshLivePortfolio().getOrNull()
            }
            val assessment = evaluatePreTradeRisksUseCase(
                draft = draft,
                snapshot = snapshot,
                requirePortfolioTelemetry = modeAtStart == ExecutionMode.LIVE
            )

            // MEDIUM-2 TOCTOU re-check: discard stale review if revision or execution mode mutated in flight
            val modeNow = activeModeProvider()
            if (currentRevision != revisionAtStart || modeNow != modeAtStart) {
                if (modeNow != modeAtStart && _reviewState.value === evaluatingState) {
                    onDraftMutated()
                }
                return ReviewTransitionResult.DiscardedStale
            }

            val account = ExecutionDomainFirewall.resolveAccountForModeOrNull(
                mode = modeAtStart,
                rawAccountHash = rawLiveAccountHashProvider()
            )
            if (account == null) {
                _reviewState.compareAndSet(evaluatingState, OrderReviewState.Editing(currentRevision))
                return ReviewTransitionResult.Blocked(
                    "Live Mode blocked: no valid live Schwab brokerage account hash is linked (shadow accounts are rejected in LIVE mode)."
                )
            }

            return if (assessment.hasWarnings) {
                val awaiting = OrderReviewState.AwaitingRiskAck(
                    revision = revisionAtStart,
                    draft = draft,
                    executionMode = modeAtStart,
                    account = account,
                    assessment = assessment,
                    walkUpConfig = walkUpConfig,
                    simulateImmediateMidFill = simulateImmediateMidFill
                )
                if (!_reviewState.compareAndSet(evaluatingState, awaiting)) {
                    ReviewTransitionResult.DiscardedStale
                } else {
                    ReviewTransitionResult.NeedsRiskAcknowledgement(assessment)
                }
            } else {
                val sealed = SealedOrderReview(
                    draftRevision = revisionAtStart,
                    draft = draft,
                    executionMode = modeAtStart,
                    account = account,
                    overriddenRiskCodes = emptyList(),
                    walkUpConfig = walkUpConfig,
                    simulateImmediateMidFill = simulateImmediateMidFill
                )
                val ready = OrderReviewState.ReadyToAuthorize(sealed)
                if (!_reviewState.compareAndSet(evaluatingState, ready)) {
                    ReviewTransitionResult.DiscardedStale
                } else {
                    ReviewTransitionResult.Ready(sealed)
                }
            }
        } finally {
            _reviewState.compareAndSet(evaluatingState, OrderReviewState.Editing(currentRevision))
        }
    }

    fun acknowledgeRisks(): ReviewTransitionResult {
        while (true) {
            val current = _reviewState.value
            if (current is OrderReviewState.Submitting) {
                return ReviewTransitionResult.Blocked("Order submission already in progress.")
            }
            if (current is OrderReviewState.AwaitingRiskAck && current.revision == currentRevision) {
                val sealed = SealedOrderReview(
                    draftRevision = current.revision,
                    draft = current.draft,
                    executionMode = current.executionMode,
                    account = current.account,
                    overriddenRiskCodes = current.assessment.overriddenCodes,
                    walkUpConfig = current.walkUpConfig,
                    simulateImmediateMidFill = current.simulateImmediateMidFill
                )
                if (_reviewState.compareAndSet(current, OrderReviewState.ReadyToAuthorize(sealed))) {
                    return ReviewTransitionResult.Ready(sealed)
                }
                continue
            }
            if (_reviewState.compareAndSet(current, OrderReviewState.Editing(currentRevision))) {
                return ReviewTransitionResult.Blocked(
                    "Order ticket changed after review; tap Review & Submit again."
                )
            }
        }
    }

    suspend fun authorizeAndSubmit(
        biometricAuthorizer: BiometricAuthorizer,
        promptSubtitle: String,
        activeModeProvider: suspend () -> ExecutionMode,
        rawLiveAccountHashProvider: () -> String?,
        walkUpScope: CoroutineScope,
        onWalkUpTerminalEvent: (String) -> Unit = {}
    ): OrderSubmissionOutcome {
        // Step 1: Atomic synchronous lock BEFORE any suspension
        val review: SealedOrderReview
        val submittingState: OrderReviewState.Submitting
        while (true) {
            val current = _reviewState.value
            if (current is OrderReviewState.Submitting) {
                return OrderSubmissionOutcome.IgnoredAlreadySubmitting
            }
            if (current !is OrderReviewState.ReadyToAuthorize) {
                return OrderSubmissionOutcome.Blocked(
                    message = "Order ticket modified or risks unacknowledged; tap Review & Submit again.",
                    invalidateReview = false,
                    resetSwipe = true
                )
            }
            if (current.review.draftRevision != currentRevision) {
                _reviewState.compareAndSet(current, OrderReviewState.Editing(currentRevision))
                return OrderSubmissionOutcome.Blocked(
                    message = "Order ticket modified or risks unacknowledged; tap Review & Submit again.",
                    invalidateReview = true,
                    resetSwipe = true
                )
            }
            val next = OrderReviewState.Submitting(current.review)
            if (_reviewState.compareAndSet(current, next)) {
                review = current.review
                submittingState = next
                break
            }
        }

        var shouldInvalidate = false
        try {
            // Step 3: Pre-biometric TOCTOU check
            val modeBeforeAuth = activeModeProvider()
            val accountBeforeAuth = ExecutionDomainFirewall.resolveAccountForModeOrNull(
                mode = modeBeforeAuth,
                rawAccountHash = rawLiveAccountHashProvider()
            )
            if (modeBeforeAuth != review.executionMode ||
                currentRevision != review.draftRevision ||
                accountBeforeAuth != review.account
            ) {
                shouldInvalidate = true
                return OrderSubmissionOutcome.Blocked(
                    message = "Execution mode, account, or ticket changed after review; tap Review & Submit again.",
                    invalidateReview = true,
                    resetSwipe = true
                )
            }

            // Step 4: Biometric Authorization (never bypassed in LIVE mode)
            if (biometricAuthorizer.canAuthenticate()) {
                val promptTitle = if (review.executionMode == ExecutionMode.LIVE) {
                    "Authorize LIVE Schwab Order"
                } else {
                    "Authorize SHADOW Paper Order"
                }
                when (val auth = biometricAuthorizer.authorize(promptTitle, promptSubtitle)) {
                    BiometricAuthorizationResult.Authorized -> Unit
                    BiometricAuthorizationResult.Cancelled -> return OrderSubmissionOutcome.Blocked(
                        message = "Biometric confirmation canceled; swipe reset.",
                        invalidateReview = false,
                        resetSwipe = true
                    )
                    is BiometricAuthorizationResult.Failed -> return OrderSubmissionOutcome.Blocked(
                        message = "Biometric verification failed: ${auth.message}",
                        invalidateReview = false,
                        resetSwipe = true
                    )
                    is BiometricAuthorizationResult.Unavailable -> return OrderSubmissionOutcome.Blocked(
                        message = auth.reason,
                        invalidateReview = false,
                        resetSwipe = true
                    )
                }
            } else if (review.executionMode == ExecutionMode.LIVE) {
                return OrderSubmissionOutcome.Blocked(
                    message = "Live Mode blocked: enroll device biometrics or screen lock in Android Settings.",
                    invalidateReview = false,
                    resetSwipe = true
                )
            }

            // Step 5: Post-biometric TOCTOU re-check
            val modeAfterAuth = activeModeProvider()
            val accountAfterAuth = ExecutionDomainFirewall.resolveAccountForModeOrNull(
                mode = modeAfterAuth,
                rawAccountHash = rawLiveAccountHashProvider()
            )
            if (currentRevision != review.draftRevision ||
                modeAfterAuth != review.executionMode ||
                accountAfterAuth != review.account
            ) {
                shouldInvalidate = true
                return OrderSubmissionOutcome.Blocked(
                    message = "Order ticket, account, or execution mode changed during biometric confirmation; review again.",
                    invalidateReview = true,
                    resetSwipe = true
                )
            }

            // Step 6: Build immutable OrderTicket from sealed account + mode
            val ticket = runCatching {
                review.draft.toOrderTicket(
                    accountHash = review.account.rawAccountHash,
                    executionMode = review.executionMode
                )
            }.getOrElse { err ->
                if (err is CancellationException) throw err
                return OrderSubmissionOutcome.Failed(
                    message = err.message ?: "Invalid order parameters.",
                    invalidateReview = false,
                    resetSwipe = true
                )
            }

            // Step 7: C-4 Replace-first routing
            val priorOrderId = ticket.replacePriorOrderId?.trim()?.takeIf { it.isNotEmpty() }
            if (priorOrderId != null) {
                val replaceOutcome = orderRepository.replaceOrder(
                    accountHash = review.account.rawAccountHash,
                    oldOrderId = priorOrderId,
                    replacementTicket = ticket,
                    risksAcknowledged = true,
                    overriddenRiskCodes = review.overriddenRiskCodes,
                    allowTerminalOrPartialReprice = review.draft.isEscalatedReprice
                ).getOrElse { err ->
                    if (err is CancellationException) throw err
                    return OrderSubmissionOutcome.Failed(
                        message = err.message ?: "Cancel-and-replace failed.",
                        invalidateReview = false,
                        resetSwipe = true
                    )
                }

                if (review.executionMode == ExecutionMode.SHADOW) {
                    portfolioRepository.refreshShadowPortfolio()
                }

                return when (replaceOutcome) {
                    is ReplaceOrderOutcome.Replaced -> {
                        reconcileSentinelRule(
                            ruleId = review.draft.sentinelRuleId,
                            submissionResult = replaceOutcome.result,
                            priorOrderId = priorOrderId
                        )
                        shouldInvalidate = true
                        OrderSubmissionOutcome.Replaced(
                            priorOrderId = priorOrderId,
                            outcome = replaceOutcome,
                            globalMessage = "Replaced #$priorOrderId -> ${replaceOutcome.result.orderId}: ${replaceOutcome.result.message}",
                            closeSheet = true
                        )
                    }
                    is ReplaceOrderOutcome.AbortedAlreadyFilled -> {
                        reconcileSentinelAlreadyFilled(
                            ruleId = review.draft.sentinelRuleId,
                            priorOrderId = priorOrderId,
                            outcome = replaceOutcome
                        )
                        shouldInvalidate = true
                        OrderSubmissionOutcome.Replaced(
                            priorOrderId = priorOrderId,
                            outcome = replaceOutcome,
                            globalMessage = "Re-price aborted (double-sell prevented): prior order #$priorOrderId reported ${replaceOutcome.priorStatus}.",
                            closeSheet = true
                        )
                    }
                    is ReplaceOrderOutcome.AbortedNotCanceled -> {
                        shouldInvalidate = false
                        OrderSubmissionOutcome.Replaced(
                            priorOrderId = priorOrderId,
                            outcome = replaceOutcome,
                            globalMessage = "Re-price aborted: prior order #$priorOrderId remained '${replaceOutcome.priorStatus}' after cancel.",
                            closeSheet = false
                        )
                    }
                }
            }

            // Step 8: HIGH-1 Fail-Closed Conflict Check (equity + option legs)
            if (review.draft.isEscalatedReprice && review.executionMode == ExecutionMode.LIVE) {
                val workingOrders = orderRepository.getWorkingOrders(forceRefresh = true).getOrElse { err ->
                    if (err is CancellationException) throw err
                    return OrderSubmissionOutcome.Blocked(
                        message = "Escalated re-price blocked: unable to verify open working orders on Schwab (${err.message ?: "network error"}). Cancel any open working order first.",
                        invalidateReview = false,
                        resetSwipe = true
                    )
                }
                val conflicting = WorkingOrderConflictDetector.findConflictsForTicket(
                    workingOrders = workingOrders,
                    ticket = ticket
                )
                if (conflicting.isNotEmpty()) {
                    val conflictIds = conflicting.joinToString(", ") { it.orderId }
                    return OrderSubmissionOutcome.Blocked(
                        message = "Escalated re-price blocked (double-sell prevented): active working order(s) $conflictIds open. Cancel the open working order first.",
                        invalidateReview = false,
                        resetSwipe = true
                    )
                }
            }

            // Step 9: Walk-Up Branch
            if (review.walkUpConfig.enabled) {
                val validatedLimit = ticket.limitPrice
                    ?.setScale(2, RoundingMode.HALF_UP)
                    ?.takeIf { it > BigDecimal.ZERO }
                val ceiling = review.walkUpConfig.hardCeiling
                    ?.setScale(2, RoundingMode.HALF_UP)
                    ?.takeIf { it > BigDecimal.ZERO }
                if (validatedLimit == null || ceiling == null) {
                    shouldInvalidate = true
                    return OrderSubmissionOutcome.Blocked(
                        message = "Walk-Up requires valid positive limit price and max ceiling.",
                        invalidateReview = true,
                        resetSwipe = true
                    )
                }
                val isDebitWalkUp = MidPriceWalkUpController.isDebitOrder(ticket.orderType, ticket.legs)
                if (isDebitWalkUp && ceiling < validatedLimit) {
                    shouldInvalidate = true
                    return OrderSubmissionOutcome.Blocked(
                        message = "Hard Max Walk-Up ceiling ($$ceiling) must be >= limit price ($$validatedLimit) for debit/buy orders.",
                        invalidateReview = true,
                        resetSwipe = true
                    )
                }
                if (!isDebitWalkUp && ceiling > validatedLimit) {
                    shouldInvalidate = true
                    return OrderSubmissionOutcome.Blocked(
                        message = "Hard Min Walk-Down floor ($$ceiling) must be <= limit price ($$validatedLimit) for credit/sell orders.",
                        invalidateReview = true,
                        resetSwipe = true
                    )
                }
                walkUpController.startWalkUp(
                    scope = walkUpScope,
                    initialTicket = ticket,
                    hardMaxCeiling = ceiling,
                    intervalSeconds = review.walkUpConfig.intervalSeconds,
                    autoStep = review.walkUpConfig.autoStep,
                    overriddenRiskCodes = review.overriddenRiskCodes,
                    onTerminalEvent = onWalkUpTerminalEvent
                )
                shouldInvalidate = true
                return OrderSubmissionOutcome.WalkUpArmed(
                    limitPrice = validatedLimit,
                    ceiling = ceiling,
                    globalMessage = "Mid-Price Walk-Up armed ($$validatedLimit -> ceiling $$ceiling)."
                )
            }

            // Step 10: Standard submitOrder Branch
            val submissionResult = orderRepository.submitOrder(
                ticket = ticket,
                risksAcknowledged = true,
                overriddenRiskCodes = review.overriddenRiskCodes,
                simulateImmediateMidFill = review.simulateImmediateMidFill
            ).getOrElse { err ->
                if (err is CancellationException) throw err
                return OrderSubmissionOutcome.Failed(
                    message = err.message ?: "Order submission failed.",
                    invalidateReview = false,
                    resetSwipe = true
                )
            }

            if (review.executionMode == ExecutionMode.SHADOW) {
                portfolioRepository.refreshShadowPortfolio()
            }
            if (review.draft.sentinelRuleId != null && review.draft.isEscalatedReprice) {
                reconcileSentinelRule(
                    ruleId = review.draft.sentinelRuleId,
                    submissionResult = submissionResult,
                    priorOrderId = null
                )
            }
            shouldInvalidate = true
            return OrderSubmissionOutcome.Submitted(
                result = submissionResult,
                globalMessage = "${submissionResult.executionMode.name} ${submissionResult.status}: ${submissionResult.message}",
                closeSheet = true
            )
        } finally {
            if (shouldInvalidate || currentRevision != review.draftRevision) {
                val finalRev = if (shouldInvalidate && currentRevision == review.draftRevision) {
                    revisionCounter.incrementAndGet()
                } else {
                    currentRevision
                }
                _reviewState.compareAndSet(submittingState, OrderReviewState.Editing(finalRev))
            } else {
                _reviewState.compareAndSet(submittingState, OrderReviewState.ReadyToAuthorize(review))
            }
        }
    }

    private suspend fun reconcileSentinelRule(
        ruleId: Long?,
        submissionResult: OrderSubmissionResult,
        priorOrderId: String?
    ) {
        if (ruleId == null) return
        val submittedOrderId = submissionResult.orderId.trim()
        val isFilled = submissionResult.status.trim().equals("FILLED", ignoreCase = true)
        withContext(NonCancellable) {
            if (isFilled) {
                val note = if (priorOrderId != null) {
                    "Escalated exit FILLED ($submittedOrderId) via re-price of #$priorOrderId."
                } else {
                    "Escalated exit FILLED ($submittedOrderId)."
                }
                sentinelRepository.updateRuleStatusWithNote(
                    ruleId = ruleId,
                    status = SentinelRuleStatus.TRIGGERED_FILLED,
                    note = note,
                    lastSubmittedOrderId = submittedOrderId.takeIf { it.isNotBlank() }
                )
            } else {
                val trackableId = submittedOrderId.takeIf {
                    it.isNotBlank() && !submissionResult.status.trim().equals("UNTRACKED", ignoreCase = true)
                }
                val note = if (priorOrderId != null) {
                    "Escalated exit re-priced: #$priorOrderId -> #${submittedOrderId.ifBlank { "UNTRACKED" }} (${submissionResult.status})."
                } else {
                    "Escalated exit submitted (#${submittedOrderId.ifBlank { "UNTRACKED" }}, ${submissionResult.status})."
                }
                sentinelRepository.updateRuleStatusWithNote(
                    ruleId = ruleId,
                    status = SentinelRuleStatus.UNFILLED_ESCALATED,
                    note = note,
                    lastSubmittedOrderId = trackableId
                )
            }
        }
    }

    private suspend fun reconcileSentinelAlreadyFilled(
        ruleId: Long?,
        priorOrderId: String,
        outcome: ReplaceOrderOutcome.AbortedAlreadyFilled
    ) {
        if (ruleId == null || outcome.remainingQuantity > 0.0) return
        withContext(NonCancellable) {
            sentinelRepository.updateRuleStatusWithNote(
                ruleId = ruleId,
                status = SentinelRuleStatus.TRIGGERED_FILLED,
                note = "Prior order #$priorOrderId already ${outcome.priorStatus} — rule marked TRIGGERED_FILLED.",
                lastSubmittedOrderId = priorOrderId
            )
        }
    }
}
