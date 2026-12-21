package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.TradingSession
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.roundToInt

enum class StopLayer {
    NONE,
    CHART_STOP,
    HARD_PREMIUM_STOP,
    TIME_STOP,
    MAX_HOLD_FLATTEN,
    PROFIT_RATCHET_STOP,
    BREAKEVEN_STOP,
    EOD_0DTE_FLATTEN,
    EOD_UNLOCKED_FLATTEN,
    PRE_CATALYST_FLATTEN
}

enum class ScaleTranche {
    T1,
    T2
}

data class OpenShortDtePosition(
    val tradeId: String,
    val symbol: String,
    val vehicle: String,
    val direction: TradeDirection,
    val entryTimestampEpochSeconds: Long,
    val dteAtEntry: Int,
    val isCall: Boolean,
    val longStrike: Double,
    val longOptionSymbol: String,
    val expiration: LocalDate,
    val entryFillPrice: Double,
    val initialContracts: Int,
    var remainingContracts: Int,
    val chartInvalidationLevel: Double,
    val t1Price: Double,
    val t2Price: Double,
    var shortStrike: Double? = null,
    var shortOptionSymbol: String? = null,
    var t1Done: Boolean = false,
    var t2Done: Boolean = false,
    var breakevenStopActive: Boolean = false,
    var runnerLockActive: Boolean = false,
    var lockedShortCreditPerShare: Double = 0.0,
    var mfePct: Double = 0.0,
    var maePct: Double = 0.0,
    val maxHoldMinutes: Int? = null,
    val dteTradingAtEntry: Int? = null,
    var profitRatchetActive: Boolean = false
)

data class StopDecision(
    val triggered: Boolean,
    val layer: StopLayer,
    val exitLimitPrice: Double,
    val isFullStop: Boolean,
    val reason: String
)

data class ScaleAction(
    val tranche: ScaleTranche,
    val contractsToClose: Int,
    val moveStopToBreakeven: Boolean,
    val reason: String
)

data class RunnerLockOrder(
    val action: OrderSide = OrderSide.SELL_TO_OPEN,
    val underlying: String,
    val expiration: LocalDate,
    val isCall: Boolean,
    val longStrike: Double,
    val shortStrike: Double,
    val shortOptionSymbol: String,
    val contracts: Int,
    val shortLegBid: Double,
    val originalEntryFillPrice: Double,
    val netLockedCostBasis: Double
)

data class RiskGateVerdict(
    val allowed: Boolean,
    val reason: String
)

/**
 * Enforces Section 6.3 Global Lockout (consecutive stops & daily drawdown),
 * Call Lockout, and Hard No-Add Guard.
 */
class ShortDteSessionRiskTracker(
    var startOfDayEquity: Double,
    val config: RiskLimitsConfig = RiskLimitsConfig(),
    var consecutiveFullStops: Int = 0,
    var callFullStopsToday: Int = 0,
    var dailyRealizedPnlUsd: Double = 0.0
) {
    fun resetDay(newEquity: Double) {
        startOfDayEquity = newEquity
        consecutiveFullStops = 0
        callFullStopsToday = 0
        dailyRealizedPnlUsd = 0.0
    }

    fun recordTradeClose(
        direction: TradeDirection,
        realizedPnlUsd: Double,
        isFullStop: Boolean
    ) {
        dailyRealizedPnlUsd += realizedPnlUsd
        if (isFullStop) {
            consecutiveFullStops += 1
            if (direction == TradeDirection.CALL) {
                callFullStopsToday += 1
            }
        } else if (realizedPnlUsd > 0.0) {
            consecutiveFullStops = 0
        }
    }

    fun canOpenTrade(direction: TradeDirection): RiskGateVerdict {
        if (consecutiveFullStops >= config.globalMaxConsecutiveStops) {
            return RiskGateVerdict(
                allowed = false,
                reason = "GLOBAL_LOCKOUT: consecutive_full_stops=$consecutiveFullStops"
            )
        }
        val ddLimit = -config.globalDailyDrawdownPct * startOfDayEquity
        if (dailyRealizedPnlUsd <= ddLimit) {
            return RiskGateVerdict(
                allowed = false,
                reason = "GLOBAL_LOCKOUT: daily_realized_pnl=$${fmt2(dailyRealizedPnlUsd)} <= $${fmt2(ddLimit)}"
            )
        }
        if (direction == TradeDirection.CALL && callFullStopsToday >= config.callMaxStopsPerDay) {
            return RiskGateVerdict(
                allowed = false,
                reason = "CALL_LOCKOUT: call_full_stops_today=$callFullStopsToday"
            )
        }
        return RiskGateVerdict(allowed = true, reason = "OK")
    }

    companion object {
        fun canAddToPosition(unrealizedPnlUsd: Double): RiskGateVerdict {
            if (unrealizedPnlUsd < 0.0) {
                return RiskGateVerdict(
                    allowed = false,
                    reason = "NO_ADD_GUARD: blocked add to losing position (unrealized=$${fmt2(unrealizedPnlUsd)})"
                )
            }
            return RiskGateVerdict(allowed = true, reason = "OK")
        }

        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    }
}

/**
 * Canonical OCC root and cash-settled index validator shared across `shortdte` engine components.
 */
internal object ShortDteOccRootValidator {
    val CASH_SETTLED_INDEX_ROOTS: Set<String> = setOf(
        "SPX", "SPXW", "XSP", "NDX", "NDXP", "XND", "RUT", "RUTW", "VIX", "VIXW"
    )

    fun canonicalUnderlying(raw: String): String {
        val clean = raw.trim().uppercase(Locale.US).removePrefix("$")
        return when (clean) {
            "SPXW" -> "SPX"
            "NDXP" -> "NDX"
            "RUTW" -> "RUT"
            "VIXW" -> "VIX"
            else -> clean
        }
    }

    fun matchesUnderlying(occRootOrChainSymbol: String, underlyingSymbol: String): Boolean {
        val left = canonicalUnderlying(occRootOrChainSymbol)
        val right = canonicalUnderlying(underlyingSymbol)
        return left.isNotEmpty() && left == right
    }

    fun isCashSettledIndexRoot(rawRootOrVehicle: String): Boolean =
        rawRootOrVehicle.trim().uppercase(Locale.US).removePrefix("$") in CASH_SETTLED_INDEX_ROOTS
}

/**
 * Pure-JVM Position Lifecycle Engine:
 * Three-Layer Stops (first trigger wins), 1-contract Profit Ratchet, Profit Scaling (T1/T2),
 * and Zero-Risk Free-Spread Runner Lock.
 */
@Singleton
class ShortDtePositionLifecycleEngine @Inject constructor(
    private val occSymbolFormatter: OccSymbolFormatter
) {
    constructor() : this(OccSymbolFormatter())

    fun evaluateThreeLayerStops(
        position: OpenShortDtePosition,
        asOfEpochSeconds: Long,
        currentMarkMid: Double,
        currentBid: Double,
        spot5mClose: Double? = null,
        is5mBarClose: Boolean = false,
        executionVehicle: ExecutionVehicle = ExecutionVehicle.ETF,
        calendarGate: CalendarGateState? = null,
        config: RiskLimitsConfig = RiskLimitsConfig(),
        updateExcursions: Boolean = true
    ): StopDecision {
        val tsEt = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds)
        val asOfDate = tsEt.toLocalDate()
        val tNow = tsEt.toLocalTime()

        val mktLimit = max(0.01, round4(currentBid - config.stopMarketableLimitOffset))
        val remainingCalDte = ChronoUnit.DAYS.between(asOfDate, position.expiration).toInt()
        val remainingTradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, position.expiration)

        // 1. 0DTE physical/ETF hard 15:30 ET flatten (independent of active config vehicle)
        val parsedLongRoot = occSymbolFormatter.parse(position.longOptionSymbol)?.root
        val effectiveLongRoot = parsedLongRoot ?: position.vehicle
        val parsedShortRoot = position.shortOptionSymbol
            ?.takeIf { it.isNotBlank() }
            ?.let { occSymbolFormatter.parse(it)?.root }
        val positionIsCashSettledIndex =
            ShortDteOccRootValidator.isCashSettledIndexRoot(effectiveLongRoot) &&
                (parsedShortRoot == null || ShortDteOccRootValidator.isCashSettledIndexRoot(parsedShortRoot)) &&
                (position.vehicle.isBlank() || ShortDteOccRootValidator.isCashSettledIndexRoot(position.vehicle))
        if (remainingCalDte <= 0 &&
            !tNow.isBefore(ShortDteTradingCalendar.parseLocalTime(config.hard0dteFlattenEt)) &&
            (executionVehicle == ExecutionVehicle.ETF || !positionIsCashSettledIndex)
        ) {
            return StopDecision(
                triggered = true,
                layer = StopLayer.EOD_0DTE_FLATTEN,
                exitLimitPrice = mktLimit,
                isFullStop = false,
                reason = "0DTE physical/ETF hard flatten >= ${config.hard0dteFlattenEt} ET"
            )
        }

        // 2. Pre-catalyst overnight hold block >= 15:45 ET on 0-2 trading-session DTE
        if (calendarGate != null &&
            calendarGate.prohibitOvernight0To2Dte &&
            remainingTradingDte <= config.preCatalystMaxDte
        ) {
            return StopDecision(
                triggered = true,
                layer = StopLayer.PRE_CATALYST_FLATTEN,
                exitLimitPrice = mktLimit,
                isFullStop = false,
                reason = "Pre-catalyst overnight hold block >= 15:45 ET"
            )
        }

        val effectiveMark = currentMarkMid + position.lockedShortCreditPerShare
        val unrealizedPct = if (position.entryFillPrice > 0.0) {
            (effectiveMark - position.entryFillPrice) / position.entryFillPrice
        } else {
            0.0
        }
        if (updateExcursions) {
            position.mfePct = max(position.mfePct, unrealizedPct)
            position.maePct = min(position.maePct, unrealizedPct)
        }
        val isZeroRiskLocked = position.runnerLockActive &&
            (position.entryFillPrice - position.lockedShortCreditPerShare) <= 1e-9

        // 3. 1-contract profit ratchet stop (strictly armed on prior 5m bar close)
        if (!isZeroRiskLocked &&
            position.initialContracts == 1 &&
            position.profitRatchetActive &&
            config.singleContractRatchetArmPct != null &&
            unrealizedPct <= config.singleContractRatchetFloorPct + 1e-9
        ) {
            return StopDecision(
                triggered = true,
                layer = StopLayer.PROFIT_RATCHET_STOP,
                exitLimitPrice = mktLimit,
                isFullStop = false,
                reason = "1-contract profit ratchet stop (${fmt1(unrealizedPct * 100.0)}% <= ${fmt1(config.singleContractRatchetFloorPct * 100.0)}%)"
            )
        }

        // 4. Post-T1 breakeven stop
        if (!isZeroRiskLocked &&
            position.breakevenStopActive &&
            effectiveMark <= position.entryFillPrice + config.breakevenBufferDollars + 1e-9
        ) {
            val beExitLimit = if (config.intrabarBreakevenStop) {
                mktLimit
            } else {
                max(0.01, round4(currentBid))
            }
            return StopDecision(
                triggered = true,
                layer = StopLayer.BREAKEVEN_STOP,
                exitLimitPrice = beExitLimit,
                isFullStop = false,
                reason = "Post-T1 breakeven stop triggered"
            )
        }

        // 5. Layer 2: Hard Premium Stop (continuous monitoring)
        val hardPct = if (position.shortStrike != null &&
            !position.runnerLockActive &&
            config.debitSpreadHardStopPct != null
        ) {
            config.debitSpreadHardStopPct
        } else if (position.direction == TradeDirection.PUT) {
            config.putHardPremiumStopPct
        } else {
            config.callHardPremiumStopPct
        }
        if (!isZeroRiskLocked && unrealizedPct <= hardPct + 1e-9) {
            return StopDecision(
                triggered = true,
                layer = StopLayer.HARD_PREMIUM_STOP,
                exitLimitPrice = mktLimit,
                isFullStop = true,
                reason = "Hard premium stop ${fmt1(unrealizedPct * 100.0)}% <= ${fmt1(hardPct * 100.0)}%"
            )
        }

        // 6. Layer 1: Closed-5m Chart Stop (strictly ignores unclosed intrabar wicks)
        if (is5mBarClose && spot5mClose != null) {
            val chartBreached = if (position.direction == TradeDirection.PUT) {
                spot5mClose > position.chartInvalidationLevel
            } else {
                spot5mClose < position.chartInvalidationLevel
            }
            if (chartBreached) {
                return StopDecision(
                    triggered = true,
                    layer = StopLayer.CHART_STOP,
                    exitLimitPrice = mktLimit,
                    isFullStop = !(position.t1Done || isZeroRiskLocked),
                    reason = "Closed 5m chart stop breached (${fmt2(spot5mClose)} vs ${fmt2(position.chartInvalidationLevel)})"
                )
            }
        }

        val elapsedRthMin = ShortDteTradingCalendar.rthMinutesBetween(
            startEpochSeconds = position.entryTimestampEpochSeconds,
            endEpochSeconds = asOfEpochSeconds
        )

        // 7. EOD unlocked single-leg flatten (never shadows price stops)
        if (config.eodUnlockedFlattenMode != EodUnlockedFlattenMode.OFF &&
            !tNow.isBefore(ShortDteTradingCalendar.parseLocalTime(config.eodUnlockedFlattenEt)) &&
            !isZeroRiskLocked &&
            position.shortStrike == null &&
            remainingTradingDte in 0..config.eodUnlockedFlattenMaxDte
        ) {
            val shouldFlatten = config.eodUnlockedFlattenMode == EodUnlockedFlattenMode.ALL || (
                config.eodUnlockedFlattenMode == EodUnlockedFlattenMode.SELECTIVE && (
                    tsEt.dayOfWeek == DayOfWeek.FRIDAY ||
                        elapsedRthMin >= config.eodUnlockedMorningHoldMin ||
                        position.t1Done
                    )
                )
            if (shouldFlatten) {
                return StopDecision(
                    triggered = true,
                    layer = StopLayer.EOD_UNLOCKED_FLATTEN,
                    exitLimitPrice = mktLimit,
                    isFullStop = false,
                    reason = "EOD unlocked flatten (${config.eodUnlockedFlattenMode}, DTE=$remainingTradingDte)"
                )
            }
        }

        // 8. Layer 3: Time Stop (0-1 trading-session DTE, strictly RTH elapsed minutes)
        val entryTradingDte = position.dteTradingAtEntry ?: ShortDteTradingCalendar.tradingSessionDte(
            asOfDate = ShortDteTradingCalendar.toEtZonedDateTime(position.entryTimestampEpochSeconds).toLocalDate(),
            expirationDate = position.expiration
        )
        if (entryTradingDte in 0..config.timeStopMaxDte) {
            val minHold = if (position.direction == TradeDirection.PUT) {
                config.putTimeStopMinutes
            } else {
                config.callTimeStopMinutes
            }
            val minMfe = if (position.direction == TradeDirection.PUT) {
                config.putTimeStopMfeMinPct
            } else {
                config.callTimeStopMfeMinPct
            }
            if (elapsedRthMin >= minHold && position.mfePct < minMfe) {
                return StopDecision(
                    triggered = true,
                    layer = StopLayer.TIME_STOP,
                    exitLimitPrice = max(0.01, round4(0.5 * (currentBid + currentMarkMid))),
                    isFullStop = false,
                    reason = "Time stop (${fmt1(elapsedRthMin)}m >= ${fmt0(minHold)}m, MFE ${fmt1(position.mfePct * 100.0)}% < ${fmt1(minMfe * 100.0)}%)"
                )
            }
        }

        // 9. Tier intended_max_hold_minutes enforcement for unlocked positions
        if (!isZeroRiskLocked &&
            position.maxHoldMinutes != null &&
            elapsedRthMin >= position.maxHoldMinutes.toDouble()
        ) {
            return StopDecision(
                triggered = true,
                layer = StopLayer.MAX_HOLD_FLATTEN,
                exitLimitPrice = mktLimit,
                isFullStop = false,
                reason = "Max hold flatten (${fmt1(elapsedRthMin)}m >= ${position.maxHoldMinutes}m RTH)"
            )
        }

        return StopDecision(
            triggered = false,
            layer = StopLayer.NONE,
            exitLimitPrice = 0.0,
            isFullStop = false,
            reason = "OK"
        )
    }

    fun evaluateProfitScaling(
        position: OpenShortDtePosition,
        currentMarkMid: Double,
        spotPrice: Double,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): ScaleAction? {
        if (position.remainingContracts <= 0 || position.entryFillPrice <= 0.0) return null

        val effectiveMark = currentMarkMid + position.lockedShortCreditPerShare
        val gainPct = (effectiveMark - position.entryFillPrice) / position.entryFillPrice
        val t1Gain = if (position.direction == TradeDirection.PUT) config.putT1GainPct else config.callT1GainPct
        val t2Gain = if (position.direction == TradeDirection.PUT) config.putT2GainPct else config.callT2GainPct

        val t1SpotHit = if (position.direction == TradeDirection.PUT) {
            spotPrice <= position.t1Price
        } else {
            spotPrice >= position.t1Price
        }
        if (!position.t1Done && (gainPct >= t1Gain || t1SpotHit)) {
            if (position.initialContracts == 1 && config.singleContractT1TrailBe) {
                return ScaleAction(
                    tranche = ScaleTranche.T1,
                    contractsToClose = 0,
                    moveStopToBreakeven = true,
                    reason = "T1 breakeven trail (0 cts closed, gain=${fmt1(gainPct * 100.0)}%)"
                )
            }
            val qty = if (position.initialContracts == 1) {
                position.remainingContracts
            } else {
                val rawQty = floor(position.initialContracts * config.t1ScalePct).toInt()
                max(1, min(position.remainingContracts, rawQty))
            }
            return ScaleAction(
                tranche = ScaleTranche.T1,
                contractsToClose = qty,
                moveStopToBreakeven = true,
                reason = "T1 scale-out ($qty cts, gain=${fmt1(gainPct * 100.0)}%)"
            )
        }

        val t2SpotHit = if (position.direction == TradeDirection.PUT) {
            spotPrice <= position.t2Price
        } else {
            spotPrice >= position.t2Price
        }
        if (position.t1Done &&
            !position.t2Done &&
            position.remainingContracts >= 2 &&
            (gainPct >= t2Gain || t2SpotHit)
        ) {
            val desired = max(1, (position.initialContracts * config.t2ScalePct).roundToInt())
            val qty = min(position.remainingContracts - 1, desired)
            if (qty >= 1) {
                return ScaleAction(
                    tranche = ScaleTranche.T2,
                    contractsToClose = qty,
                    moveStopToBreakeven = true,
                    reason = "T2 scale-out ($qty cts, gain=${fmt1(gainPct * 100.0)}%)"
                )
            }
        }
        return null
    }

    fun armProfitRatchetIfEligible(
        position: OpenShortDtePosition,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): Boolean {
        val armPct = config.singleContractRatchetArmPct ?: return false
        if (position.initialContracts == 1 &&
            !position.profitRatchetActive &&
            position.mfePct >= armPct
        ) {
            position.profitRatchetActive = true
            return true
        }
        return false
    }

    fun applyScaleOutFill(
        position: OpenShortDtePosition,
        scaleAction: ScaleAction,
        filledContracts: Int = scaleAction.contractsToClose
    ): OpenShortDtePosition {
        require(scaleAction.contractsToClose >= 0) {
            "ScaleAction contractsToClose must be >= 0, got ${scaleAction.contractsToClose}"
        }
        if (scaleAction.contractsToClose == 0) {
            require(filledContracts == 0) {
                "filledContracts must be 0 when ScaleAction contractsToClose == 0, got $filledContracts"
            }
        } else {
            require(filledContracts in 1..position.remainingContracts) {
                "filledContracts ($filledContracts) must be in 1..${position.remainingContracts}"
            }
            require(filledContracts <= scaleAction.contractsToClose) {
                "filledContracts ($filledContracts) exceeds ScaleAction contractsToClose (${scaleAction.contractsToClose})"
            }
            position.remainingContracts -= filledContracts
        }
        if (scaleAction.tranche == ScaleTranche.T1) position.t1Done = true
        if (scaleAction.tranche == ScaleTranche.T2) position.t2Done = true
        if (scaleAction.moveStopToBreakeven) position.breakevenStopActive = true
        return position
    }

    fun applyRunnerLockFill(
        position: OpenShortDtePosition,
        lockOrder: RunnerLockOrder,
        fillPrice: Double = lockOrder.shortLegBid
    ): OpenShortDtePosition {
        require(
            !position.runnerLockActive &&
                position.shortStrike == null &&
                position.shortOptionSymbol.isNullOrBlank()
        ) {
            "Runner lock cannot be applied to an already-locked or vertical position"
        }
        require(lockOrder.contracts == position.remainingContracts && position.remainingContracts >= 1) {
            "RunnerLockOrder contracts (${lockOrder.contracts}) must match remainingContracts (${position.remainingContracts}) >= 1"
        }
        require(fillPrice.isFinite() && fillPrice > 0.0) {
            "fillPrice must be finite and strictly positive, got $fillPrice"
        }
        val targetUnderlying = position.vehicle.trim().ifEmpty { position.symbol.trim() }
            .uppercase(Locale.US).removePrefix("$")
        val parsed = occSymbolFormatter.parse(lockOrder.shortOptionSymbol)
            ?: throw IllegalArgumentException("Invalid 21-char OCC option symbol: '${lockOrder.shortOptionSymbol}'")
        require(ShortDteOccRootValidator.matchesUnderlying(parsed.root, targetUnderlying)) {
            "OCC root '${parsed.root}' does not match expected underlying '$targetUnderlying' for '${lockOrder.shortOptionSymbol}'"
        }
        position.shortStrike = lockOrder.shortStrike
        position.shortOptionSymbol = lockOrder.shortOptionSymbol
        position.runnerLockActive = true
        position.lockedShortCreditPerShare = fillPrice
        return position
    }

    fun evaluateFreeSpreadRunnerLock(
        position: OpenShortDtePosition,
        currentLongMark: Double,
        chain: ParsedOptionChain,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): RunnerLockOrder? {
        if (position.runnerLockActive ||
            position.shortStrike != null ||
            position.remainingContracts < 1 ||
            position.entryFillPrice <= 0.0
        ) {
            return null
        }

        val gainPct = (currentLongMark - position.entryFillPrice) / position.entryFillPrice
        val reqGain = if (position.direction == TradeDirection.PUT) {
            config.runnerLockPutGainPct
        } else {
            config.runnerLockCallGainPct
        }
        if (gainPct < reqGain) return null

        val targetUnderlying = position.vehicle.trim().ifEmpty { position.symbol.trim() }
            .uppercase(Locale.US).removePrefix("$")
        val candidates = chain.contracts.filter { c ->
            val parsed = occSymbolFormatter.parse(c.symbol) ?: return@filter false
            if (!ShortDteOccRootValidator.matchesUnderlying(parsed.root, targetUnderlying)) return@filter false
            if (c.expirationDate != position.expiration || c.isCall != position.isCall) return@filter false
            val width = if (!position.isCall) {
                position.longStrike - c.strike
            } else {
                c.strike - position.longStrike
            }
            if (width !in config.runnerLockMinWidth..config.runnerLockMaxWidth) return@filter false
            if (!c.bid.isFinite() || !c.ask.isFinite() || !c.mid.isFinite()) return@filter false
            if (c.bid <= 0.0 || c.ask < c.bid || c.mid <= 0.0) return@filter false
            if (c.openInterest < config.runnerLockMinOpenInterest) return@filter false
            val spread = c.ask - c.bid
            if (spread > config.runnerLockMaxSpreadDollars + 1e-9) return@filter false
            if ((spread / c.mid) > config.runnerLockMaxSpreadPctOfMid + 1e-9) return@filter false
            c.bid >= position.entryFillPrice
        }
        if (candidates.isEmpty()) return null

        val bestShort = candidates.maxWith(
            compareBy<ParsedOptionContract> { it.bid }
                .thenByDescending { abs(it.strike - position.longStrike) }
        )
        val netBasis = position.entryFillPrice - bestShort.bid
        return RunnerLockOrder(
            action = OrderSide.SELL_TO_OPEN,
            underlying = targetUnderlying,
            expiration = position.expiration,
            isCall = position.isCall,
            longStrike = position.longStrike,
            shortStrike = bestShort.strike,
            shortOptionSymbol = bestShort.symbol,
            contracts = position.remainingContracts,
            shortLegBid = bestShort.bid,
            originalEntryFillPrice = position.entryFillPrice,
            netLockedCostBasis = netBasis
        )
    }

    companion object {
        private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
        private fun fmt0(value: Double): String = String.format(Locale.US, "%.0f", value)
        private fun fmt1(value: Double): String = String.format(Locale.US, "%.1f", value)
        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    }
}

/**
 * Validated [OrderDraft] builder for Institutional Short-DTE entries, scale-outs, stops/flattens,
 * and zero-risk runner locks. Enforces strict 21-char OCC symbols via [OccSymbolFormatter.parse],
 * positive 2-decimal HALF_UP limit prices, NORMAL session, and DAY duration.
 */
@Singleton
class ShortDteOrderDraftBuilder @Inject constructor(
    private val occSymbolFormatter: OccSymbolFormatter
) {
    constructor() : this(OccSymbolFormatter())

    fun buildEntryOrderDraft(
        plan: SelectedOptionPlan,
        contracts: Int,
        sourceLabel: String = "Short-DTE Entry"
    ): OrderDraft {
        require(contracts >= 1) { "contracts must be >= 1, got $contracts" }
        val limitPrice = toValidatedLimitPrice(plan.entryLimitPrice, "entryLimitPrice")
        val spec = plan.positionSpec
        require(spec.legs.isNotEmpty()) { "SelectedOptionPlan has no legs" }

        val execUnderlying = plan.executionSymbol.trim().uppercase(Locale.US).removePrefix("$")
        require(execUnderlying.isNotEmpty()) { "plan.executionSymbol must not be blank" }

        val orderLegs = spec.legs.map { leg ->
            val occ = requireValidOccForUnderlying(leg.contract.symbol, execUnderlying)
            OrderLeg(
                symbol = occ,
                category = AssetCategory.OPTION,
                side = leg.side,
                quantity = contracts * leg.ratio,
                underlyingSymbol = execUnderlying,
                estimatedUnitPrice = toOptionalUnitPrice(leg.contract.mid),
                strike = leg.contract.strike,
                expirationIsoDate = leg.contract.expirationDate.toString(),
                dte = plan.dteCalendar,
                isCall = leg.contract.isCall,
                delta = leg.contract.delta
            )
        }

        val isVertical = spec.structure == OptionStructure.DEBIT_SPREAD && orderLegs.size == 2
        val (bidEst, midEst, askEst) = if (isVertical) {
            val longC = spec.legs[0].contract
            val shortC = spec.legs[1].contract
            Triple(
                max(0.01, longC.bid - shortC.ask),
                max(0.01, longC.mid - shortC.mid),
                max(0.01, longC.ask - shortC.bid)
            )
        } else {
            val c = spec.legs[0].contract
            Triple(c.bid, c.mid, c.ask)
        }

        return OrderDraft(
            strategyCategory = if (isVertical) OrderStrategyCategory.VERTICAL else OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = execUnderlying,
            orderType = if (isVertical) OrderType.NET_DEBIT else OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = limitPrice,
            legs = orderLegs,
            estimatedBid = bidEst,
            estimatedMid = midEst,
            estimatedAsk = askEst,
            estimatedBpr = limitPrice.toDouble() * contracts * 100.0,
            sourceLabel = sourceLabel
        )
    }

    fun buildScaleOutOrderDraft(
        position: OpenShortDtePosition,
        scaleAction: ScaleAction,
        exitLimitPrice: Double,
        sourceLabel: String = "Short-DTE Scale-Out"
    ): OrderDraft {
        require(scaleAction.contractsToClose >= 1) {
            "ScaleAction contractsToClose must be >= 1, got ${scaleAction.contractsToClose}"
        }
        require(scaleAction.contractsToClose <= position.remainingContracts) {
            "ScaleAction contractsToClose (${scaleAction.contractsToClose}) exceeds remaining (${position.remainingContracts})"
        }
        return buildClosingDraft(
            position = position,
            contractsToClose = scaleAction.contractsToClose,
            exitLimitPrice = exitLimitPrice,
            sourceLabel = "$sourceLabel (${scaleAction.tranche})"
        )
    }

    fun buildFlattenOrderDraft(
        position: OpenShortDtePosition,
        stopDecision: StopDecision,
        sourceLabel: String = "Short-DTE Exit"
    ): OrderDraft {
        require(stopDecision.triggered) { "StopDecision must be triggered to build flatten draft" }
        require(position.remainingContracts >= 1) {
            "Cannot flatten position with remainingContracts=${position.remainingContracts}"
        }
        return buildClosingDraft(
            position = position,
            contractsToClose = position.remainingContracts,
            exitLimitPrice = stopDecision.exitLimitPrice,
            sourceLabel = "$sourceLabel (${stopDecision.layer})"
        )
    }

    fun buildRunnerLockOrderDraft(
        lockOrder: RunnerLockOrder,
        sourceLabel: String = "Short-DTE Runner Lock"
    ): OrderDraft {
        require(lockOrder.contracts >= 1) {
            "RunnerLockOrder contracts must be >= 1, got ${lockOrder.contracts}"
        }
        val lockUnderlying = lockOrder.underlying.trim().uppercase(Locale.US).removePrefix("$")
        require(lockUnderlying.isNotEmpty()) { "lockOrder.underlying must not be blank" }
        val occ = requireValidOccForUnderlying(lockOrder.shortOptionSymbol, lockUnderlying)
        val limitPrice = toValidatedLimitPrice(lockOrder.shortLegBid, "shortLegBid")
        return OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = lockUnderlying,
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = limitPrice,
            legs = listOf(
                OrderLeg(
                    symbol = occ,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = lockOrder.contracts,
                    underlyingSymbol = lockUnderlying,
                    estimatedUnitPrice = limitPrice,
                    strike = lockOrder.shortStrike,
                    expirationIsoDate = lockOrder.expiration.toString(),
                    isCall = lockOrder.isCall
                )
            ),
            estimatedBid = lockOrder.shortLegBid,
            estimatedMid = lockOrder.shortLegBid,
            estimatedAsk = lockOrder.shortLegBid,
            sourceLabel = sourceLabel
        )
    }

    private fun buildClosingDraft(
        position: OpenShortDtePosition,
        contractsToClose: Int,
        exitLimitPrice: Double,
        sourceLabel: String
    ): OrderDraft {
        val closeUnderlying = position.vehicle.trim().uppercase(Locale.US).removePrefix("$")
        require(closeUnderlying.isNotEmpty()) { "position.vehicle must not be blank" }
        val shortOccRaw = position.shortOptionSymbol
        require((position.shortStrike != null) == !shortOccRaw.isNullOrBlank()) {
            "Asymmetric vertical leg state: shortStrike=${position.shortStrike}, shortOptionSymbol=$shortOccRaw"
        }
        val isVertical = position.shortStrike != null
        val longOcc = requireValidOccForUnderlying(position.longOptionSymbol, closeUnderlying)
        val limitPrice = toValidatedLimitPrice(exitLimitPrice, "exitLimitPrice")

        val legs = if (isVertical) {
            val shortOcc = requireValidOccForUnderlying(requireNotNull(shortOccRaw), closeUnderlying)
            listOf(
                OrderLeg(
                    symbol = longOcc,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_CLOSE,
                    quantity = contractsToClose,
                    underlyingSymbol = closeUnderlying,
                    strike = position.longStrike,
                    expirationIsoDate = position.expiration.toString(),
                    isCall = position.isCall
                ),
                OrderLeg(
                    symbol = shortOcc,
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_CLOSE,
                    quantity = contractsToClose,
                    underlyingSymbol = closeUnderlying,
                    strike = position.shortStrike,
                    expirationIsoDate = position.expiration.toString(),
                    isCall = position.isCall
                )
            )
        } else {
            listOf(
                OrderLeg(
                    symbol = longOcc,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_CLOSE,
                    quantity = contractsToClose,
                    underlyingSymbol = closeUnderlying,
                    estimatedUnitPrice = limitPrice,
                    strike = position.longStrike,
                    expirationIsoDate = position.expiration.toString(),
                    isCall = position.isCall
                )
            )
        }

        return OrderDraft(
            strategyCategory = if (isVertical) OrderStrategyCategory.VERTICAL else OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = closeUnderlying,
            orderType = if (isVertical) OrderType.NET_CREDIT else OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = limitPrice,
            legs = legs,
            estimatedMid = exitLimitPrice,
            sourceLabel = sourceLabel
        )
    }

    private fun requireValidOccForUnderlying(occSymbol: String, expectedUnderlying: String): String {
        val parsed = occSymbolFormatter.parse(occSymbol)
            ?: throw IllegalArgumentException("Invalid 21-char OCC option symbol: '$occSymbol'")
        require(ShortDteOccRootValidator.matchesUnderlying(parsed.root, expectedUnderlying)) {
            "OCC root '${parsed.root}' does not match expected underlying '$expectedUnderlying' for '$occSymbol'"
        }
        return occSymbol
    }

    private fun toValidatedLimitPrice(rawPrice: Double, fieldName: String): BigDecimal {
        require(rawPrice.isFinite() && rawPrice > 0.0) {
            "$fieldName must be finite and strictly positive, got $rawPrice"
        }
        val rounded = BigDecimal.valueOf(rawPrice).setScale(2, RoundingMode.HALF_UP)
        require(rounded > BigDecimal.ZERO) {
            "$fieldName rounded to non-positive price: $rounded (raw=$rawPrice)"
        }
        return rounded
    }

    private fun toOptionalUnitPrice(rawPrice: Double): BigDecimal? =
        if (rawPrice.isFinite() && rawPrice > 0.0) {
            BigDecimal.valueOf(rawPrice).setScale(2, RoundingMode.HALF_UP)
                .takeIf { it > BigDecimal.ZERO }
        } else {
            null
        }
}
