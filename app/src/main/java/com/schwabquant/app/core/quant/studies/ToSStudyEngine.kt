package com.schwabquant.app.core.quant.studies

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Singleton
class ToSStudyEngine @Inject constructor() {

    fun computeAll(
        bars: List<StudyBarInput>,
        studies: List<StudyInstance>,
        isIntradayTimeframe: Boolean,
        zoneId: ZoneId = DEFAULT_ZONE_ID
    ): List<ComputedStudyOutput> {
        val sanitized = sanitizeBars(bars)
        val capped = ToSStudyCatalog.enforceLowerPaneCap(studies)
        return capped
            .filter { it.enabled }
            .map { instance -> computeSanitized(sanitized, instance, isIntradayTimeframe, zoneId) }
    }

    fun computeStudy(
        bars: List<StudyBarInput>,
        instance: StudyInstance,
        isIntradayTimeframe: Boolean,
        zoneId: ZoneId = DEFAULT_ZONE_ID
    ): ComputedStudyOutput {
        val sanitized = sanitizeBars(bars)
        return computeSanitized(sanitized, instance, isIntradayTimeframe, zoneId)
    }

    private fun computeSanitized(
        bars: List<StudyBarInput>,
        instance: StudyInstance,
        isIntradayTimeframe: Boolean,
        zoneId: ZoneId
    ): ComputedStudyOutput {
        val meta = ToSStudyCatalog.metadataFor(instance.type)
        if (meta.intradayOnly && !isIntradayTimeframe) {
            return ComputedStudyOutput(
                instanceId = instance.instanceId,
                type = instance.type,
                title = meta.shortName,
                pane = instance.pane,
                intradayOnlySkipped = true
            )
        }

        val intParams = clampIntParams(instance, meta)
        val doubleParams = clampDoubleParams(instance, meta)
        val styles = resolvePlotStyles(instance, meta)
        val styleByKey = styles.associateBy { it.plotKey }
        val title = formatTitle(meta, intParams, doubleParams)

        if (bars.isEmpty()) {
            return ComputedStudyOutput(
                instanceId = instance.instanceId,
                type = instance.type,
                title = title,
                pane = instance.pane
            )
        }

        val src = extractPriceSource(bars, instance.priceSource)
        val highs = DoubleArray(bars.size) { bars[it].high }
        val lows = DoubleArray(bars.size) { bars[it].low }
        val closes = DoubleArray(bars.size) { bars[it].close }
        val volumes = DoubleArray(bars.size) { bars[it].volume.toDouble() }

        return when (instance.type) {
            StudyType.SMA -> {
                val period = intParams.getValue("period")
                val values = smaArray(src, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.EMA -> {
                val period = intParams.getValue("period")
                val values = emaArray(src, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.WMA -> {
                val period = intParams.getValue("period")
                val values = wmaArray(src, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.RMA -> {
                val period = intParams.getValue("period")
                val values = rmaArray(src, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.HMA -> {
                val period = intParams.getValue("period")
                val halfPeriod = max(1, period / 2)
                val sqrtPeriod = max(1, sqrt(period.toDouble()).roundToInt())
                val wmaHalf = wmaArray(src, halfPeriod)
                val wmaFull = wmaArray(src, period)
                val diff = DoubleArray(bars.size) { i ->
                    if (wmaHalf[i].isFinite() && wmaFull[i].isFinite()) 2.0 * wmaHalf[i] - wmaFull[i] else Double.NaN
                }
                val hma = wmaArray(diff, sqrtPeriod)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), hma)
            }

            StudyType.VWMA -> {
                val period = intParams.getValue("period")
                val values = vwmaArray(src, volumes, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.DEMA -> {
                val period = intParams.getValue("period")
                val ema1 = emaArray(src, period)
                val ema2 = emaArray(ema1, period)
                val dema = DoubleArray(bars.size) { i ->
                    if (ema1[i].isFinite() && ema2[i].isFinite()) 2.0 * ema1[i] - ema2[i] else Double.NaN
                }
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), dema)
            }

            StudyType.TEMA -> {
                val period = intParams.getValue("period")
                val ema1 = emaArray(src, period)
                val ema2 = emaArray(ema1, period)
                val ema3 = emaArray(ema2, period)
                val tema = DoubleArray(bars.size) { i ->
                    if (ema1[i].isFinite() && ema2[i].isFinite() && ema3[i].isFinite()) {
                        3.0 * ema1[i] - 3.0 * ema2[i] + ema3[i]
                    } else {
                        Double.NaN
                    }
                }
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), tema)
            }

            StudyType.EMA_CLOUD -> {
                val fastPeriod = intParams.getValue("fastPeriod")
                val slowPeriod = intParams.getValue("slowPeriod")
                val fast = emaArray(src, fastPeriod)
                val slow = emaArray(src, slowPeriod)
                val fastStyle = styleByKey.getValue("fast")
                val slowStyle = styleByKey.getValue("slow")
                val series = listOfNotNull(
                    buildSeries(bars, fastStyle, fast),
                    buildSeries(bars, slowStyle, slow)
                )
                val clouds = listOfNotNull(
                    buildCloud(
                        bars = bars,
                        id = "${instance.instanceId}_cloud",
                        upperStyle = fastStyle,
                        lowerStyle = slowStyle,
                        upperValues = fast,
                        lowerValues = slow,
                        bullishHex = "#26A69A33",
                        bearishHex = "#EF535033"
                    )
                )
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, clouds = clouds)
            }

            StudyType.LINEAR_REG_CURVE -> {
                val period = intParams.getValue("period")
                val values = linRegEndpointArray(src, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("line"), values)
            }

            StudyType.PARABOLIC_SAR -> {
                val step = doubleParams.getValue("step")
                val maxAf = doubleParams.getValue("maxAf")
                val values = parabolicSarArray(bars, step, maxAf)
                singleLineOutput(instance, title, bars, styleByKey.getValue("sar"), values)
            }

            StudyType.BOLLINGER_BANDS -> {
                val period = intParams.getValue("period")
                val mult = doubleParams.getValue("stdDev")
                val mid = smaArray(src, period)
                val sd = popStdDevArray(src, period)
                val upper = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && sd[i].isFinite()) mid[i] + mult * sd[i] else Double.NaN
                }
                val lower = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && sd[i].isFinite()) mid[i] - mult * sd[i] else Double.NaN
                }
                channelOutput(instance, title, bars, styleByKey, upper, mid, lower, "#42A5F522", "#42A5F522")
            }

            StudyType.KELTNER_CHANNELS -> {
                val emaPeriod = intParams.getValue("emaPeriod")
                val atrPeriod = intParams.getValue("atrPeriod")
                val mult = doubleParams.getValue("multiplier")
                val mid = emaArray(src, emaPeriod)
                val atr = wilderAtrArray(bars, atrPeriod)
                val upper = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && atr[i].isFinite()) mid[i] + mult * atr[i] else Double.NaN
                }
                val lower = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && atr[i].isFinite()) mid[i] - mult * atr[i] else Double.NaN
                }
                channelOutput(instance, title, bars, styleByKey, upper, mid, lower, "#26C6DA22", "#26C6DA22")
            }

            StudyType.DONCHIAN_CHANNELS -> {
                val period = intParams.getValue("period")
                val upper = rollingMaxArray(highs, period)
                val lower = rollingMinArray(lows, period)
                val mid = DoubleArray(bars.size) { i ->
                    if (upper[i].isFinite() && lower[i].isFinite()) (upper[i] + lower[i]) / 2.0 else Double.NaN
                }
                channelOutput(instance, title, bars, styleByKey, upper, mid, lower, "#7E57C222", "#7E57C222")
            }

            StudyType.STD_DEV_CHANNEL -> {
                val period = intParams.getValue("period")
                val mult = doubleParams.getValue("stdDev")
                val (mid, residSd) = linRegWithResidualStdDev(src, period)
                val upper = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && residSd[i].isFinite()) mid[i] + mult * residSd[i] else Double.NaN
                }
                val lower = DoubleArray(bars.size) { i ->
                    if (mid[i].isFinite() && residSd[i].isFinite()) mid[i] - mult * residSd[i] else Double.NaN
                }
                channelOutput(instance, title, bars, styleByKey, upper, mid, lower, "#FF704322", "#FF704322")
            }

            StudyType.ATR_TRAILING_STOP -> {
                val atrPeriod = intParams.getValue("atrPeriod")
                val mult = doubleParams.getValue("multiplier")
                val stop = atrTrailingStopArray(bars, atrPeriod, mult)
                singleLineOutput(instance, title, bars, styleByKey.getValue("stop"), stop)
            }

            StudyType.SUPERTREND -> {
                val atrPeriod = intParams.getValue("atrPeriod")
                val mult = doubleParams.getValue("multiplier")
                val (values, colors) = supertrendArrays(bars, atrPeriod, mult)
                singleLineOutput(instance, title, bars, styleByKey.getValue("supertrend"), values, colors)
            }

            StudyType.ICHIMOKU -> computeIchimoku(instance, title, bars, highs, lows, closes, intParams, styleByKey)

            StudyType.PIVOT_POINTS -> computePivotPoints(instance, title, bars, styleByKey, zoneId)

            StudyType.ATR -> {
                val period = intParams.getValue("period")
                val atr = wilderAtrArray(bars, period)
                singleLineOutput(instance, title, bars, styleByKey.getValue("atr"), atr)
            }

            StudyType.TTM_SQUEEZE -> computeTtmSqueeze(instance, title, bars, highs, lows, closes, intParams, doubleParams, styleByKey)

            StudyType.RSI -> {
                val period = intParams.getValue("period")
                val overbought = intParams.getValue("overbought").toDouble()
                val oversold = intParams.getValue("oversold").toDouble()
                val rsi = rsiArray(src, period)
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("rsi"), rsi))
                val guides = listOfNotNull(
                    guideLine("${instance.instanceId}_ob", overbought, "OB ${overbought.toInt()}", "#EF5350"),
                    guideLine("${instance.instanceId}_os", oversold, "OS ${oversold.toInt()}", "#26A69A")
                )
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.MACD -> computeMacd(instance, title, bars, src, intParams, styleByKey)

            StudyType.STOCHASTIC_FULL -> {
                val kPeriod = intParams.getValue("kPeriod")
                val smoothK = intParams.getValue("smoothK")
                val dPeriod = intParams.getValue("dPeriod")
                val rawK = rawStochasticArray(highs, lows, closes, kPeriod)
                val fullK = smaArray(rawK, smoothK)
                val fullD = smaArray(fullK, dPeriod)
                val series = listOfNotNull(
                    buildSeries(bars, styleByKey.getValue("k"), fullK),
                    buildSeries(bars, styleByKey.getValue("d"), fullD)
                )
                val guides = eightyTwentyGuides(instance.instanceId)
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.STOCHASTIC_SLOW -> {
                val kPeriod = intParams.getValue("kPeriod")
                val smoothK = intParams.getValue("smoothK")
                val dPeriod = intParams.getValue("dPeriod")
                val fastK = rawStochasticArray(highs, lows, closes, kPeriod)
                val slowK = smaArray(fastK, smoothK)
                val slowD = smaArray(slowK, dPeriod)
                val series = listOfNotNull(
                    buildSeries(bars, styleByKey.getValue("slowK"), slowK),
                    buildSeries(bars, styleByKey.getValue("slowD"), slowD)
                )
                val guides = eightyTwentyGuides(instance.instanceId)
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.STOCH_RSI -> {
                val rsiPeriod = intParams.getValue("rsiPeriod")
                val stochPeriod = intParams.getValue("stochPeriod")
                val kSmooth = intParams.getValue("kSmooth")
                val dSmooth = intParams.getValue("dSmooth")
                val rsi = rsiArray(src, rsiPeriod)
                val rawStochRsi = stochasticOverSeries(rsi, stochPeriod)
                val k = smaArray(rawStochRsi, kSmooth)
                val d = smaArray(k, dSmooth)
                val series = listOfNotNull(
                    buildSeries(bars, styleByKey.getValue("k"), k),
                    buildSeries(bars, styleByKey.getValue("d"), d)
                )
                val guides = eightyTwentyGuides(instance.instanceId)
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.CCI -> {
                val period = intParams.getValue("period")
                val cci = cciArray(bars, period)
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("cci"), cci))
                val guides = listOf(
                    StudyHorizontalLine("${instance.instanceId}_p100", 100.0, "+100", "#EF5350"),
                    StudyHorizontalLine("${instance.instanceId}_m100", -100.0, "-100", "#26A69A")
                )
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.WILLIAMS_PERCENT_R -> {
                val period = intParams.getValue("period")
                val hh = rollingMaxArray(highs, period)
                val ll = rollingMinArray(lows, period)
                val wr = DoubleArray(bars.size) { i ->
                    if (!hh[i].isFinite() || !ll[i].isFinite()) {
                        Double.NaN
                    } else {
                        val range = hh[i] - ll[i]
                        if (range <= 0.0) -50.0 else -100.0 * (hh[i] - closes[i]) / range
                    }
                }
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("wr"), wr))
                val guides = listOf(
                    StudyHorizontalLine("${instance.instanceId}_m20", -20.0, "-20", "#EF5350"),
                    StudyHorizontalLine("${instance.instanceId}_m80", -80.0, "-80", "#26A69A")
                )
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.ADX_DMI -> computeAdxDmi(instance, title, bars, intParams, styleByKey)

            StudyType.ROC -> {
                val period = intParams.getValue("period")
                val roc = DoubleArray(bars.size) { i ->
                    if (i < period) {
                        Double.NaN
                    } else {
                        val prev = src[i - period]
                        if (prev == 0.0) 0.0 else 100.0 * (src[i] - prev) / prev
                    }
                }
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("roc"), roc))
                val guides = listOf(StudyHorizontalLine("${instance.instanceId}_zero", 0.0, "0", "#78909C"))
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.MFI -> {
                val period = intParams.getValue("period")
                val mfi = mfiArray(bars, period)
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("mfi"), mfi))
                val guides = eightyTwentyGuides(instance.instanceId)
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.VWAP_BANDS -> computeVwapBands(instance, title, bars, doubleParams, styleByKey, zoneId)

            StudyType.OPENING_RANGE_BREAKOUT -> computeOrb(instance, title, bars, intParams, styleByKey, zoneId)

            StudyType.VOLUME_PROFILE -> computeVolumeProfile(instance, title, bars, intParams, styleByKey)

            StudyType.OBV -> {
                val obv = obvArray(bars)
                singleLineOutput(instance, title, bars, styleByKey.getValue("obv"), obv)
            }

            StudyType.ACCUM_DIST -> {
                val ad = accumDistArray(bars)
                singleLineOutput(instance, title, bars, styleByKey.getValue("ad"), ad)
            }

            StudyType.CMF -> {
                val period = intParams.getValue("period")
                val cmf = cmfArray(bars, period)
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("cmf"), cmf))
                val guides = listOf(StudyHorizontalLine("${instance.instanceId}_zero", 0.0, "0", "#78909C"))
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }

            StudyType.RVOL -> {
                val period = intParams.getValue("period")
                val avgVol = smaArray(volumes, period)
                val rvol = DoubleArray(bars.size) { i ->
                    if (!avgVol[i].isFinite()) Double.NaN
                    else if (avgVol[i] <= 0.0) 0.0
                    else volumes[i] / avgVol[i]
                }
                val series = listOfNotNull(buildSeries(bars, styleByKey.getValue("rvol"), rvol))
                val guides = listOf(StudyHorizontalLine("${instance.instanceId}_one", 1.0, "1.0x", "#78909C"))
                ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
            }
        }
    }

    private fun computeIchimoku(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        intParams: Map<String, Int>,
        styleByKey: Map<String, StudyPlotStyle>
    ): ComputedStudyOutput {
        val tenkanPeriod = intParams.getValue("tenkanPeriod")
        val kijunPeriod = intParams.getValue("kijunPeriod")
        val senkouBPeriod = intParams.getValue("senkouBPeriod")
        val displacement = intParams.getValue("displacement")

        val tenkan = midpointArray(highs, lows, tenkanPeriod)
        val kijun = midpointArray(highs, lows, kijunPeriod)
        val rawSpanA = DoubleArray(bars.size) { i ->
            if (tenkan[i].isFinite() && kijun[i].isFinite()) (tenkan[i] + kijun[i]) / 2.0 else Double.NaN
        }
        val rawSpanB = midpointArray(highs, lows, senkouBPeriod)

        val spanA = DoubleArray(bars.size) { t ->
            val srcIdx = t - displacement
            if (srcIdx >= 0) rawSpanA[srcIdx] else Double.NaN
        }
        val spanB = DoubleArray(bars.size) { t ->
            val srcIdx = t - displacement
            if (srcIdx >= 0) rawSpanB[srcIdx] else Double.NaN
        }
        val chikou = DoubleArray(bars.size) { t ->
            val futureIdx = t + displacement
            if (futureIdx < bars.size) closes[futureIdx] else Double.NaN
        }

        val tenkanStyle = styleByKey.getValue("tenkan")
        val kijunStyle = styleByKey.getValue("kijun")
        val spanAStyle = styleByKey.getValue("senkouA")
        val spanBStyle = styleByKey.getValue("senkouB")
        val chikouStyle = styleByKey.getValue("chikou")

        val series = listOfNotNull(
            buildSeries(bars, tenkanStyle, tenkan),
            buildSeries(bars, kijunStyle, kijun),
            buildSeries(bars, spanAStyle, spanA),
            buildSeries(bars, spanBStyle, spanB),
            buildSeries(bars, chikouStyle, chikou)
        )
        val clouds = listOfNotNull(
            buildCloud(
                bars = bars,
                id = "${instance.instanceId}_kumo",
                upperStyle = spanAStyle,
                lowerStyle = spanBStyle,
                upperValues = spanA,
                lowerValues = spanB,
                bullishHex = "#26A69A33",
                bearishHex = "#EF535033"
            )
        )
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, clouds = clouds)
    }

    private fun computePivotPoints(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        styleByKey: Map<String, StudyPlotStyle>,
        zoneId: ZoneId
    ): ComputedStudyOutput {
        if (bars.size < 2) {
            return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane)
        }
        val groupedByDate = LinkedHashMap<LocalDate, MutableList<StudyBarInput>>()
        for (bar in bars) {
            val date = Instant.ofEpochSecond(bar.epochSeconds).atZone(zoneId).toLocalDate()
            groupedByDate.getOrPut(date) { mutableListOf() }.add(bar)
        }
        val dates = groupedByDate.keys.toList()
        val (prevHigh, prevLow, prevClose) = if (dates.size >= 2) {
            val prevSessionBars = groupedByDate.getValue(dates[dates.size - 2])
            Triple(
                prevSessionBars.maxOf { it.high },
                prevSessionBars.minOf { it.low },
                prevSessionBars.last().close
            )
        } else {
            val prevBar = bars[bars.size - 2]
            Triple(prevBar.high, prevBar.low, prevBar.close)
        }

        val pp = (prevHigh + prevLow + prevClose) / 3.0
        val r1 = 2.0 * pp - prevLow
        val s1 = 2.0 * pp - prevHigh
        val r2 = pp + (prevHigh - prevLow)
        val s2 = pp - (prevHigh - prevLow)

        val levels = listOf(
            "pp" to pp,
            "r1" to r1,
            "s1" to s1,
            "r2" to r2,
            "s2" to s2
        )
        val priceLines = levels.mapNotNull { (key, price) ->
            val style = styleByKey.getValue(key)
            if (!style.visible || !price.isFinite()) null
            else StudyHorizontalLine(
                id = "${instance.instanceId}_$key",
                price = price,
                label = style.label,
                colorHex = style.colorHex,
                dashed = style.style != StudyLineStyle.SOLID
            )
        }
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, priceLines = priceLines)
    }

    private fun computeTtmSqueeze(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        intParams: Map<String, Int>,
        doubleParams: Map<String, Double>,
        styleByKey: Map<String, StudyPlotStyle>
    ): ComputedStudyOutput {
        val length = intParams.getValue("length")
        val bbMult = doubleParams.getValue("bbMult")
        val kcMult = doubleParams.getValue("kcMult")

        val basis = smaArray(closes, length)
        val bbSd = popStdDevArray(closes, length)
        val tr = DoubleArray(bars.size) { i ->
            if (i == 0) {
                bars[0].high - bars[0].low
            } else {
                val hl = bars[i].high - bars[i].low
                val hc = abs(bars[i].high - bars[i - 1].close)
                val lc = abs(bars[i].low - bars[i - 1].close)
                max(hl, max(hc, lc))
            }
        }
        val kcRange = smaArray(tr, length)

        val donchianMid = midpointArray(highs, lows, length)
        val delta = DoubleArray(bars.size) { i ->
            if (donchianMid[i].isFinite() && basis[i].isFinite()) {
                closes[i] - (donchianMid[i] + basis[i]) / 2.0
            } else {
                Double.NaN
            }
        }
        val momentum = linRegEndpointArray(delta, length)

        val momColors = arrayOfNulls<String>(bars.size)
        var prevMom = Double.NaN
        for (i in bars.indices) {
            val m = momentum[i]
            if (m.isFinite()) {
                val ref = if (prevMom.isFinite()) prevMom else 0.0
                momColors[i] = when {
                    m >= 0.0 && m >= ref -> "#00E5FF"
                    m >= 0.0 -> "#2563EB"
                    m < 0.0 && m <= ref -> "#EF4444"
                    else -> "#FACC15"
                }
                prevMom = m
            }
        }

        val squeezeValues = DoubleArray(bars.size) { Double.NaN }
        val squeezeColors = arrayOfNulls<String>(bars.size)
        val squeezeStates = arrayOfNulls<String>(bars.size)
        var consecutiveOn = 0
        var prevSqueezeOn = false
        for (i in bars.indices) {
            if (basis[i].isFinite() && bbSd[i].isFinite() && kcRange[i].isFinite()) {
                val bbUpper = basis[i] + bbMult * bbSd[i]
                val bbLower = basis[i] - bbMult * bbSd[i]
                val kcUpper = basis[i] + kcMult * kcRange[i]
                val kcLower = basis[i] - kcMult * kcRange[i]
                val isSqueezeOn = bbUpper < kcUpper && bbLower > kcLower
                squeezeValues[i] = 0.0
                squeezeColors[i] = if (isSqueezeOn) "#FF3B30" else "#22C55E"
                squeezeStates[i] = when {
                    isSqueezeOn -> {
                        consecutiveOn++
                        "ON ($consecutiveOn)"
                    }
                    prevSqueezeOn -> {
                        consecutiveOn = 0
                        if (momentum[i].isFinite() && momentum[i] < 0.0) "FIRED ▼" else "FIRED ▲"
                    }
                    else -> {
                        consecutiveOn = 0
                        "OFF"
                    }
                }
                prevSqueezeOn = isSqueezeOn
            }
        }

        val series = listOfNotNull(
            buildSeries(bars, styleByKey.getValue("momentum"), momentum, momColors),
            buildSeries(bars, styleByKey.getValue("squeeze"), squeezeValues, squeezeColors, squeezeStates)
        )
        val guides = listOf(StudyHorizontalLine("${instance.instanceId}_zero", 0.0, "0.00", "#78909C88", dashed = true))
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
    }

    private fun computeMacd(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        src: DoubleArray,
        intParams: Map<String, Int>,
        styleByKey: Map<String, StudyPlotStyle>
    ): ComputedStudyOutput {
        val fastPeriod = intParams.getValue("fastPeriod")
        val slowPeriod = intParams.getValue("slowPeriod")
        val signalPeriod = intParams.getValue("signalPeriod")

        val fastEma = emaArray(src, fastPeriod)
        val slowEma = emaArray(src, slowPeriod)
        val macd = DoubleArray(bars.size) { i ->
            if (fastEma[i].isFinite() && slowEma[i].isFinite()) fastEma[i] - slowEma[i] else Double.NaN
        }
        val signal = emaArray(macd, signalPeriod)
        val hist = DoubleArray(bars.size) { i ->
            if (macd[i].isFinite() && signal[i].isFinite()) macd[i] - signal[i] else Double.NaN
        }
        val histColors = Array(bars.size) { i ->
            if (hist[i].isFinite()) {
                if (hist[i] >= 0.0) "#26A69A" else "#EF5350"
            } else {
                null
            }
        }

        val series = listOfNotNull(
            buildSeries(bars, styleByKey.getValue("macd"), macd),
            buildSeries(bars, styleByKey.getValue("signal"), signal),
            buildSeries(bars, styleByKey.getValue("histogram"), hist, histColors)
        )
        val guides = listOf(StudyHorizontalLine("${instance.instanceId}_zero", 0.0, "0", "#78909C"))
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
    }

    private fun computeAdxDmi(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        intParams: Map<String, Int>,
        styleByKey: Map<String, StudyPlotStyle>
    ): ComputedStudyOutput {
        val period = intParams.getValue("period")
        val n = bars.size
        val plusDi = DoubleArray(n) { Double.NaN }
        val minusDi = DoubleArray(n) { Double.NaN }
        val adx = DoubleArray(n) { Double.NaN }

        if (n >= period + 1) {
            val tr = DoubleArray(n) { Double.NaN }
            val plusDm = DoubleArray(n) { Double.NaN }
            val minusDm = DoubleArray(n) { Double.NaN }
            for (i in 1 until n) {
                val upMove = bars[i].high - bars[i - 1].high
                val downMove = bars[i - 1].low - bars[i].low
                plusDm[i] = if (upMove > downMove && upMove > 0.0) upMove else 0.0
                minusDm[i] = if (downMove > upMove && downMove > 0.0) downMove else 0.0
                val hl = bars[i].high - bars[i].low
                val hc = abs(bars[i].high - bars[i - 1].close)
                val lc = abs(bars[i].low - bars[i - 1].close)
                tr[i] = max(hl, max(hc, lc))
            }

            val smoothTr = rmaArray(tr, period)
            val smoothPlusDm = rmaArray(plusDm, period)
            val smoothMinusDm = rmaArray(minusDm, period)
            val dx = DoubleArray(n) { Double.NaN }

            for (i in period until n) {
                val sTr = smoothTr[i]
                val sP = smoothPlusDm[i]
                val sM = smoothMinusDm[i]
                if (sTr.isFinite() && sP.isFinite() && sM.isFinite()) {
                    plusDi[i] = if (sTr <= 0.0) 0.0 else 100.0 * sP / sTr
                    minusDi[i] = if (sTr <= 0.0) 0.0 else 100.0 * sM / sTr
                    val sum = plusDi[i] + minusDi[i]
                    dx[i] = if (sum <= 0.0) 0.0 else 100.0 * abs(plusDi[i] - minusDi[i]) / sum
                }
            }
            val adxRma = rmaArray(dx, period)
            for (i in n.indicesCompat()) {
                adx[i] = adxRma[i]
            }
        }

        val series = listOfNotNull(
            buildSeries(bars, styleByKey.getValue("adx"), adx),
            buildSeries(bars, styleByKey.getValue("plusDi"), plusDi),
            buildSeries(bars, styleByKey.getValue("minusDi"), minusDi)
        )
        val guides = listOf(StudyHorizontalLine("${instance.instanceId}_25", 25.0, "25", "#78909C"))
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, guideLines = guides)
    }

    private fun computeVwapBands(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        doubleParams: Map<String, Double>,
        styleByKey: Map<String, StudyPlotStyle>,
        zoneId: ZoneId
    ): ComputedStudyOutput {
        val band1 = doubleParams.getValue("band1")
        val band2 = doubleParams.getValue("band2")
        val n = bars.size
        val vwap = DoubleArray(n) { Double.NaN }
        val upper1 = DoubleArray(n) { Double.NaN }
        val lower1 = DoubleArray(n) { Double.NaN }
        val upper2 = DoubleArray(n) { Double.NaN }
        val lower2 = DoubleArray(n) { Double.NaN }

        var currentDate: LocalDate? = null
        var cumPv = 0.0
        var cumPv2 = 0.0
        var cumVol = 0.0
        var unweightedSumTp = 0.0
        var unweightedCount = 0

        for (i in bars.indices) {
            val bar = bars[i]
            val barDate = Instant.ofEpochSecond(bar.epochSeconds).atZone(zoneId).toLocalDate()
            if (currentDate != barDate) {
                currentDate = barDate
                cumPv = 0.0
                cumPv2 = 0.0
                cumVol = 0.0
                unweightedSumTp = 0.0
                unweightedCount = 0
            }
            val tp = (bar.high + bar.low + bar.close) / 3.0
            val vol = bar.volume.toDouble()
            cumPv += tp * vol
            cumPv2 += tp * tp * vol
            cumVol += vol
            unweightedSumTp += tp
            unweightedCount++

            val mean: Double
            val sd: Double
            if (cumVol > 0.0) {
                mean = cumPv / cumVol
                val variance = max(0.0, cumPv2 / cumVol - mean * mean)
                sd = sqrt(variance)
            } else {
                mean = unweightedSumTp / unweightedCount
                sd = 0.0
            }

            vwap[i] = mean
            upper1[i] = mean + band1 * sd
            lower1[i] = mean - band1 * sd
            upper2[i] = mean + band2 * sd
            lower2[i] = mean - band2 * sd
        }

        val vwapStyle = styleByKey.getValue("vwap")
        val u1Style = styleByKey.getValue("upper1")
        val l1Style = styleByKey.getValue("lower1")
        val u2Style = styleByKey.getValue("upper2")
        val l2Style = styleByKey.getValue("lower2")

        val series = listOfNotNull(
            buildSeries(bars, vwapStyle, vwap),
            buildSeries(bars, u1Style, upper1),
            buildSeries(bars, l1Style, lower1),
            buildSeries(bars, u2Style, upper2),
            buildSeries(bars, l2Style, lower2)
        )
        val clouds = listOfNotNull(
            buildCloud(
                bars = bars,
                id = "${instance.instanceId}_band1_cloud",
                upperStyle = u1Style,
                lowerStyle = l1Style,
                upperValues = upper1,
                lowerValues = lower1,
                bullishHex = "#80DEEA20",
                bearishHex = "#80DEEA20"
            )
        )
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, clouds = clouds)
    }

    private fun computeOrb(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        intParams: Map<String, Int>,
        styleByKey: Map<String, StudyPlotStyle>,
        zoneId: ZoneId
    ): ComputedStudyOutput {
        val orbMinutes = intParams.getValue("orbMinutes")
        val rthStartTime = LocalTime.of(9, 30)
        val rthEndTime = LocalTime.of(16, 0)

        var latestRthDate: LocalDate? = null
        val zonedBars = bars.map { bar ->
            val zdt = Instant.ofEpochSecond(bar.epochSeconds).atZone(zoneId)
            val lt = zdt.toLocalTime()
            if (!lt.isBefore(rthStartTime) && lt.isBefore(rthEndTime)) {
                val d = zdt.toLocalDate()
                if (latestRthDate == null || d.isAfter(latestRthDate)) {
                    latestRthDate = d
                }
            }
            bar to zdt
        }

        val sessionDate = latestRthDate ?: return ComputedStudyOutput(
            instance.instanceId, instance.type, title, instance.pane
        )
        val orbStartSec = ZonedDateTime.of(sessionDate, rthStartTime, zoneId).toEpochSecond()
        val orbEndSec = orbStartSec + orbMinutes * 60L

        val orbBars = zonedBars.mapNotNull { (bar, _) ->
            if (bar.epochSeconds >= orbStartSec && bar.epochSeconds < orbEndSec) bar else null
        }
        if (orbBars.isEmpty()) {
            return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane)
        }

        val orbHigh = orbBars.maxOf { it.high }
        val orbLow = orbBars.minOf { it.low }

        val highStyle = styleByKey.getValue("orbHigh")
        val lowStyle = styleByKey.getValue("orbLow")
        val priceLines = buildList {
            if (highStyle.visible && orbHigh.isFinite()) {
                add(
                    StudyHorizontalLine(
                        id = "${instance.instanceId}_high",
                        price = orbHigh,
                        label = "ORB High (${orbMinutes}m)",
                        colorHex = highStyle.colorHex,
                        dashed = highStyle.style != StudyLineStyle.SOLID
                    )
                )
            }
            if (lowStyle.visible && orbLow.isFinite()) {
                add(
                    StudyHorizontalLine(
                        id = "${instance.instanceId}_low",
                        price = orbLow,
                        label = "ORB Low (${orbMinutes}m)",
                        colorHex = lowStyle.colorHex,
                        dashed = lowStyle.style != StudyLineStyle.SOLID
                    )
                )
            }
        }
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, priceLines = priceLines)
    }

    private fun computeVolumeProfile(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        intParams: Map<String, Int>,
        styleByKey: Map<String, StudyPlotStyle>
    ): ComputedStudyOutput {
        val numBins = intParams.getValue("numBins")
        val valueAreaPct = intParams.getValue("valueAreaPct")

        val minLow = bars.minOf { it.low }
        val maxHigh = bars.maxOf { it.high }

        val bins: List<VolumeProfileBin>
        val vpocPrice: Double
        val vahPrice: Double
        val valPrice: Double

        if (maxHigh <= minLow) {
            val totalVol = bars.sumOf { it.volume.toDouble() }
            bins = listOf(VolumeProfileBin(minLow, minLow, totalVol))
            vpocPrice = minLow
            vahPrice = minLow
            valPrice = minLow
        } else {
            val binWidth = (maxHigh - minLow) / numBins.toDouble()
            val binVols = DoubleArray(numBins)

            for (bar in bars) {
                val vol = bar.volume.toDouble()
                if (vol <= 0.0) continue
                val barRange = bar.high - bar.low
                if (barRange <= 0.0) {
                    val idx = ((bar.close - minLow) / binWidth).toInt().coerceIn(0, numBins - 1)
                    binVols[idx] += vol
                } else {
                    for (b in 0 until numBins) {
                        val bLow = minLow + b * binWidth
                        val bHigh = if (b == numBins - 1) maxHigh else minLow + (b + 1) * binWidth
                        val overlap = min(bar.high, bHigh) - max(bar.low, bLow)
                        if (overlap > 0.0) {
                            binVols[b] += vol * (overlap / barRange)
                        }
                    }
                }
            }

            bins = (0 until numBins).map { b ->
                val bLow = minLow + b * binWidth
                val bHigh = if (b == numBins - 1) maxHigh else minLow + (b + 1) * binWidth
                VolumeProfileBin(bLow, bHigh, binVols[b])
            }

            val totalVol = binVols.sum()
            if (totalVol <= 0.0) {
                val midIdx = numBins / 2
                vpocPrice = (bins[midIdx].lowPrice + bins[midIdx].highPrice) / 2.0
                vahPrice = bins[midIdx].highPrice
                valPrice = bins[midIdx].lowPrice
            } else {
                var vpocIdx = 0
                for (b in 1 until numBins) {
                    if (binVols[b] > binVols[vpocIdx]) {
                        vpocIdx = b
                    }
                }
                vpocPrice = (bins[vpocIdx].lowPrice + bins[vpocIdx].highPrice) / 2.0

                val targetVol = totalVol * (valueAreaPct / 100.0)
                var lowIdx = vpocIdx
                var highIdx = vpocIdx
                var accVol = binVols[vpocIdx]

                while (accVol < targetVol && (lowIdx > 0 || highIdx < numBins - 1)) {
                    val belowVol = if (lowIdx > 0) binVols[lowIdx - 1] else -1.0
                    val aboveVol = if (highIdx < numBins - 1) binVols[highIdx + 1] else -1.0
                    if (aboveVol >= belowVol && highIdx < numBins - 1) {
                        highIdx++
                        accVol += binVols[highIdx]
                    } else if (lowIdx > 0) {
                        lowIdx--
                        accVol += binVols[lowIdx]
                    } else {
                        break
                    }
                }
                vahPrice = bins[highIdx].highPrice
                valPrice = bins[lowIdx].lowPrice
            }
        }

        val vpocStyle = styleByKey.getValue("vpoc")
        val vahStyle = styleByKey.getValue("vah")
        val valStyle = styleByKey.getValue("val")
        val priceLines = buildList {
            if (vpocStyle.visible && vpocPrice.isFinite()) {
                add(StudyHorizontalLine("${instance.instanceId}_vpoc", vpocPrice, "VPOC", vpocStyle.colorHex, vpocStyle.style != StudyLineStyle.SOLID))
            }
            if (vahStyle.visible && vahPrice.isFinite()) {
                add(StudyHorizontalLine("${instance.instanceId}_vah", vahPrice, "VAH", vahStyle.colorHex, vahStyle.style != StudyLineStyle.SOLID))
            }
            if (valStyle.visible && valPrice.isFinite()) {
                add(StudyHorizontalLine("${instance.instanceId}_val", valPrice, "VAL", valStyle.colorHex, valStyle.style != StudyLineStyle.SOLID))
            }
        }

        return ComputedStudyOutput(
            instanceId = instance.instanceId,
            type = instance.type,
            title = title,
            pane = instance.pane,
            priceLines = priceLines,
            volumeProfile = VolumeProfileOutput(
                bins = bins,
                vpocPrice = vpocPrice,
                vahPrice = vahPrice,
                valPrice = valPrice
            )
        )
    }

    private fun sanitizeBars(bars: List<StudyBarInput>): List<StudyBarInput> {
        if (bars.isEmpty()) return emptyList()
        val dedup = LinkedHashMap<Long, StudyBarInput>(bars.size)
        for (bar in bars) {
            if (!bar.open.isFinite() || !bar.high.isFinite() || !bar.low.isFinite() || !bar.close.isFinite()) {
                continue
            }
            dedup[bar.epochSeconds] = if (bar.volume < 0L) bar.copy(volume = 0L) else bar
        }
        return dedup.values.sortedBy { it.epochSeconds }
    }

    private fun clampIntParams(instance: StudyInstance, meta: StudyMetadata): Map<String, Int> =
        meta.intParams.associate { spec ->
            spec.key to ToSStudyCatalog.resolveIntParam(instance, spec)
        }

    private fun clampDoubleParams(instance: StudyInstance, meta: StudyMetadata): Map<String, Double> =
        meta.doubleParams.associate { spec ->
            spec.key to ToSStudyCatalog.resolveDoubleParam(instance, spec)
        }

    private fun resolvePlotStyles(instance: StudyInstance, meta: StudyMetadata): List<StudyPlotStyle> {
        val overrideByKey = instance.plotStyles.associateBy { it.plotKey }
        return meta.defaultPlotStyles.map { def -> overrideByKey[def.plotKey] ?: def }
    }

    private fun formatTitle(
        meta: StudyMetadata,
        intParams: Map<String, Int>,
        doubleParams: Map<String, Double>
    ): String {
        if (meta.type == StudyType.TTM_SQUEEZE) {
            val length = intParams.getValue("length")
            val bbMult = formatParamDouble(doubleParams.getValue("bbMult"))
            val kcMult = formatParamDouble(doubleParams.getValue("kcMult"))
            return "TTM Squeeze ($length, $bbMult, $kcMult)"
        }
        val parts = mutableListOf<String>()
        for (spec in meta.intParams) {
            parts.add(intParams.getValue(spec.key).toString())
        }
        for (spec in meta.doubleParams) {
            parts.add(doubleParams.getValue(spec.key).toString())
        }
        return if (parts.isEmpty()) meta.shortName else "${meta.shortName}(${parts.joinToString(",")})"
    }

    private fun formatParamDouble(value: Double): String {
        val roundedTenths = (value * 10.0).roundToInt() / 10.0
        return if (abs(value - roundedTenths) < 1e-6) {
            String.format(Locale.US, "%.1f", value)
        } else {
            String.format(Locale.US, "%.2f", value).trimEnd('0').let { s ->
                if (s.endsWith('.')) "${s}0" else s
            }
        }
    }

    private fun extractPriceSource(bars: List<StudyBarInput>, source: StudyPriceSource): DoubleArray =
        DoubleArray(bars.size) { i ->
            val b = bars[i]
            when (source) {
                StudyPriceSource.CLOSE -> b.close
                StudyPriceSource.OPEN -> b.open
                StudyPriceSource.HIGH -> b.high
                StudyPriceSource.LOW -> b.low
                StudyPriceSource.HL2 -> (b.high + b.low) / 2.0
                StudyPriceSource.HLC3 -> (b.high + b.low + b.close) / 3.0
                StudyPriceSource.OHLC4 -> (b.open + b.high + b.low + b.close) / 4.0
            }
        }

    private fun singleLineOutput(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        style: StudyPlotStyle,
        values: DoubleArray,
        pointColors: Array<String?>? = null
    ): ComputedStudyOutput {
        val series = listOfNotNull(buildSeries(bars, style, values, pointColors))
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series)
    }

    private fun channelOutput(
        instance: StudyInstance,
        title: String,
        bars: List<StudyBarInput>,
        styleByKey: Map<String, StudyPlotStyle>,
        upper: DoubleArray,
        mid: DoubleArray,
        lower: DoubleArray,
        bullishHex: String,
        bearishHex: String
    ): ComputedStudyOutput {
        val uStyle = styleByKey.getValue("upper")
        val mStyle = styleByKey.getValue("middle")
        val lStyle = styleByKey.getValue("lower")
        val series = listOfNotNull(
            buildSeries(bars, uStyle, upper),
            buildSeries(bars, mStyle, mid),
            buildSeries(bars, lStyle, lower)
        )
        val clouds = listOfNotNull(
            buildCloud(
                bars = bars,
                id = "${instance.instanceId}_cloud",
                upperStyle = uStyle,
                lowerStyle = lStyle,
                upperValues = upper,
                lowerValues = lower,
                bullishHex = bullishHex,
                bearishHex = bearishHex
            )
        )
        return ComputedStudyOutput(instance.instanceId, instance.type, title, instance.pane, series = series, clouds = clouds)
    }

    private fun buildSeries(
        bars: List<StudyBarInput>,
        style: StudyPlotStyle,
        values: DoubleArray,
        pointColors: Array<String?>? = null,
        pointStateLabels: Array<String?>? = null
    ): StudySeriesOutput? {
        if (!style.visible) return null
        val points = ArrayList<StudyPoint>(bars.size)
        for (i in bars.indices) {
            val v = values[i]
            if (v.isFinite()) {
                points.add(
                    StudyPoint(
                        time = bars[i].epochSeconds,
                        value = v,
                        colorHex = pointColors?.get(i),
                        stateLabel = pointStateLabels?.get(i)
                    )
                )
            }
        }
        return StudySeriesOutput(
            plotKey = style.plotKey,
            label = style.label,
            colorHex = style.colorHex,
            lineWidth = style.lineWidth,
            style = style.style,
            points = points
        )
    }

    private fun buildCloud(
        bars: List<StudyBarInput>,
        id: String,
        upperStyle: StudyPlotStyle,
        lowerStyle: StudyPlotStyle,
        upperValues: DoubleArray,
        lowerValues: DoubleArray,
        bullishHex: String,
        bearishHex: String
    ): StudyCloudOutput? {
        if (!upperStyle.visible || !lowerStyle.visible) return null
        val points = ArrayList<StudyCloudPoint>(bars.size)
        for (i in bars.indices) {
            val u = upperValues[i]
            val l = lowerValues[i]
            if (u.isFinite() && l.isFinite()) {
                points.add(StudyCloudPoint(bars[i].epochSeconds, u, l))
            }
        }
        return StudyCloudOutput(
            id = id,
            upperPlotKey = upperStyle.plotKey,
            lowerPlotKey = lowerStyle.plotKey,
            bullishFillHex = bullishHex,
            bearishFillHex = bearishHex,
            points = points
        )
    }

    private fun guideLine(id: String, price: Double, label: String, colorHex: String): StudyHorizontalLine? =
        if (price.isFinite()) StudyHorizontalLine(id, price, label, colorHex, dashed = true) else null

    private fun eightyTwentyGuides(instanceId: String): List<StudyHorizontalLine> = listOf(
        StudyHorizontalLine("${instanceId}_ob", 80.0, "80", "#EF5350"),
        StudyHorizontalLine("${instanceId}_os", 20.0, "20", "#26A69A")
    )

    // --- Pure-array mathematical primitives ---

    private fun smaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteCount = 0
        var sum = 0.0
        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteCount = 0
                sum = 0.0
                continue
            }
            sum += v
            finiteCount++
            if (finiteCount > period) {
                sum -= values[i - period]
                finiteCount = period
            }
            if (finiteCount == period) {
                out[i] = sum / period
            }
        }
        return out
    }

    private fun emaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val k = 2.0 / (period + 1.0)
        var finiteRun = 0
        var sum = 0.0
        var prevEma = Double.NaN

        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteRun = 0
                sum = 0.0
                prevEma = Double.NaN
                continue
            }
            if (!prevEma.isFinite()) {
                sum += v
                finiteRun++
                if (finiteRun == period) {
                    prevEma = sum / period
                    out[i] = prevEma
                }
            } else {
                val ema = v * k + prevEma * (1.0 - k)
                out[i] = ema
                prevEma = ema
            }
        }
        return out
    }

    private fun rmaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteRun = 0
        var sum = 0.0
        var prevRma = Double.NaN

        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteRun = 0
                sum = 0.0
                prevRma = Double.NaN
                continue
            }
            if (!prevRma.isFinite()) {
                sum += v
                finiteRun++
                if (finiteRun == period) {
                    prevRma = sum / period
                    out[i] = prevRma
                }
            } else {
                val rma = (prevRma * (period - 1) + v) / period
                out[i] = rma
                prevRma = rma
            }
        }
        return out
    }

    private fun wmaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val denom = period * (period + 1) / 2.0
        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                var weightedSum = 0.0
                val start = i - period + 1
                for (j in 0 until period) {
                    weightedSum += (j + 1) * values[start + j]
                }
                out[i] = weightedSum / denom
            }
        }
        return out
    }

    private fun vwmaArray(values: DoubleArray, volumes: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        for (i in period - 1 until n) {
            var pvSum = 0.0
            var vSum = 0.0
            var pSum = 0.0
            var valid = true
            for (j in i - period + 1..i) {
                if (!values[j].isFinite()) {
                    valid = false
                    break
                }
                pvSum += values[j] * volumes[j]
                vSum += volumes[j]
                pSum += values[j]
            }
            if (valid) {
                out[i] = if (vSum > 0.0) pvSum / vSum else pSum / period
            }
        }
        return out
    }

    private fun popStdDevArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val means = smaArray(values, period)
        for (i in period - 1 until n) {
            val mean = means[i]
            if (!mean.isFinite()) continue
            var sqDiffSum = 0.0
            for (j in i - period + 1..i) {
                val d = values[j] - mean
                sqDiffSum += d * d
            }
            out[i] = sqrt(max(0.0, sqDiffSum / period))
        }
        return out
    }

    private fun linRegEndpointArray(values: DoubleArray, period: Int): DoubleArray {
        return linRegWithResidualStdDev(values, period).first
    }

    private fun linRegWithResidualStdDev(values: DoubleArray, period: Int): Pair<DoubleArray, DoubleArray> {
        val n = values.size
        val endpoints = DoubleArray(n) { Double.NaN }
        val residSd = DoubleArray(n) { Double.NaN }
        if (period < 2 || n < period) return endpoints to residSd

        val sumX = period * (period - 1) / 2.0
        val sumX2 = (period - 1) * period * (2 * period - 1) / 6.0
        val denom = period * sumX2 - sumX * sumX
        if (denom <= 0.0) return endpoints to residSd

        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                val start = i - period + 1
                var sumY = 0.0
                var sumXY = 0.0
                for (x in 0 until period) {
                    val y = values[start + x]
                    sumY += y
                    sumXY += x * y
                }
                val slope = (period * sumXY - sumX * sumY) / denom
                val intercept = (sumY - slope * sumX) / period
                endpoints[i] = intercept + slope * (period - 1)

                var sqErr = 0.0
                for (x in 0 until period) {
                    val err = values[start + x] - (intercept + slope * x)
                    sqErr += err * err
                }
                residSd[i] = sqrt(max(0.0, sqErr / period))
            }
        }
        return endpoints to residSd
    }

    private fun rollingMaxArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        for (i in period - 1 until n) {
            var m = Double.NEGATIVE_INFINITY
            for (j in i - period + 1..i) {
                if (values[j] > m) m = values[j]
            }
            if (m.isFinite()) out[i] = m
        }
        return out
    }

    private fun rollingMinArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        for (i in period - 1 until n) {
            var m = Double.POSITIVE_INFINITY
            for (j in i - period + 1..i) {
                if (values[j] < m) m = values[j]
            }
            if (m.isFinite()) out[i] = m
        }
        return out
    }

    private fun midpointArray(highs: DoubleArray, lows: DoubleArray, period: Int): DoubleArray {
        val hh = rollingMaxArray(highs, period)
        val ll = rollingMinArray(lows, period)
        return DoubleArray(highs.size) { i ->
            if (hh[i].isFinite() && ll[i].isFinite()) (hh[i] + ll[i]) / 2.0 else Double.NaN
        }
    }

    private fun wilderAtrArray(bars: List<StudyBarInput>, period: Int): DoubleArray {
        val n = bars.size
        if (n == 0) return DoubleArray(0)
        val tr = DoubleArray(n) { i ->
            if (i == 0) {
                bars[0].high - bars[0].low
            } else {
                val hl = bars[i].high - bars[i].low
                val hc = abs(bars[i].high - bars[i - 1].close)
                val lc = abs(bars[i].low - bars[i - 1].close)
                max(hl, max(hc, lc))
            }
        }
        return rmaArray(tr, period)
    }

    private fun parabolicSarArray(bars: List<StudyBarInput>, step: Double, maxAf: Double): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        if (n < 2) return out

        var isUp = bars[1].close >= bars[0].close
        var sar = if (isUp) bars[0].low else bars[0].high
        var ep = if (isUp) max(bars[0].high, bars[1].high) else min(bars[0].low, bars[1].low)
        var af = min(step, maxAf)
        out[1] = sar

        for (i in 2 until n) {
            var nextSar = sar + af * (ep - sar)
            if (isUp) {
                nextSar = min(nextSar, min(bars[i - 1].low, bars[i - 2].low))
                if (bars[i].low < nextSar) {
                    isUp = false
                    sar = max(ep, bars[i].high)
                    ep = bars[i].low
                    af = min(step, maxAf)
                } else {
                    sar = nextSar
                    if (bars[i].high > ep) {
                        ep = bars[i].high
                        af = min(maxAf, af + step)
                    }
                }
            } else {
                nextSar = max(nextSar, max(bars[i - 1].high, bars[i - 2].high))
                if (bars[i].high > nextSar) {
                    isUp = true
                    sar = min(ep, bars[i].low)
                    ep = bars[i].high
                    af = min(step, maxAf)
                } else {
                    sar = nextSar
                    if (bars[i].low < ep) {
                        ep = bars[i].low
                        af = min(maxAf, af + step)
                    }
                }
            }
            out[i] = sar
        }
        return out
    }

    private fun atrTrailingStopArray(bars: List<StudyBarInput>, atrPeriod: Int, multiplier: Double): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        val atr = wilderAtrArray(bars, atrPeriod)
        var prevStop = Double.NaN

        for (i in 0 until n) {
            if (!atr[i].isFinite()) continue
            val loss = multiplier * atr[i]
            val close = bars[i].close
            val stop = if (!prevStop.isFinite()) {
                val prevClose = if (i > 0) bars[i - 1].close else close
                if (close >= prevClose) close - loss else close + loss
            } else {
                val prevClose = bars[i - 1].close
                when {
                    close > prevStop && prevClose > prevStop -> max(prevStop, close - loss)
                    close < prevStop && prevClose < prevStop -> min(prevStop, close + loss)
                    close > prevStop -> close - loss
                    else -> close + loss
                }
            }
            out[i] = stop
            prevStop = stop
        }
        return out
    }

    private fun supertrendArrays(
        bars: List<StudyBarInput>,
        atrPeriod: Int,
        multiplier: Double
    ): Pair<DoubleArray, Array<String?>> {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        val colors = arrayOfNulls<String>(n)
        val atr = wilderAtrArray(bars, atrPeriod)

        var initialized = false
        var finalUpper = 0.0
        var finalLower = 0.0
        var isUp = true

        for (i in 0 until n) {
            if (!atr[i].isFinite()) continue
            val hl2 = (bars[i].high + bars[i].low) / 2.0
            val basicUpper = hl2 + multiplier * atr[i]
            val basicLower = hl2 - multiplier * atr[i]

            if (!initialized) {
                finalUpper = basicUpper
                finalLower = basicLower
                isUp = bars[i].close >= hl2
                initialized = true
            } else {
                val prevClose = bars[i - 1].close
                finalUpper = if (basicUpper < finalUpper || prevClose > finalUpper) basicUpper else finalUpper
                finalLower = if (basicLower > finalLower || prevClose < finalLower) basicLower else finalLower
                isUp = if (isUp) {
                    bars[i].close >= finalLower
                } else {
                    bars[i].close > finalUpper
                }
            }

            out[i] = if (isUp) finalLower else finalUpper
            colors[i] = if (isUp) "#26A69A" else "#EF5350"
        }
        return out to colors
    }

    private fun rsiArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period < 1 || n < period + 1) return out

        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val diff = values[i] - values[i - 1]
            if (diff > 0.0) gainSum += diff else lossSum -= diff
        }
        var avgGain = gainSum / period
        var avgLoss = lossSum / period
        out[period] = rsiFromAverages(avgGain, avgLoss)

        for (i in period + 1 until n) {
            val diff = values[i] - values[i - 1]
            val gain = if (diff > 0.0) diff else 0.0
            val loss = if (diff < 0.0) -diff else 0.0
            avgGain = (avgGain * (period - 1) + gain) / period
            avgLoss = (avgLoss * (period - 1) + loss) / period
            out[i] = rsiFromAverages(avgGain, avgLoss)
        }
        return out
    }

    private fun rsiFromAverages(avgGain: Double, avgLoss: Double): Double = when {
        avgGain == 0.0 && avgLoss == 0.0 -> 50.0
        avgLoss == 0.0 -> 100.0
        avgGain == 0.0 -> 0.0
        else -> 100.0 - 100.0 / (1.0 + avgGain / avgLoss)
    }

    private fun rawStochasticArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        period: Int
    ): DoubleArray {
        val hh = rollingMaxArray(highs, period)
        val ll = rollingMinArray(lows, period)
        return DoubleArray(closes.size) { i ->
            if (!hh[i].isFinite() || !ll[i].isFinite()) {
                Double.NaN
            } else {
                val range = hh[i] - ll[i]
                if (range <= 0.0) 50.0 else 100.0 * (closes[i] - ll[i]) / range
            }
        }
    }

    private fun stochasticOverSeries(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                var minV = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY
                for (j in i - period + 1..i) {
                    val v = values[j]
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                val range = maxV - minV
                out[i] = if (range <= 0.0) 50.0 else 100.0 * (values[i] - minV) / range
            }
        }
        return out
    }

    private fun cciArray(bars: List<StudyBarInput>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        if (period < 2 || n < period) return out

        val tp = DoubleArray(n) { i -> (bars[i].high + bars[i].low + bars[i].close) / 3.0 }
        val smaTp = smaArray(tp, period)

        for (i in period - 1 until n) {
            val mean = smaTp[i]
            if (!mean.isFinite()) continue
            var devSum = 0.0
            for (j in i - period + 1..i) {
                devSum += abs(tp[j] - mean)
            }
            val meanDev = devSum / period
            out[i] = if (meanDev <= 0.0) 0.0 else (tp[i] - mean) / (0.015 * meanDev)
        }
        return out
    }

    private fun mfiArray(bars: List<StudyBarInput>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        if (period < 1 || n < period + 1) return out

        val tp = DoubleArray(n) { i -> (bars[i].high + bars[i].low + bars[i].close) / 3.0 }
        val posFlow = DoubleArray(n)
        val negFlow = DoubleArray(n)
        for (i in 1 until n) {
            val rmf = tp[i] * bars[i].volume.toDouble()
            if (tp[i] > tp[i - 1]) {
                posFlow[i] = rmf
            } else if (tp[i] < tp[i - 1]) {
                negFlow[i] = rmf
            }
        }

        for (i in period until n) {
            var posSum = 0.0
            var negSum = 0.0
            for (j in i - period + 1..i) {
                posSum += posFlow[j]
                negSum += negFlow[j]
            }
            out[i] = when {
                posSum == 0.0 && negSum == 0.0 -> 50.0
                negSum == 0.0 -> 100.0
                posSum == 0.0 -> 0.0
                else -> 100.0 - 100.0 / (1.0 + posSum / negSum)
            }
        }
        return out
    }

    private fun obvArray(bars: List<StudyBarInput>): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        if (n == 0) return out
        out[0] = 0.0
        for (i in 1 until n) {
            val delta = when {
                bars[i].close > bars[i - 1].close -> bars[i].volume.toDouble()
                bars[i].close < bars[i - 1].close -> -bars[i].volume.toDouble()
                else -> 0.0
            }
            out[i] = out[i - 1] + delta
        }
        return out
    }

    private fun accumDistArray(bars: List<StudyBarInput>): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n)
        var acc = 0.0
        for (i in 0 until n) {
            val b = bars[i]
            val hl = b.high - b.low
            val mfm = if (hl <= 0.0) 0.0 else ((b.close - b.low) - (b.high - b.close)) / hl
            acc += mfm * b.volume.toDouble()
            out[i] = acc
        }
        return out
    }

    private fun cmfArray(bars: List<StudyBarInput>, period: Int): DoubleArray {
        val n = bars.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val mfv = DoubleArray(n) { i ->
            val b = bars[i]
            val hl = b.high - b.low
            val mfm = if (hl <= 0.0) 0.0 else ((b.close - b.low) - (b.high - b.close)) / hl
            mfm * b.volume.toDouble()
        }

        for (i in period - 1 until n) {
            var mfvSum = 0.0
            var volSum = 0.0
            for (j in i - period + 1..i) {
                mfvSum += mfv[j]
                volSum += bars[j].volume.toDouble()
            }
            out[i] = if (volSum <= 0.0) 0.0 else (mfvSum / volSum).coerceIn(-1.0, 1.0)
        }
        return out
    }

    private fun Int.indicesCompat(): IntRange = 0 until this

    companion object {
        private val DEFAULT_ZONE_ID: ZoneId = ZoneId.of("America/New_York")
    }
}
