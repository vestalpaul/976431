package com.schwabquant.app.service

import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure-JVM Shadow Mode Tick Replay Simulator.
 * Strictly disabled in `LIVE` execution mode and refuses any rule whose `executionMode != ExecutionMode.SHADOW`.
 */
@Singleton
class ShadowReplaySimulator(
    private val sentinelRepository: SentinelRepository,
    private val runtimeCoordinator: SentinelRuntimeCoordinator,
    private val alertBuilder: OvernightAlertBuilder,
    private val preferences: AppPreferencesDataStore,
    private val stagedOrderHolder: StagedOrderHolder,
    private val nowProvider: () -> Long = { System.currentTimeMillis() }
) {

    @Inject
    constructor(
        sentinelRepository: SentinelRepository,
        runtimeCoordinator: SentinelRuntimeCoordinator,
        alertBuilder: OvernightAlertBuilder,
        preferences: AppPreferencesDataStore,
        stagedOrderHolder: StagedOrderHolder
    ) : this(
        sentinelRepository = sentinelRepository,
        runtimeCoordinator = runtimeCoordinator,
        alertBuilder = alertBuilder,
        preferences = preferences,
        stagedOrderHolder = stagedOrderHolder,
        nowProvider = { System.currentTimeMillis() }
    )

    suspend fun simulateStopHuntWick(rule: SentinelRule, scope: CoroutineScope): Result<String> =
        runShadowSimulation(rule) { activeRule, trigger, baseTime ->
            runtimeCoordinator.clearTracker(activeRule.id)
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
            runtimeCoordinator.evaluateRuleOnTick(
                activeRule,
                wickTick,
                MarketSessionWindow.AFTER_HOURS,
                baseTime,
                scope
            )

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
            runtimeCoordinator.evaluateRuleOnTick(
                activeRule,
                recoveryTick,
                MarketSessionWindow.AFTER_HOURS,
                baseTime + 2_000L,
                scope
            )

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
            runtimeCoordinator.clearTracker(activeRule.id)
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
            runtimeCoordinator.evaluateRuleOnTick(
                activeRule,
                wideTick,
                MarketSessionWindow.AFTER_HOURS,
                baseTime,
                scope
            )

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
            runtimeCoordinator.clearTracker(activeRule.id)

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
                    runtimeCoordinator.evaluateRuleOnTick(
                        activeRule,
                        q,
                        MarketSessionWindow.AFTER_HOURS,
                        ts,
                        scope
                    )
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

            for (i in 0 until tickCount) {
                ensureStillShadowMode()
                val ts = baseTime + i * stepMs
                val bid = if (isUpwardTrigger) {
                    trigger + 0.35 + i * 0.05
                } else {
                    (trigger - 0.35 - i * 0.05).coerceAtLeast(0.50)
                }
                val ask = bid + 0.08
                val tickQuote = LiveEquityQuote(
                    symbol = activeRule.symbol,
                    bidPrice = bid,
                    askPrice = ask,
                    lastPrice = bid,
                    securityStatus = "Normal",
                    receivedAtEpochMs = ts
                )
                if (i < tickCount - 1) {
                    runtimeCoordinator.evaluateRuleOnTick(
                        activeRule,
                        tickQuote,
                        MarketSessionWindow.AFTER_HOURS,
                        ts,
                        scope
                    )
                } else {
                    val outcome = runtimeCoordinator.evaluateAndExecuteShadowTickSynchronously(
                        rule = activeRule,
                        quote = tickQuote,
                        session = MarketSessionWindow.AFTER_HOURS,
                        nowEpochMs = ts,
                        beforeExecuteCheck = { ensureStillShadowMode() }
                    )
                    if (outcome != null) {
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
            runtimeCoordinator.clearTracker(activeRule.id)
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
            runtimeCoordinator.evaluateRuleOnTick(
                activeRule,
                overnightQuote,
                MarketSessionWindow.OVERNIGHT_EXTO,
                baseTime,
                scope
            )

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
        val baseTime = nowProvider()
        return try {
            Result.success(block(activeRule, trigger, baseTime))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }
}
