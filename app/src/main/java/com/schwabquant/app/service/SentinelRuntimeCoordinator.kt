package com.schwabquant.app.service

import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MicrostructureEvalOutcome
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.RuleRuntimeTelemetry
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelServiceStatus
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.OvernightAlertPayload
import com.schwabquant.app.domain.usecase.RuleEvaluationTracker
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

data class TrackedRuntimeEvent(
    val event: SentinelRuntimeEvent,
    val ack: CompletableDeferred<Unit>? = null
)

data class DisarmAllResult(
    val executionMode: ExecutionMode,
    val hasInFlightExecutions: Boolean
)

/**
 * Direct sink implemented by `SentinelRuntimeCoordinator` so `SentinelChandelierCoordinator`
 * emits telemetry, trigger-sync resets, and exit/alert dispatches without callback lambdas.
 */
interface SentinelChandelierSink {
    fun onChandelierTriggerSynced(ruleId: Long)
    fun onChandelierTelemetryUpdated(ruleId: Long, telemetry: RuleRuntimeTelemetry)
    fun dispatchChandelierTriggeredExit(
        scope: CoroutineScope,
        rule: SentinelRule,
        quote: LiveEquityQuote,
        session: MarketSessionWindow,
        reasonTag: String,
        onNonTerminalRollback: suspend () -> Unit
    ): Boolean

    suspend fun dispatchChandelierOvernightAlert(
        scope: CoroutineScope,
        rule: SentinelRule,
        quote: LiveEquityQuote,
        reasonTag: String
    ): Boolean
}

sealed interface SentinelRuntimeEvent {
    data class OrderFilled(
        val ruleId: Long,
        val symbol: String,
        val orderId: String,
        val message: String
    ) : SentinelRuntimeEvent

    data class UnfilledEscalated(
        val ruleId: Long,
        val symbol: String,
        val orderId: String,
        val repriceDraft: OrderDraft,
        val message: String,
        val executionMode: ExecutionMode = ExecutionMode.SHADOW
    ) : SentinelRuntimeEvent

    data class OvernightAlert(
        val payload: OvernightAlertPayload
    ) : SentinelRuntimeEvent

    data class DipBuyAlert(
        val payload: OvernightAlertPayload
    ) : SentinelRuntimeEvent

    data class OrphanedRulesRecovered(
        val rules: List<SentinelRule>
    ) : SentinelRuntimeEvent

    data class InfoMessage(
        val message: String
    ) : SentinelRuntimeEvent
}

/**
 * Shared runtime coordinator uniting `SentinelSessionController`, `AntiStopHuntEvaluator`,
 * `SentinelExecutionStateMachine`, `OvernightAlertBuilder`, and `SentinelChandelierSink`.
 */
@Singleton
class SentinelRuntimeCoordinator private constructor(
    private val sentinelRepository: SentinelRepository,
    private val antiStopHuntEvaluator: AntiStopHuntEvaluator,
    private val marketSessionResolver: MarketSessionResolver,
    private val executionStateMachine: SentinelExecutionStateMachine,
    private val alertBuilder: OvernightAlertBuilder,
    private val preferences: AppPreferencesDataStore,
    private val shortDteCoordinator: ShortDteSentinelCoordinator?,
    private val eventHandlingAckTimeoutMs: Long
) : SentinelChandelierSink {

    @Inject
    constructor(
        sentinelRepository: SentinelRepository,
        antiStopHuntEvaluator: AntiStopHuntEvaluator,
        marketSessionResolver: MarketSessionResolver,
        executionStateMachine: SentinelExecutionStateMachine,
        alertBuilder: OvernightAlertBuilder,
        preferences: AppPreferencesDataStore,
        shortDteCoordinator: ShortDteSentinelCoordinator
    ) : this(
        sentinelRepository = sentinelRepository,
        antiStopHuntEvaluator = antiStopHuntEvaluator,
        marketSessionResolver = marketSessionResolver,
        executionStateMachine = executionStateMachine,
        alertBuilder = alertBuilder,
        preferences = preferences,
        shortDteCoordinator = shortDteCoordinator,
        eventHandlingAckTimeoutMs = EVENT_HANDLING_ACK_TIMEOUT_MS
    )

    constructor(
        sentinelRepository: SentinelRepository,
        antiStopHuntEvaluator: AntiStopHuntEvaluator,
        marketSessionResolver: MarketSessionResolver,
        executionStateMachine: SentinelExecutionStateMachine,
        alertBuilder: OvernightAlertBuilder,
        preferences: AppPreferencesDataStore
    ) : this(
        sentinelRepository = sentinelRepository,
        antiStopHuntEvaluator = antiStopHuntEvaluator,
        marketSessionResolver = marketSessionResolver,
        executionStateMachine = executionStateMachine,
        alertBuilder = alertBuilder,
        preferences = preferences,
        shortDteCoordinator = null,
        eventHandlingAckTimeoutMs = EVENT_HANDLING_ACK_TIMEOUT_MS
    )

    private val trackerLock = Any()
    private val trackers = ConcurrentHashMap<Long, RuleEvaluationTracker>()
    private val inFlightAlertRuleIds: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    private val _serviceStatus = MutableStateFlow(
        SentinelServiceStatus(
            activeSession = marketSessionResolver.resolve()
        )
    )
    val serviceStatus: StateFlow<SentinelServiceStatus> = _serviceStatus.asStateFlow()

    private val _ruleTelemetry = MutableStateFlow<Map<Long, RuleRuntimeTelemetry>>(emptyMap())
    val ruleTelemetry: StateFlow<Map<Long, RuleRuntimeTelemetry>> = _ruleTelemetry.asStateFlow()

    private val _runtimeEvents = MutableSharedFlow<SentinelRuntimeEvent>(extraBufferCapacity = 32)
    val runtimeEvents: SharedFlow<SentinelRuntimeEvent> = _runtimeEvents.asSharedFlow()

    private val _trackedRuntimeEvents = MutableSharedFlow<TrackedRuntimeEvent>(extraBufferCapacity = 32)
    val trackedRuntimeEvents: SharedFlow<TrackedRuntimeEvent> = _trackedRuntimeEvents.asSharedFlow()

    private val _activeExecutionCount = MutableStateFlow(0)
    val activeExecutionCount: StateFlow<Int> = _activeExecutionCount.asStateFlow()

    private suspend fun emitRuntimeEventAndAwaitHandled(event: SentinelRuntimeEvent) {
        _runtimeEvents.emit(event)
        if (_trackedRuntimeEvents.subscriptionCount.value > 0) {
            val ack = CompletableDeferred<Unit>()
            _trackedRuntimeEvents.emit(TrackedRuntimeEvent(event, ack))
            withTimeoutOrNull(eventHandlingAckTimeoutMs) {
                ack.await()
            }
        }
    }

    fun updateServiceStatus(transform: (SentinelServiceStatus) -> SentinelServiceStatus) {
        _serviceStatus.update(transform)
    }

    fun clearTracker(ruleId: Long) {
        synchronized(trackerLock) {
            trackers.remove(ruleId)
            _ruleTelemetry.update { it - ruleId }
        }
    }

    fun clearAllTrackers() {
        synchronized(trackerLock) {
            trackers.clear()
            _ruleTelemetry.update { emptyMap() }
        }
    }

    /**
     * Unified mode-scoped Disarm All flow shared by `SentinelSessionController` (notification action)
     * and `SentinelViewModel` (UI Command Center action).
     */
    suspend fun disarmAllActiveModeRules(
        note: String,
        auditMessage: (ExecutionMode) -> String,
        fallbackMode: ExecutionMode = ExecutionMode.SHADOW
    ): DisarmAllResult {
        val activeMode = try {
            preferences.executionMode.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            fallbackMode
        }
        try {
            sentinelRepository.disarmAllRules(
                executionMode = activeMode,
                note = note
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort DB disarm; still clear trackers & audit
        }
        clearAllTrackers()
        try {
            shortDteCoordinator?.disarmMode(
                mode = activeMode,
                reason = note
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort Short-DTE disarm; live lease revocation already guarded inside coordinator
        }
        try {
            sentinelRepository.recordAuditEvent(
                category = "SENTINEL_DISARM_ALL",
                severity = "WARNING",
                symbol = null,
                executionMode = activeMode.name,
                message = auditMessage(activeMode)
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort audit logging
        }
        return DisarmAllResult(
            executionMode = activeMode,
            hasInFlightExecutions = activeExecutionCount.value > 0 ||
                (shortDteCoordinator?.activeExecutionCount?.value ?: 0) > 0
        )
    }

    /**
     * Safeguard #5 + M-5: Recover any orphaned rules stuck in `EXECUTING` after an unexpected OS kill
     * or reboot by escalating them to `UNFILLED_ESCALATED` without blindly re-submitting orders,
     * excluding rules actively running in-memory and attributing audit entries to `rule.executionMode.name`.
     */
    suspend fun recoverOrphanedExecutingRules(): List<SentinelRule> {
        val activeIds = executionStateMachine.getActiveRuleIds()
        val orphaned = sentinelRepository.getRulesByStatus(SentinelRuleStatus.EXECUTING)
            .filter { it.id !in activeIds }
        if (orphaned.isEmpty()) return emptyList()

        orphaned.forEach { rule ->
            sentinelRepository.updateRuleStatusWithNote(
                ruleId = rule.id,
                status = SentinelRuleStatus.UNFILLED_ESCALATED,
                note = ORPHANED_EXECUTING_NOTE
            )
            sentinelRepository.recordAuditEvent(
                category = "SENTINEL_ORPHANED_EXECUTING_RECOVERED",
                severity = "CRITICAL",
                symbol = rule.symbol,
                executionMode = rule.executionMode.name,
                message = "Rule #${rule.id} (${rule.symbol}) found in EXECUTING on startup — $ORPHANED_EXECUTING_NOTE"
            )
            clearTracker(rule.id)
        }
        emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.OrphanedRulesRecovered(orphaned))
        return orphaned
    }

    /**
     * Evaluates an incoming Level-1 Equity quote against every currently ARMED rule matching its symbol
     * and the currently active ExecutionMode (C-5 Shadow/Live isolation).
     */
    suspend fun evaluateIncomingQuote(
        quote: LiveEquityQuote,
        scope: CoroutineScope,
        sessionOverride: MarketSessionWindow? = null,
        nowEpochMs: Long = quote.receivedAtEpochMs.takeIf { it > 0L } ?: System.currentTimeMillis()
    ) {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(quote.symbol)
        val activeMode = if (preferences.isLiveMode.first()) ExecutionMode.LIVE else ExecutionMode.SHADOW
        val armedRules = sentinelRepository.getArmedRulesOnce()
            .filter {
                it.executionMode == activeMode &&
                    SchwabSymbolNormalizer.toDisplaySymbol(it.symbol) == displaySym
            }
        if (armedRules.isEmpty()) return

        val session = sessionOverride ?: marketSessionResolver.resolve()
        for (rule in armedRules) {
            evaluateRuleOnTick(rule, quote, session, nowEpochMs, scope)
        }
    }

    internal suspend fun evaluateRuleOnTick(
        rule: SentinelRule,
        quote: LiveEquityQuote,
        session: MarketSessionWindow,
        nowEpochMs: Long,
        scope: CoroutineScope
    ) {
        if (rule.trailingMode == SentinelTrailingMode.CHANDELIER) {
            val chState = rule.chandelierState
            if (chState == null) {
                val telemetry = RuleRuntimeTelemetry(
                    ruleId = rule.id,
                    outcome = MicrostructureEvalOutcome.IGNORED_BAD_QUOTE_OR_HALTED,
                    bid = quote.bidPrice,
                    ask = quote.askPrice,
                    spreadPct = quote.spreadPct,
                    detailMessage = "Corrupt Chandelier state — fail-closed (no automated execution)."
                )
                _ruleTelemetry.update { it + (rule.id to telemetry) }
                return
            }
            if (chState.config.triggerMode == ChandelierTriggerMode.BAR_CLOSE) {
                val tfLabel = rule.chandelierTimeframe?.dbValue ?: "1D"
                val telemetry = RuleRuntimeTelemetry(
                    ruleId = rule.id,
                    outcome = MicrostructureEvalOutcome.WATCHING,
                    bid = quote.bidPrice,
                    ask = quote.askPrice,
                    spreadPct = quote.spreadPct,
                    detailMessage = "Chandelier Bar-Close ($tfLabel) — waiting for settled bar vs $${rule.triggerPrice.toPlainString()}."
                )
                _ruleTelemetry.update { it + (rule.id to telemetry) }
                return
            }
        }

        val eval = synchronized(trackerLock) {
            val currentTracker = trackers[rule.id] ?: RuleEvaluationTracker()
            val evaluated = antiStopHuntEvaluator.evaluateTick(
                rule = rule,
                quote = quote,
                session = session,
                tracker = currentTracker,
                nowEpochMs = nowEpochMs
            )
            trackers[rule.id] = evaluated.tracker
            val telemetry = RuleRuntimeTelemetry(
                ruleId = rule.id,
                outcome = evaluated.outcome,
                elapsedHoldSeconds = evaluated.elapsedSeconds,
                consecutiveTicks = evaluated.tracker.consecutiveBreachTicks,
                bid = quote.bidPrice,
                ask = quote.askPrice,
                spreadPct = evaluated.spreadPct,
                detailMessage = evaluated.detailMessage
            )
            _ruleTelemetry.update { it + (rule.id to telemetry) }
            evaluated
        }

        when (eval.outcome) {
            MicrostructureEvalOutcome.CONFIRMED_EXECUTE -> {
                launchTrackedExecution(
                    scope = scope,
                    rule = rule,
                    quote = quote,
                    session = session
                )
            }

            MicrostructureEvalOutcome.CONFIRMED_DIP_ALERT -> {
                if (inFlightAlertRuleIds.add(rule.id)) {
                    try {
                        launchTrackedAction(
                            scope = scope,
                            onFinally = { inFlightAlertRuleIds.remove(rule.id) }
                        ) {
                            val outcome = executionStateMachine.executeTriggeredRule(
                                rule = rule,
                                quote = quote,
                                session = session
                            )
                            handleExecutionOutcome(rule, outcome)
                        }
                    } catch (t: Throwable) {
                        inFlightAlertRuleIds.remove(rule.id)
                        throw t
                    }
                }
            }

            MicrostructureEvalOutcome.OVERNIGHT_ALERT_ONLY -> {
                if (inFlightAlertRuleIds.add(rule.id)) {
                    try {
                        val payload = alertBuilder.buildOvernightAlert(rule, quote)
                        val note = "Overnight EXTO breach @ $${eval.evaluatedPrice ?: rule.triggerPrice} — alert only (zero API order)."
                        launchTrackedAction(
                            scope = scope,
                            onFinally = { inFlightAlertRuleIds.remove(rule.id) }
                        ) {
                            sentinelRepository.updateRuleStatusWithNote(
                                rule.id,
                                SentinelRuleStatus.ALERTED,
                                note
                            )
                            sentinelRepository.recordAuditEvent(
                                category = "SENTINEL_OVERNIGHT_ALERT",
                                severity = "INFO",
                                symbol = rule.symbol,
                                executionMode = rule.executionMode.name,
                                message = note
                            )
                            clearTracker(rule.id)
                            emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.OvernightAlert(payload))
                        }
                    } catch (t: Throwable) {
                        inFlightAlertRuleIds.remove(rule.id)
                        throw t
                    }
                }
            }

            else -> Unit
        }
    }

    /**
     * Synchronous final-tick evaluation & execution helper strictly for `ShadowReplaySimulator`.
     * Refuses non-SHADOW rules and re-verifies Shadow Mode before invoking `executionStateMachine`.
     */
    internal suspend fun evaluateAndExecuteShadowTickSynchronously(
        rule: SentinelRule,
        quote: LiveEquityQuote,
        session: MarketSessionWindow,
        nowEpochMs: Long,
        beforeExecuteCheck: suspend () -> Unit
    ): SentinelExecutionOutcome? {
        check(rule.executionMode == ExecutionMode.SHADOW) {
            "Synchronous shadow tick execution blocked for ${rule.executionMode.name} rule #${rule.id}."
        }
        val eval = synchronized(trackerLock) {
            val evaluated = antiStopHuntEvaluator.evaluateTick(
                rule = rule,
                quote = quote,
                session = session,
                tracker = trackers[rule.id] ?: RuleEvaluationTracker(),
                nowEpochMs = nowEpochMs
            )
            trackers[rule.id] = evaluated.tracker
            val telemetry = RuleRuntimeTelemetry(
                ruleId = rule.id,
                outcome = evaluated.outcome,
                elapsedHoldSeconds = evaluated.elapsedSeconds,
                consecutiveTicks = evaluated.tracker.consecutiveBreachTicks,
                bid = quote.bidPrice,
                ask = quote.askPrice,
                spreadPct = evaluated.spreadPct,
                detailMessage = evaluated.detailMessage
            )
            _ruleTelemetry.update { it + (rule.id to telemetry) }
            evaluated
        }
        if (eval.outcome != MicrostructureEvalOutcome.CONFIRMED_EXECUTE) {
            return null
        }
        beforeExecuteCheck()
        check(!preferences.isLiveMode.first()) {
            "Tick Replay Simulator aborted: execution mode switched to LIVE."
        }
        _activeExecutionCount.update { it + 1 }
        return try {
            executionStateMachine.executeTriggeredRule(
                rule = rule,
                quote = quote,
                session = session,
                allowSessionOverride = true
            ).also { out ->
                handleExecutionOutcome(rule, out)
            }
        } finally {
            _activeExecutionCount.update { (it - 1).coerceAtLeast(0) }
        }
    }

    override fun onChandelierTriggerSynced(ruleId: Long) {
        clearTracker(ruleId)
    }

    override fun onChandelierTelemetryUpdated(ruleId: Long, telemetry: RuleRuntimeTelemetry) {
        _ruleTelemetry.update { it + (ruleId to telemetry) }
    }

    override fun dispatchChandelierTriggeredExit(
        scope: CoroutineScope,
        rule: SentinelRule,
        quote: LiveEquityQuote,
        session: MarketSessionWindow,
        reasonTag: String,
        onNonTerminalRollback: suspend () -> Unit
    ): Boolean = launchTrackedExecution(
        scope = scope,
        rule = rule,
        quote = quote,
        session = session,
        bypassHoldTimer = true,
        triggerReasonTag = reasonTag,
        onNonTerminalRollback = onNonTerminalRollback
    )

    override suspend fun dispatchChandelierOvernightAlert(
        scope: CoroutineScope,
        rule: SentinelRule,
        quote: LiveEquityQuote,
        reasonTag: String
    ): Boolean {
        if (!scope.isActive) return false
        if (!inFlightAlertRuleIds.add(rule.id)) return false
        var committed = false
        return try {
            val payload = alertBuilder.buildOvernightAlert(rule, quote)
            val note = "Chandelier $reasonTag @ $${rule.triggerPrice.toPlainString()} during Overnight EXTO — alert only (zero API order)."
            withContext(NonCancellable) {
                sentinelRepository.updateRuleStatusWithNote(
                    rule.id,
                    SentinelRuleStatus.ALERTED,
                    note
                )
                sentinelRepository.recordAuditEvent(
                    category = "SENTINEL_CHANDELIER_OVERNIGHT_ALERT",
                    severity = "INFO",
                    symbol = rule.symbol,
                    executionMode = rule.executionMode.name,
                    message = note
                )
            }
            committed = true
            clearTracker(rule.id)
            launchTrackedAction(
                scope = scope,
                onFinally = { inFlightAlertRuleIds.remove(rule.id) }
            ) {
                emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.OvernightAlert(payload))
            }
            true
        } catch (ce: CancellationException) {
            if (!committed) inFlightAlertRuleIds.remove(rule.id)
            throw ce
        } catch (_: Throwable) {
            if (!committed) inFlightAlertRuleIds.remove(rule.id)
            committed
        }
    }

    private fun launchTrackedExecution(
        scope: CoroutineScope,
        rule: SentinelRule,
        quote: LiveEquityQuote,
        session: MarketSessionWindow,
        bypassHoldTimer: Boolean = false,
        triggerReasonTag: String? = null,
        onNonTerminalRollback: (suspend () -> Unit)? = null
    ): Boolean = launchTrackedAction(scope) {
        try {
            val outcome = executionStateMachine.executeTriggeredRule(
                rule = rule,
                quote = quote,
                session = session,
                bypassHoldTimer = bypassHoldTimer,
                triggerReasonTag = triggerReasonTag
            )
            handleExecutionOutcome(rule, outcome)
        } finally {
            if (onNonTerminalRollback != null) {
                withContext(NonCancellable) {
                    val freshRule = sentinelRepository.getRuleById(rule.id)
                    if (freshRule?.status == SentinelRuleStatus.ARMED &&
                        freshRule.chandelierState?.phase == ChandelierPhase.TRIGGERED &&
                        rule.id !in executionStateMachine.getActiveRuleIds()
                    ) {
                        onNonTerminalRollback()
                    }
                }
            }
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun launchTrackedAction(
        scope: CoroutineScope,
        onFinally: () -> Unit = {},
        block: suspend () -> Unit
    ): Boolean {
        if (!scope.isActive) {
            onFinally()
            return false
        }
        _activeExecutionCount.update { it + 1 }
        val released = AtomicBoolean(false)
        val releaseOnce = {
            if (released.compareAndSet(false, true)) {
                try {
                    onFinally()
                } finally {
                    _activeExecutionCount.update { (it - 1).coerceAtLeast(0) }
                }
            }
        }
        try {
            val job = scope.launch(start = CoroutineStart.ATOMIC) {
                try {
                    block()
                } finally {
                    releaseOnce()
                }
            }
            job.invokeOnCompletion { releaseOnce() }
            return true
        } catch (t: Throwable) {
            releaseOnce()
            throw t
        }
    }

    private suspend fun handleExecutionOutcome(
        rule: SentinelRule,
        outcome: SentinelExecutionOutcome
    ) {
        when (outcome) {
            is SentinelExecutionOutcome.Filled -> {
                clearTracker(rule.id)
                emitRuntimeEventAndAwaitHandled(
                    SentinelRuntimeEvent.OrderFilled(
                        ruleId = rule.id,
                        symbol = rule.symbol,
                        orderId = outcome.orderId,
                        message = outcome.message
                    )
                )
            }

            is SentinelExecutionOutcome.UnfilledEscalated -> {
                clearTracker(rule.id)
                emitRuntimeEventAndAwaitHandled(
                    SentinelRuntimeEvent.UnfilledEscalated(
                        ruleId = rule.id,
                        symbol = rule.symbol,
                        orderId = outcome.orderId,
                        repriceDraft = outcome.repriceDraft,
                        message = outcome.message,
                        executionMode = rule.executionMode
                    )
                )
            }

            is SentinelExecutionOutcome.StagedAlertOnly -> {
                clearTracker(rule.id)
                if (outcome.payload.isDipBuyAlert) {
                    emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.DipBuyAlert(outcome.payload))
                } else {
                    emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.OvernightAlert(outcome.payload))
                }
            }

            is SentinelExecutionOutcome.AbortedNoPosition -> {
                clearTracker(rule.id)
                emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.InfoMessage(outcome.reason))
            }

            is SentinelExecutionOutcome.RejectedOvernight -> {
                emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.InfoMessage(outcome.reason))
            }

            is SentinelExecutionOutcome.Failed -> {
                clearTracker(rule.id)
                emitRuntimeEventAndAwaitHandled(SentinelRuntimeEvent.InfoMessage(outcome.reason))
            }

            is SentinelExecutionOutcome.AlreadyInProgress -> Unit
        }
    }

    companion object {
        const val ORPHANED_EXECUTING_NOTE = "Interrupted mid-exit — verify position/orders"
        private const val EVENT_HANDLING_ACK_TIMEOUT_MS = 2_000L
    }
}
