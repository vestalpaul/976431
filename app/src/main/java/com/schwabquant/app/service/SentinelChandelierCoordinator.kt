package com.schwabquant.app.service

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.chandelier.ChandelierBar
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierState
import com.schwabquant.app.core.quant.chandelier.ChandelierSyncPolicy
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MicrostructureEvalOutcome
import com.schwabquant.app.domain.model.RuleRuntimeTelemetry
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.DayOfWeek
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Automated Chandelier Exit bar-close scheduler, historical ATR warm-up & restart catch-up
 * coordinator, `0.10 * ATR` trigger-price sync driver, and breach dispatcher.
 */
@Singleton
class SentinelChandelierCoordinator(
    private val sentinelRepository: SentinelRepository,
    private val marketDataRepository: MarketDataRepository,
    private val marketSessionResolver: MarketSessionResolver,
    private val streamerClient: SchwabStreamerClient,
    private val preferences: AppPreferencesDataStore,
    private val sink: SentinelChandelierSink,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: Clock = Clock.system(MarketSessionResolver.NY_ZONE)
) {

    @Inject
    constructor(
        sentinelRepository: SentinelRepository,
        marketDataRepository: MarketDataRepository,
        marketSessionResolver: MarketSessionResolver,
        streamerClient: SchwabStreamerClient,
        preferences: AppPreferencesDataStore,
        runtimeCoordinator: SentinelRuntimeCoordinator
    ) : this(
        sentinelRepository = sentinelRepository,
        marketDataRepository = marketDataRepository,
        marketSessionResolver = marketSessionResolver,
        streamerClient = streamerClient,
        preferences = preferences,
        sink = runtimeCoordinator,
        defaultDispatcher = Dispatchers.Default,
        ioDispatcher = Dispatchers.IO,
        clock = Clock.system(MarketSessionResolver.NY_ZONE)
    )

    private val ruleMutexes = ConcurrentHashMap<Long, Mutex>()
    private val pollingLock = Any()
    private var pollingJob: Job? = null
    private var pollingSignature: String? = null

    fun syncPollingLoop(
        scope: CoroutineScope,
        activeRules: List<SentinelRule>,
        executionMode: ExecutionMode,
        isShuttingDown: () -> Boolean = { false }
    ) {
        val armedChandelier = activeRules.filter {
            it.status == SentinelRuleStatus.ARMED &&
                it.executionMode == executionMode &&
                it.trailingMode == SentinelTrailingMode.CHANDELIER &&
                it.chandelierTimeframe != null
        }
        if (armedChandelier.isEmpty() || isShuttingDown()) {
            stopPolling()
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

        synchronized(pollingLock) {
            if (pollingJob?.isActive == true && pollingSignature == signature) {
                return
            }
            pollingJob?.cancel()
            pollingSignature = signature
            val timeframes: Set<ChandelierBarTimeframe> = armedChandelier
                .mapNotNull { it.chandelierTimeframe }
                .toSet()
            pollingJob = scope.launch {
                while (isActive && !isShuttingDown()) {
                    evaluateArmedChandelierRulesOnce(
                        activeMode = executionMode,
                        scope = scope,
                        isShuttingDown = isShuttingDown
                    )
                    if (!isActive || isShuttingDown()) break
                    val delayMs = computeNextPollDelayMs(
                        activeTimeframes = timeframes,
                        nowInstant = clock.instant()
                    )
                    delay(delayMs)
                }
            }
        }
    }

    fun stopPolling() {
        synchronized(pollingLock) {
            pollingJob?.cancel()
            pollingJob = null
            pollingSignature = null
        }
    }

    suspend fun evaluateArmedChandelierRulesOnce(
        activeMode: ExecutionMode,
        scope: CoroutineScope,
        nowEpochSeconds: Long = clock.instant().epochSecond,
        forceRefreshCandles: Boolean = true,
        isShuttingDown: () -> Boolean = { false }
    ) {
        if (isShuttingDown()) return
        val currentMode = if (preferences.isLiveMode.first()) ExecutionMode.LIVE else ExecutionMode.SHADOW
        if (currentMode != activeMode) return

        val armedRules = sentinelRepository.getArmedRulesOnce().filter { rule ->
            rule.executionMode == activeMode &&
                rule.trailingMode == SentinelTrailingMode.CHANDELIER &&
                rule.chandelierTimeframe != null &&
                rule.chandelierState != null
        }
        if (armedRules.isEmpty()) return

        val grouped = armedRules.groupBy { rule ->
            SchwabSymbolNormalizer.toDisplaySymbol(rule.symbol) to rule.chandelierTimeframe!!
        }

        for ((key, rulesForKey) in grouped) {
            if (isShuttingDown()) return
            val (displaySym, timeframe) = key
            val candlesResult = withContext(ioDispatcher) {
                try {
                    marketDataRepository.getChartCandles(
                        symbol = displaySym,
                        timeframe = timeframe.chartTimeframe,
                        executionMode = activeMode,
                        forceRefresh = forceRefreshCandles,
                        allowLiveNetwork = true
                    ).map { it.candles }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            val rawCandles = candlesResult.getOrNull() ?: continue
            val settledBars = withContext(defaultDispatcher) {
                prepareSettledBars(rawCandles, timeframe, nowEpochSeconds)
            }

            for (rule in rulesForKey) {
                if (isShuttingDown()) return
                val mutex = ruleMutexes.computeIfAbsent(rule.id) { Mutex() }
                mutex.withLock {
                    processSingleRuleLocked(
                        ruleId = rule.id,
                        displaySym = displaySym,
                        timeframe = timeframe,
                        settledBars = settledBars,
                        activeMode = activeMode,
                        scope = scope,
                        nowEpochSeconds = nowEpochSeconds,
                        isShuttingDown = isShuttingDown
                    )
                }
            }
        }
    }

    private suspend fun processSingleRuleLocked(
        ruleId: Long,
        displaySym: String,
        timeframe: ChandelierBarTimeframe,
        settledBars: List<ChandelierBar>,
        activeMode: ExecutionMode,
        scope: CoroutineScope,
        nowEpochSeconds: Long,
        isShuttingDown: () -> Boolean
    ) {
        if (isShuttingDown()) return
        val modeNow = if (preferences.isLiveMode.first()) ExecutionMode.LIVE else ExecutionMode.SHADOW
        if (modeNow != activeMode) return

        val latestRule = sentinelRepository.getRuleById(ruleId) ?: return
        if (latestRule.status != SentinelRuleStatus.ARMED ||
            latestRule.executionMode != activeMode ||
            latestRule.trailingMode != SentinelTrailingMode.CHANDELIER
        ) {
            return
        }
        var workingState = latestRule.chandelierState ?: return
        var currentSyncedStop = latestRule.chandelierLastSyncedTriggerPrice
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?: latestRule.triggerPrice.toDouble().takeIf { it.isFinite() && it > 0.0 }
        var lastProcessed = latestRule.chandelierLastProcessedBarEpochSeconds

        if (workingState.phase == ChandelierPhase.TRIGGERED) {
            val restoredPhase = restoreNonTerminalPhase(workingState)
            val repairedState = workingState.copy(phase = restoredPhase)
            val repairedRows = withContext(NonCancellable) {
                sentinelRepository.updateChandelierStateAndTrigger(
                    ruleId = latestRule.id,
                    state = repairedState,
                    lastProcessedBarEpochSeconds = lastProcessed,
                    lastSyncedTriggerPrice = currentSyncedStop,
                    newTriggerPrice = null
                )
            }
            if (repairedRows <= 0) return
            workingState = repairedState
        }

        var warmedSeedApplied = false
        if (!workingState.atrReady &&
            workingState.barsProcessed == 0 &&
            workingState.trWarmupCount == 0
        ) {
            val preEntryBars = settledBars.filter {
                barEndEpochSeconds(it.epochSeconds, timeframe) <= workingState.entryEpochSeconds
            }
            if (preEntryBars.isNotEmpty()) {
                workingState = withContext(defaultDispatcher) {
                    val seed = ChandelierExitEngine.warmUpAtr(
                        priorSettledBars = preEntryBars,
                        atrPeriod = workingState.config.atrPeriod,
                        emaPeriod = workingState.config.extensionEmaPeriod
                    )
                    ChandelierExitEngine.initialize(
                        config = workingState.config,
                        entryPrice = workingState.entryPrice,
                        initialStop = workingState.initialStop,
                        entryEpochSeconds = workingState.entryEpochSeconds,
                        atrSeed = seed
                    )
                }
                warmedSeedApplied = true
            }
        }

        val barsToStep = settledBars.filter {
            barEndEpochSeconds(it.epochSeconds, timeframe) > workingState.entryEpochSeconds &&
                (lastProcessed == null || it.epochSeconds > lastProcessed!!)
        }

        if (barsToStep.isEmpty()) {
            if (warmedSeedApplied) {
                sentinelRepository.updateChandelierStateAndTrigger(
                    ruleId = latestRule.id,
                    state = workingState,
                    lastProcessedBarEpochSeconds = lastProcessed,
                    lastSyncedTriggerPrice = currentSyncedStop,
                    newTriggerPrice = null
                )
            }
            emitNonTriggerTelemetry(latestRule.id, timeframe, workingState, currentSyncedStop)
            return
        }

        for (bar in barsToStep) {
            if (isShuttingDown()) return
            val stepMode = if (preferences.isLiveMode.first()) ExecutionMode.LIVE else ExecutionMode.SHADOW
            if (stepMode != activeMode) return

            val preTriggerState = workingState
            val preTriggerLastProcessed = lastProcessed
            val barForStep = bar.copy(isEntryBar = bar.epochSeconds <= workingState.entryEpochSeconds)
            val prevPhase = workingState.phase
            val stepResult = withContext(defaultDispatcher) {
                if (workingState.config.triggerMode == ChandelierTriggerMode.BAR_CLOSE) {
                    ChandelierExitEngine.step(workingState, barForStep)
                } else {
                    // For INTRABAR_TICK rules, settled historical bars evaluate GAP_OPEN & BAR_CLOSE_BREACH
                    // so defeated intrabar wicks do not falsely freeze ratcheting.
                    val barCloseEvalState = workingState.copy(
                        config = workingState.config.copy(triggerMode = ChandelierTriggerMode.BAR_CLOSE)
                    )
                    val res = ChandelierExitEngine.step(barCloseEvalState, barForStep)
                    res.copy(
                        nextState = res.nextState.copy(config = workingState.config)
                    )
                }
            }

            if (stepResult.event.triggered) {
                val session = marketSessionResolver.resolve(Instant.ofEpochSecond(nowEpochSeconds))
                val liveQuote = streamerClient.liveQuotesSnapshot.value[displaySym]
                if (session.allowsAutomatedExecution && liveQuote != null) {
                    val statusText = liveQuote.securityStatus?.trim().orEmpty()
                    val haltedOrClosed = statusText.equals("Halted", ignoreCase = true) ||
                        statusText.equals("Closed", ignoreCase = true)
                    val spreadPct = liveQuote.spreadPct
                    val effectiveMaxSpread = if (latestRule.maxSpreadPct > 0.0) {
                        latestRule.maxSpreadPct
                    } else if (session == MarketSessionWindow.REGULAR) {
                        AntiStopHuntEvaluator.DEFAULT_RTH_MAX_SPREAD_PCT
                    } else {
                        AntiStopHuntEvaluator.DEFAULT_EXT_MAX_SPREAD_PCT
                    }
                    if (haltedOrClosed || (spreadPct != null && spreadPct.isFinite() && spreadPct > effectiveMaxSpread)) {
                        val detailMsg = if (haltedOrClosed) {
                            "Chandelier ${stepResult.event.triggerReason.name} suppressed ($statusText) on $displaySym."
                        } else {
                            "Chandelier ${stepResult.event.triggerReason.name} suppressed: spread ${fmt2(spreadPct!!)}% > max ${fmt2(effectiveMaxSpread)}%."
                        }
                        sink.onChandelierTelemetryUpdated(
                            latestRule.id,
                            RuleRuntimeTelemetry(
                                ruleId = latestRule.id,
                                outcome = if (haltedOrClosed) {
                                    MicrostructureEvalOutcome.IGNORED_BAD_QUOTE_OR_HALTED
                                } else {
                                    MicrostructureEvalOutcome.SPREAD_BLOWOUT_SUPPRESSED
                                },
                                bid = liveQuote.bidPrice,
                                ask = liveQuote.askPrice,
                                spreadPct = spreadPct,
                                detailMessage = detailMsg
                            )
                        )
                        sentinelRepository.recordAuditEvent(
                            category = "SENTINEL_CHANDELIER_SPREAD_SUPPRESSED",
                            severity = "WARNING",
                            symbol = displaySym,
                            executionMode = activeMode.name,
                            message = detailMsg
                        )
                        return
                    }
                }

                val rowsUpdated = withContext(NonCancellable) {
                    sentinelRepository.updateChandelierStateAndTrigger(
                        ruleId = latestRule.id,
                        state = stepResult.nextState,
                        lastProcessedBarEpochSeconds = bar.epochSeconds,
                        lastSyncedTriggerPrice = currentSyncedStop,
                        newTriggerPrice = null
                    )
                }
                if (rowsUpdated <= 0) return

                val updatedRule = latestRule.copy(
                    chandelierState = stepResult.nextState,
                    chandelierLastProcessedBarEpochSeconds = bar.epochSeconds,
                    chandelierLastSyncedTriggerPrice = currentSyncedStop
                )
                val triggerQuote = buildTriggerQuote(
                    displaySym = displaySym,
                    liveQuote = liveQuote,
                    fallbackPrice = stepResult.event.fillPrice ?: bar.close,
                    session = session,
                    nowEpochSeconds = nowEpochSeconds
                )
                val reasonTag = stepResult.event.triggerReason.name
                val rollbackPreTrigger: suspend () -> Unit = {
                    withContext(NonCancellable) {
                        sentinelRepository.updateChandelierStateAndTrigger(
                            ruleId = latestRule.id,
                            state = preTriggerState,
                            lastProcessedBarEpochSeconds = preTriggerLastProcessed,
                            lastSyncedTriggerPrice = currentSyncedStop,
                            newTriggerPrice = null
                        )
                    }
                }
                if (!session.allowsAutomatedExecution) {
                    val committed = try {
                        sink.dispatchChandelierOvernightAlert(scope, updatedRule, triggerQuote, reasonTag)
                    } catch (t: Throwable) {
                        rollbackPreTrigger()
                        throw t
                    }
                    if (!committed) {
                        rollbackPreTrigger()
                    }
                } else {
                    val accepted = try {
                        sink.dispatchChandelierTriggeredExit(
                            scope = scope,
                            rule = updatedRule,
                            quote = triggerQuote,
                            session = session,
                            reasonTag = reasonTag,
                            onNonTerminalRollback = rollbackPreTrigger
                        )
                    } catch (t: Throwable) {
                        rollbackPreTrigger()
                        throw t
                    }
                    if (!accepted) {
                        rollbackPreTrigger()
                    }
                }
                return
            }

            workingState = stepResult.nextState
            val phaseTransitionedToActive =
                prevPhase != ChandelierPhase.CHANDELIER_ACTIVE &&
                    workingState.phase == ChandelierPhase.CHANDELIER_ACTIVE

            val decision = ChandelierSyncPolicy.evaluateStopSync(
                previousSyncedStop = currentSyncedStop,
                candidateActiveStop = workingState.activeStop,
                atr = workingState.atr,
                atrReady = workingState.atrReady,
                phaseTransitionedToActive = phaseTransitionedToActive,
                side = workingState.config.side
            )

            if (decision.shouldSync && decision.syncedStop != null) {
                currentSyncedStop = decision.syncedStop
                val newTriggerBd = formatStopBigDecimal(currentSyncedStop)
                val rowsUpdated = sentinelRepository.updateChandelierStateAndTrigger(
                    ruleId = latestRule.id,
                    state = workingState,
                    lastProcessedBarEpochSeconds = bar.epochSeconds,
                    lastSyncedTriggerPrice = currentSyncedStop,
                    newTriggerPrice = newTriggerBd
                )
                if (rowsUpdated <= 0) return
                lastProcessed = bar.epochSeconds
                sink.onChandelierTriggerSynced(latestRule.id)
            } else {
                val rowsUpdated = sentinelRepository.updateChandelierStateAndTrigger(
                    ruleId = latestRule.id,
                    state = workingState,
                    lastProcessedBarEpochSeconds = bar.epochSeconds,
                    lastSyncedTriggerPrice = currentSyncedStop,
                    newTriggerPrice = null
                )
                if (rowsUpdated <= 0) return
                lastProcessed = bar.epochSeconds
            }
        }

        emitNonTriggerTelemetry(latestRule.id, timeframe, workingState, currentSyncedStop)
    }

    private fun emitNonTriggerTelemetry(
        ruleId: Long,
        timeframe: ChandelierBarTimeframe,
        state: ChandelierState,
        syncedStop: Double?
    ) {
        val atrText = if (state.atrReady && state.atr != null && state.atr.isFinite()) {
            "ATR $${fmt2(state.atr)}"
        } else {
            "ATR warming (${state.trWarmupCount}/${state.config.atrPeriod})"
        }
        val stopStr = fmt2(syncedStop ?: state.activeStop)
        sink.onChandelierTelemetryUpdated(
            ruleId,
            RuleRuntimeTelemetry(
                ruleId = ruleId,
                outcome = MicrostructureEvalOutcome.WATCHING,
                detailMessage = "Chandelier ${timeframe.dbValue} [${state.phase.name}] stop $$stopStr • $atrText • ${fmt2(state.peakR)}R."
            )
        )
    }

    private fun buildTriggerQuote(
        displaySym: String,
        liveQuote: LiveEquityQuote?,
        fallbackPrice: Double,
        session: MarketSessionWindow,
        nowEpochSeconds: Long
    ): LiveEquityQuote {
        val validLive = liveQuote?.takeIf { q ->
            val b = q.bidPrice
            val a = q.askPrice
            b != null && a != null && b.isFinite() && a.isFinite() && b > 0.0 && a >= b &&
                !q.securityStatus.equals("Halted", ignoreCase = true) &&
                !q.securityStatus.equals("Closed", ignoreCase = true)
        }
        if (validLive != null) return validLive

        val safeFallback = fallbackPrice.takeIf { it.isFinite() && it > 0.0 } ?: 0.01
        return LiveEquityQuote(
            symbol = displaySym,
            bidPrice = safeFallback,
            askPrice = safeFallback,
            lastPrice = safeFallback,
            markPrice = safeFallback,
            securityStatus = if (session.allowsAutomatedExecution) "Normal" else "Closed",
            receivedAtEpochMs = nowEpochSeconds * 1_000L,
            hasFreshBidUpdate = true,
            hasFreshAskUpdate = true
        )
    }

    private fun prepareSettledBars(
        rawCandles: List<ChartCandle>,
        timeframe: ChandelierBarTimeframe,
        nowEpochSeconds: Long
    ): List<ChandelierBar> {
        if (rawCandles.isEmpty()) return emptyList()
        val sanitized = if (timeframe.isIntraday) {
            IntradayCandleSanitizer.sanitizeChartCandles(rawCandles).candles
        } else {
            rawCandles
        }
        return sanitized
            .asSequence()
            .filter { c ->
                c.epochSeconds > 0L &&
                    c.open.isFinite() && c.open > 0.0 &&
                    c.high.isFinite() && c.high > 0.0 &&
                    c.low.isFinite() && c.low > 0.0 &&
                    c.close.isFinite() && c.close > 0.0 &&
                    c.high >= maxOf(c.open, c.close) &&
                    c.low <= minOf(c.open, c.close) &&
                    barEndEpochSeconds(c.epochSeconds, timeframe) <= nowEpochSeconds
            }
            .sortedBy { it.epochSeconds }
            .distinctBy { it.epochSeconds }
            .map { c ->
                ChandelierBar(
                    epochSeconds = c.epochSeconds,
                    open = c.open,
                    high = c.high,
                    low = c.low,
                    close = c.close,
                    isSettled = true,
                    isEntryBar = false
                )
            }
            .toList()
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    companion object {
        const val SETTLE_BUFFER_SECONDS = 5L
        private const val MIN_POLL_DELAY_MS = 1_000L
        private const val MAX_POLL_DELAY_MS = 300_000L
        private val SESSION_OPEN_ET: LocalTime = LocalTime.of(7, 0, 0)
        private val SESSION_CLOSE_ET: LocalTime = LocalTime.of(20, 0, 0)
        private val DAILY_CLOSE_ET: LocalTime = LocalTime.of(16, 0, SETTLE_BUFFER_SECONDS.toInt())

        fun restoreNonTerminalPhase(state: ChandelierState): ChandelierPhase {
            val crossedInitialFavorably = when (state.config.side) {
                PositionSide.LONG -> state.activeStop > state.initialStop
                PositionSide.SHORT -> state.activeStop < state.initialStop
            }
            return if (crossedInitialFavorably) {
                ChandelierPhase.CHANDELIER_ACTIVE
            } else {
                ChandelierPhase.INITIAL_STRUCTURAL
            }
        }

        fun barEndEpochSeconds(
            barStartEpochSeconds: Long,
            timeframe: ChandelierBarTimeframe
        ): Long = when (timeframe) {
            ChandelierBarTimeframe.M5 -> barStartEpochSeconds + 300L
            ChandelierBarTimeframe.M15 -> barStartEpochSeconds + 900L
            ChandelierBarTimeframe.D1 -> Instant.ofEpochSecond(barStartEpochSeconds)
                .atZone(MarketSessionResolver.NY_ZONE)
                .toLocalDate()
                .atTime(16, 0)
                .atZone(MarketSessionResolver.NY_ZONE)
                .toEpochSecond()
        }

        fun formatStopBigDecimal(stop: Double): BigDecimal {
            val safe = stop.takeIf { it.isFinite() && it > 0.0 } ?: 0.01
            val bd = BigDecimal.valueOf(safe)
            val scale = if (bd >= BigDecimal.ONE) 2 else 4
            return bd.setScale(scale, RoundingMode.HALF_UP)
        }

        fun computeNextPollDelayMs(
            activeTimeframes: Set<ChandelierBarTimeframe>,
            nowInstant: Instant
        ): Long {
            if (activeTimeframes.isEmpty()) return MAX_POLL_DELAY_MS
            val zonedNow = nowInstant.atZone(MarketSessionResolver.NY_ZONE)
            val isWeekday = zonedNow.dayOfWeek != DayOfWeek.SATURDAY &&
                zonedNow.dayOfWeek != DayOfWeek.SUNDAY
            val nowTime = zonedNow.toLocalTime()

            var minDelayMs = MAX_POLL_DELAY_MS
            for (tf in activeTimeframes) {
                val delayMs = when (tf) {
                    ChandelierBarTimeframe.M5,
                    ChandelierBarTimeframe.M15 -> {
                        val stepSec = tf.barDurationSeconds ?: 900L
                        if (isWeekday && !nowTime.isBefore(SESSION_OPEN_ET) && nowTime.isBefore(SESSION_CLOSE_ET)) {
                            val nowSec = nowInstant.epochSecond
                            val nextBoundarySec = (Math.floorDiv(nowSec, stepSec) + 1L) * stepSec + SETTLE_BUFFER_SECONDS
                            (nextBoundarySec - nowSec) * 1_000L
                        } else {
                            var targetDate = zonedNow.toLocalDate()
                            if (!isWeekday || !nowTime.isBefore(SESSION_OPEN_ET)) {
                                do {
                                    targetDate = targetDate.plusDays(1)
                                } while (targetDate.dayOfWeek == DayOfWeek.SATURDAY || targetDate.dayOfWeek == DayOfWeek.SUNDAY)
                            }
                            val targetInstant = targetDate.atTime(SESSION_OPEN_ET)
                                .atZone(MarketSessionResolver.NY_ZONE)
                                .toInstant()
                                .plusSeconds(stepSec + SETTLE_BUFFER_SECONDS)
                            Duration.between(nowInstant, targetInstant).toMillis()
                        }
                    }

                    ChandelierBarTimeframe.D1 -> {
                        var targetDate = zonedNow.toLocalDate()
                        if (!isWeekday || !nowTime.isBefore(DAILY_CLOSE_ET)) {
                            do {
                                targetDate = targetDate.plusDays(1)
                            } while (targetDate.dayOfWeek == DayOfWeek.SATURDAY || targetDate.dayOfWeek == DayOfWeek.SUNDAY)
                        }
                        val targetInstant = targetDate.atTime(DAILY_CLOSE_ET)
                            .atZone(MarketSessionResolver.NY_ZONE)
                            .toInstant()
                        Duration.between(nowInstant, targetInstant).toMillis()
                    }
                }
                if (delayMs < minDelayMs) {
                    minDelayMs = delayMs
                }
            }
            return minDelayMs.coerceIn(MIN_POLL_DELAY_MS, MAX_POLL_DELAY_MS)
        }
    }
}
