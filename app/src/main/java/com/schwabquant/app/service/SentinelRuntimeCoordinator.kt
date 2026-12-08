package com.schwabquant.app.service

import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MicrostructureEvalOutcome
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.RuleRuntimeTelemetry
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.SentinelServiceStatus
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.OvernightAlertPayload
import com.schwabquant.app.domain.usecase.RuleEvaluationTracker
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

data class TrackedRuntimeEvent(
    val event: SentinelRuntimeEvent,
    val ack: CompletableDeferred<Unit>? = null
)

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
 * Shared runtime coordinator uniting `SentinelForegroundService`, `AntiStopHuntEvaluator`,
 * `SentinelExecutionStateMachine`, `OvernightAlertBuilder`, and the Shadow Mode Tick Replay Simulator.
 */
@Singleton
class SentinelRuntimeCoordinator(
    private val sentinelRepository: SentinelRepository,
    private val antiStopHuntEvaluator: AntiStopHuntEvaluator,
    private val marketSessionResolver: MarketSessionResolver,
    private val executionStateMachine: SentinelExecutionStateMachine,
    private val alertBuilder: OvernightAlertBuilder,
    private val streamerClient: SchwabStreamerClient,
    private val preferences: AppPreferencesDataStore,
    private val stagedOrderHolder: StagedOrderHolder,
    private val chandelierCoordinator: SentinelChandelierCoordinator? = null
) {

    @Inject
    constructor(
        sentinelRepository: SentinelRepository,
        antiStopHuntEvaluator: AntiStopHuntEvaluator,
        marketSessionResolver: MarketSessionResolver,
        executionStateMachine: SentinelExecutionStateMachine,
        alertBuilder: OvernightAlertBuilder,
        streamerClient: SchwabStreamerClient,
        preferences: AppPreferencesDataStore,
        stagedOrderHolder: StagedOrderHolder,
        chandelierCoordinatorLazy: Lazy<SentinelChandelierCoordinator>
    ) : this(
        sentinelRepository = sentinelRepository,
        antiStopHuntEvaluator = antiStopHuntEvaluator,
        marketSessionResolver = marketSessionResolver,
        executionStateMachine = executionStateMachine,
        alertBuilder = alertBuilder,
        streamerClient = streamerClient,
        preferences = preferences,
        stagedOrderHolder = stagedOrderHolder,
        chandelierCoordinator = chandelierCoordinatorLazy.get()
    )

    private val trackerLock = Any()
    private val chandelierLock = Any()
    private var chandelierPollingJob: Job? = null
    private var chandelierPollingSignature: String? = null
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
            withTimeoutOrNull(EVENT_HANDLING_ACK_TIMEOUT_MS) {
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

    private suspend fun evaluateRuleOnTick(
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

    fun syncChandelierPollingLoop(
        scope: CoroutineScope,
        activeRules: List<SentinelRule>,
        executionMode: ExecutionMode,
        isShuttingDown: () -> Boolean = { false }
    ) {
        val coordinator = chandelierCoordinator ?: return
        val armedChandelier = activeRules.filter {
            it.status == SentinelRuleStatus.ARMED &&
                it.executionMode == executionMode &&
                it.trailingMode == SentinelTrailingMode.CHANDELIER &&
                it.chandelierTimeframe != null
        }
        if (armedChandelier.isEmpty() || isShuttingDown()) {
            stopChandelierPolling()
            return
        }

        val signature = buildString {
            append(executionMode.name)
            append(':')
            armedChandelier
                .sortedBy { it.id }
                .forEach { r ->
                    append(r.id)
                    append('@')
                    append(r.chandelierTimeframe?.dbValue)
                    append(',')
                }
        }

        synchronized(chandelierLock) {
            if (chandelierPollingJob?.isActive == true && chandelierPollingSignature == signature) {
                return
            }
            chandelierPollingJob?.cancel()
            chandelierPollingSignature = signature
            val timeframes: Set<ChandelierBarTimeframe> = armedChandelier
                .mapNotNull { it.chandelierTimeframe }
                .toSet()
            chandelierPollingJob = scope.launch {
                while (isActive && !isShuttingDown()) {
                    coordinator.evaluateArmedChandelierRulesOnce(
                        activeMode = executionMode,
                        scope = scope,
                        isShuttingDown = isShuttingDown,
                        onTriggerSynced = { ruleId -> clearTracker(ruleId) },
                        onTelemetryUpdate = { ruleId, telemetry ->
                            _ruleTelemetry.update { it + (ruleId to telemetry) }
                        },
                        onDispatchTriggeredExit = { dispatchScope, triggeredRule, quote, session, reasonTag, rollbackPreTrigger ->
                            launchTrackedExecution(
                                scope = dispatchScope,
                                rule = triggeredRule,
                                quote = quote,
                                session = session,
                                bypassHoldTimer = true,
                                triggerReasonTag = reasonTag,
                                onNonTerminalRollback = rollbackPreTrigger
                            )
                        },
                        onDispatchOvernightAlert = { dispatchScope, triggeredRule, quote, reasonTag ->
                            dispatchChandelierOvernightAlert(
                                scope = dispatchScope,
                                rule = triggeredRule,
                                quote = quote,
                                reasonTag = reasonTag
                            )
                        }
                    )
                    if (!isActive || isShuttingDown()) break
                    val delayMs = SentinelChandelierCoordinator.computeNextPollDelayMs(
                        activeTimeframes = timeframes,
                        nowInstant = Instant.now()
                    )
                    delay(delayMs)
                }
            }
        }
    }

    fun stopChandelierPolling() {
        synchronized(chandelierLock) {
            chandelierPollingJob?.cancel()
            chandelierPollingJob = null
            chandelierPollingSignature = null
        }
    }

    private suspend fun dispatchChandelierOvernightAlert(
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

    // -------------------------------------------------------------------------
    // Shadow Mode Tick Replay Simulator (Strictly disabled in LIVE mode!)
    // -------------------------------------------------------------------------

    suspend fun simulateStopHuntWick(rule: SentinelRule, scope: CoroutineScope): Result<String> =
        runShadowSimulation(rule) { activeRule, trigger, baseTime ->
            clearTracker(activeRule.id)
            val isShortSide = activeRule.ruleType == SentinelRuleType.SHORT_STOP_LOSS ||
                (activeRule.ruleType == SentinelRuleType.TAKE_PROFIT && activeRule.isShortPosition)

            val breachBid = if (isShortSide) trigger + 0.30 else (trigger - 0.80).coerceAtLeast(0.05)
            val breachAsk = if (isShortSide) trigger + 0.50 else (breachBid + 0.12)

            val wickTick = LiveEquityQuote(
                symbol = activeRule.symbol,
                bidPrice = breachBid,
                askPrice = breachAsk,
                lastPrice = breachBid,
                securityStatus = "Normal",
                receivedAtEpochMs = baseTime
            )
            ensureStillShadowMode()
            evaluateRuleOnTick(activeRule, wickTick, MarketSessionWindow.AFTER_HOURS, baseTime, scope)

            val recoverBid = if (isShortSide) (trigger - 0.60).coerceAtLeast(0.05) else trigger + 0.60
            val recoverAsk = recoverBid + 0.10
            val recoveryTick = LiveEquityQuote(
                symbol = activeRule.symbol,
                bidPrice = recoverBid,
                askPrice = recoverAsk,
                lastPrice = recoverBid,
                securityStatus = "Normal",
                receivedAtEpochMs = baseTime + 2_000L
            )
            ensureStillShadowMode()
            evaluateRuleOnTick(activeRule, recoveryTick, MarketSessionWindow.AFTER_HOURS, baseTime + 2_000L, scope)

            val msg = "Stop-Hunt Wick defeated on ${activeRule.symbol}: 2s flash wick reset back to WATCHING (0 orders submitted)."
            ensureStillShadowMode()
            sentinelRepository.recordAuditEvent(
                category = "SHADOW_SIM_STOP_HUNT_WICK",
                severity = "INFO",
                symbol = activeRule.symbol,
                executionMode = ExecutionMode.SHADOW.name,
                message = msg
            )
            msg
        }

    suspend fun simulateSpreadBlowout(rule: SentinelRule, scope: CoroutineScope): Result<String> =
        runShadowSimulation(rule) { activeRule, trigger, baseTime ->
            clearTracker(activeRule.id)
            val bid = (trigger - 2.00).coerceAtLeast(1.00)
            val ask = bid * 1.08 // 7.7% spread blowout
            val wideTick = LiveEquityQuote(
                symbol = activeRule.symbol,
                bidPrice = bid,
                askPrice = ask,
                lastPrice = bid,
                securityStatus = "Normal",
                receivedAtEpochMs = baseTime
            )
            ensureStillShadowMode()
            evaluateRuleOnTick(activeRule, wideTick, MarketSessionWindow.AFTER_HOURS, baseTime, scope)

            val msg = "Spread Blowout suppressed on ${activeRule.symbol} (spread ~7.7% > max ${activeRule.maxSpreadPct}%): execution paused, 0 orders submitted."
            ensureStillShadowMode()
            sentinelRepository.recordAuditEvent(
                category = "SHADOW_SIM_SPREAD_BLOWOUT",
                severity = "INFO",
                symbol = activeRule.symbol,
                executionMode = ExecutionMode.SHADOW.name,
                message = msg
            )
            msg
        }

    suspend fun simulateConfirmedPmBreak(rule: SentinelRule, scope: CoroutineScope): Result<String> =
        runShadowSimulation(rule) { activeRule, trigger, baseTime ->
            clearTracker(activeRule.id)

            if (activeRule.ruleType == SentinelRuleType.DIP_BUY_ANTI_KNIFE) {
                val lowBid = (trigger - 1.50).coerceAtLeast(1.00)
                val bounceStep = (lowBid * (activeRule.antiKnifeBouncePct / 100.0 + 0.002)).coerceAtLeast(0.10)
                val ticks = listOf(
                    lowBid to baseTime,
                    (lowBid + bounceStep * 0.4) to (baseTime + 2_000L),
                    (lowBid + bounceStep * 0.8) to (baseTime + 4_000L),
                    (lowBid + bounceStep * 1.2) to (baseTime + 6_000L)
                )
                ticks.forEach { (b, ts) ->
                    ensureStillShadowMode()
                    val q = LiveEquityQuote(
                        symbol = activeRule.symbol,
                        bidPrice = b,
                        askPrice = b + 0.08,
                        lastPrice = b,
                        securityStatus = "Normal",
                        receivedAtEpochMs = ts
                    )
                    evaluateRuleOnTick(activeRule, q, MarketSessionWindow.AFTER_HOURS, ts, scope)
                }
                ensureStillShadowMode()
                val payload = alertBuilder.buildDipBuyStagingPayload(
                    activeRule,
                    LiveEquityQuote(
                        symbol = activeRule.symbol,
                        bidPrice = lowBid + bounceStep * 1.2,
                        askPrice = lowBid + bounceStep * 1.2 + 0.08
                    )
                )
                stagedOrderHolder.stageDraft(payload.stagedOrderDraft)
                return@runShadowSimulation "Anti-Knife Dip stabilized on ${activeRule.symbol} — staged SEAMLESS LIMIT buy in Order Ticket for Biometric confirmation (zero auto-buy)."
            }

            val tickCount = activeRule.minConsecutiveTicks.coerceAtLeast(3)
            val holdMs = (activeRule.holdSeconds.coerceAtLeast(1) + 2) * 1_000L
            val stepMs = (holdMs / (tickCount - 1).coerceAtLeast(1)).coerceAtLeast(1_000L)

            val isUpwardTrigger = activeRule.ruleType == SentinelRuleType.SHORT_STOP_LOSS ||
                (activeRule.ruleType == SentinelRuleType.TAKE_PROFIT && !activeRule.isShortPosition)

            var finalQuote = LiveEquityQuote(symbol = activeRule.symbol)
            for (i in 0 until tickCount) {
                ensureStillShadowMode()
                val ts = baseTime + i * stepMs
                val bid = if (isUpwardTrigger) {
                    trigger + 0.35 + i * 0.05
                } else {
                    (trigger - 0.35 - i * 0.05).coerceAtLeast(0.50)
                }
                val ask = bid + 0.08
                finalQuote = LiveEquityQuote(
                    symbol = activeRule.symbol,
                    bidPrice = bid,
                    askPrice = ask,
                    lastPrice = bid,
                    securityStatus = "Normal",
                    receivedAtEpochMs = ts
                )
                if (i < tickCount - 1) {
                    evaluateRuleOnTick(activeRule, finalQuote, MarketSessionWindow.AFTER_HOURS, ts, scope)
                } else {
                    // Run final confirmed evaluation synchronously to return direct outcome feedback
                    val eval = synchronized(trackerLock) {
                        val evaluated = antiStopHuntEvaluator.evaluateTick(
                            rule = activeRule,
                            quote = finalQuote,
                            session = MarketSessionWindow.AFTER_HOURS,
                            tracker = trackers[activeRule.id] ?: RuleEvaluationTracker(),
                            nowEpochMs = ts
                        )
                        trackers[activeRule.id] = evaluated.tracker
                        val telemetry = RuleRuntimeTelemetry(
                            ruleId = activeRule.id,
                            outcome = evaluated.outcome,
                            elapsedHoldSeconds = evaluated.elapsedSeconds,
                            consecutiveTicks = evaluated.tracker.consecutiveBreachTicks,
                            bid = finalQuote.bidPrice,
                            ask = finalQuote.askPrice,
                            spreadPct = evaluated.spreadPct,
                            detailMessage = evaluated.detailMessage
                        )
                        _ruleTelemetry.update { it + (activeRule.id to telemetry) }
                        evaluated
                    }
                    if (eval.outcome == MicrostructureEvalOutcome.CONFIRMED_EXECUTE) {
                        ensureStillShadowMode()
                        _activeExecutionCount.update { it + 1 }
                        val outcome = try {
                            executionStateMachine.executeTriggeredRule(
                                rule = activeRule,
                                quote = finalQuote,
                                session = MarketSessionWindow.AFTER_HOURS,
                                allowSessionOverride = true
                            ).also { out ->
                                handleExecutionOutcome(activeRule, out)
                            }
                        } finally {
                            _activeExecutionCount.update { (it - 1).coerceAtLeast(0) }
                        }
                        return@runShadowSimulation when (outcome) {
                            is SentinelExecutionOutcome.Filled -> outcome.message
                            is SentinelExecutionOutcome.AbortedNoPosition -> outcome.reason
                            is SentinelExecutionOutcome.UnfilledEscalated -> outcome.message
                            is SentinelExecutionOutcome.Failed -> outcome.reason
                            else -> "Confirmed PM break processed for ${activeRule.symbol}."
                        }
                    }
                }
            }
            "Confirmed PM break simulated for ${activeRule.symbol}."
        }

    suspend fun simulateOvernightAlert(rule: SentinelRule, scope: CoroutineScope): Result<String> =
        runShadowSimulation(rule) { activeRule, trigger, baseTime ->
            clearTracker(activeRule.id)
            val isShortSide = activeRule.ruleType == SentinelRuleType.SHORT_STOP_LOSS ||
                (activeRule.ruleType == SentinelRuleType.TAKE_PROFIT && activeRule.isShortPosition)
            val bid = if (isShortSide) trigger + 0.90 else (trigger - 0.90).coerceAtLeast(0.50)
            val ask = bid + 0.20

            val overnightQuote = LiveEquityQuote(
                symbol = activeRule.symbol,
                bidPrice = bid,
                askPrice = ask,
                lastPrice = bid,
                markPrice = bid,
                securityStatus = "Closed",
                receivedAtEpochMs = baseTime
            )
            ensureStillShadowMode()
            evaluateRuleOnTick(activeRule, overnightQuote, MarketSessionWindow.OVERNIGHT_EXTO, baseTime, scope)

            ensureStillShadowMode()
            val payload = alertBuilder.buildOvernightAlert(activeRule, overnightQuote)
            stagedOrderHolder.stageDraft(payload.stagedOrderDraft)
            "Overnight EXTO alert fired on ${activeRule.symbol}: ZERO order submitted; staged 7:00 AM SEAMLESS LIMIT in Order Ticket."
        }

    private suspend fun ensureStillShadowMode() {
        if (preferences.isLiveMode.first()) {
            throw IllegalStateException("Tick Replay Simulator aborted: execution mode switched to LIVE.")
        }
    }

    private suspend fun runShadowSimulation(
        rule: SentinelRule,
        block: suspend (activeRule: SentinelRule, trigger: Double, baseTime: Long) -> String
    ): Result<String> {
        if (preferences.isLiveMode.first()) {
            return Result.failure(
                IllegalStateException("Tick Replay Simulator is strictly disabled in LIVE mode.")
            )
        }
        if (rule.executionMode != ExecutionMode.SHADOW) {
            return Result.failure(
                IllegalStateException(
                    "Tick Replay Simulator only allows SHADOW-mode rules (blocked ${rule.executionMode.name} rule #${rule.id})."
                )
            )
        }
        val activeRule = if (rule.status != SentinelRuleStatus.ARMED) {
            sentinelRepository.updateRuleStatusWithNote(rule.id, SentinelRuleStatus.ARMED, null)
            rule.copy(status = SentinelRuleStatus.ARMED, lastTriggerNote = null)
        } else {
            rule
        }
        val trigger = activeRule.triggerPrice.toDouble().coerceAtLeast(1.0)
        val baseTime = System.currentTimeMillis()
        return runCatching { block(activeRule, trigger, baseTime) }
    }

    companion object {
        const val ORPHANED_EXECUTING_NOTE = "Interrupted mid-exit — verify position/orders"
        private const val EVENT_HANDLING_ACK_TIMEOUT_MS = 2_000L
    }
}
