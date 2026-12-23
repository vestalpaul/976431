package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import java.time.LocalDate
import java.time.LocalTime
import java.util.ArrayDeque
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

enum class TradeDirection {
    PUT,
    CALL
}

enum class SetupType {
    PUT_SETUP_A,
    PUT_SETUP_B,
    CALL_SETUP_A,
    CALL_SETUP_B
}

enum class GapDirection {
    UP,
    DOWN
}

enum class VixVwapMode {
    VWAP,
    TWAP_FALLBACK
}

data class UnfilledGapZone(
    val sessionDate: String,
    val priorClose: Double,
    val sessionOpen: Double,
    val gapLow: Double,
    val gapHigh: Double,
    val gapPct: Double,
    val direction: GapDirection,
    val filled: Boolean
)

data class SessionLiquidityLevels(
    val asOfEpochSeconds: Long,
    val sessionDate: String,
    val pdh: Double?,
    val pdl: Double?,
    val pdc: Double?,
    val onh: Double?,
    val onl: Double?,
    val orh15: Double?,
    val orl15: Double?,
    val orMid: Double?,
    val ibh60: Double?,
    val ibl60: Double?,
    val unfilledGapZones: List<UnfilledGapZone>
)

data class GateVerdict(
    val passed: Boolean,
    val reason: String
)

data class RollingAvwapPoint(
    val avwapMacroHighA: Double,
    val avwapClimaxLowB: Double,
    val avwapLowerHighC: Double,
    val climaxLowBPrice: Double
)

data class IntradayVwapBandPoint(
    val intradayVwap: Double,
    val vwapSigma: Double,
    val vwapPlus1: Double,
    val vwapMinus1: Double,
    val vwapPlus2: Double,
    val vwapMinus2: Double
)

data class VixVwapSeries(
    val values: List<Double>,
    val mode: VixVwapMode
)

data class ProfileReclaimContext(
    val upperHvnEdge: Double?,
    val primaryReclaimPivot: Double?,
    val pairedReclaimPivot: Double?
)

data class ClosedBarContext(
    val symbol: String,
    val barTimestampEpochSeconds: Long,
    val isClosedBar: Boolean,
    val open5m: Double,
    val high5m: Double,
    val low5m: Double,
    val close5m: Double,
    val volume5m: Double,
    val prevOpen5m: Double,
    val prevHigh5m: Double,
    val prevLow5m: Double,
    val prevClose5m: Double,
    val rvol5m: Double,
    val intradayVwap: Double,
    val vwapPlus1: Double,
    val vwapMinus1: Double,
    val vwapPlus2: Double,
    val vwapMinus2: Double,
    val liquidity: SessionLiquidityLevels,
    val avwapMacroHighA: Double? = null,
    val avwapClimaxLowB: Double? = null,
    val avwapLowerHighC: Double? = null,
    val climaxLowBPrice: Double? = null,
    val upperHvnEdge: Double? = null,
    val pairedSpot: Double? = null,
    val pairedVwap: Double? = null,
    val pairedReclaimPivot: Double? = null,
    val primaryReclaimPivot: Double? = null,
    val vixClose: Double? = null,
    val vixVwap: Double? = null,
    val vixRising2Bars: Boolean = false,
    val tickClose: Double? = null,
    val tick3BarAvg: Double? = null,
    val barTimeframeMinutes: Int = 5
)

data class SetupSignal(
    val symbol: String,
    val timestampEpochSeconds: Long,
    val direction: TradeDirection,
    val setupType: SetupType,
    val referenceLevelName: String,
    val referenceLevelPrice: Double,
    val chartInvalidationLevel: Double,
    val signalClose: Double,
    val rvol5m: Double,
    val reason: String
)

/**
 * Pure-JVM Layer 2 Structural Levels, Market Internals, and Alignment Gates.
 */
@Singleton
class ShortDteLayer2SignalEngine @Inject constructor() {

    /**
     * Strictly causal Anchored VWAP accumulating from [anchorDate] open with zero pre-bleed.
     */
    fun computeAnchoredVwap(
        candles: List<ChartCandle>,
        anchorDate: LocalDate
    ): List<Double> {
        if (candles.isEmpty()) return emptyList()
        val out = DoubleArray(candles.size) { Double.NaN }
        var cumPv = 0.0
        var cumV = 0.0

        for (i in candles.indices) {
            val bar = candles[i]
            val barDate = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds).toLocalDate()
            if (barDate.isBefore(anchorDate)) continue
            val v = max(0L, bar.volume).toDouble()
            val tp = (bar.high + bar.low + bar.close) / 3.0
            cumPv += tp * v
            cumV += v
            out[i] = if (cumV > 0.0) cumPv / cumV else tp
        }
        return out.toList()
    }

    fun computeMultiAnchorAvwaps(
        candles: List<ChartCandle>,
        anchors: SymbolAnchors
    ): Triple<List<Double>, List<Double>, List<Double>> {
        val dateA = LocalDate.parse(anchors.macroHighA.date.trim().take(10))
        val dateB = LocalDate.parse(anchors.climaxLowB.date.trim().take(10))
        val dateC = LocalDate.parse(anchors.lowerHighC.date.trim().take(10))
        return Triple(
            computeAnchoredVwap(candles, dateA),
            computeAnchoredVwap(candles, dateB),
            computeAnchoredVwap(candles, dateC)
        )
    }

    /**
     * Strictly causal O(N) prefix-sum rolling A/B/C AVWAPs using prior [lookbackSessions].
     */
    fun computeRollingMultiAnchorAvwaps(
        candles: List<ChartCandle>,
        lookbackSessions: Int
    ): List<RollingAvwapPoint> {
        require(lookbackSessions >= 1) { "lookbackSessions must be >= 1, got $lookbackSessions" }
        val n = candles.size
        if (n == 0) return emptyList()

        val tp = DoubleArray(n)
        val dates = Array<LocalDate>(n) {
            ShortDteTradingCalendar.toEtZonedDateTime(candles[it].epochSeconds).toLocalDate()
        }
        val prefixPv = DoubleArray(n + 1)
        val prefixV = DoubleArray(n + 1)

        for (i in 0 until n) {
            val b = candles[i]
            val tpI = (b.high + b.low + b.close) / 3.0
            val vI = max(0L, b.volume).toDouble()
            tp[i] = tpI
            prefixPv[i + 1] = prefixPv[i] + tpI * vI
            prefixV[i + 1] = prefixV[i] + vI
        }

        val sessStarts = ArrayList<Int>()
        val sessEnds = ArrayList<Int>()
        val dailyHighs = ArrayList<Double>()
        val dailyLows = ArrayList<Double>()

        var runStart = 0
        for (i in 1..n) {
            if (i == n || dates[i] != dates[runStart]) {
                sessStarts.add(runStart)
                sessEnds.add(i)
                var maxH = Double.NEGATIVE_INFINITY
                var minL = Double.POSITIVE_INFINITY
                for (j in runStart until i) {
                    if (candles[j].high > maxH) maxH = candles[j].high
                    if (candles[j].low < minL) minL = candles[j].low
                }
                dailyHighs.add(maxH)
                dailyLows.add(minL)
                runStart = i
            }
        }

        val avwapA = DoubleArray(n) { Double.NaN }
        val avwapB = DoubleArray(n) { Double.NaN }
        val avwapC = DoubleArray(n) { Double.NaN }
        val climaxBPx = DoubleArray(n) { Double.NaN }

        for (k in sessStarts.indices) {
            val sK = sessStarts[k]
            val eK = sessEnds[k]
            val idxA: Int
            val idxB: Int
            val idxC: Int
            val climaxPx: Double

            if (k == 0) {
                idxA = 0
                idxB = 0
                idxC = 0
                climaxPx = candles[sK].open
            } else {
                val wStart = max(0, k - lookbackSessions)
                var bestIdxA = wStart
                var bestHigh = dailyHighs[wStart]
                for (j in (wStart + 1) until k) {
                    if (dailyHighs[j] > bestHigh) {
                        bestHigh = dailyHighs[j]
                        bestIdxA = j
                    }
                }
                idxA = bestIdxA

                var bestIdxB = wStart
                var bestLow = dailyLows[wStart]
                for (j in (wStart + 1) until k) {
                    if (dailyLows[j] <= bestLow) {
                        bestLow = dailyLows[j]
                        bestIdxB = j
                    }
                }
                idxB = bestIdxB
                climaxPx = dailyLows[idxB]

                if (idxB + 1 < k) {
                    var bestIdxC = idxB + 1
                    var bestC = dailyHighs[bestIdxC]
                    for (j in (idxB + 2) until k) {
                        if (dailyHighs[j] > bestC) {
                            bestC = dailyHighs[j]
                            bestIdxC = j
                        }
                    }
                    idxC = bestIdxC
                } else {
                    idxC = idxA
                }
            }

            val ancStartA = sessStarts[idxA]
            val ancStartB = sessStarts[idxB]
            val ancStartC = sessStarts[idxC]

            for (i in sK until eK) {
                val pvA = prefixPv[i + 1] - prefixPv[ancStartA]
                val vA = prefixV[i + 1] - prefixV[ancStartA]
                avwapA[i] = if (vA > 0.0) pvA / vA else tp[i]

                val pvB = prefixPv[i + 1] - prefixPv[ancStartB]
                val vB = prefixV[i + 1] - prefixV[ancStartB]
                avwapB[i] = if (vB > 0.0) pvB / vB else tp[i]

                val pvC = prefixPv[i + 1] - prefixPv[ancStartC]
                val vC = prefixV[i + 1] - prefixV[ancStartC]
                avwapC[i] = if (vC > 0.0) pvC / vC else tp[i]

                climaxBPx[i] = climaxPx
            }
        }

        return List(n) { i ->
            RollingAvwapPoint(
                avwapMacroHighA = avwapA[i],
                avwapClimaxLowB = avwapB[i],
                avwapLowerHighC = avwapC[i],
                climaxLowBPrice = climaxBPx[i]
            )
        }
    }

    /**
     * Daily 09:30 ET-resetting Intraday RTH VWAP and ±1σ / ±2σ bands.
     */
    fun computeIntradayVwapBands(candles: List<ChartCandle>): List<IntradayVwapBandPoint> {
        if (candles.isEmpty()) return emptyList()
        val out = ArrayList<IntradayVwapBandPoint>(candles.size)

        var curDate: LocalDate? = null
        var cumPv = 0.0
        var cumP2v = 0.0
        var cumV = 0.0

        for (bar in candles) {
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            val d = zdt.toLocalDate()
            val t = zdt.toLocalTime()

            if (d != curDate) {
                curDate = d
                cumPv = 0.0
                cumP2v = 0.0
                cumV = 0.0
            }

            if (!ShortDteTradingCalendar.isWithinRth(t)) {
                out.add(NAN_VWAP_POINT)
                continue
            }

            val v = max(0L, bar.volume).toDouble()
            val tp = (bar.high + bar.low + bar.close) / 3.0
            cumPv += tp * v
            cumP2v += (tp * tp) * v
            cumV += v

            if (cumV > 0.0) {
                val vwap = cumPv / cumV
                val variance = max(0.0, (cumP2v / cumV) - (vwap * vwap))
                val sigma = sqrt(variance)
                out.add(
                    IntradayVwapBandPoint(
                        intradayVwap = vwap,
                        vwapSigma = sigma,
                        vwapPlus1 = vwap + sigma,
                        vwapMinus1 = vwap - sigma,
                        vwapPlus2 = vwap + 2.0 * sigma,
                        vwapMinus2 = vwap - 2.0 * sigma
                    )
                )
            } else {
                out.add(NAN_VWAP_POINT)
            }
        }
        return out
    }

    fun checkOverextensionGuard(
        direction: TradeDirection,
        close5m: Double,
        vwapPlus2: Double,
        vwapMinus2: Double
    ): GateVerdict {
        if (direction == TradeDirection.PUT && vwapMinus2.isFinite() && close5m < vwapMinus2) {
            return GateVerdict(
                passed = false,
                reason = "PUT blocked: close ${fmt2(close5m)} < VWAP_Minus2 ${fmt2(vwapMinus2)}"
            )
        }
        if (direction == TradeDirection.CALL && vwapPlus2.isFinite() && close5m > vwapPlus2) {
            return GateVerdict(
                passed = false,
                reason = "CALL blocked: close ${fmt2(close5m)} > VWAP_Plus2 ${fmt2(vwapPlus2)}"
            )
        }
        return GateVerdict(passed = true, reason = "OK")
    }

    /**
     * Strictly causal objective session liquidity levels using only candles closed at or before
     * [asOfEpochSeconds] (barEnd = bar.epochSeconds + barMinutes * 60 <= asOfEpochSeconds).
     */
    fun computeSessionLiquidity(
        candles: List<ChartCandle>,
        asOfEpochSeconds: Long,
        barMinutes: Int = 5,
        gapMinPct: Double = 0.0025
    ): SessionLiquidityLevels {
        val asOfZdt = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds)
        val curDate = asOfZdt.toLocalDate()
        val curTime = asOfZdt.toLocalTime()
        val sessStr = curDate.toString()

        val barDurationSec = barMinutes.toLong() * 60L
        val causal = candles.filter { it.epochSeconds + barDurationSec <= asOfEpochSeconds }
        if (causal.isEmpty()) {
            return SessionLiquidityLevels(
                asOfEpochSeconds = asOfEpochSeconds,
                sessionDate = sessStr,
                pdh = null,
                pdl = null,
                pdc = null,
                onh = null,
                onl = null,
                orh15 = null,
                orl15 = null,
                orMid = null,
                ibh60 = null,
                ibl60 = null,
                unfilledGapZones = emptyList()
            )
        }

        val withZdt = causal.map { it to ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds) }
        val priorRthDates = withZdt
            .filter { (_, z) ->
                ShortDteTradingCalendar.isWithinRth(z.toLocalTime()) && z.toLocalDate().isBefore(curDate)
            }
            .map { (_, z) -> z.toLocalDate() }
            .distinct()
            .sorted()

        val priorDate = priorRthDates.lastOrNull()
        var pdh: Double? = null
        var pdl: Double? = null
        var pdc: Double? = null
        if (priorDate != null) {
            val priorBars = withZdt
                .filter { (_, z) ->
                    z.toLocalDate() == priorDate && ShortDteTradingCalendar.isWithinRth(z.toLocalTime())
                }
                .map { it.first }
            if (priorBars.isNotEmpty()) {
                pdh = priorBars.maxOf { it.high }
                pdl = priorBars.minOf { it.low }
                pdc = priorBars.last().close
            }
        }

        val overnightStartDate = priorDate ?: curDate.minusDays(1)
        val onStartEpoch = ShortDteTradingCalendar.toEpochSeconds(overnightStartDate, LocalTime.of(18, 0, 0))
        val onEndEpoch = ShortDteTradingCalendar.toEpochSeconds(curDate, LocalTime.of(9, 29, 59))
        val overnightBars = causal.filter { it.epochSeconds in onStartEpoch..onEndEpoch }
        val onh = if (overnightBars.isNotEmpty()) overnightBars.maxOf { it.high } else null
        val onl = if (overnightBars.isNotEmpty()) overnightBars.minOf { it.low } else null

        val todayRth = withZdt.filter { (_, z) ->
            z.toLocalDate() == curDate && ShortDteTradingCalendar.isWithinRth(z.toLocalTime())
        }

        var orh15: Double? = null
        var orl15: Double? = null
        var orMid: Double? = null
        if (!curTime.isBefore(ORB_UNLOCK_TIME) && todayRth.isNotEmpty()) {
            val orbBars = todayRth
                .filter { (_, z) -> z.toLocalTime().isBefore(ORB_UNLOCK_TIME) }
                .map { it.first }
            if (orbBars.isNotEmpty()) {
                orh15 = orbBars.maxOf { it.high }
                orl15 = orbBars.minOf { it.low }
                orMid = 0.5 * (orh15 + orl15)
            }
        }

        var ibh60: Double? = null
        var ibl60: Double? = null
        if (!curTime.isBefore(IB_UNLOCK_TIME) && todayRth.isNotEmpty()) {
            val ibBars = todayRth
                .filter { (_, z) -> z.toLocalTime().isBefore(IB_UNLOCK_TIME) }
                .map { it.first }
            if (ibBars.isNotEmpty()) {
                ibh60 = ibBars.maxOf { it.high }
                ibl60 = ibBars.minOf { it.low }
            }
        }

        val gapZones = mutableListOf<UnfilledGapZone>()
        if (pdc != null && pdc > 0.0 && todayRth.isNotEmpty()) {
            val sessOpen = todayRth.first().first.open
            val gapPct = (sessOpen - pdc) / pdc
            if (abs(gapPct) >= gapMinPct) {
                val direction = if (gapPct > 0.0) GapDirection.UP else GapDirection.DOWN
                val filled = if (direction == GapDirection.UP) {
                    todayRth.minOf { it.first.low } <= pdc
                } else {
                    todayRth.maxOf { it.first.high } >= pdc
                }
                gapZones.add(
                    UnfilledGapZone(
                        sessionDate = sessStr,
                        priorClose = pdc,
                        sessionOpen = sessOpen,
                        gapLow = min(pdc, sessOpen),
                        gapHigh = max(pdc, sessOpen),
                        gapPct = gapPct,
                        direction = direction,
                        filled = filled
                    )
                )
            }
        }

        return SessionLiquidityLevels(
            asOfEpochSeconds = asOfEpochSeconds,
            sessionDate = sessStr,
            pdh = pdh,
            pdl = pdl,
            pdc = pdc,
            onh = onh,
            onl = onl,
            orh15 = orh15,
            orl15 = orl15,
            orMid = orMid,
            ibh60 = ibh60,
            ibl60 = ibl60,
            unfilledGapZones = gapZones
        )
    }

    /**
     * Strictly causal shift(1) same-HH:MM-slot rolling RVOL on 5-minute bars.
     */
    fun computeRvol5m(
        candles5m: List<ChartCandle>,
        lookbackSessions: Int = 20,
        minPeriods: Int = 5
    ): List<Double> {
        if (candles5m.isEmpty()) return emptyList()
        val out = DoubleArray(candles5m.size) { Double.NaN }
        val slotWindows = HashMap<Int, ArrayDeque<Double>>()
        val slotSums = HashMap<Int, Double>()

        for (i in candles5m.indices) {
            val bar = candles5m[i]
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            val slotKey = zdt.hour * 60 + zdt.minute
            val queue = slotWindows.getOrPut(slotKey) { ArrayDeque(lookbackSessions + 1) }
            val currentSum = slotSums.getOrDefault(slotKey, 0.0)

            val vol = max(0L, bar.volume).toDouble()
            if (queue.size >= minPeriods) {
                val baseline = currentSum / queue.size.toDouble()
                if (baseline > 0.0 && baseline.isFinite()) {
                    out[i] = vol / baseline
                }
            }

            var updatedSum = currentSum + vol
            queue.addLast(vol)
            if (queue.size > lookbackSessions) {
                updatedSum -= queue.removeFirst()
            }
            slotSums[slotKey] = updatedSum
        }
        return out.toList()
    }

    /**
     * VIX Intraday VWAP with automatic TWAP_FALLBACK when VIX bars have zero volume.
     */
    fun computeVixIntradayVwap(vixCandles: List<ChartCandle>): VixVwapSeries {
        if (vixCandles.isEmpty()) {
            return VixVwapSeries(values = emptyList(), mode = VixVwapMode.TWAP_FALLBACK)
        }
        val hasVolume = vixCandles.any { it.volume > 0L }
        val out = DoubleArray(vixCandles.size) { Double.NaN }

        if (hasVolume) {
            var curDate: LocalDate? = null
            var cumPv = 0.0
            var cumV = 0.0
            for (i in vixCandles.indices) {
                val bar = vixCandles[i]
                val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
                val d = zdt.toLocalDate()
                if (d != curDate) {
                    curDate = d
                    cumPv = 0.0
                    cumV = 0.0
                }
                if (!ShortDteTradingCalendar.isWithinRth(zdt.toLocalTime())) continue
                val v = max(0L, bar.volume).toDouble()
                val tp = (bar.high + bar.low + bar.close) / 3.0
                cumPv += tp * v
                cumV += v
                if (cumV > 0.0) {
                    out[i] = cumPv / cumV
                }
            }
            return VixVwapSeries(values = out.toList(), mode = VixVwapMode.VWAP)
        }

        var curDate: LocalDate? = null
        var cumP = 0.0
        var count = 0
        for (i in vixCandles.indices) {
            val bar = vixCandles[i]
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            val d = zdt.toLocalDate()
            if (d != curDate) {
                curDate = d
                cumP = 0.0
                count = 0
            }
            if (!ShortDteTradingCalendar.isWithinRth(zdt.toLocalTime())) continue
            val tp = (bar.high + bar.low + bar.close) / 3.0
            cumP += tp
            count++
            out[i] = cumP / count.toDouble()
        }
        return VixVwapSeries(values = out.toList(), mode = VixVwapMode.TWAP_FALLBACK)
    }

    fun evaluatePutAlignmentGate(
        pairedSpot: Double?,
        pairedVwap: Double?,
        vixClose: Double?,
        vixVwap: Double?,
        vixRising2Bars: Boolean
    ): GateVerdict {
        if (pairedSpot == null || pairedVwap == null || !pairedVwap.isFinite()) {
            return GateVerdict(passed = false, reason = "Missing paired index VWAP context")
        }
        if (pairedSpot >= pairedVwap) {
            return GateVerdict(
                passed = false,
                reason = "Cross-asset divergence: paired spot ${fmt2(pairedSpot)} >= VWAP ${fmt2(pairedVwap)}"
            )
        }
        val vixAbove = vixClose != null &&
            vixVwap != null &&
            vixClose.isFinite() &&
            vixVwap.isFinite() &&
            vixClose > vixVwap
        if (!vixAbove && !vixRising2Bars) {
            return GateVerdict(
                passed = false,
                reason = "VIX neither above VIX_Intraday_VWAP nor rising over prior 2 bars"
            )
        }
        return GateVerdict(passed = true, reason = "PUT_ALIGNMENT_PASS")
    }

    fun evaluateCallAlignmentGate(
        primarySpot: Double,
        primaryVwap: Double,
        primaryReclaimPivot: Double?,
        pairedSpot: Double?,
        pairedVwap: Double?,
        pairedReclaimPivot: Double?,
        vixClose: Double?,
        vixVwap: Double?,
        tickClose: Double?,
        tick3BarAvg: Double?,
        tickMin: Double = 400.0
    ): GateVerdict {
        if (vixClose == null || vixVwap == null || !vixClose.isFinite() || !vixVwap.isFinite()) {
            return GateVerdict(passed = false, reason = "Missing VIX or VIX_Intraday_VWAP for Call gate")
        }
        if (vixClose >= vixVwap) {
            return GateVerdict(
                passed = false,
                reason = "Call rejected: VIX ${fmt2(vixClose)} >= VIX_Intraday_VWAP ${fmt2(vixVwap)}"
            )
        }
        val tickOk = (tickClose != null && tickClose.isFinite() && tickClose >= tickMin) ||
            (tick3BarAvg != null && tick3BarAvg.isFinite() && tick3BarAvg >= tickMin)
        if (!tickOk) {
            return GateVerdict(
                passed = false,
                reason = "Call rejected: NYSE_TICK ($tickClose) below +${String.format(Locale.US, "%.0f", tickMin)}"
            )
        }
        val primaryOk = (primaryVwap.isFinite() && primarySpot > primaryVwap) ||
            (primaryReclaimPivot != null && primarySpot > primaryReclaimPivot)
        if (!primaryOk) {
            return GateVerdict(passed = false, reason = "Call rejected: primary symbol below VWAP/pivot")
        }
        if (pairedSpot == null || pairedVwap == null) {
            return GateVerdict(passed = false, reason = "Missing paired symbol context for Call gate")
        }
        val pairedOk = (pairedVwap.isFinite() && pairedSpot > pairedVwap) ||
            (pairedReclaimPivot != null && pairedSpot > pairedReclaimPivot)
        if (!pairedOk) {
            return GateVerdict(passed = false, reason = "Call rejected: paired index below VWAP/reclaim pivot")
        }
        return GateVerdict(passed = true, reason = "CALL_ALIGNMENT_PASS")
    }

    fun resolveProfileAndReclaimContext(
        spot: Double,
        priorVolumeProfileHvns: List<Double>,
        liquidity: SessionLiquidityLevels,
        pairedPdl: Double?,
        config: Layer2Config
    ): ProfileReclaimContext {
        if (!config.wireProfileAndReclaimContext) {
            return ProfileReclaimContext(
                upperHvnEdge = null,
                primaryReclaimPivot = null,
                pairedReclaimPivot = null
            )
        }
        val upperHvnEdge = priorVolumeProfileHvns.filter { it > spot }.minOrNull()
        return ProfileReclaimContext(
            upperHvnEdge = upperHvnEdge,
            primaryReclaimPivot = liquidity.pdl,
            pairedReclaimPivot = pairedPdl
        )
    }

    companion object {
        private val ORB_UNLOCK_TIME: LocalTime = LocalTime.of(9, 45, 0)
        private val IB_UNLOCK_TIME: LocalTime = LocalTime.of(10, 30, 0)
        private val NAN_VWAP_POINT = IntradayVwapBandPoint(
            intradayVwap = Double.NaN,
            vwapSigma = Double.NaN,
            vwapPlus1 = Double.NaN,
            vwapMinus1 = Double.NaN,
            vwapPlus2 = Double.NaN,
            vwapMinus2 = Double.NaN
        )

        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    }
}

/**
 * Deterministic closed-bar state machine for PUT_SETUP_A, PUT_SETUP_B, CALL_SETUP_A, CALL_SETUP_B.
 */
class ShortDteSetupStateMachine(
    private val config: Layer2Config = Layer2Config(),
    private val signalEngine: ShortDteLayer2SignalEngine = ShortDteLayer2SignalEngine()
) {
    private data class PendingBreakdown(
        val levelName: String,
        val levelPrice: Double,
        var barsElapsed: Int = 0
    )

    private data class RecentSweep(
        val levelName: String,
        val levelPrice: Double,
        var barsElapsed: Int = 0
    )

    private val pendingBreakdowns = LinkedHashMap<Pair<String, String>, PendingBreakdown>()
    private val recentSweeps = LinkedHashMap<Pair<String, String>, RecentSweep>()
    private val vwapPullbackFiredSession = HashMap<String, String>()

    var activeSessionDateEt: LocalDate? = null
        private set
    var lastEvaluatedBarTimestampEpochSeconds: Long? = null
        private set

    fun resetSession(symbol: String? = null) {
        if (symbol == null) {
            pendingBreakdowns.clear()
            recentSweeps.clear()
            vwapPullbackFiredSession.clear()
            activeSessionDateEt = null
            lastEvaluatedBarTimestampEpochSeconds = null
            return
        }
        val sym = symbol.trim().uppercase()
        pendingBreakdowns.keys.removeIf { it.first == sym }
        recentSweeps.keys.removeIf { it.first == sym }
        vwapPullbackFiredSession.remove(sym)
    }

    fun markSignalAccepted(signal: SetupSignal, sessionDate: String) {
        if (signal.setupType == SetupType.CALL_SETUP_B &&
            signal.referenceLevelName == "Intraday_VWAP"
        ) {
            vwapPullbackFiredSession[signal.symbol.trim().uppercase()] = sessionDate
        }
    }

    fun evaluateBar(ctx: ClosedBarContext): List<SetupSignal> {
        if (!ctx.isClosedBar) return emptyList()

        val barDateEt = ShortDteTradingCalendar.toEtZonedDateTime(ctx.barTimestampEpochSeconds).toLocalDate()
        if (activeSessionDateEt != null && activeSessionDateEt != barDateEt) {
            resetSession()
        }
        val lastTs = lastEvaluatedBarTimestampEpochSeconds
        if (lastTs != null && ctx.barTimestampEpochSeconds <= lastTs) {
            return emptyList()
        }
        activeSessionDateEt = barDateEt
        lastEvaluatedBarTimestampEpochSeconds = ctx.barTimestampEpochSeconds

        val sym = ctx.symbol.trim().uppercase()
        val signals = mutableListOf<SetupSignal>()

        val putExt = signalEngine.checkOverextensionGuard(
            TradeDirection.PUT,
            ctx.close5m,
            ctx.vwapPlus2,
            ctx.vwapMinus2
        )
        val callExt = signalEngine.checkOverextensionGuard(
            TradeDirection.CALL,
            ctx.close5m,
            ctx.vwapPlus2,
            ctx.vwapMinus2
        )
        val putGate = signalEngine.evaluatePutAlignmentGate(
            pairedSpot = ctx.pairedSpot,
            pairedVwap = ctx.pairedVwap,
            vixClose = ctx.vixClose,
            vixVwap = ctx.vixVwap,
            vixRising2Bars = ctx.vixRising2Bars
        )
        val callGate = signalEngine.evaluateCallAlignmentGate(
            primarySpot = ctx.close5m,
            primaryVwap = ctx.intradayVwap,
            primaryReclaimPivot = ctx.primaryReclaimPivot,
            pairedSpot = ctx.pairedSpot,
            pairedVwap = ctx.pairedVwap,
            pairedReclaimPivot = ctx.pairedReclaimPivot,
            vixClose = ctx.vixClose,
            vixVwap = ctx.vixVwap,
            tickClose = ctx.tickClose,
            tick3BarAvg = ctx.tick3BarAvg,
            tickMin = config.callTickMin
        )

        // 1. PUT_SETUP_A — Failed Relief Bounce into Resistance
        val resLevels = mutableListOf<Pair<String, Double>>()
        if (ctx.intradayVwap.isFinite()) {
            resLevels.add("Intraday_VWAP" to ctx.intradayVwap)
        }
        if (ctx.avwapLowerHighC != null && ctx.avwapLowerHighC.isFinite()) {
            resLevels.add("AVWAP_lower_high_C" to ctx.avwapLowerHighC)
        }
        if (ctx.liquidity.pdh != null) {
            resLevels.add("PDH" to ctx.liquidity.pdh)
        }
        if (ctx.liquidity.onh != null) {
            resLevels.add("ONH" to ctx.liquidity.onh)
        }
        if (ctx.upperHvnEdge != null) {
            resLevels.add("Upper_HVN" to ctx.upperHvnEdge)
        }

        val bearishEngulfing = ctx.close5m < ctx.open5m &&
            ctx.prevClose5m > ctx.prevOpen5m &&
            ctx.open5m >= ctx.prevClose5m &&
            ctx.close5m <= ctx.prevOpen5m
        val lowerHighRejection = ctx.close5m < ctx.open5m && ctx.high5m <= ctx.prevHigh5m
        val putARvolOk = config.putSetupAMinRvol <= 0.0 ||
            (ctx.rvol5m.isFinite() && ctx.rvol5m >= config.putSetupAMinRvol)

        if ((bearishEngulfing || lowerHighRejection) &&
            putExt.passed &&
            putGate.passed &&
            putARvolOk
        ) {
            val tol = config.resistanceTolerancePct
            for ((name, lvl) in resLevels) {
                val tagged = ctx.high5m >= lvl * (1.0 - tol) &&
                    ctx.high5m <= lvl * (1.0 + tol) * 1.002
                if (tagged && ctx.close5m < lvl) {
                    val swingHigh = max(ctx.high5m, ctx.prevHigh5m)
                    val stopLvl = swingHigh + ctx.close5m * config.chartStopBufferPct
                    signals.add(
                        SetupSignal(
                            symbol = sym,
                            timestampEpochSeconds = ctx.barTimestampEpochSeconds,
                            direction = TradeDirection.PUT,
                            setupType = SetupType.PUT_SETUP_A,
                            referenceLevelName = name,
                            referenceLevelPrice = lvl,
                            chartInvalidationLevel = stopLvl,
                            signalClose = ctx.close5m,
                            rvol5m = ctx.rvol5m,
                            reason = "Failed relief bounce at $name (${fmt2(lvl)})"
                        )
                    )
                    break
                }
            }
        }

        // 2. PUT_SETUP_B — Confirmed Support Breakdown & Two-Phase Retest State Machine
        val supportLevels = mutableListOf<Pair<String, Double>>()
        if (ctx.liquidity.pdl != null) supportLevels.add("PDL" to ctx.liquidity.pdl)
        if (ctx.liquidity.onl != null) supportLevels.add("ONL" to ctx.liquidity.onl)
        if (ctx.liquidity.orl15 != null) supportLevels.add("ORL_15" to ctx.liquidity.orl15)
        if (ctx.climaxLowBPrice != null) supportLevels.add("climax_low_B" to ctx.climaxLowBPrice)
        if (ctx.avwapClimaxLowB != null && ctx.avwapClimaxLowB.isFinite()) {
            supportLevels.add("AVWAP_climax_low_B" to ctx.avwapClimaxLowB)
        }

        var putBEmitted = false
        val activeBreakdownKeys = pendingBreakdowns.keys.filter { it.first == sym }.toList()
        for (key in activeBreakdownKeys) {
            val pending = pendingBreakdowns[key] ?: continue
            pending.barsElapsed += 1
            if (pending.barsElapsed > config.retestMaxBars) {
                pendingBreakdowns.remove(key)
                continue
            }
            if (ctx.close5m > pending.levelPrice) {
                pendingBreakdowns.remove(key)
                continue
            }
            val retestFloor = pending.levelPrice * (1.0 - config.retestTolerancePct)
            val touchedFromBelow = ctx.high5m >= retestFloor
            val bearishClose = ctx.close5m < ctx.open5m && ctx.close5m < pending.levelPrice
            if (!putBEmitted &&
                touchedFromBelow &&
                bearishClose &&
                putExt.passed &&
                putGate.passed
            ) {
                val stopLvl = pending.levelPrice + stopBuffer(pending.levelName, ctx.close5m)
                signals.add(
                    SetupSignal(
                        symbol = sym,
                        timestampEpochSeconds = ctx.barTimestampEpochSeconds,
                        direction = TradeDirection.PUT,
                        setupType = SetupType.PUT_SETUP_B,
                        referenceLevelName = pending.levelName,
                        referenceLevelPrice = pending.levelPrice,
                        chartInvalidationLevel = stopLvl,
                        signalClose = ctx.close5m,
                        rvol5m = ctx.rvol5m,
                        reason = "2-phase breakdown retest rejection at ${pending.levelName} (${fmt2(pending.levelPrice)})"
                    )
                )
                pendingBreakdowns.remove(key)
                putBEmitted = true
            }
        }

        val rvolOk = ctx.rvol5m.isFinite() && ctx.rvol5m >= config.rvolBreakoutMin
        if (rvolOk) {
            for ((name, lvl) in supportLevels) {
                val key = sym to name
                if (pendingBreakdowns.containsKey(key)) continue
                val brokeBelow = ctx.close5m < lvl &&
                    (ctx.prevClose5m >= lvl || ctx.open5m >= lvl || ctx.high5m >= lvl)
                if (brokeBelow) {
                    pendingBreakdowns[key] = PendingBreakdown(
                        levelName = name,
                        levelPrice = lvl,
                        barsElapsed = 0
                    )
                }
            }
        }

        // 3. CALL_SETUP_A — Liquidity-Sweep Double-Bottom Reclaim
        val sweepLevels = mutableListOf<Pair<String, Double>>()
        if (ctx.liquidity.pdl != null) sweepLevels.add("PDL" to ctx.liquidity.pdl)
        if (ctx.liquidity.onl != null) sweepLevels.add("ONL" to ctx.liquidity.onl)
        if (ctx.climaxLowBPrice != null) sweepLevels.add("climax_low_B" to ctx.climaxLowBPrice)

        val sweepKeys = recentSweeps.keys.filter { it.first == sym }.toList()
        var callAEmitted = false
        val reclaimRvolOk = ctx.rvol5m.isFinite() && ctx.rvol5m >= config.rvolReclaimMin
        for (key in sweepKeys) {
            val sweep = recentSweeps[key] ?: continue
            sweep.barsElapsed += 1
            if (sweep.barsElapsed > config.sweepReclaimMaxBars) {
                recentSweeps.remove(key)
                continue
            }
            val reclaimedBoth = ctx.close5m > sweep.levelPrice &&
                ctx.intradayVwap.isFinite() &&
                ctx.close5m > ctx.intradayVwap
            if (!callAEmitted &&
                reclaimedBoth &&
                reclaimRvolOk &&
                callExt.passed &&
                callGate.passed
            ) {
                val lvlStop = sweep.levelPrice - stopBuffer(sweep.levelName, ctx.close5m)
                val stopLvl = max(lvlStop, ctx.intradayVwap)
                signals.add(
                    SetupSignal(
                        symbol = sym,
                        timestampEpochSeconds = ctx.barTimestampEpochSeconds,
                        direction = TradeDirection.CALL,
                        setupType = SetupType.CALL_SETUP_A,
                        referenceLevelName = sweep.levelName,
                        referenceLevelPrice = sweep.levelPrice,
                        chartInvalidationLevel = stopLvl,
                        signalClose = ctx.close5m,
                        rvol5m = ctx.rvol5m,
                        reason = "Liquidity sweep reclaim of ${sweep.levelName} + VWAP"
                    )
                )
                recentSweeps.remove(key)
                callAEmitted = true
            }
        }

        for ((name, lvl) in sweepLevels) {
            val key = sym to name
            if (ctx.low5m < lvl && ctx.close5m <= lvl && !recentSweeps.containsKey(key)) {
                recentSweeps[key] = RecentSweep(
                    levelName = name,
                    levelPrice = lvl,
                    barsElapsed = 0
                )
            }
        }

        // 4. CALL_SETUP_B — Post-Catalyst ORB / VWAP Pullback Hold
        if (callExt.passed && callGate.passed && ctx.intradayVwap.isFinite()) {
            val sessKey = ctx.liquidity.sessionDate
            val pbTol = config.vwapPullbackTolerancePct
            val touchedVwap = ctx.low5m <= ctx.intradayVwap * (1.0 + pbTol) &&
                ctx.low5m >= ctx.intradayVwap * (1.0 - pbTol * 3.0)
            val bullishHold = ctx.close5m > ctx.open5m &&
                ctx.close5m > ctx.intradayVwap &&
                ctx.low5m >= ctx.prevLow5m * (1.0 - 0.0005)
            val path1Ready = vwapPullbackFiredSession[sym] != sessKey && touchedVwap && bullishHold
            val orh = ctx.liquidity.orh15
            val path2Ready = orh != null &&
                ctx.close5m > orh &&
                ctx.prevClose5m <= orh &&
                rvolOk

            if (path1Ready || path2Ready) {
                if (path1Ready && !config.deferVwapPullbackLatchUntilAccepted) {
                    vwapPullbackFiredSession[sym] = sessKey
                }
                val stopCandidates = mutableListOf(ctx.intradayVwap)
                if (ctx.liquidity.orMid != null && ctx.liquidity.orMid < ctx.close5m) {
                    stopCandidates.add(ctx.liquidity.orMid)
                }
                val stopLvl = stopCandidates.max()
                val refName = if (path1Ready) "Intraday_VWAP" else "ORH_15"
                val refPrice = if (path1Ready) ctx.intradayVwap else requireNotNull(orh)
                signals.add(
                    SetupSignal(
                        symbol = sym,
                        timestampEpochSeconds = ctx.barTimestampEpochSeconds,
                        direction = TradeDirection.CALL,
                        setupType = SetupType.CALL_SETUP_B,
                        referenceLevelName = refName,
                        referenceLevelPrice = refPrice,
                        chartInvalidationLevel = stopLvl,
                        signalClose = ctx.close5m,
                        rvol5m = ctx.rvol5m,
                        reason = "CALL_SETUP_B triggered via $refName (${fmt2(refPrice)})"
                    )
                )
            }
        }

        return signals
    }

    private fun stopBuffer(levelName: String, spot: Double): Double {
        val pctBuf = spot * config.chartStopBufferPct
        return if (levelName in MACRO_STOP_BUFFER_LEVELS) {
            max(pctBuf, config.macroPivotStopBufferDollars)
        } else {
            pctBuf
        }
    }

    companion object {
        private val MACRO_STOP_BUFFER_LEVELS = setOf("PDL", "PDH", "climax_low_B", "AVWAP_climax_low_B")
        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    }
}
