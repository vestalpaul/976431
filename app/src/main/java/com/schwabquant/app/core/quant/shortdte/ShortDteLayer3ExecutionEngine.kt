package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.OrderSide
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sqrt

enum class DriverTag {
    AVWAP_LIQ_LVN,
    AVWAP_LIQ_LVN_WALL_MAGNET,
    FIB_ONLY,
    INSIDE_HVN
}

enum class TimeGateWindow {
    OBSERVE_ONLY,
    PRIME_WINDOW_1,
    SELECTIVE_TREND,
    MIDDAY_CHOP_BAN,
    PRE_AFTERNOON_WAIT,
    PRIME_WINDOW_2,
    EXITS_ONLY,
    HARD_0DTE_FLATTEN
}

enum class OptionStructure {
    LONG_OPTION,
    DEBIT_SPREAD
}

data class VolumeProfile(
    val buckets: List<Double>,
    val volumes: List<Double>,
    val poc: Double,
    val vah: Double,
    val valPrice: Double,
    val hvns: List<Double>,
    val lvns: List<Double>,
    val totalVolume: Double,
    val meanVolume: Double,
    val stdVolume: Double
)

data class EightyPercentRuleSignal(
    val active: Boolean,
    val direction: TradeDirection?,
    val targetBoundary: Double?,
    val reason: String
)

data class TargetLadder(
    val t1: Double,
    val t2: Double,
    val runner: Double,
    val t1ZScore: Double,
    val traversesLvn: Boolean,
    val insideHvn: Boolean,
    val driverTag: DriverTag,
    val fibConfluenceFlag: Boolean,
    val hasGexWallMagnet: Boolean = false
)

data class SelectedOptionLeg(
    val contract: ParsedOptionContract,
    val side: OrderSide,
    val ratio: Int = 1
)

data class OptionPositionSpec(
    val structure: OptionStructure,
    val direction: TradeDirection,
    val legs: List<SelectedOptionLeg>,
    val expiration: LocalDate,
    val longStrike: Double,
    val shortStrike: Double?,
    val entryIv: Double,
    val entryDelta: Double
)

data class SelectedOptionPlan(
    val executionSymbol: String,
    val positionSpec: OptionPositionSpec,
    val dteTier: DteTierName,
    val dteCalendar: Int,
    val intendedMaxHoldMinutes: Int,
    val entryLimitPrice: Double,
    val maxRiskPerContractUsd: Double,
    val isSpreadSubstitution: Boolean,
    val selectionReason: String,
    val dteTradingSessions: Int = 1
)

data class ContractSelectionResult(
    val plan: SelectedOptionPlan?,
    val rejectReason: String
)

data class TimeGateDecision(
    val asOfEpochSeconds: Long,
    val window: TimeGateWindow,
    val entriesAllowed: Boolean,
    val selectiveOnly: Boolean,
    val stopsActive: Boolean,
    val forceFlatten0DteEtf: Boolean,
    val reason: String
)

data class AntiChaseDecision(
    val shouldCancel: Boolean,
    val reason: String
)

data class SizingDecision(
    val accepted: Boolean,
    val contracts: Int,
    val allocPct: Double,
    val maxDebitUsd: Double,
    val reason: String
)

data class ChartStopGeometryVerdict(
    val passed: Boolean,
    val impliedChartStopPct: Double?,
    val rejectReason: String?
)

/**
 * Causal incremental Volume Profile matching [ShortDteLayer3ExecutionEngine.computeVolumeProfile].
 */
class IncrementalVolumeProfile(
    val bucketSize: Double = 0.25,
    val valueAreaPct: Double = 0.70,
    val hvnStdMult: Double = 1.0,
    val lvnStdMult: Double = 0.5,
    val lvnPercentile: Double = 25.0,
    val proportional: Boolean = true
) {
    private val fastPow2: Boolean = proportional && isExactPowerOfTwo(bucketSize)
    private var hasBars: Boolean = false
    private var minPrice: Double = Double.POSITIVE_INFINITY
    private var maxPrice: Double = Double.NEGATIVE_INFINITY
    private val bucketVols = HashMap<Int, Double>()
    private val dojiBars = ArrayList<Pair<Double, Double>>()
    private val rawHighs = ArrayList<Double>()
    private val rawLows = ArrayList<Double>()
    private val rawCloses = ArrayList<Double>()
    private val rawVols = ArrayList<Double>()

    init {
        require(bucketSize.isFinite() && bucketSize > 0.0) {
            "bucketSize must be finite and > 0, got $bucketSize"
        }
        require(valueAreaPct.isFinite() && valueAreaPct > 0.0 && valueAreaPct <= 1.0) {
            "valueAreaPct must be in (0, 1], got $valueAreaPct"
        }
    }

    fun addBar(high: Double, low: Double, close: Double, volume: Double) {
        if (!hasBars) {
            hasBars = true
            minPrice = low
            maxPrice = high
        } else {
            if (low < minPrice) minPrice = low
            if (high > maxPrice) maxPrice = high
        }

        if (!fastPow2) {
            rawHighs.add(high)
            rawLows.add(low)
            rawCloses.add(close)
            rawVols.add(volume)
            return
        }

        if (!volume.isFinite() || volume <= 0.0) return

        if (high > low) {
            val kLo = floor(low / bucketSize).toInt()
            val kHi = floor(high / bucketSize).toInt()
            val span = kHi - kLo + 1
            val share = volume / span.toDouble()
            for (k in kLo..kHi) {
                bucketVols[k] = (bucketVols[k] ?: 0.0) + share
            }
        } else {
            val tp = (high + low + close) / 3.0
            dojiBars.add(tp to volume)
        }
    }

    fun snapshot(): VolumeProfile {
        if (!hasBars) return EMPTY_VOLUME_PROFILE

        val startBucket = floor(minPrice / bucketSize) * bucketSize
        val endBucket = ceil(maxPrice / bucketSize) * bucketSize
        val nBuckets = max(1, round((endBucket - startBucket) / bucketSize).toInt() + 1)
        val bucketPrices = DoubleArray(nBuckets) { i ->
            round6(startBucket + i * bucketSize)
        }

        val vols = DoubleArray(nBuckets)
        if (fastPow2) {
            val kMin = floor(minPrice / bucketSize).toInt()
            for (i in 0 until nBuckets) {
                vols[i] = bucketVols[kMin + i] ?: 0.0
            }
            for ((tp, vol) in dojiBars) {
                val idx = round((tp - startBucket) / bucketSize).toInt().coerceIn(0, nBuckets - 1)
                vols[idx] += vol
            }
        } else {
            fillVolumeBuckets(
                bucketVols = vols,
                highs = rawHighs,
                lows = rawLows,
                closes = rawCloses,
                vols = rawVols,
                startBucket = startBucket,
                bucketSize = bucketSize,
                nBuckets = nBuckets,
                proportional = proportional
            )
        }

        return buildVolumeProfileFromBuckets(
            bucketPrices = bucketPrices,
            bucketVols = vols,
            valueAreaPct = valueAreaPct,
            hvnStdMult = hvnStdMult,
            lvnStdMult = lvnStdMult,
            lvnPercentile = lvnPercentile
        )
    }

    companion object {
        private fun isExactPowerOfTwo(v: Double): Boolean {
            if (!v.isFinite() || v <= 0.0) return false
            val bits = java.lang.Double.doubleToRawLongBits(v)
            return (bits and 0x000F_FFFF_FFFF_FFFFL) == 0L
        }
    }
}

/**
 * Pure-JVM Layer 3 Execution Engine:
 * Volume Profile (AMT), 80% Rule, Optional Fib Confluence, Target Ladder, Asymmetric Contract Selector,
 * 8-window ET Time Gate, Anti-Chase Cancel, and Asymmetric Position Sizing.
 */
@Singleton
class ShortDteLayer3ExecutionEngine @Inject constructor(
    private val layer1Engine: ShortDteLayer1RegimeEngine,
    private val occSymbolFormatter: OccSymbolFormatter
) {
    constructor(
        layer1Engine: ShortDteLayer1RegimeEngine = ShortDteLayer1RegimeEngine()
    ) : this(layer1Engine, OccSymbolFormatter())

    fun computeVolumeProfile(
        candles: List<ChartCandle>,
        bucketSize: Double = 0.25,
        valueAreaPct: Double = 0.70,
        hvnStdMult: Double = 1.0,
        lvnStdMult: Double = 0.5,
        lvnPercentile: Double = 25.0,
        proportional: Boolean = true,
        asOfEpochSeconds: Long? = null,
        startDate: LocalDate? = null,
        barMinutes: Int = 5
    ): VolumeProfile {
        require(bucketSize.isFinite() && bucketSize > 0.0) {
            "bucketSize must be finite and > 0, got $bucketSize"
        }
        require(valueAreaPct.isFinite() && valueAreaPct > 0.0 && valueAreaPct <= 1.0) {
            "valueAreaPct must be in (0, 1], got $valueAreaPct"
        }
        if (candles.isEmpty()) return EMPTY_VOLUME_PROFILE

        val barDurationSec = barMinutes.toLong() * 60L
        val filtered = candles.filter { bar ->
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            if (!ShortDteTradingCalendar.isWithinRth(zdt.toLocalTime())) return@filter false
            if (startDate != null && zdt.toLocalDate().isBefore(startDate)) return@filter false
            if (asOfEpochSeconds != null && bar.epochSeconds + barDurationSec > asOfEpochSeconds) {
                return@filter false
            }
            true
        }
        if (filtered.isEmpty()) return EMPTY_VOLUME_PROFILE

        val minPrice = filtered.minOf { it.low }
        val maxPrice = filtered.maxOf { it.high }
        val startBucket = floor(minPrice / bucketSize) * bucketSize
        val endBucket = ceil(maxPrice / bucketSize) * bucketSize
        val nBuckets = max(1, round((endBucket - startBucket) / bucketSize).toInt() + 1)
        val bucketPrices = DoubleArray(nBuckets) { i -> round6(startBucket + i * bucketSize) }
        val bucketVols = DoubleArray(nBuckets)

        fillVolumeBuckets(
            bucketVols = bucketVols,
            highs = filtered.map { it.high },
            lows = filtered.map { it.low },
            closes = filtered.map { it.close },
            vols = filtered.map { it.volume.toDouble() },
            startBucket = startBucket,
            bucketSize = bucketSize,
            nBuckets = nBuckets,
            proportional = proportional
        )

        return buildVolumeProfileFromBuckets(
            bucketPrices = bucketPrices,
            bucketVols = bucketVols,
            valueAreaPct = valueAreaPct,
            hvnStdMult = hvnStdMult,
            lvnStdMult = lvnStdMult,
            lvnPercentile = lvnPercentile
        )
    }

    fun checkInsideHvn(
        spot: Double,
        hvns: List<Double>,
        tolerancePct: Double = 0.0015
    ): Pair<Boolean, Double?> {
        for (h in hvns) {
            if (h > 0.0 && abs(spot - h) / h <= tolerancePct) {
                return true to h
            }
        }
        return false to null
    }

    fun evaluate80PercentRule(
        priorVal: Double,
        priorVah: Double,
        todayRthOpen: Double,
        closed30mCloses: List<Double>
    ): EightyPercentRuleSignal {
        if (priorVah <= priorVal || closed30mCloses.size < 2) {
            return EightyPercentRuleSignal(
                active = false,
                direction = null,
                targetBoundary = null,
                reason = "Insufficient 30m bars or invalid VA bounds"
            )
        }
        val lastTwo = closed30mCloses.takeLast(2)
        val bothInside = lastTwo.all { it in priorVal..priorVah }
        if (!bothInside) {
            return EightyPercentRuleSignal(
                active = false,
                direction = null,
                targetBoundary = null,
                reason = "Last two closed 30m bars not both inside prior VA"
            )
        }
        return when {
            todayRthOpen > priorVah -> EightyPercentRuleSignal(
                active = true,
                direction = TradeDirection.PUT,
                targetBoundary = priorVal,
                reason = "80% Rule bearish re-entry: open ${fmt2(todayRthOpen)} > VAH ${fmt2(priorVah)} -> VAL ${fmt2(priorVal)}"
            )
            todayRthOpen < priorVal -> EightyPercentRuleSignal(
                active = true,
                direction = TradeDirection.CALL,
                targetBoundary = priorVah,
                reason = "80% Rule bullish re-entry: open ${fmt2(todayRthOpen)} < VAL ${fmt2(priorVal)} -> VAH ${fmt2(priorVah)}"
            )
            else -> EightyPercentRuleSignal(
                active = false,
                direction = null,
                targetBoundary = null,
                reason = "RTH open already inside prior Value Area"
            )
        }
    }

    fun computeFibConfluence(
        candidateLevels: List<Double>,
        anchors: SymbolAnchors,
        activeStructuralLevels: List<Double>,
        enabled: Boolean = false,
        ratios: List<Double> = listOf(0.382, 0.50, 0.618, 0.786, 1.00),
        tolerancePct: Double = 0.0015
    ): Boolean {
        if (!enabled) return false
        val swing = anchors.macroHighA.price - anchors.climaxLowB.price
        if (swing <= 0.0) return false
        val c = anchors.lowerHighC.price

        for (r in ratios) {
            val fib = c - r * swing
            if (fib <= 0.0) continue
            val nearStructure = activeStructuralLevels.any { lvl ->
                lvl > 0.0 && abs(fib - lvl) / lvl <= tolerancePct
            }
            val nearCandidate = candidateLevels.any { lvl ->
                lvl > 0.0 && abs(fib - lvl) / lvl <= tolerancePct
            }
            if (nearStructure && (candidateLevels.isEmpty() || nearCandidate)) {
                return true
            }
        }
        return false
    }

    fun buildTargetLadder(
        direction: TradeDirection,
        spot: Double,
        em1Sigma: Double,
        priorProfile: VolumeProfile,
        compositeProfile: VolumeProfile,
        gexState: GexRegimeState?,
        eightyPctSignal: EightyPercentRuleSignal?,
        macroLevels: List<Double> = emptyList(),
        fibConfluenceFlag: Boolean = false,
        config: Layer3Config = Layer3Config(),
        layer1Config: Layer1Config = Layer1Config()
    ): TargetLadder? {
        val frontRun = config.vpFrontRunDollars
        val minWallRoom = config.minWallT1RoomEmMult * em1Sigma
        val combinedHvns = (priorProfile.hvns + compositeProfile.hvns).distinct().sorted()
        val (insideHvn, _) = checkInsideHvn(
            spot = spot,
            hvns = combinedHvns,
            tolerancePct = config.vpInsideHvnTolerancePct
        )

        val t1: Double
        val t2: Double
        val runner: Double
        val traversesLvn: Boolean

        if (direction == TradeDirection.PUT) {
            val t1Cands = mutableListOf(spot - 0.5 * em1Sigma)
            if (priorProfile.poc > 0.0 && priorProfile.poc < spot - frontRun) {
                t1Cands.add(priorProfile.poc + frontRun)
            }
            for (h in combinedHvns) {
                if (h > 0.0 && h < spot - frontRun) {
                    t1Cands.add(h + frontRun)
                }
            }
            if (config.frontRunIntradayWallsT1 &&
                gexState != null &&
                gexState.regime.isPositive &&
                gexState.intradayPutWall != null
            ) {
                val wallT1 = gexState.intradayPutWall + frontRun
                if ((spot - wallT1) <= 0.0 || (spot - wallT1) < minWallRoom) {
                    return null
                }
                t1Cands.add(wallT1)
            }
            val validT1 = t1Cands.filter { it < spot }
            t1 = validT1.maxOrNull() ?: (spot - 0.5 * em1Sigma)

            val t2Cands = mutableListOf(spot - em1Sigma)
            if (gexState?.putWall != null && gexState.putWall < t1) {
                t2Cands.add(gexState.putWall)
            }
            if (eightyPctSignal != null &&
                eightyPctSignal.active &&
                eightyPctSignal.direction == TradeDirection.PUT &&
                eightyPctSignal.targetBoundary != null &&
                eightyPctSignal.targetBoundary < t1
            ) {
                t2Cands.add(eightyPctSignal.targetBoundary)
            }
            for (m in macroLevels) {
                if (m > 0.0 && m < t1) t2Cands.add(m)
            }
            val t2Below = t2Cands.filter { it < t1 }
            t2 = t2Below.maxOrNull() ?: (spot - em1Sigma)
            runner = min(t2 - 0.25 * em1Sigma, spot - 1.5 * em1Sigma)

            val allLvns = priorProfile.lvns + compositeProfile.lvns
            traversesLvn = allLvns.any { it in t1..spot }
        } else {
            val t1Cands = mutableListOf(spot + 0.5 * em1Sigma)
            if (priorProfile.poc > spot + frontRun) {
                t1Cands.add(priorProfile.poc - frontRun)
            }
            for (h in combinedHvns) {
                if (h > spot + frontRun) {
                    t1Cands.add(h - frontRun)
                }
            }
            if (config.frontRunIntradayWallsT1 && gexState?.intradayCallWall != null) {
                val wallT1 = gexState.intradayCallWall - frontRun
                if ((wallT1 - spot) <= 0.0 || (wallT1 - spot) < minWallRoom) {
                    return null
                }
                t1Cands.add(wallT1)
            }
            val validT1 = t1Cands.filter { it > spot }
            t1 = validT1.minOrNull() ?: (spot + 0.5 * em1Sigma)

            val t2Cands = mutableListOf(spot + em1Sigma)
            if (gexState?.callWall != null && gexState.callWall > t1) {
                t2Cands.add(gexState.callWall)
            }
            if (eightyPctSignal != null &&
                eightyPctSignal.active &&
                eightyPctSignal.direction == TradeDirection.CALL &&
                eightyPctSignal.targetBoundary != null &&
                eightyPctSignal.targetBoundary > t1
            ) {
                t2Cands.add(eightyPctSignal.targetBoundary)
            }
            for (m in macroLevels) {
                if (m > t1) t2Cands.add(m)
            }
            val t2Above = t2Cands.filter { it > t1 }
            t2 = t2Above.minOrNull() ?: (spot + em1Sigma)
            runner = max(t2 + 0.25 * em1Sigma, spot + 1.5 * em1Sigma)

            val allLvns = priorProfile.lvns + compositeProfile.lvns
            traversesLvn = allLvns.any { it in spot..t1 }
        }

        val verdict = layer1Engine.evaluateTargetReachability(
            spotPrice = spot,
            targetPrice = t1,
            em1Sigma = em1Sigma,
            isT1 = true,
            config = layer1Config
        )
        if (!verdict.passed) return null

        val magnetWall: Double? = if (gexState != null && gexState.regime.isNegative) {
            if (direction == TradeDirection.PUT) {
                gexState.intradayPutWall ?: gexState.putWall
            } else {
                gexState.intradayCallWall ?: gexState.callWall
            }
        } else {
            null
        }
        val hasGexWallMagnet = magnetWall != null && (
            abs(spot - magnetWall) <= config.wallBreakProximityDollars ||
                abs(t1 - magnetWall) <= config.wallBreakProximityDollars
            )

        val driverTag = when {
            insideHvn && !traversesLvn -> DriverTag.INSIDE_HVN
            config.tagWallMagnetDriver && hasGexWallMagnet -> DriverTag.AVWAP_LIQ_LVN_WALL_MAGNET
            else -> DriverTag.AVWAP_LIQ_LVN
        }

        return TargetLadder(
            t1 = t1,
            t2 = t2,
            runner = runner,
            t1ZScore = verdict.zScore,
            traversesLvn = traversesLvn,
            insideHvn = insideHvn,
            driverTag = driverTag,
            fibConfluenceFlag = fibConfluenceFlag,
            hasGexWallMagnet = hasGexWallMagnet
        )
    }

    fun resolveExecutionSymbol(
        symbol: String,
        vehicle: ExecutionVehicle,
        accountEquity: Double,
        largeAccountSpxThreshold: Double
    ): String {
        val sym = symbol.trim().uppercase()
        if (vehicle == ExecutionVehicle.ETF) return sym
        return when (sym) {
            "SPY" -> if (accountEquity >= largeAccountSpxThreshold) "SPX" else "XSP"
            "QQQ" -> "XND"
            else -> sym
        }
    }

    fun computeEntryLimitPrice(
        bid: Double,
        ask: Double,
        mid: Double,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): Double {
        val tick = if (config.optionTickSize > 0.0) config.optionTickSize else 0.01
        val target = round((mid + config.entryLimitMidOffset) / tick) * tick
        val capped = min(ask, target)
        return round4(max(bid, capped))
    }

    fun evaluateImpliedChartStopGeometry(
        direction: TradeDirection,
        spotPrice: Double,
        chartInvalidationLevel: Double,
        plan: SelectedOptionPlan,
        config: Layer3Config
    ): ChartStopGeometryVerdict {
        val maxCsPct = config.maxImpliedChartStopPct ?: return ChartStopGeometryVerdict(
            passed = true,
            impliedChartStopPct = null,
            rejectReason = null
        )
        if (plan.isSpreadSubstitution ||
            plan.entryLimitPrice <= 0.0 ||
            !plan.positionSpec.entryDelta.isFinite()
        ) {
            return ChartStopGeometryVerdict(
                passed = true,
                impliedChartStopPct = null,
                rejectReason = null
            )
        }
        val chartDist = if (direction == TradeDirection.PUT) {
            max(0.0, chartInvalidationLevel - spotPrice)
        } else {
            max(0.0, spotPrice - chartInvalidationLevel)
        }
        val impliedCsPct = (chartDist * abs(plan.positionSpec.entryDelta)) / plan.entryLimitPrice
        return if (impliedCsPct > maxCsPct) {
            ChartStopGeometryVerdict(
                passed = false,
                impliedChartStopPct = impliedCsPct,
                rejectReason = "CHART_STOP_GEOMETRY_TOO_WIDE"
            )
        } else {
            ChartStopGeometryVerdict(
                passed = true,
                impliedChartStopPct = impliedCsPct,
                rejectReason = null
            )
        }
    }

    fun selectOptionContractWithReason(
        symbol: String,
        direction: TradeDirection,
        chain: ParsedOptionChain,
        asOfEpochSeconds: Long = chain.fetchedAtEpochMs / 1000L,
        config: InstitutionalShortDteConfig,
        dteTier: DteTierName? = null,
        calendarGate: CalendarGateState? = null,
        vixValue: Double? = null,
        entryIvRank: Double? = null,
        atmIv: Double? = null,
        targetT2: Double? = null,
        spotPrice: Double? = null,
        chartInvalidationLevel: Double? = null,
        accountEquity: Double = config.accountEquity
    ): ContractSelectionResult {
        val l3 = config.layer3
        val risk = config.risk
        val wantCall = direction == TradeDirection.CALL
        var tierName = dteTier ?: l3.defaultDteTier

        var minAllowedExp: LocalDate? = null
        if (calendarGate != null &&
            calendarGate.opexPinGateActive &&
            calendarGate.minAllowedExpiration != null
        ) {
            minAllowedExp = calendarGate.minAllowedExpiration
            if (tierName == DteTierName.TIER_0_DTE || tierName == DteTierName.TIER_1_2_DTE) {
                tierName = DteTierName.TIER_3_5_DTE
            }
        }

        val tierCfg = l3.contractTiers[tierName.serialKey]
            ?: return ContractSelectionResult(null, "OPTION_DTE_TIER_MISSING")
        val dMin = if (direction == TradeDirection.PUT) tierCfg.putDeltaMin else tierCfg.callDeltaMin
        val dMax = if (direction == TradeDirection.PUT) tierCfg.putDeltaMax else tierCfg.callDeltaMax
        val maxHold = if (direction == TradeDirection.PUT) {
            tierCfg.maxHoldMinutesPut
        } else {
            tierCfg.maxHoldMinutesCall
        }

        val rightPool = chain.contracts.filter { it.isCall == wantCall }
        if (rightPool.isEmpty()) {
            return ContractSelectionResult(null, "OPTION_CHAIN_EMPTY")
        }

        val execSym = resolveExecutionSymbol(
            symbol = symbol,
            vehicle = config.executionVehicle,
            accountEquity = accountEquity,
            largeAccountSpxThreshold = l3.largeAccountSpxThreshold
        )
        if (chain.symbol.isBlank() || !ShortDteOccRootValidator.matchesUnderlying(chain.symbol, execSym)) {
            return ContractSelectionResult(null, "OPTION_CHAIN_VEHICLE_MISMATCH")
        }
        if (spotPrice != null &&
            spotPrice.isFinite() &&
            spotPrice > 0.0 &&
            chain.underlyingPrice.isFinite() &&
            chain.underlyingPrice > 0.0
        ) {
            val scaleRatio = chain.underlyingPrice / spotPrice
            if (scaleRatio !in 0.5..2.0) {
                return ContractSelectionResult(null, "OPTION_CHAIN_VEHICLE_MISMATCH")
            }
        }
        val vehiclePool = rightPool.filter { c ->
            val parsed = occSymbolFormatter.parse(c.symbol)
            parsed != null && ShortDteOccRootValidator.matchesUnderlying(parsed.root, execSym)
        }
        if (vehiclePool.isEmpty()) {
            return ContractSelectionResult(null, "OPTION_CHAIN_VEHICLE_MISMATCH")
        }

        val liquid = vehiclePool.filter { c ->
            if (minAllowedExp != null && c.expirationDate.isBefore(minAllowedExp)) return@filter false
            if (c.openInterest < l3.minOptionOpenInterest) return@filter false
            if (!c.mid.isFinite() || c.mid <= 0.0) return@filter false
            if (!c.bid.isFinite() || !c.ask.isFinite() || c.ask < c.bid) return@filter false
            val spread = c.ask - c.bid
            if (spread > l3.maxOptionSpreadDollars + 1e-9) return@filter false
            if ((spread / c.mid) > l3.maxOptionSpreadPctOfMid + 1e-9) return@filter false
            true
        }
        if (liquid.isEmpty()) {
            return ContractSelectionResult(null, "OPTION_LIQUIDITY_FILTER")
        }

        val asOfDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
        val unexpired = liquid.filter { !it.expirationDate.isBefore(asOfDate) }
        var inTierExp = unexpired.filter { c ->
            val tDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, c.expirationDate)
            tDte in tierCfg.dteMin..tierCfg.dteMax
        }
        if (inTierExp.isEmpty() && minAllowedExp != null && unexpired.isNotEmpty()) {
            val earliestPostOpex = unexpired.minOf { it.expirationDate }
            inTierExp = unexpired.filter { it.expirationDate == earliestPostOpex }
        } else if (inTierExp.isEmpty()) {
            return ContractSelectionResult(null, "OPTION_DTE_TIER_MISSING")
        }

        val highIv = (entryIvRank != null && entryIvRank.isFinite() && entryIvRank >= l3.highIvRankThreshold) ||
            (vixValue != null && vixValue.isFinite() && vixValue >= l3.highVixSpreadThreshold) ||
            (l3.highAtmIvSpreadThreshold != null && atmIv != null && atmIv.isFinite() &&
                atmIv >= l3.highAtmIvSpreadThreshold)
        val shouldUseSpread = l3.alwaysUseDebitSpread ||
            (highIv && (direction == TradeDirection.CALL || l3.allowHighIvPutDebitSpread))

        if (shouldUseSpread) {
            val longRng = if (direction == TradeDirection.CALL) {
                l3.debitSpreadCallLongDelta
            } else {
                l3.debitSpreadPutLongDelta
            }
            val shortRng = if (direction == TradeDirection.CALL) {
                l3.debitSpreadCallShortDelta
            } else {
                l3.debitSpreadPutShortDelta
            }
            val longTarget = 0.5 * (longRng[0] + longRng[1])
            val shortTarget = 0.5 * (shortRng[0] + shortRng[1])

            val byExp = inTierExp.groupBy { it.expirationDate }.toSortedMap()
            for ((exp, expPool) in byExp) {
                val longCands = expPool.filter { abs(it.delta) in longRng[0]..longRng[1] }
                    .ifEmpty { expPool }
                val longLeg = longCands.minBy { abs(abs(it.delta) - longTarget) }

                val widthAndSide = expPool.filter { c ->
                    val width = abs(c.strike - longLeg.strike)
                    val widthOk = width in l3.spreadWidthMinDollars..l3.spreadWidthMaxDollars
                    val sideOk = if (direction == TradeDirection.CALL) {
                        c.strike > longLeg.strike
                    } else {
                        c.strike < longLeg.strike
                    }
                    widthOk && sideOk
                }
                val shortCands = widthAndSide
                    .filter { abs(it.delta) in shortRng[0]..shortRng[1] }
                    .ifEmpty { widthAndSide }
                if (shortCands.isEmpty()) continue

                val shortLeg = if (targetT2 != null) {
                    shortCands.minWith(
                        compareBy<ParsedOptionContract> { abs(it.strike - targetT2) }
                            .thenBy { abs(abs(it.delta) - shortTarget) }
                    )
                } else {
                    shortCands.minBy { abs(abs(it.delta) - shortTarget) }
                }

                val netMid = max(0.01, longLeg.mid - shortLeg.mid)
                val netBid = max(0.01, longLeg.bid - shortLeg.ask)
                val netAsk = max(netMid, longLeg.ask - shortLeg.bid)
                val limitPx = computeEntryLimitPrice(netBid, netAsk, netMid, config = risk)
                val calDte = ChronoUnit.DAYS.between(asOfDate, longLeg.expirationDate).toInt()
                val tradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, longLeg.expirationDate)

                val spec = OptionPositionSpec(
                    structure = OptionStructure.DEBIT_SPREAD,
                    direction = direction,
                    legs = listOf(
                        SelectedOptionLeg(contract = longLeg, side = OrderSide.BUY_TO_OPEN, ratio = 1),
                        SelectedOptionLeg(contract = shortLeg, side = OrderSide.SELL_TO_OPEN, ratio = 1)
                    ),
                    expiration = exp,
                    longStrike = longLeg.strike,
                    shortStrike = shortLeg.strike,
                    entryIv = longLeg.iv,
                    entryDelta = longLeg.delta - shortLeg.delta
                )
                return ContractSelectionResult(
                    plan = SelectedOptionPlan(
                        executionSymbol = execSym,
                        positionSpec = spec,
                        dteTier = tierName,
                        dteCalendar = calDte,
                        intendedMaxHoldMinutes = maxHold,
                        entryLimitPrice = limitPx,
                        maxRiskPerContractUsd = limitPx * risk.contractMultiplier.toDouble(),
                        isSpreadSubstitution = true,
                        selectionReason = if (l3.alwaysUseDebitSpread) {
                            "Mandatory $direction debit spread ${longLeg.strike}/${shortLeg.strike}"
                        } else {
                            "High-IV $direction debit spread ${longLeg.strike}/${shortLeg.strike}"
                        },
                        dteTradingSessions = tradingDte
                    ),
                    rejectReason = ""
                )
            }
            if (l3.alwaysUseDebitSpread) {
                return ContractSelectionResult(null, "DEBIT_SPREAD_LEG_UNAVAILABLE")
            }
        }

        val deltaCands = inTierExp.filter { abs(it.delta) in dMin..dMax }
        if (deltaCands.isEmpty()) {
            return ContractSelectionResult(null, "OPTION_DELTA_BAND_MISSING")
        }

        val targetDelta = 0.5 * (dMin + dMax)
        val chosen = deltaCands.minWith(
            compareBy<ParsedOptionContract> { ChronoUnit.DAYS.between(asOfDate, it.expirationDate).toInt() }
                .thenBy { abs(abs(it.delta) - targetDelta) }
                .thenBy { it.ask - it.bid }
        )
        val limitPx = computeEntryLimitPrice(chosen.bid, chosen.ask, chosen.mid, config = risk)
        val calDte = ChronoUnit.DAYS.between(asOfDate, chosen.expirationDate).toInt()
        val tradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, chosen.expirationDate)

        val spec = OptionPositionSpec(
            structure = OptionStructure.LONG_OPTION,
            direction = direction,
            legs = listOf(SelectedOptionLeg(contract = chosen, side = OrderSide.BUY_TO_OPEN, ratio = 1)),
            expiration = chosen.expirationDate,
            longStrike = chosen.strike,
            shortStrike = null,
            entryIv = chosen.iv,
            entryDelta = chosen.delta
        )
        val plan = SelectedOptionPlan(
            executionSymbol = execSym,
            positionSpec = spec,
            dteTier = tierName,
            dteCalendar = calDte,
            intendedMaxHoldMinutes = maxHold,
            entryLimitPrice = limitPx,
            maxRiskPerContractUsd = limitPx * risk.contractMultiplier.toDouble(),
            isSpreadSubstitution = false,
            selectionReason = "${tierName.serialKey} $direction delta=${fmt2(abs(chosen.delta))} exp=${chosen.expirationDate}",
            dteTradingSessions = tradingDte
        )

        if (spotPrice != null && chartInvalidationLevel != null) {
            val geom = evaluateImpliedChartStopGeometry(
                direction = direction,
                spotPrice = spotPrice,
                chartInvalidationLevel = chartInvalidationLevel,
                plan = plan,
                config = l3
            )
            if (!geom.passed) {
                return ContractSelectionResult(null, geom.rejectReason ?: "CHART_STOP_GEOMETRY_TOO_WIDE")
            }
        }

        return ContractSelectionResult(plan = plan, rejectReason = "")
    }

    fun evaluateTimeGate(
        asOfEpochSeconds: Long,
        dteCalendar: Int = 1,
        dteTradingSessions: Int? = null,
        executionVehicle: ExecutionVehicle = ExecutionVehicle.ETF,
        isAPlusLvnAvwap: Boolean = false,
        hasGexWallMagnet: Boolean = false,
        calendarGate: CalendarGateState? = null,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): TimeGateDecision {
        val tsEt = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds)
        val tNow = tsEt.toLocalTime()

        val tObs = ShortDteTradingCalendar.parseLocalTime(config.observeOnlyStartEt)
        val tPw1 = ShortDteTradingCalendar.parseLocalTime(config.primeWindow1StartEt)
        val tSel = ShortDteTradingCalendar.parseLocalTime(config.selectiveTrendStartEt)
        val tMid = ShortDteTradingCalendar.parseLocalTime(config.middayChopStartEt)
        val tPreAft = ShortDteTradingCalendar.parseLocalTime(config.preAfternoonWaitStartEt)
        val tPw2 = ShortDteTradingCalendar.parseLocalTime(config.primeWindow2StartEt)
        val tExit = ShortDteTradingCalendar.parseLocalTime(config.exitsOnlyStartEt)
        val tFlat = ShortDteTradingCalendar.parseLocalTime(config.hard0dteFlattenEt)

        if (calendarGate != null && calendarGate.postCatalystObserveOnly) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.OBSERVE_ONLY,
                entriesAllowed = false,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "Post-08:30 ET catalyst settlement OBSERVE_ONLY"
            )
        }
        if (!tNow.isBefore(tFlat)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.HARD_0DTE_FLATTEN,
                entriesAllowed = false,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = executionVehicle == ExecutionVehicle.ETF,
                reason = ">= ${config.hard0dteFlattenEt} ET HARD_0DTE_FLATTEN"
            )
        }
        if (!tNow.isBefore(tExit)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.EXITS_ONLY,
                entriesAllowed = false,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "15:15-15:29:59 ET EXITS_ONLY"
            )
        }
        if (!tNow.isBefore(tPw2)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.PRIME_WINDOW_2,
                entriesAllowed = true,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "14:00-15:14:59 ET PRIME_WINDOW_2"
            )
        }
        if (!tNow.isBefore(tPreAft)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.PRE_AFTERNOON_WAIT,
                entriesAllowed = false,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "13:30-13:59:59 ET PRE_AFTERNOON_WAIT"
            )
        }
        if (!tNow.isBefore(tMid)) {
            val effDte = dteTradingSessions ?: dteCalendar
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.MIDDAY_CHOP_BAN,
                entriesAllowed = effDte > 2,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "11:30-13:29:59 ET MIDDAY_CHOP_BAN (0-2 DTE blocked; stops active)"
            )
        }
        if (!tNow.isBefore(tSel)) {
            val wallOk = !config.selectiveTrendRequireWallMagnet || hasGexWallMagnet
            val entriesOk = config.allowSelectiveTrendWindow && isAPlusLvnAvwap && wallOk
            val selReason = when {
                !config.allowSelectiveTrendWindow ->
                    "SELECTIVE_TREND_BLOCKED (disabled by config)"
                !wallOk ->
                    "SELECTIVE_TREND_NO_WALL_MAGNET"
                else ->
                    "SELECTIVE_TREND (A+ LVN + AVWAP only)"
            }
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.SELECTIVE_TREND,
                entriesAllowed = entriesOk,
                selectiveOnly = true,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = selReason
            )
        }
        if (!tNow.isBefore(tPw1)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.PRIME_WINDOW_1,
                entriesAllowed = true,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "09:45-selective_start ET PRIME_WINDOW_1"
            )
        }
        if (!tNow.isBefore(tObs)) {
            return TimeGateDecision(
                asOfEpochSeconds = asOfEpochSeconds,
                window = TimeGateWindow.OBSERVE_ONLY,
                entriesAllowed = false,
                selectiveOnly = false,
                stopsActive = true,
                forceFlatten0DteEtf = false,
                reason = "09:30-09:44:59 ET OBSERVE_ONLY"
            )
        }
        return TimeGateDecision(
            asOfEpochSeconds = asOfEpochSeconds,
            window = TimeGateWindow.OBSERVE_ONLY,
            entriesAllowed = false,
            selectiveOnly = false,
            stopsActive = true,
            forceFlatten0DteEtf = false,
            reason = "Pre-09:30 ET market closed"
        )
    }

    fun checkAntiChaseCancel(
        signalClose: Double,
        bar1mHigh: Double,
        bar1mLow: Double,
        elapsedSeconds: Double,
        config: RiskLimitsConfig = RiskLimitsConfig()
    ): AntiChaseDecision {
        if (elapsedSeconds > config.antiChaseTimeoutSeconds.toDouble()) {
            return AntiChaseDecision(
                shouldCancel = true,
                reason = "ANTI_CHASE_TIMEOUT (${String.format(Locale.US, "%.0f", elapsedSeconds)}s > ${config.antiChaseTimeoutSeconds}s)"
            )
        }
        if (signalClose > 0.0) {
            val maxMovePct = max(
                abs(bar1mHigh - signalClose),
                abs(bar1mLow - signalClose)
            ) / signalClose
            if (maxMovePct > config.antiChaseMax1mMovePct) {
                return AntiChaseDecision(
                    shouldCancel = true,
                    reason = "ANTI_CHASE_MOVE (${String.format(Locale.US, "%.3f", maxMovePct * 100.0)}% > ${fmt2(config.antiChaseMax1mMovePct * 100.0)}%)"
                )
            }
        }
        return AntiChaseDecision(shouldCancel = false, reason = "OK")
    }

    fun computeAsymmetricPositionSize(
        accountEquity: Double,
        direction: TradeDirection,
        gexRegime: GexRegimeLabel,
        entryLimitPrice: Double,
        config: InstitutionalShortDteConfig,
        hasGexWallMagnet: Boolean = true,
        availableOptionBuyingPowerUsd: Double? = null
    ): SizingDecision {
        val risk = config.risk
        val baseAlloc = if (direction == TradeDirection.PUT) risk.putAllocPct else risk.callAllocPct
        var mult = if (gexRegime.isPositive) config.layer1.positiveGexSizingMult else 1.0
        if (direction == TradeDirection.PUT && !hasGexWallMagnet) {
            mult = if (gexRegime.isPositive) {
                min(mult, risk.deadZonePutSizingMult)
            } else {
                mult * risk.deadZonePutSizingMult
            }
        }
        if ((config.dailyTrendBias == DailyTrendBias.BEARISH && direction == TradeDirection.CALL) ||
            (config.dailyTrendBias == DailyTrendBias.BULLISH && direction == TradeDirection.PUT)
        ) {
            mult *= config.layer1.counterTrendSizingMult
        }
        val effAlloc = baseAlloc * mult
        val maxDebitUsd = accountEquity * effAlloc
        if (availableOptionBuyingPowerUsd != null &&
            (!availableOptionBuyingPowerUsd.isFinite() || availableOptionBuyingPowerUsd <= 0.0)
        ) {
            return SizingDecision(
                accepted = false,
                contracts = 0,
                allocPct = effAlloc,
                maxDebitUsd = 0.0,
                reason = "INSUFFICIENT_OPTION_BUYING_POWER"
            )
        }
        val effectiveMaxDebitUsd = if (availableOptionBuyingPowerUsd != null) {
            min(maxDebitUsd, availableOptionBuyingPowerUsd)
        } else {
            maxDebitUsd
        }
        val contractCost = entryLimitPrice * risk.contractMultiplier.toDouble()
        if (!contractCost.isFinite() || contractCost <= 0.0) {
            return SizingDecision(
                accepted = false,
                contracts = 0,
                allocPct = effAlloc,
                maxDebitUsd = effectiveMaxDebitUsd,
                reason = "Invalid non-positive entry_limit_price"
            )
        }
        val contracts = floor(effectiveMaxDebitUsd / contractCost).toInt()
        if (contracts < 1) {
            val reason = if (availableOptionBuyingPowerUsd != null && availableOptionBuyingPowerUsd < maxDebitUsd) {
                "INSUFFICIENT_OPTION_BUYING_POWER (bp=$${fmt2(availableOptionBuyingPowerUsd)} < cost=$${fmt2(contractCost)})"
            } else {
                "contracts == 0 (max_debit=$${fmt2(effectiveMaxDebitUsd)} < cost=$${fmt2(contractCost)})"
            }
            return SizingDecision(
                accepted = false,
                contracts = 0,
                allocPct = effAlloc,
                maxDebitUsd = effectiveMaxDebitUsd,
                reason = reason
            )
        }
        return SizingDecision(
            accepted = true,
            contracts = contracts,
            allocPct = effAlloc,
            maxDebitUsd = effectiveMaxDebitUsd,
            reason = "SIZING_OK"
        )
    }

    companion object {
        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
        private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
    }
}

private val EMPTY_VOLUME_PROFILE = VolumeProfile(
    buckets = emptyList(),
    volumes = emptyList(),
    poc = 0.0,
    vah = 0.0,
    valPrice = 0.0,
    hvns = emptyList(),
    lvns = emptyList(),
    totalVolume = 0.0,
    meanVolume = 0.0,
    stdVolume = 0.0
)

private fun round6(value: Double): Double = round(value * 1_000_000.0) / 1_000_000.0

private fun fillVolumeBuckets(
    bucketVols: DoubleArray,
    highs: List<Double>,
    lows: List<Double>,
    closes: List<Double>,
    vols: List<Double>,
    startBucket: Double,
    bucketSize: Double,
    nBuckets: Int,
    proportional: Boolean
) {
    for (i in highs.indices) {
        val v = vols[i]
        if (!v.isFinite() || v <= 0.0) continue
        val hi = highs[i]
        val lo = lows[i]
        val cl = closes[i]
        if (proportional && hi > lo) {
            val idxLo = max(0, floor((lo - startBucket) / bucketSize).toInt())
            val idxHi = min(nBuckets - 1, floor((hi - startBucket) / bucketSize).toInt())
            val span = idxHi - idxLo + 1
            val share = v / span.toDouble()
            for (idx in idxLo..idxHi) {
                bucketVols[idx] += share
            }
        } else {
            val tp = (hi + lo + cl) / 3.0
            val idx = round((tp - startBucket) / bucketSize).toInt().coerceIn(0, nBuckets - 1)
            bucketVols[idx] += v
        }
    }
}

private fun buildVolumeProfileFromBuckets(
    bucketPrices: DoubleArray,
    bucketVols: DoubleArray,
    valueAreaPct: Double,
    hvnStdMult: Double,
    lvnStdMult: Double,
    lvnPercentile: Double
): VolumeProfile {
    val nBuckets = bucketPrices.size
    val totalVol = bucketVols.sum()
    if (totalVol <= 0.0) {
        val midB = bucketPrices[nBuckets / 2]
        return VolumeProfile(
            buckets = bucketPrices.toList(),
            volumes = bucketVols.toList(),
            poc = midB,
            vah = midB,
            valPrice = midB,
            hvns = emptyList(),
            lvns = emptyList(),
            totalVolume = 0.0,
            meanVolume = 0.0,
            stdVolume = 0.0
        )
    }

    var pocIdx = 0
    for (i in 1 until nBuckets) {
        if (bucketVols[i] > bucketVols[pocIdx]) {
            pocIdx = i
        }
    }
    val pocPrice = bucketPrices[pocIdx]

    var vaLo = pocIdx
    var vaHi = pocIdx
    var vaVol = bucketVols[pocIdx]
    val targetVol = valueAreaPct * totalVol

    while (vaVol < targetVol && (vaLo > 0 || vaHi < nBuckets - 1)) {
        var upSum = 0.0
        var upStep = 0
        if (vaHi < nBuckets - 1) {
            val upEnd = min(nBuckets, vaHi + 3)
            for (i in (vaHi + 1) until upEnd) upSum += bucketVols[i]
            upStep = upEnd - 1 - vaHi
        }

        var dnSum = 0.0
        var dnStep = 0
        if (vaLo > 0) {
            val dnStart = max(0, vaLo - 2)
            for (i in dnStart until vaLo) dnSum += bucketVols[i]
            dnStep = vaLo - dnStart
        }

        if (upStep == 0 && dnStep == 0) break
        when {
            upSum >= dnSum && upStep > 0 -> {
                vaHi += upStep
                vaVol += upSum
            }
            dnStep > 0 -> {
                vaLo -= dnStep
                vaVol += dnSum
            }
            else -> {
                vaHi += upStep
                vaVol += upSum
            }
        }
    }

    val vahPrice = bucketPrices[vaHi]
    val valPrice = bucketPrices[vaLo]

    val meanVol = totalVol / nBuckets.toDouble()
    var varSum = 0.0
    for (v in bucketVols) {
        val diff = v - meanVol
        varSum += diff * diff
    }
    val stdVol = sqrt(varSum / nBuckets.toDouble())
    val hvnThresh = meanVol + hvnStdMult * stdVol
    val lvnThresh = meanVol - lvnStdMult * stdVol
    val p25 = linearPercentile(bucketVols, lvnPercentile)
    val lvnCutoff = if (lvnThresh > 0.0) max(lvnThresh, p25) else p25

    val hvns = mutableListOf<Double>()
    for (i in 0 until nBuckets) {
        if (bucketVols[i] >= hvnThresh && bucketVols[i] > 0.0) {
            val leftOk = i == 0 || bucketVols[i] >= bucketVols[i - 1]
            val rightOk = i == nBuckets - 1 || bucketVols[i] >= bucketVols[i + 1]
            if (leftOk && rightOk) {
                hvns.add(bucketPrices[i])
            }
        }
    }
    if (hvns.isEmpty()) {
        hvns.add(pocPrice)
    }

    val lvns = mutableListOf<Double>()
    for (i in 1 until (nBuckets - 1)) {
        if (bucketVols[i] <= lvnCutoff) {
            lvns.add(bucketPrices[i])
        }
    }

    return VolumeProfile(
        buckets = bucketPrices.toList(),
        volumes = bucketVols.toList(),
        poc = pocPrice,
        vah = vahPrice,
        valPrice = valPrice,
        hvns = hvns,
        lvns = lvns,
        totalVolume = totalVol,
        meanVolume = meanVol,
        stdVolume = stdVol
    )
}

private fun linearPercentile(values: DoubleArray, percentile: Double): Double {
    if (values.isEmpty()) return 0.0
    val sorted = values.copyOf().apply { sort() }
    if (sorted.size == 1) return sorted[0]
    val clampedP = percentile.coerceIn(0.0, 100.0)
    val pos = (clampedP / 100.0) * (sorted.size - 1).toDouble()
    val lo = floor(pos).toInt().coerceIn(0, sorted.size - 1)
    val hi = ceil(pos).toInt().coerceIn(0, sorted.size - 1)
    if (lo == hi) return sorted[lo]
    val frac = pos - lo.toDouble()
    return sorted[lo] + frac * (sorted[hi] - sorted[lo])
}
