package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.studies.ToSStudyMath
import java.time.Instant
import java.time.LocalDate
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

internal data class ThinkScriptRefStudyResult(
    val defaultPlotName: String,
    val plots: Map<String, DoubleArray>
)

/**
 * Pure-JVM registry of built-in thinkorswim studies callable via `reference StudyName(...)`
 * or `StudyName(...).PlotName`. Shared formulas delegate directly to [ToSStudyMath].
 */
internal object ThinkScriptReferenceStudies {

    private val SUPPORTED: Set<String> = setOf(
        "ttm_squeeze",
        "rsi",
        "macd",
        "bollingerbands",
        "keltnerchannels",
        "atr",
        "adx",
        "dmi",
        "stochasticfull",
        "stochasticslow",
        "vwap",
        "movavgexponential",
        "simplemovingavg",
        "ichimoku",
        "parabolicsar",
        "onbalancevolume",
        "moneyflowindex",
        "cci",
        "williamspercentr",
        "atrtrailingstop"
    )

    fun isSupportedStudy(name: String): Boolean = name.lowercase(Locale.ROOT) in SUPPORTED

    private fun arg(
        positionalArgs: List<Any?>,
        namedArgs: Map<String, Any?>,
        index: Int,
        vararg names: String
    ): Any? {
        for (nm in names) {
            val v = namedArgs[nm.lowercase(Locale.ROOT)]
            if (v != null) return v
        }
        return positionalArgs.getOrNull(index)
    }

    private fun intArg(
        positionalArgs: List<Any?>,
        namedArgs: Map<String, Any?>,
        index: Int,
        defaultVal: Int,
        vararg names: String
    ): Int {
        val raw = arg(positionalArgs, namedArgs, index, *names) as? Number ?: return defaultVal
        val d = raw.toDouble()
        return if (d.isFinite()) d.toInt().coerceIn(1, ThinkScriptLimits.MAX_WINDOW_LENGTH) else defaultVal
    }

    private fun avgTypeArg(
        positionalArgs: List<Any?>,
        namedArgs: Map<String, Any?>,
        index: Int,
        defaultType: ThinkScriptAverageType,
        vararg names: String
    ): ThinkScriptAverageType {
        val raw = arg(positionalArgs, namedArgs, index, *names)
            ?.toString()
            ?.substringAfterLast('.')
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?: return defaultType
        return ThinkScriptEnums.AVERAGE_TYPES[raw] ?: defaultType
    }

    internal fun movingAverageOpCostPerBar(avgType: String, period: Int): Int {
        val len = period.coerceIn(1, ThinkScriptLimits.MAX_WINDOW_LENGTH)
        return when (avgType.substringAfterLast('.').trim().uppercase(Locale.ROOT)) {
            "SIMPLE", "EXPONENTIAL", "WILDERS" -> 2
            "WEIGHTED" -> max(2, len)
            "HULL" -> len + max(1, len / 2) + max(1, sqrt(len.toDouble()).roundToInt()) + 2
            else -> 2
        }
    }

    private fun maCost(avgType: ThinkScriptAverageType, period: Int): Int =
        movingAverageOpCostPerBar(avgType.name, period)

    fun estimateOpsPerBar(
        studyName: String,
        positionalArgs: List<Any?>,
        namedArgs: Map<String, Any?>
    ): Int {
        val lower = studyName.lowercase(Locale.ROOT)
        return when (lower) {
            "ttm_squeeze" -> {
                val length = intArg(positionalArgs, namedArgs, 1, 20, "length")
                5 * length + 16
            }
            "ichimoku" -> {
                val tenkanPeriod = intArg(positionalArgs, namedArgs, 0, 9, "tenkan_period", "tenkanperiod")
                val kijunPeriod = intArg(positionalArgs, namedArgs, 1, 26, "kijun_period", "kijunperiod")
                2 * tenkanPeriod + 6 * kijunPeriod + 10
            }
            "bollingerbands" -> {
                val length = intArg(positionalArgs, namedArgs, 2, 20, "length")
                val avgType = avgTypeArg(positionalArgs, namedArgs, 5, ThinkScriptAverageType.SIMPLE, "averagetype")
                maCost(avgType, length) + length + 6
            }
            "keltnerchannels" -> {
                val length = intArg(positionalArgs, namedArgs, 2, 20, "length")
                val avgType = avgTypeArg(positionalArgs, namedArgs, 4, ThinkScriptAverageType.SIMPLE, "averagetype")
                val trAvgType = avgTypeArg(positionalArgs, namedArgs, 5, ThinkScriptAverageType.SIMPLE, "truerangeaveragetype")
                maCost(avgType, length) + maCost(trAvgType, length) + 6
            }
            "stochasticfull", "stochasticslow" -> {
                val kPeriod = intArg(positionalArgs, namedArgs, 2, 10, "kperiod")
                val dPeriod = intArg(positionalArgs, namedArgs, 3, 10, "dperiod")
                val slowK = if (lower == "stochasticfull") {
                    intArg(positionalArgs, namedArgs, 7, 3, "slowing_period", "slowk", "smoothk")
                } else {
                    3
                }
                val avgType = avgTypeArg(
                    positionalArgs,
                    namedArgs,
                    index = if (lower == "stochasticfull") 8 else 7,
                    defaultType = ThinkScriptAverageType.SIMPLE,
                    "averagetype"
                )
                (2 * kPeriod + 2) + maCost(avgType, slowK) + maCost(avgType, dPeriod) + 2
            }
            "macd" -> {
                val fastLen = intArg(positionalArgs, namedArgs, 0, 12, "fastlength", "fast")
                val slowLen = intArg(positionalArgs, namedArgs, 1, 26, "slowlength", "slow")
                val macdLen = intArg(positionalArgs, namedArgs, 2, 9, "macdlength", "signallength", "signal")
                val avgType = avgTypeArg(positionalArgs, namedArgs, 3, ThinkScriptAverageType.EXPONENTIAL, "averagetype")
                maCost(avgType, fastLen) + maCost(avgType, slowLen) + maCost(avgType, macdLen) + 4
            }
            "rsi" -> {
                val length = intArg(positionalArgs, namedArgs, 0, 14, "length")
                val avgType = avgTypeArg(positionalArgs, namedArgs, 4, ThinkScriptAverageType.WILDERS, "averagetype")
                if (avgType == ThinkScriptAverageType.WILDERS) 4 else 2 * maCost(avgType, length) + 4
            }
            "atr" -> {
                val length = intArg(positionalArgs, namedArgs, 0, 14, "length")
                val avgType = avgTypeArg(positionalArgs, namedArgs, 1, ThinkScriptAverageType.WILDERS, "averagetype")
                maCost(avgType, length) + 2
            }
            "moneyflowindex", "cci" -> {
                val length = intArg(positionalArgs, namedArgs, 0, 14, "length")
                length + 4
            }
            "williamspercentr" -> {
                val length = intArg(positionalArgs, namedArgs, 0, 14, "length")
                2 * length + 4
            }
            "adx", "dmi" -> 10
            "vwap", "atrtrailingstop" -> 6
            else -> 4
        }
    }

    fun evaluate(
        studyName: String,
        series: BarSeriesData,
        isIntraday: Boolean,
        positionalArgs: List<Any?>,
        namedArgs: Map<String, Any?>,
        allowLookAhead: Boolean = false
    ): ThinkScriptRefStudyResult {
        val lower = studyName.lowercase(Locale.ROOT)
        val n = series.size
        if (n == 0) {
            return ThinkScriptRefStudyResult("value", mapOf("value" to DoubleArray(0)))
        }

        fun argLocal(index: Int, vararg names: String): Any? =
            arg(positionalArgs, namedArgs, index, *names)

        fun intArgLocal(index: Int, defaultVal: Int, vararg names: String): Int =
            intArg(positionalArgs, namedArgs, index, defaultVal, *names)

        fun doubleArg(index: Int, defaultVal: Double, vararg names: String): Double {
            val raw = argLocal(index, *names) as? Number ?: return defaultVal
            val d = raw.toDouble()
            return if (d.isFinite()) d else defaultVal
        }

        fun seriesArg(index: Int, defaultArr: DoubleArray, vararg names: String): DoubleArray {
            val raw = argLocal(index, *names)
            return when (raw) {
                is DoubleArray -> raw
                is Number -> {
                    val v = raw.toDouble()
                    DoubleArray(n) { v }
                }
                else -> defaultArr
            }
        }

        fun avgTypeArgLocal(index: Int, defaultType: ThinkScriptAverageType, vararg names: String): ThinkScriptAverageType =
            avgTypeArg(positionalArgs, namedArgs, index, defaultType, *names)

        val highs = series.highs
        val lows = series.lows
        val closes = series.closes
        val volumes = series.volumes

        return when (lower) {
            "ttm_squeeze" -> {
                // TTM_Squeeze(price = close, length = 20, nk = 1.5, nbb = 2.0, alert line = 1.0)
                val price = seriesArg(0, closes, "price", "data")
                val length = intArgLocal(1, 20, "length")
                val nk = doubleArg(2, 1.5, "nk")
                val nbb = doubleArg(3, 2.0, "nbb")
                val alertLine = doubleArg(4, 1.0, "alertline", "alert line", "alert_line")

                val basis = ToSStudyMath.smaArray(price, length)
                val sd = ToSStudyMath.popStdDevArray(price, length)
                val tr = ToSStudyMath.trueRangeArray(highs, lows, closes)
                val atrSma = ToSStudyMath.smaArray(tr, length)
                val donchianMid = ToSStudyMath.midpointArray(highs, lows, length)

                val delta = DoubleArray(n) { i ->
                    if (donchianMid[i].isFinite() && basis[i].isFinite() && price[i].isFinite()) {
                        price[i] - (donchianMid[i] + basis[i]) / 2.0
                    } else {
                        Double.NaN
                    }
                }
                val histogram = ToSStudyMath.linRegEndpointArray(delta, length)
                val zeroLine = DoubleArray(n)
                val squeezeAlert = DoubleArray(n) { Double.NaN }
                val volComp = DoubleArray(n) { Double.NaN }

                for (i in 0 until n) {
                    if (sd[i].isFinite() && atrSma[i].isFinite()) {
                        val denom = nk * atrSma[i]
                        val ratio = if (denom != 0.0 && denom.isFinite()) (nbb * sd[i]) / denom else 0.0
                        volComp[i] = if (ratio.isFinite()) ratio else Double.NaN
                        squeezeAlert[i] = if (ratio.isFinite() && ratio < alertLine) 0.0 else 1.0
                    }
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "histogram",
                    plots = mapOf(
                        "histogram" to histogram,
                        "zeroline" to zeroLine,
                        "squeezealert" to squeezeAlert,
                        "volcomp" to volComp
                    )
                )
            }

            "rsi" -> {
                val length = intArgLocal(0, 14, "length")
                val overBought = doubleArg(1, 70.0, "over_bought", "overbought")
                val overSold = doubleArg(2, 30.0, "over_sold", "oversold")
                val price = seriesArg(3, closes, "price", "data")
                val avgType = avgTypeArgLocal(4, ThinkScriptAverageType.WILDERS, "averagetype")
                val rsi = if (avgType == ThinkScriptAverageType.WILDERS) {
                    ToSStudyMath.rsiArray(price, length)
                } else {
                    val gains = DoubleArray(n) { Double.NaN }
                    val losses = DoubleArray(n) { Double.NaN }
                    for (i in 1 until n) {
                        if (price[i].isFinite() && price[i - 1].isFinite()) {
                            val diff = price[i] - price[i - 1]
                            gains[i] = if (diff > 0.0) diff else 0.0
                            losses[i] = if (diff < 0.0) -diff else 0.0
                        }
                    }
                    val avgGain = movingAverageArray(avgType, gains, length)
                    val avgLoss = movingAverageArray(avgType, losses, length)
                    DoubleArray(n) { i ->
                        val g = avgGain[i]
                        val l = avgLoss[i]
                        when {
                            !g.isFinite() || !l.isFinite() -> Double.NaN
                            l <= 0.0 -> if (g <= 0.0) 50.0 else 100.0
                            else -> 100.0 - 100.0 / (1.0 + g / l)
                        }
                    }
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "rsi",
                    plots = mapOf(
                        "rsi" to rsi,
                        "overbought" to DoubleArray(n) { overBought },
                        "oversold" to DoubleArray(n) { overSold }
                    )
                )
            }

            "macd" -> {
                val fastLen = intArgLocal(0, 12, "fastlength", "fast")
                val slowLen = intArgLocal(1, 26, "slowlength", "slow")
                val macdLen = intArgLocal(2, 9, "macdlength", "signallength", "signal")
                val avgType = avgTypeArgLocal(3, ThinkScriptAverageType.EXPONENTIAL, "averagetype")
                val price = seriesArg(4, closes, "price", "data")

                val fast = movingAverageArray(avgType, price, fastLen)
                val slow = movingAverageArray(avgType, price, slowLen)
                val value = DoubleArray(n) { i ->
                    if (fast[i].isFinite() && slow[i].isFinite()) fast[i] - slow[i] else Double.NaN
                }
                val avg = movingAverageArray(avgType, value, macdLen)
                val diff = DoubleArray(n) { i ->
                    if (value[i].isFinite() && avg[i].isFinite()) value[i] - avg[i] else Double.NaN
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "value",
                    plots = mapOf(
                        "value" to value,
                        "avg" to avg,
                        "diff" to diff,
                        "zeroline" to DoubleArray(n)
                    )
                )
            }

            "bollingerbands" -> {
                val price = seriesArg(0, closes, "price", "data")
                val displace = intArgUnbounded(argLocal(1, "displace"), 0)
                val length = intArgLocal(2, 20, "length")
                val numDevDn = doubleArg(3, -2.0, "num_dev_dn", "numdevdn")
                val numDevUp = doubleArg(4, 2.0, "num_dev_up", "numdevup")
                val avgType = avgTypeArgLocal(5, ThinkScriptAverageType.SIMPLE, "averagetype")

                val midRaw = movingAverageArray(avgType, price, length)
                val sdRaw = ToSStudyMath.popStdDevArray(price, length)
                val mid = shiftSeries(midRaw, displace, allowLookAhead)
                val sd = shiftSeries(sdRaw, displace, allowLookAhead)
                val upper = DoubleArray(n) { i ->
                    if (mid[i].isFinite() && sd[i].isFinite()) mid[i] + numDevUp * sd[i] else Double.NaN
                }
                val lowerBand = DoubleArray(n) { i ->
                    if (mid[i].isFinite() && sd[i].isFinite()) mid[i] + numDevDn * sd[i] else Double.NaN
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "midline",
                    plots = mapOf(
                        "midline" to mid,
                        "upperband" to upper,
                        "lowerband" to lowerBand
                    )
                )
            }

            "keltnerchannels" -> {
                val displace = intArgUnbounded(argLocal(0, "displace"), 0)
                val factor = doubleArg(1, 1.5, "factor", "multiplier")
                val length = intArgLocal(2, 20, "length")
                val price = seriesArg(3, closes, "price", "data")
                val avgType = avgTypeArgLocal(4, ThinkScriptAverageType.SIMPLE, "averagetype")
                val trAvgType = avgTypeArgLocal(5, ThinkScriptAverageType.SIMPLE, "truerangeaveragetype")

                val midRaw = movingAverageArray(avgType, price, length)
                val tr = ToSStudyMath.trueRangeArray(highs, lows, closes)
                val shiftRaw = movingAverageArray(trAvgType, tr, length)
                val mid = shiftSeries(midRaw, displace, allowLookAhead)
                val shift = shiftSeries(shiftRaw, displace, allowLookAhead)
                val upper = DoubleArray(n) { i ->
                    if (mid[i].isFinite() && shift[i].isFinite()) mid[i] + factor * shift[i] else Double.NaN
                }
                val lowerBand = DoubleArray(n) { i ->
                    if (mid[i].isFinite() && shift[i].isFinite()) mid[i] - factor * shift[i] else Double.NaN
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "avg",
                    plots = mapOf(
                        "avg" to mid,
                        "upper_band" to upper,
                        "upperband" to upper,
                        "lower_band" to lowerBand,
                        "lowerband" to lowerBand
                    )
                )
            }

            "atr" -> {
                val length = intArgLocal(0, 14, "length")
                val avgType = avgTypeArgLocal(1, ThinkScriptAverageType.WILDERS, "averagetype")
                val tr = ToSStudyMath.trueRangeArray(highs, lows, closes)
                val atr = movingAverageArray(avgType, tr, length)
                ThinkScriptRefStudyResult(
                    defaultPlotName = "atr",
                    plots = mapOf("atr" to atr)
                )
            }

            "adx", "dmi" -> {
                val length = intArgLocal(0, 14, "length")
                val res = ToSStudyMath.adxDmiArrays(highs, lows, closes, length)
                ThinkScriptRefStudyResult(
                    defaultPlotName = if (lower == "adx") "adx" else "di+",
                    plots = mapOf(
                        "adx" to res.adx,
                        "di+" to res.plusDi,
                        "diplus" to res.plusDi,
                        "di-" to res.minusDi,
                        "diminus" to res.minusDi
                    )
                )
            }

            "stochasticfull", "stochasticslow" -> {
                val overBought = doubleArg(0, 80.0, "over_bought", "overbought")
                val overSold = doubleArg(1, 20.0, "over_sold", "oversold")
                val kPeriod = intArgLocal(2, 10, "kperiod")
                val dPeriod = intArgLocal(3, 10, "dperiod")
                val priceH = seriesArg(4, highs, "priceh", "high")
                val priceL = seriesArg(5, lows, "pricel", "low")
                val priceC = seriesArg(6, closes, "pricec", "close")
                val slowK = if (lower == "stochasticfull") {
                    intArgLocal(7, 3, "slowing_period", "slowk", "smoothk")
                } else {
                    3
                }
                val avgType = avgTypeArgLocal(
                    index = if (lower == "stochasticfull") 8 else 7,
                    defaultType = ThinkScriptAverageType.SIMPLE,
                    "averagetype"
                )
                val rawK = ToSStudyMath.rawStochasticArray(priceH, priceL, priceC, kPeriod)
                val fullK = movingAverageArray(avgType, rawK, slowK)
                val fullD = movingAverageArray(avgType, fullK, dPeriod)
                val defaultKey = if (lower == "stochasticfull") "fullk" else "slowk"
                ThinkScriptRefStudyResult(
                    defaultPlotName = defaultKey,
                    plots = mapOf(
                        "fullk" to fullK,
                        "fulld" to fullD,
                        "slowk" to fullK,
                        "slowd" to fullD,
                        "overbought" to DoubleArray(n) { overBought },
                        "oversold" to DoubleArray(n) { overSold }
                    )
                )
            }

            "vwap" -> {
                val numDevDn = doubleArg(0, -2.0, "numdevdn")
                val numDevUp = doubleArg(1, 2.0, "numdevup")
                val vwap = DoubleArray(n) { Double.NaN }
                val upper = DoubleArray(n) { Double.NaN }
                val lowerBand = DoubleArray(n) { Double.NaN }
                if (isIntraday) {
                    var currentDate: LocalDate? = null
                    var cumPv = 0.0
                    var cumPv2 = 0.0
                    var cumVol = 0.0
                    for (i in 0 until n) {
                        val barDate = Instant.ofEpochMilli(series.timestampsMs[i])
                            .atZone(ThinkScriptBarResampler.NY_ZONE)
                            .toLocalDate()
                        if (currentDate != barDate) {
                            currentDate = barDate
                            cumPv = 0.0
                            cumPv2 = 0.0
                            cumVol = 0.0
                        }
                        val h = highs[i]
                        val l = lows[i]
                        val c = closes[i]
                        val rawV = volumes[i]
                        if (h.isFinite() && l.isFinite() && c.isFinite() && rawV.isFinite()) {
                            val tp = (h + l + c) / 3.0
                            val vol = rawV.coerceAtLeast(0.0)
                            if (tp.isFinite() && vol > 0.0) {
                                val nextPv = cumPv + tp * vol
                                val nextPv2 = cumPv2 + tp * tp * vol
                                val nextVol = cumVol + vol
                                if (nextPv.isFinite() && nextPv2.isFinite() && nextVol.isFinite()) {
                                    cumPv = nextPv
                                    cumPv2 = nextPv2
                                    cumVol = nextVol
                                }
                            }
                        }
                        if (cumVol > 0.0 && cumPv.isFinite() && cumPv2.isFinite()) {
                            val mean = cumPv / cumVol
                            val variance = max(0.0, cumPv2 / cumVol - mean * mean)
                            val sd = kotlin.math.sqrt(variance)
                            if (mean.isFinite() && sd.isFinite()) {
                                vwap[i] = mean
                                upper[i] = mean + numDevUp * sd
                                lowerBand[i] = mean + numDevDn * sd
                            }
                        }
                    }
                }
                ThinkScriptRefStudyResult(
                    defaultPlotName = "vwap",
                    plots = mapOf(
                        "vwap" to vwap,
                        "upperband" to upper,
                        "lowerband" to lowerBand
                    )
                )
            }

            "movavgexponential" -> {
                val price = seriesArg(0, closes, "price", "data")
                val length = intArgLocal(1, 9, "length")
                val displace = intArgUnbounded(argLocal(2, "displace"), 0)
                val ema = shiftSeries(ToSStudyMath.emaArray(price, length), displace, allowLookAhead)
                ThinkScriptRefStudyResult("avgexp", mapOf("avgexp" to ema))
            }

            "simplemovingavg" -> {
                val price = seriesArg(0, closes, "price", "data")
                val length = intArgLocal(1, 9, "length")
                val displace = intArgUnbounded(argLocal(2, "displace"), 0)
                val sma = shiftSeries(ToSStudyMath.smaArray(price, length), displace, allowLookAhead)
                ThinkScriptRefStudyResult("sma", mapOf("sma" to sma))
            }

            "ichimoku" -> {
                val tenkanPeriod = intArgLocal(0, 9, "tenkan_period", "tenkanperiod")
                val kijunPeriod = intArgLocal(1, 26, "kijun_period", "kijunperiod")
                val tenkan = ToSStudyMath.midpointArray(highs, lows, tenkanPeriod)
                val kijun = ToSStudyMath.midpointArray(highs, lows, kijunPeriod)
                val rawSpanA = DoubleArray(n) { i ->
                    if (tenkan[i].isFinite() && kijun[i].isFinite()) (tenkan[i] + kijun[i]) / 2.0 else Double.NaN
                }
                val rawSpanB = ToSStudyMath.midpointArray(highs, lows, kijunPeriod * 2)
                val spanA = shiftSeries(rawSpanA, -kijunPeriod, allowLookAhead)
                val spanB = shiftSeries(rawSpanB, -kijunPeriod, allowLookAhead)
                val chikou = shiftSeries(closes, kijunPeriod, allowLookAhead)
                ThinkScriptRefStudyResult(
                    defaultPlotName = "tenkan",
                    plots = mapOf(
                        "tenkan" to tenkan,
                        "kijun" to kijun,
                        "spana" to spanA,
                        "spanb" to spanB,
                        "chikou" to chikou
                    )
                )
            }

            "parabolicsar" -> {
                val step = doubleArg(0, 0.02, "acceleration_factor", "step")
                val maxAf = doubleArg(1, 0.2, "acceleration_limit", "maxaf")
                val sar = ToSStudyMath.parabolicSarArray(highs, lows, closes, step, maxAf)
                ThinkScriptRefStudyResult("parabolicsar", mapOf("parabolicsar" to sar))
            }

            "onbalancevolume" -> {
                val obv = ToSStudyMath.obvArray(closes, volumes)
                ThinkScriptRefStudyResult("obv", mapOf("obv" to obv))
            }

            "moneyflowindex" -> {
                val length = intArgLocal(0, 14, "length")
                val mfi = ToSStudyMath.mfiArray(highs, lows, closes, volumes, length)
                ThinkScriptRefStudyResult("moneyflowindex", mapOf("moneyflowindex" to mfi))
            }

            "cci" -> {
                val length = intArgLocal(0, 14, "length")
                val overSold = doubleArg(1, -100.0, "over_sold", "oversold")
                val overBought = doubleArg(2, 100.0, "over_bought", "overbought")
                val cci = ToSStudyMath.cciArray(highs, lows, closes, length)
                ThinkScriptRefStudyResult(
                    defaultPlotName = "cci",
                    plots = mapOf(
                        "cci" to cci,
                        "zeroline" to DoubleArray(n),
                        "overbought" to DoubleArray(n) { overBought },
                        "oversold" to DoubleArray(n) { overSold }
                    )
                )
            }

            "williamspercentr" -> {
                val length = intArgLocal(0, 14, "length")
                val overBought = doubleArg(1, -20.0, "over_bought", "overbought")
                val overSold = doubleArg(2, -80.0, "over_sold", "oversold")
                val wr = ToSStudyMath.williamsRArray(highs, lows, closes, length)
                ThinkScriptRefStudyResult(
                    defaultPlotName = "wr",
                    plots = mapOf(
                        "wr" to wr,
                        "overbought" to DoubleArray(n) { overBought },
                        "oversold" to DoubleArray(n) { overSold }
                    )
                )
            }

            "atrtrailingstop" -> {
                val arg0 = argLocal(0, "trailtype")
                val isNumeric0 = arg0 is Number
                val atrPeriod = if (isNumeric0) {
                    intArgLocal(0, 5, "atrperiod", "length")
                } else {
                    intArgLocal(1, 5, "atrperiod", "length")
                }
                val factor = if (isNumeric0) {
                    doubleArg(1, 3.5, "atrfactor", "multiplier")
                } else {
                    doubleArg(2, 3.5, "atrfactor", "multiplier")
                }
                val stop = ToSStudyMath.atrTrailingStopArray(highs, lows, closes, atrPeriod, factor)
                ThinkScriptRefStudyResult("trailingstop", mapOf("trailingstop" to stop))
            }

            else -> ThinkScriptRefStudyResult("value", mapOf("value" to DoubleArray(n) { Double.NaN }))
        }
    }

    internal fun movingAverageArray(
        avgType: ThinkScriptAverageType,
        values: DoubleArray,
        period: Int
    ): DoubleArray = when (avgType) {
        ThinkScriptAverageType.SIMPLE -> ToSStudyMath.smaArray(values, period)
        ThinkScriptAverageType.EXPONENTIAL -> ToSStudyMath.emaArray(values, period)
        ThinkScriptAverageType.WEIGHTED -> ToSStudyMath.wmaArray(values, period)
        ThinkScriptAverageType.WILDERS -> ToSStudyMath.rmaArray(values, period)
        ThinkScriptAverageType.HULL -> ToSStudyMath.hmaArray(values, period)
    }

    private fun intArgUnbounded(raw: Any?, defaultVal: Int): Int {
        val d = (raw as? Number)?.toDouble() ?: return defaultVal
        return if (d.isFinite()) d.toInt() else defaultVal
    }

    private fun shiftSeries(values: DoubleArray, displace: Int, allowLookAhead: Boolean): DoubleArray {
        if (displace == 0) return values
        val n = values.size
        return DoubleArray(n) { i ->
            val src = i + displace
            if (!allowLookAhead && src > i) {
                Double.NaN
            } else if (src in 0 until n) {
                values[src]
            } else {
                Double.NaN
            }
        }
    }
}
