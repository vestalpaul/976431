package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

enum class GexRegimeLabel {
    NEGATIVE_GEX,
    POSITIVE_GEX,
    NEGATIVE_GEX_PROXY,
    POSITIVE_GEX_PROXY,
    NEUTRAL_GEX_PROXY;

    val isPositive: Boolean
        get() = this == POSITIVE_GEX || this == POSITIVE_GEX_PROXY

    val isNegative: Boolean
        get() = this == NEGATIVE_GEX || this == NEGATIVE_GEX_PROXY
}

enum class ReachabilityTier {
    HIGH_PROBABILITY,
    STANDARD_TARGET,
    STRETCH_MOVE,
    TAIL_TRAP
}

enum class ExpectedMoveMethod {
    STRADDLE,
    PARAMETRIC_IV
}

data class StrikeGex(
    val strike: Double,
    val callGex: Double,
    val putGex: Double,
    val netGex: Double,
    val callOi: Int,
    val putOi: Int
)

data class GexRegimeState(
    val asOfEpochSeconds: Long,
    val underlying: String,
    val spotPrice: Double,
    val perStrike: List<StrikeGex>,
    val totalGex: Double,
    val intradayTotalGex: Double,
    val putWall: Double?,
    val callWall: Double?,
    val gammaFlip: Double?,
    val regime: GexRegimeLabel,
    val sizingMultiplier: Double,
    val usedVixProxy: Boolean,
    val intradayPutWall: Double? = null,
    val intradayCallWall: Double? = null,
    val intradayMaxPain: Double? = null
)

data class ExpectedMoveBand(
    val sigmaMult: Double,
    val dollars: Double,
    val upper: Double,
    val lower: Double
)

data class ExpectedMoveEnvelope(
    val horizonDays: Double,
    val priorClose: Double,
    val ivAtm: Double,
    val em1Sigma: Double,
    val method: ExpectedMoveMethod,
    val bands: List<ExpectedMoveBand>
) {
    fun band(sigmaMult: Double): ExpectedMoveBand =
        bands.firstOrNull { abs(it.sigmaMult - sigmaMult) <= 1e-6 }
            ?: throw NoSuchElementException("Expected move band sigma=$sigmaMult not computed")
}

data class ReachabilityVerdict(
    val zScore: Double,
    val tier: ReachabilityTier,
    val passed: Boolean,
    val reason: String
)

data class CalendarGateState(
    val asOfEpochSeconds: Long,
    val postCatalystObserveOnly: Boolean,
    val prohibitOvernight0To2Dte: Boolean,
    val opexPinGateActive: Boolean,
    val minAllowedExpiration: LocalDate?,
    val activeReasons: List<String>,
    val daysUntilLatestCatalyst: Long? = null,
    val isCatalystCalendarStale: Boolean = false
)

data class Layer1EntryGateVerdict(
    val passed: Boolean,
    val rejectReason: String?
)

/**
 * Pure-JVM Layer 1 Regime & Range Gate Engine:
 * Dealer GEX profile, Put/Call walls, intraday Max Pain, Black-Scholes zero-gamma flip,
 * Expected Move cones, z-score target reachability, Calendar/OpEx gates, and VIX/pin-alignment gates.
 */
@Singleton
class ShortDteLayer1RegimeEngine @Inject constructor(
    private val blackScholesEngine: BlackScholesEngine
) {
    constructor() : this(BlackScholesEngine())

    fun computeGexProfile(
        chain: ParsedOptionChain,
        asOfEpochSeconds: Long = chain.fetchedAtEpochMs / 1000L,
        config: Layer1Config = Layer1Config(),
        vixValue: Double? = null
    ): GexRegimeState {
        val asOfDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
        val spot = chain.underlyingPrice
        val sym = chain.symbol.trim().uppercase()

        val active = chain.contracts.filter { c ->
            val calDte = ChronoUnit.DAYS.between(asOfDate, c.expirationDate).toInt()
            calDte in config.gexDteMin..config.gexDteMax
        }
        val hasGammaOi = active.any { it.openInterest > 0 && it.gamma > 0.0 }
        if (active.isEmpty() || !hasGammaOi || !spot.isFinite() || spot <= 0.0) {
            return classifyVixProxy(
                asOfEpochSeconds = asOfEpochSeconds,
                underlying = sym,
                spotPrice = spot,
                config = config,
                vixValue = vixValue
            )
        }

        val scale = 100.0 * (spot * spot) * 0.01
        val signConv = config.dealerSignConvention

        val strikeAgg = HashMap<Double, MutableStrikeAccumulator>()
        val intradayStrikeAgg = HashMap<Double, MutableStrikeAccumulator>()
        var intradayTotal = 0.0

        for (c in active) {
            if (!c.gamma.isFinite() || c.gamma < 0.0 || c.openInterest < 0) continue
            val gexContrib = c.gamma * c.openInterest.toDouble() * scale
            val bucket = strikeAgg.getOrPut(c.strike) { MutableStrikeAccumulator() }
            val signedVal = if (c.isCall) {
                val v = signConv * gexContrib
                bucket.callGex += v
                bucket.callOi += c.openInterest
                v
            } else {
                val v = -signConv * gexContrib
                bucket.putGex += v
                bucket.putOi += c.openInterest
                v
            }

            val tradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, c.expirationDate)
            if (tradingDte in 0..config.gexIntradayDteMax) {
                intradayTotal += signedVal
                val iBucket = intradayStrikeAgg.getOrPut(c.strike) { MutableStrikeAccumulator() }
                if (c.isCall) {
                    iBucket.callGex += signedVal
                    iBucket.callOi += c.openInterest
                } else {
                    iBucket.putGex += signedVal
                    iBucket.putOi += c.openInterest
                }
            }
        }

        val perStrike = strikeAgg.entries
            .sortedBy { it.key }
            .map { (strike, acc) ->
                StrikeGex(
                    strike = strike,
                    callGex = acc.callGex,
                    putGex = acc.putGex,
                    netGex = acc.callGex + acc.putGex,
                    callOi = acc.callOi,
                    putOi = acc.putOi
                )
            }

        val intradayPerStrike = intradayStrikeAgg.entries
            .sortedBy { it.key }
            .map { (strike, acc) ->
                StrikeGex(
                    strike = strike,
                    callGex = acc.callGex,
                    putGex = acc.putGex,
                    netGex = acc.callGex + acc.putGex,
                    callOi = acc.callOi,
                    putOi = acc.putOi
                )
            }

        val totalGex = perStrike.sumOf { it.netGex }

        val putWall = perStrike
            .filter { it.strike <= spot }
            .minWithOrNull(
                compareBy<StrikeGex> { it.netGex }
                    .thenByDescending { it.putOi }
                    .thenBy { abs(it.strike - spot) }
            )?.strike

        val callWall = perStrike
            .filter { it.strike >= spot }
            .maxWithOrNull(
                compareBy<StrikeGex> { it.netGex }
                    .thenBy { it.callOi }
                    .thenByDescending { abs(it.strike - spot) }
            )?.strike

        val intradayPutWall = intradayPerStrike
            .filter { it.strike <= spot && it.putOi > 0 }
            .minWithOrNull(
                compareBy<StrikeGex> { it.netGex }
                    .thenByDescending { it.putOi }
                    .thenBy { abs(it.strike - spot) }
            )?.strike

        val intradayCallWall = intradayPerStrike
            .filter { it.strike >= spot && it.callOi > 0 }
            .maxWithOrNull(
                compareBy<StrikeGex> { it.netGex }
                    .thenBy { it.callOi }
                    .thenByDescending { abs(it.strike - spot) }
            )?.strike

        val oiStrikes = intradayPerStrike.filter { (it.callOi + it.putOi) > 0 }
        val intradayMaxPain = if (oiStrikes.size >= 3) {
            var bestIdx = 0
            var bestPain = Double.POSITIVE_INFINITY
            var bestDist = Double.POSITIVE_INFINITY
            for (i in oiStrikes.indices) {
                val candidateK = oiStrikes[i].strike
                var pain = 0.0
                for (s in oiStrikes) {
                    val diff = candidateK - s.strike
                    if (diff > 0.0) {
                        pain += diff * s.callOi.toDouble()
                    } else if (diff < 0.0) {
                        pain += (-diff) * s.putOi.toDouble()
                    }
                }
                val dist = abs(candidateK - spot)
                if (pain < bestPain - 1e-9 || (abs(pain - bestPain) <= 1e-9 && dist < bestDist)) {
                    bestPain = pain
                    bestDist = dist
                    bestIdx = i
                }
            }
            oiStrikes[bestIdx].strike
        } else {
            null
        }

        val gammaFlip = interpolateGammaFlip(
            activeContracts = active,
            spotPrice = spot,
            asOfEpochSeconds = asOfEpochSeconds,
            config = config
        )
        val isNeg = if (gammaFlip != null) spot < gammaFlip else totalGex < 0.0
        val regime = if (isNeg) GexRegimeLabel.NEGATIVE_GEX else GexRegimeLabel.POSITIVE_GEX
        val sizingMult = if (isNeg) 1.0 else config.positiveGexSizingMult

        return GexRegimeState(
            asOfEpochSeconds = asOfEpochSeconds,
            underlying = sym,
            spotPrice = spot,
            perStrike = perStrike,
            totalGex = totalGex,
            intradayTotalGex = intradayTotal,
            putWall = putWall,
            callWall = callWall,
            gammaFlip = gammaFlip,
            regime = regime,
            sizingMultiplier = sizingMult,
            usedVixProxy = false,
            intradayPutWall = intradayPutWall,
            intradayCallWall = intradayCallWall,
            intradayMaxPain = intradayMaxPain
        )
    }

    fun computeStraddleExpectedMove(
        atmCallMid: Double,
        atmPutMid: Double,
        factor: Double = 0.85
    ): Double {
        require(
            atmCallMid.isFinite() && atmCallMid >= 0.0 &&
                atmPutMid.isFinite() && atmPutMid >= 0.0 &&
                factor.isFinite() && factor > 0.0
        ) { "Straddle mids must be non-negative and factor must be > 0" }
        return factor * (atmCallMid + atmPutMid)
    }

    fun computeParametricExpectedMove(
        priorClose: Double,
        ivAtm: Double,
        horizonDays: Double,
        sigmaMult: Double = 1.0
    ): Double {
        require(
            priorClose.isFinite() && priorClose > 0.0 &&
                ivAtm.isFinite() && ivAtm >= 0.0 &&
                horizonDays.isFinite() && horizonDays >= 0.0 &&
                sigmaMult.isFinite() && sigmaMult >= 0.0
        ) { "Expected move inputs must be non-negative with priorClose > 0" }
        return sigmaMult * priorClose * ivAtm * sqrt(horizonDays / ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR)
    }

    fun computeExpectedMoveEnvelopes(
        priorClose: Double,
        ivAtm: Double,
        horizons: List<Double>? = null,
        sigmaMultipliers: List<Double>? = null,
        atmStraddleMidByHorizon: Map<Double, Double>? = null,
        config: Layer1Config = Layer1Config()
    ): Map<Double, ExpectedMoveEnvelope> {
        val horizonList = horizons ?: config.emHorizonsDays
        val multList = sigmaMultipliers ?: config.emSigmaMultipliers
        val envelopes = LinkedHashMap<Double, ExpectedMoveEnvelope>(horizonList.size)

        for (nDays in horizonList) {
            val straddleMid = atmStraddleMidByHorizon?.get(nDays)
            val em1Sigma: Double
            val method: ExpectedMoveMethod
            if (straddleMid != null && straddleMid.isFinite() && straddleMid > 0.0) {
                em1Sigma = config.straddleEmFactor * straddleMid
                method = ExpectedMoveMethod.STRADDLE
            } else {
                em1Sigma = computeParametricExpectedMove(priorClose, ivAtm, nDays, sigmaMult = 1.0)
                method = ExpectedMoveMethod.PARAMETRIC_IV
            }

            val bands = multList.map { k ->
                val dollars = k * em1Sigma
                ExpectedMoveBand(
                    sigmaMult = k,
                    dollars = dollars,
                    upper = priorClose + dollars,
                    lower = priorClose - dollars
                )
            }
            envelopes[nDays] = ExpectedMoveEnvelope(
                horizonDays = nDays,
                priorClose = priorClose,
                ivAtm = ivAtm,
                em1Sigma = em1Sigma,
                method = method,
                bands = bands
            )
        }
        return envelopes
    }

    fun extractChainEmInputs(
        chain: ParsedOptionChain,
        spot: Double,
        asOfDate: LocalDate,
        fallbackIv: Double = 0.25
    ): Pair<Double, Map<Double, Double>> {
        if (chain.contracts.isEmpty() || !spot.isFinite() || spot <= 0.0) {
            return fallbackIv to emptyMap()
        }
        val byExp = chain.contracts
            .filter { !it.expirationDate.isBefore(asOfDate) }
            .groupBy { it.expirationDate }
        if (byExp.isEmpty()) return fallbackIv to emptyMap()

        val straddleByHorizon = LinkedHashMap<Double, Double>()
        var atmIv = fallbackIv
        var atmIvFound = false

        for ((exp, contracts) in byExp.entries.sortedBy { it.key }) {
            val tradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, exp)
            if (tradingDte < 1) continue
            val atmCall = contracts.filter { it.isCall && it.mid > 0.0 }.minByOrNull { abs(it.strike - spot) }
            val atmPut = contracts.filter { !it.isCall && it.mid > 0.0 }.minByOrNull { abs(it.strike - spot) }

            if (atmCall != null && atmPut != null && abs(atmCall.strike - atmPut.strike) <= 1.0) {
                val straddleMid = atmCall.mid + atmPut.mid
                val horizonKey = tradingDte.toDouble()
                if (!straddleByHorizon.containsKey(horizonKey) && straddleMid > 0.0) {
                    straddleByHorizon[horizonKey] = straddleMid
                }
                if (!atmIvFound) {
                    val ivs = listOf(atmCall.iv, atmPut.iv).filter { it.isFinite() && it > 0.0 }
                    if (ivs.isNotEmpty()) {
                        atmIv = ivs.average()
                        atmIvFound = true
                    }
                }
            }
        }
        return atmIv to straddleByHorizon
    }

    fun evaluateTargetReachability(
        spotPrice: Double,
        targetPrice: Double,
        em1Sigma: Double,
        isT1: Boolean = true,
        config: Layer1Config = Layer1Config()
    ): ReachabilityVerdict {
        if (!em1Sigma.isFinite() || em1Sigma <= 1e-12) {
            return ReachabilityVerdict(
                zScore = Double.POSITIVE_INFINITY,
                tier = ReachabilityTier.TAIL_TRAP,
                passed = false,
                reason = "Non-positive Expected Move"
            )
        }
        val z = abs(targetPrice - spotPrice) / em1Sigma
        return when {
            z <= config.zHighProbMax -> ReachabilityVerdict(
                zScore = z,
                tier = ReachabilityTier.HIGH_PROBABILITY,
                passed = true,
                reason = "z=${format3(z)} <= ${format2(config.zHighProbMax)}"
            )
            z <= config.zStandardMax -> ReachabilityVerdict(
                zScore = z,
                tier = ReachabilityTier.STANDARD_TARGET,
                passed = true,
                reason = "z=${format3(z)} <= ${format2(config.zStandardMax)}"
            )
            z <= config.zStretchMax -> {
                val passed = !isT1
                val reason = if (isT1) {
                    "STRETCH_MOVE rejected for T1 (z=${format3(z)})"
                } else {
                    "STRETCH_MOVE allowed for T2/Runner (z=${format3(z)})"
                }
                ReachabilityVerdict(
                    zScore = z,
                    tier = ReachabilityTier.STRETCH_MOVE,
                    passed = passed,
                    reason = reason
                )
            }
            else -> ReachabilityVerdict(
                zScore = z,
                tier = ReachabilityTier.TAIL_TRAP,
                passed = false,
                reason = "TAIL_TRAP hard reject (z=${format3(z)} > ${format2(config.zStretchMax)})"
            )
        }
    }

    fun computeIvRank(
        currentAtmIv: Double,
        priorSessionAtmIvs: List<Double>,
        lookback: Int,
        minPeriods: Int
    ): Double? {
        if (!currentAtmIv.isFinite() || currentAtmIv <= 0.0 || priorSessionAtmIvs.size < minPeriods) {
            return null
        }
        val window = priorSessionAtmIvs.takeLast(lookback).filter { it.isFinite() && it > 0.0 }
        if (window.size < minPeriods) return null
        val lo = window.min()
        val hi = window.max()
        return when {
            hi > lo + 1e-12 -> ((currentAtmIv - lo) / (hi - lo) * 100.0).coerceIn(0.0, 100.0)
            currentAtmIv > hi + 1e-12 -> 100.0
            currentAtmIv < lo - 1e-12 -> 0.0
            else -> 50.0
        }
    }

    fun evaluateCalendarGates(
        asOfEpochSeconds: Long,
        config: InstitutionalShortDteConfig
    ): CalendarGateState {
        val tsEt = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds)
        val l1 = config.layer1
        val curDate = tsEt.toLocalDate()
        val curTime = tsEt.toLocalTime()

        val reasons = mutableListOf<String>()
        var postCatObserve = false
        var prohibitOvernight = false

        val preCutoff = ShortDteTradingCalendar.parseLocalTime(l1.preCatalystCutoffEt)
        val postObserveEnd = ShortDteTradingCalendar.parseLocalTime(l1.postCatalystObserveEndEt)
        val opexThuCutoff = ShortDteTradingCalendar.parseLocalTime(l1.opexThursdayCutoffEt)

        val nextRthDate = ShortDteTradingCalendar.addTradingDays(curDate, 1)
        val nextRthOpenEt = nextRthDate.atTime(ShortDteTradingCalendar.RTH_OPEN)
            .atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)

        for (cat in config.macroCatalystsEt) {
            val catZdt = ShortDteTradingCalendar.parseEtTimestamp(cat.timestampEt)
            val catDate = catZdt.toLocalDate()
            val catTime = catZdt.toLocalTime()

            if (catDate == curDate &&
                !catTime.isAfter(ShortDteTradingCalendar.RTH_OPEN) &&
                !curTime.isAfter(postObserveEnd)
            ) {
                postCatObserve = true
                reasons.add("POST_CATALYST_OBSERVE_ONLY(${cat.name})")
            }

            if (cat.blockOvernightHolds &&
                tsEt.isBefore(catZdt) &&
                !catZdt.isAfter(nextRthOpenEt) &&
                !curTime.isBefore(preCutoff)
            ) {
                prohibitOvernight = true
                reasons.add("PRE_CATALYST_OVERNIGHT_BLOCK(${cat.name})")
            }
        }

        var opexPinActive = false
        var minAllowedExp: LocalDate? = null
        val opexDates = LinkedHashSet<LocalDate>()
        for (opexStr in config.opexDates) {
            runCatching { LocalDate.parse(opexStr.trim()) }.getOrNull()?.let(opexDates::add)
        }
        opexDates.addAll(ShortDteTradingCalendar.dynamicOpExDatesAround(curDate))
        for (opexDate in opexDates.sorted()) {
            val priorDay = opexDate.minusDays(1)
            val isPriorDayAfterCutoff = curDate == priorDay && !curTime.isBefore(opexThuCutoff)
            val isOpexDay = curDate == opexDate
            if (isPriorDayAfterCutoff || isOpexDay) {
                opexPinActive = true
                val rolled = ShortDteTradingCalendar.addTradingDays(opexDate, 1)
                if (minAllowedExp == null || rolled.isAfter(minAllowedExp)) {
                    minAllowedExp = rolled
                }
                reasons.add("OPEX_PIN_GATE(roll>=$rolled)")
            }
        }

        val daysUntilLatest = ShortDteTradingCalendar.daysUntilLatestScheduledCatalyst(
            asOfDate = curDate,
            catalysts = config.macroCatalystsEt
        )
        val isCatalystCalendarStale = daysUntilLatest == null || daysUntilLatest < 14L

        return CalendarGateState(
            asOfEpochSeconds = asOfEpochSeconds,
            postCatalystObserveOnly = postCatObserve,
            prohibitOvernight0To2Dte = prohibitOvernight,
            opexPinGateActive = opexPinActive,
            minAllowedExpiration = minAllowedExp,
            activeReasons = reasons,
            daysUntilLatestCatalyst = daysUntilLatest,
            isCatalystCalendarStale = isCatalystCalendarStale
        )
    }

    fun evaluateEntryRegimeGates(
        direction: TradeDirection,
        spotPrice: Double,
        gexState: GexRegimeState,
        vixValue: Double?,
        config: Layer1Config
    ): Layer1EntryGateVerdict {
        val effMinVix = if (direction == TradeDirection.CALL && config.minVixEntryCall != null) {
            config.minVixEntryCall
        } else {
            config.minVixEntry
        }

        if (config.blockPositiveGexEntries && gexState.regime.isPositive) {
            return Layer1EntryGateVerdict(passed = false, rejectReason = "POSITIVE_GEX_BLOCKED")
        }
        if (effMinVix != null && (vixValue == null || !vixValue.isFinite() || vixValue < effMinVix)) {
            return Layer1EntryGateVerdict(passed = false, rejectReason = "VIX_BELOW_MIN")
        }
        if (config.maxVixEntry != null &&
            (vixValue == null || !vixValue.isFinite() || vixValue > config.maxVixEntry)
        ) {
            return Layer1EntryGateVerdict(passed = false, rejectReason = "VIX_ABOVE_MAX")
        }
        if (config.requirePositiveGexPinAlignment && gexState.regime.isPositive) {
            val pinCenter = gexState.intradayMaxPain ?: gexState.gammaFlip
            if (pinCenter != null && pinCenter.isFinite()) {
                val deadband = config.pinAlignmentDeadbandDollars
                val againstPin = (direction == TradeDirection.PUT && spotPrice < pinCenter - deadband) ||
                    (direction == TradeDirection.CALL && spotPrice > pinCenter + deadband)
                if (againstPin) {
                    return Layer1EntryGateVerdict(
                        passed = false,
                        rejectReason = "POSITIVE_GEX_AGAINST_PIN"
                    )
                }
            }
        }
        return Layer1EntryGateVerdict(passed = true, rejectReason = null)
    }

    private fun interpolateGammaFlip(
        activeContracts: List<ParsedOptionContract>,
        spotPrice: Double,
        asOfEpochSeconds: Long,
        config: Layer1Config
    ): Double? {
        if (activeContracts.isEmpty() || !spotPrice.isFinite() || spotPrice <= 0.0 ||
            config.gammaFlipGridStep <= 0.0
        ) {
            return null
        }

        val lowS = max(0.5, spotPrice * (1.0 - config.gammaFlipSpanPct))
        val highS = spotPrice * (1.0 + config.gammaFlipSpanPct)
        val step = config.gammaFlipGridStep
        val signConv = config.dealerSignConvention

        val grid = ArrayList<Double>()
        var cur = lowS
        while (cur <= highS + 1e-9) {
            grid.add(cur)
            cur += step
        }
        if (grid.isEmpty()) return null

        val prepared = ArrayList<GammaFlipContract>(activeContracts.size)
        val zeroDteFloorYears = (1.0 / ShortDteTradingCalendar.RTH_MINUTES_PER_DAY) /
            ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR

        for (c in activeContracts) {
            if (c.openInterest <= 0 || !c.iv.isFinite() || c.iv <= 1e-9) continue
            var tYears = ShortDteTradingCalendar.tradingDaysToExpiry(asOfEpochSeconds, c.expirationDate) /
                ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR
            if (tYears <= 1e-9 && c.gamma > 0.0) {
                tYears = zeroDteFloorYears
            }
            if (tYears <= 1e-9) continue
            val signedOi = (if (c.isCall) signConv else -signConv) * c.openInterest.toDouble()
            prepared.add(
                GammaFlipContract(
                    isCall = c.isCall,
                    strike = c.strike,
                    tYears = tYears,
                    iv = c.iv,
                    signedOi = signedOi
                )
            )
        }
        if (prepared.isEmpty()) return null

        val gexVals = DoubleArray(grid.size)
        for (i in grid.indices) {
            val sVal = grid[i]
            val scale = 100.0 * (sVal * sVal) * 0.01
            var sum = 0.0
            for (pc in prepared) {
                val gamma = blackScholesEngine.greeks(
                    isCall = pc.isCall,
                    spot = sVal,
                    strike = pc.strike,
                    timeYears = pc.tYears,
                    rate = config.riskFreeRate,
                    divYield = config.dividendYield,
                    iv = pc.iv
                ).gamma
                sum += pc.signedOi * gamma * scale
            }
            gexVals[i] = sum
        }

        val crossings = mutableListOf<Double>()
        for (idx in grid.indices) {
            val sVal = grid[idx]
            val gVal = gexVals[idx]
            if (abs(gVal) <= 1e-9) {
                crossings.add(sVal)
                continue
            }
            if (idx == 0) continue
            val prevS = grid[idx - 1]
            val prevG = gexVals[idx - 1]
            if ((prevG < 0.0 && gVal > 0.0) || (prevG > 0.0 && gVal < 0.0)) {
                val denom = gVal - prevG
                if (abs(denom) > 1e-12) {
                    val sFlip = prevS - prevG * (sVal - prevS) / denom
                    crossings.add(sFlip)
                }
            }
        }
        return crossings.minByOrNull { abs(it - spotPrice) }
    }

    private fun classifyVixProxy(
        asOfEpochSeconds: Long,
        underlying: String,
        spotPrice: Double,
        config: Layer1Config,
        vixValue: Double?
    ): GexRegimeState {
        val (regime, mult) = if (vixValue != null && vixValue.isFinite()) {
            when {
                vixValue >= config.vixNegativeGexThreshold -> GexRegimeLabel.NEGATIVE_GEX_PROXY to 1.0
                vixValue < config.vixPositiveGexThreshold ->
                    GexRegimeLabel.POSITIVE_GEX_PROXY to config.positiveGexSizingMult
                else -> GexRegimeLabel.NEUTRAL_GEX_PROXY to 1.0
            }
        } else {
            GexRegimeLabel.NEUTRAL_GEX_PROXY to 1.0
        }

        return GexRegimeState(
            asOfEpochSeconds = asOfEpochSeconds,
            underlying = underlying,
            spotPrice = spotPrice,
            perStrike = emptyList(),
            totalGex = 0.0,
            intradayTotalGex = 0.0,
            putWall = null,
            callWall = null,
            gammaFlip = null,
            regime = regime,
            sizingMultiplier = mult,
            usedVixProxy = true
        )
    }

    private class MutableStrikeAccumulator {
        var callGex: Double = 0.0
        var putGex: Double = 0.0
        var callOi: Int = 0
        var putOi: Int = 0
    }

    private data class GammaFlipContract(
        val isCall: Boolean,
        val strike: Double,
        val tYears: Double,
        val iv: Double,
        val signedOi: Double
    )

    private fun format2(value: Double): String = String.format(java.util.Locale.US, "%.2f", value)
    private fun format3(value: Double): String = String.format(java.util.Locale.US, "%.3f", value)
}
