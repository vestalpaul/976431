package com.schwabquant.app.presentation.market.chart

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartIndicatorBundle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.IndicatorPoint
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCurveStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptOrderSide
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPaintingStrategy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.presentation.theme.AppThemeType
import com.schwabquant.app.presentation.theme.SchwabQuantPalettes
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlin.math.abs
import kotlin.math.round

@OptIn(ExperimentalSerializationApi::class)
internal val ChartBridgeJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    encodeDefaults = true
    explicitNulls = false
}

internal fun roundBridgeDouble(value: Double): Double {
    if (!value.isFinite()) return Double.NaN
    val rounded = if (abs(value) >= 1_000_000_000.0) {
        round(value)
    } else {
        round(value * 10_000.0) / 10_000.0
    }
    return if (rounded == 0.0) 0.0 else rounded
}

enum class RsiPaneMode(val label: String) {
    OFF("RSI Off"),
    RSI_14("RSI(14)"),
    RSI_2("RSI(2)")
}

data class ChartOverlayToggles(
    val ema9: Boolean = true,
    val ema21: Boolean = true,
    val sma50: Boolean = false,
    val sma200: Boolean = false,
    val rma: Boolean = false,
    val vwap: Boolean = true,
    val rsiMode: RsiPaneMode = RsiPaneMode.RSI_14,
    val showAnalyzerZones: Boolean = false,
    val showAnalyzerAvwap: Boolean = false,
    val showAnalyzerLevels: Boolean = false,
    val showChandelierStop: Boolean = false
) {
    val anyAnalyzerOverlayEnabled: Boolean
        get() = showAnalyzerZones || showAnalyzerAvwap || showAnalyzerLevels
}

@Serializable
data class ChartThemePayload(
    val backgroundColor: String,
    val gridColor: String,
    val textColor: String,
    val borderColor: String,
    val upColor: String,
    val downColor: String,
    val accentColor: String
)

@Serializable
data class JsCandleBar(
    val time: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double
)

@Serializable
data class JsVolumeBar(
    val time: Long,
    val value: Double,
    val color: String
)

@Serializable
data class JsLinePoint(
    val time: Long,
    val value: Double
)

@Serializable
data class JsPriceLine(
    val price: Double,
    val color: String,
    val lineWidth: Int = 1,
    val dashed: Boolean = true,
    val title: String
)

@Serializable
data class ChartDataPayload(
    val candles: List<JsCandleBar>,
    val volume: List<JsVolumeBar>,
    val ema9: List<JsLinePoint> = emptyList(),
    val ema21: List<JsLinePoint> = emptyList(),
    val sma50: List<JsLinePoint> = emptyList(),
    val sma200: List<JsLinePoint> = emptyList(),
    val rmaFast: List<JsLinePoint> = emptyList(),
    val rmaSlow: List<JsLinePoint> = emptyList(),
    val vwap: List<JsLinePoint> = emptyList(),
    val rsi: List<JsLinePoint> = emptyList(),
    val rsiMode: String = RsiPaneMode.OFF.name,
    val fitContent: Boolean = true,
    val initialVisibleBars: Int? = null
)

@Serializable
data class JsLiveBarUpdate(
    val candle: JsCandleBar,
    val volume: JsVolumeBar
)

@Serializable
data class CrosshairTelemetry(
    val epochSeconds: Long? = null,
    val open: Double? = null,
    val high: Double? = null,
    val low: Double? = null,
    val close: Double? = null,
    val volume: Long? = null,
    val ema9: Double? = null,
    val ema21: Double? = null,
    val sma50: Double? = null,
    val sma200: Double? = null,
    val rmaFast: Double? = null,
    val rmaSlow: Double? = null,
    val vwap: Double? = null,
    val rsi: Double? = null,
    val active: Boolean = false
)

@Serializable
data class JsStudyPoint(
    val time: Long,
    val value: Double,
    val color: String? = null
)

@Serializable
data class JsStudySeries(
    val id: String,
    val plotKey: String,
    val label: String,
    val color: String,
    val lineWidth: Int = 2,
    val style: String = StudyLineStyle.SOLID.name,
    val points: List<JsStudyPoint>,
    val paintingStrategy: String? = null
)

@Serializable
data class JsChartMarker(
    val time: Long,
    val position: String, // "aboveBar" | "belowBar" | "inBar"
    val shape: String,    // "arrowUp" | "arrowDown" | "circle" | "square"
    val color: String,
    val text: String? = null,
    val size: Int = 1
)

@Serializable
data class JsVerticalLine(
    val time: Long,
    val color: String,
    val label: String? = null,
    val dashed: Boolean = true
)

@Serializable
data class JsBarColorOverride(
    val time: Long,
    val color: String
)

@Serializable
data class JsStudyCloudPoint(
    val time: Long,
    val upper: Double,
    val lower: Double
)

@Serializable
data class JsStudyCloud(
    val id: String,
    val bullishFillColor: String,
    val bearishFillColor: String,
    val points: List<JsStudyCloudPoint>
)

@Serializable
data class JsGuideLine(
    val price: Double,
    val label: String,
    val color: String,
    val dashed: Boolean = true
)

@Serializable
data class JsVolumeProfileBin(
    val lowPrice: Double,
    val highPrice: Double,
    val volume: Double
)

@Serializable
data class JsVolumeProfile(
    val bins: List<JsVolumeProfileBin>,
    val vpocPrice: Double,
    val vahPrice: Double,
    val valPrice: Double
)

@Serializable
data class LowerSubgraphPanePayload(
    val paneId: String,
    val title: String,
    val yAxisFormat: String = "price",
    val series: List<JsStudySeries>,
    val guideLines: List<JsGuideLine> = emptyList(),
    val clouds: List<JsStudyCloud> = emptyList(),
    val markers: List<JsChartMarker> = emptyList(),
    val verticalLines: List<JsVerticalLine> = emptyList()
)

@Serializable
data class JsCustomLabel(
    val text: String,
    val color: String
)

@Serializable
data class ChartStudiesBridgePayload(
    val upperSeries: List<JsStudySeries> = emptyList(),
    val upperClouds: List<JsStudyCloud> = emptyList(),
    val upperPriceLines: List<JsPriceLine> = emptyList(),
    val volumeProfile: JsVolumeProfile? = null,
    val lowerPanes: List<LowerSubgraphPanePayload> = emptyList(),
    val customLabels: List<JsCustomLabel> = emptyList(),
    val upperMarkers: List<JsChartMarker> = emptyList(),
    val upperVerticalLines: List<JsVerticalLine> = emptyList(),
    val barColorOverrides: List<JsBarColorOverride> = emptyList(),
    val backgroundColor: String? = null
)

data class ComputedCustomThinkScriptOutput(
    val studyId: String,
    val studyName: String,
    val result: ThinkScriptEvalResult
)

data class StudiesBridgeBuildResult(
    val payload: ChartStudiesBridgePayload,
    val skippedLowerCustomStudyNames: List<String> = emptyList()
)

object ChartStudiesBridgeMapper {

    const val MAX_LOWER_PANES = 3
    private const val MAX_TOTAL_CUSTOM_LABELS = 12

    fun buildPayload(
        computedStudies: List<ComputedStudyOutput>,
        legacyRsiPoints: List<IndicatorPoint> = emptyList(),
        legacyRsiMode: RsiPaneMode = RsiPaneMode.OFF,
        accentColor: String = "#58A6FF",
        minEpochSeconds: Long? = null
    ): ChartStudiesBridgePayload = buildPayloadWithMeta(
        computedStudies = computedStudies,
        customStudies = emptyList(),
        barTimestamps = emptyList(),
        legacyRsiPoints = legacyRsiPoints,
        legacyRsiMode = legacyRsiMode,
        accentColor = accentColor,
        minEpochSeconds = minEpochSeconds
    ).payload

    fun buildPayloadWithMeta(
        computedStudies: List<ComputedStudyOutput>,
        customStudies: List<ComputedCustomThinkScriptOutput> = emptyList(),
        barTimestamps: List<Long> = emptyList(),
        legacyRsiPoints: List<IndicatorPoint> = emptyList(),
        legacyRsiMode: RsiPaneMode = RsiPaneMode.OFF,
        accentColor: String = "#58A6FF",
        minEpochSeconds: Long? = null
    ): StudiesBridgeBuildResult {
        val upperSeries = mutableListOf<JsStudySeries>()
        val upperClouds = mutableListOf<JsStudyCloud>()
        val upperPriceLines = mutableListOf<JsPriceLine>()
        var volumeProfile: JsVolumeProfile? = null
        val lowerPanes = mutableListOf<LowerSubgraphPanePayload>()
        val customLabels = mutableListOf<JsCustomLabel>()
        val upperMarkers = mutableListOf<JsChartMarker>()
        val upperVerticalLines = mutableListOf<JsVerticalLine>()
        val barColorOverrides = mutableListOf<JsBarColorOverride>()
        var customBgColor: String? = null
        val skippedLowerNames = mutableListOf<String>()

        for (study in computedStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.pane == StudyPane.UPPER) {
                study.series.forEach { s ->
                    val js = s.toJsSeries(study.instanceId, minEpochSeconds)
                    if (js.points.isNotEmpty()) {
                        upperSeries += js
                    }
                }
                study.clouds.forEach { c ->
                    val pts = c.points.mapNotNull { pt ->
                        if ((minEpochSeconds == null || pt.time >= minEpochSeconds) &&
                            pt.upper.isFinite() && pt.lower.isFinite()
                        ) {
                            JsStudyCloudPoint(
                                time = pt.time,
                                upper = roundBridgeDouble(pt.upper),
                                lower = roundBridgeDouble(pt.lower)
                            )
                        } else {
                            null
                        }
                    }
                    if (pts.size >= 2) {
                        upperClouds += JsStudyCloud(
                            id = "${study.instanceId}_${c.id}",
                            bullishFillColor = hexToRgba(c.bullishFillHex, 0.16),
                            bearishFillColor = hexToRgba(c.bearishFillHex, 0.16),
                            points = pts
                        )
                    }
                }
                study.priceLines.forEach { pl ->
                    if (pl.price.isFinite() && pl.price > 0.0) {
                        upperPriceLines += JsPriceLine(
                            price = roundBridgeDouble(pl.price),
                            color = pl.colorHex,
                            lineWidth = 1,
                            dashed = pl.dashed,
                            title = pl.label
                        )
                    }
                }
                if (volumeProfile == null && study.volumeProfile != null && study.volumeProfile.bins.isNotEmpty()) {
                    val vp = study.volumeProfile
                    if (vp.vpocPrice.isFinite() && vp.vahPrice.isFinite() && vp.valPrice.isFinite()) {
                        val validBins = vp.bins.mapNotNull { b ->
                            if (b.lowPrice.isFinite() && b.highPrice.isFinite() && b.volume.isFinite()) {
                                JsVolumeProfileBin(
                                    lowPrice = roundBridgeDouble(b.lowPrice),
                                    highPrice = roundBridgeDouble(b.highPrice),
                                    volume = roundBridgeDouble(b.volume)
                                )
                            } else {
                                null
                            }
                        }
                        if (validBins.isNotEmpty()) {
                            volumeProfile = JsVolumeProfile(
                                bins = validBins,
                                vpocPrice = roundBridgeDouble(vp.vpocPrice),
                                vahPrice = roundBridgeDouble(vp.vahPrice),
                                valPrice = roundBridgeDouble(vp.valPrice)
                            )
                        }
                    }
                }
            } else if (lowerPanes.size < MAX_LOWER_PANES) {
                val paneSeries = study.series.mapNotNull { s ->
                    s.toJsSeries(study.instanceId, minEpochSeconds).takeIf { it.points.isNotEmpty() }
                }
                if (paneSeries.isNotEmpty()) {
                    val meta = ToSStudyCatalog.metadataFor(study.type)
                    lowerPanes += LowerSubgraphPanePayload(
                        paneId = study.instanceId,
                        title = study.title,
                        yAxisFormat = meta.yAxisFormat,
                        series = paneSeries,
                        guideLines = study.guideLines.mapNotNull { gl ->
                            if (gl.price.isFinite()) {
                                JsGuideLine(
                                    price = roundBridgeDouble(gl.price),
                                    label = gl.label,
                                    color = gl.colorHex,
                                    dashed = gl.dashed
                                )
                            } else {
                                null
                            }
                        }
                    )
                }
            }
        }

        for (custom in customStudies) {
            val eval = custom.result
            if (eval.hasErrors || eval.abortedByCancellation) continue
            if ((eval.hideOnDaily || eval.hideOnIntraday) &&
                barTimestamps.isNotEmpty() &&
                eval.plots.isEmpty() &&
                eval.clouds.isEmpty() &&
                eval.labels.isEmpty() &&
                eval.bubbles.isEmpty() &&
                eval.verticalLines.isEmpty() &&
                eval.orderMarkers.isEmpty()
            ) {
                continue
            }

            if (customLabels.size < MAX_TOTAL_CUSTOM_LABELS) {
                for (lbl in eval.labels) {
                    if (customLabels.size >= MAX_TOTAL_CUSTOM_LABELS) break
                    val cleanText = ThinkScriptSanitizer.sanitizeLabelText(lbl.text)
                    if (cleanText.isNotEmpty()) {
                        customLabels += JsCustomLabel(
                            text = cleanText,
                            color = ThinkScriptSanitizer.sanitizeHexColor(lbl.colorHex)
                        )
                    }
                }
            }

            if (barTimestamps.isEmpty()) continue

            if (customBgColor == null && eval.backgroundColorHex != null) {
                customBgColor = ThinkScriptSanitizer.sanitizeHexColor(eval.backgroundColorHex)
            }
            eval.barPriceColorsArgb?.let { argbs ->
                val count = minOf(barTimestamps.size, argbs.size)
                for (i in 0 until count) {
                    val t = barTimestamps[i]
                    if (minEpochSeconds != null && t < minEpochSeconds) continue
                    val argb = argbs[i]
                    if (argb != 0) {
                        barColorOverrides += JsBarColorOverride(time = t, color = ThinkScriptSanitizer.argbToHex(argb))
                    }
                }
            }

            val customClouds = mapCustomClouds(custom.studyId, eval.clouds, barTimestamps, minEpochSeconds)
            val customMarkers = mapCustomOverlaysToMarkers(eval, barTimestamps, minEpochSeconds)
            val customVerticals = mapCustomVerticalLines(eval, barTimestamps, minEpochSeconds)

            if (eval.placement == ThinkScriptPlacement.UPPER) {
                eval.plots.forEachIndexed { plotIdx, plot ->
                    if (plot.isHidden) return@forEachIndexed
                    if (isArrowMarkerStrategy(plot.paintingStrategy)) {
                        upperMarkers += booleanPlotToMarkers(plot, plotIdx, barTimestamps, minEpochSeconds)
                    } else {
                        val js = customPlotToJsSeries(
                            studyId = custom.studyId,
                            plotIndex = plotIdx,
                            plot = plot,
                            barTimestamps = barTimestamps,
                            minEpochSeconds = minEpochSeconds
                        )
                        if (js.points.isNotEmpty()) {
                            upperSeries += js
                        }
                    }
                }
                upperClouds += customClouds
                upperMarkers += customMarkers
                upperVerticalLines += customVerticals
            } else {
                val paneMarkers = mutableListOf<JsChartMarker>()
                val paneSeries = eval.plots.mapIndexedNotNull { plotIdx, plot ->
                    if (plot.isHidden) return@mapIndexedNotNull null
                    if (isArrowMarkerStrategy(plot.paintingStrategy)) {
                        paneMarkers += booleanPlotToMarkers(plot, plotIdx, barTimestamps, minEpochSeconds)
                        null
                    } else {
                        customPlotToJsSeries(
                            studyId = custom.studyId,
                            plotIndex = plotIdx,
                            plot = plot,
                            barTimestamps = barTimestamps,
                            minEpochSeconds = minEpochSeconds
                        ).takeIf { it.points.isNotEmpty() }
                    }
                }
                paneMarkers += customMarkers
                if (paneSeries.isNotEmpty() || paneMarkers.isNotEmpty() || customClouds.isNotEmpty() || customVerticals.isNotEmpty()) {
                    if (lowerPanes.size < MAX_LOWER_PANES) {
                        val safeTitle = ThinkScriptSanitizer.sanitizeDisplayText(
                            custom.studyName,
                            ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                        ).ifBlank { "Custom Script" }
                        val yFmt = if (isDiscreteIntegerSeries(paneSeries)) "integer" else "price"
                        lowerPanes += LowerSubgraphPanePayload(
                            paneId = "custom_${custom.studyId}",
                            title = safeTitle,
                            yAxisFormat = yFmt,
                            series = paneSeries,
                            guideLines = emptyList(),
                            clouds = customClouds,
                            markers = paneMarkers.sortedBy { it.time },
                            verticalLines = customVerticals
                        )
                    } else {
                        skippedLowerNames += ThinkScriptSanitizer.sanitizeDisplayText(
                            custom.studyName,
                            ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                        ).ifBlank { custom.studyId }
                    }
                }
            }
        }

        val hasToSRsi = computedStudies.any {
            !it.intradayOnlySkipped && it.pane == StudyPane.LOWER && it.type == StudyType.RSI
        }
        if (lowerPanes.size < MAX_LOWER_PANES &&
            !hasToSRsi &&
            legacyRsiMode != RsiPaneMode.OFF &&
            legacyRsiPoints.isNotEmpty()
        ) {
            val lowLevel = if (legacyRsiMode == RsiPaneMode.RSI_2) 10.0 else 30.0
            val highLevel = if (legacyRsiMode == RsiPaneMode.RSI_2) 90.0 else 70.0
            val pts = legacyRsiPoints.mapNotNull { pt ->
                if ((minEpochSeconds == null || pt.epochSeconds >= minEpochSeconds) && pt.value.isFinite()) {
                    JsStudyPoint(time = pt.epochSeconds, value = roundBridgeDouble(pt.value))
                } else {
                    null
                }
            }
            if (pts.isNotEmpty()) {
                lowerPanes += LowerSubgraphPanePayload(
                    paneId = "legacy_rsi_${legacyRsiMode.name}",
                    title = legacyRsiMode.label,
                    yAxisFormat = "percent",
                    series = listOf(
                        JsStudySeries(
                            id = "legacy_rsi_line",
                            plotKey = "rsi",
                            label = legacyRsiMode.label,
                            color = accentColor,
                            lineWidth = 2,
                            style = StudyLineStyle.SOLID.name,
                            points = pts
                        )
                    ),
                    guideLines = listOf(
                        JsGuideLine(price = highLevel, label = highLevel.toInt().toString(), color = "#FF525288", dashed = true),
                        JsGuideLine(price = lowLevel, label = lowLevel.toInt().toString(), color = "#00E67688", dashed = true)
                    )
                )
            }
        }

        return StudiesBridgeBuildResult(
            payload = ChartStudiesBridgePayload(
                upperSeries = upperSeries,
                upperClouds = upperClouds,
                upperPriceLines = upperPriceLines,
                volumeProfile = volumeProfile,
                lowerPanes = lowerPanes.take(MAX_LOWER_PANES),
                customLabels = customLabels,
                upperMarkers = upperMarkers.sortedBy { it.time },
                upperVerticalLines = upperVerticalLines.sortedBy { it.time },
                barColorOverrides = barColorOverrides,
                backgroundColor = customBgColor
            ),
            skippedLowerCustomStudyNames = skippedLowerNames
        )
    }

    private fun isArrowMarkerStrategy(ps: ThinkScriptPaintingStrategy): Boolean =
        ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_DOWN ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_DOWN ||
            ps == ThinkScriptPaintingStrategy.ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.ARROW_DOWN ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_POINTS ||
            ps == ThinkScriptPaintingStrategy.VALUES_ABOVE ||
            ps == ThinkScriptPaintingStrategy.VALUES_BELOW

    private fun booleanPlotToMarkers(
        plot: ThinkScriptPlotOutput,
        plotIndex: Int,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsChartMarker> {
        val ps = plot.paintingStrategy
        val isValuesLabel = ps == ThinkScriptPaintingStrategy.VALUES_ABOVE ||
            ps == ThinkScriptPaintingStrategy.VALUES_BELOW
        val isBooleanPoints = ps == ThinkScriptPaintingStrategy.BOOLEAN_POINTS
        val isUp = ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP ||
            ps == ThinkScriptPaintingStrategy.ARROW_UP
        val position = when (ps) {
            ThinkScriptPaintingStrategy.BOOLEAN_POINTS -> "inBar"
            ThinkScriptPaintingStrategy.VALUES_ABOVE -> "aboveBar"
            ThinkScriptPaintingStrategy.VALUES_BELOW -> "belowBar"
            else -> if (isUp) "belowBar" else "aboveBar"
        }
        val shape = when {
            isBooleanPoints || isValuesLabel -> "circle"
            isUp -> "arrowUp"
            else -> "arrowDown"
        }
        val cleanColor = ThinkScriptSanitizer.sanitizeHexColor(
            plot.colorHex,
            ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[plotIndex % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
        )
        val raw = plot.rawValues
        val count = minOf(barTimestamps.size, if (raw.isNotEmpty()) raw.size else plot.values.size)
        val out = ArrayList<JsChartMarker>()
        for (i in 0 until count) {
            val t = barTimestamps[i]
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val v = if (raw.isNotEmpty()) raw[i] else (plot.values[i] ?: Double.NaN)
            if (!v.isFinite()) continue
            if (!isValuesLabel && v == 0.0) continue
            val argb = plot.barColorsArgb?.getOrNull(i) ?: 0
            val ptColor = if (argb != 0) ThinkScriptSanitizer.argbToHex(argb) else cleanColor
            val markerText = if (isValuesLabel) {
                formatMarkerNumericValue(roundBridgeDouble(v))
            } else {
                null
            }
            out += JsChartMarker(
                time = t,
                position = position,
                shape = shape,
                color = ptColor,
                text = markerText,
                size = if (isValuesLabel) 0 else 1
            )
        }
        return out
    }

    private fun formatMarkerNumericValue(value: Double): String {
        if (!value.isFinite()) return ""
        val asLong = value.toLong()
        return if (abs(value) < 1e12 && value == asLong.toDouble()) {
            asLong.toString()
        } else {
            String.format(java.util.Locale.US, "%.2f", value)
        }
    }

    private fun mapCustomClouds(
        studyId: String,
        clouds: List<com.schwabquant.app.core.quant.thinkscript.ThinkScriptCloudOutput>,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsStudyCloud> {
        val out = mutableListOf<JsStudyCloud>()
        clouds.forEachIndexed { cloudIdx, cloud ->
            val count = minOf(barTimestamps.size, cloud.series1.size, cloud.series2.size)
            val pts = ArrayList<JsStudyCloudPoint>(count)
            for (i in 0 until count) {
                val t = barTimestamps[i]
                if (minEpochSeconds != null && t < minEpochSeconds) continue
                val u = cloud.series1[i]
                val l = cloud.series2[i]
                if (u != null && l != null && u.isFinite() && l.isFinite()) {
                    val ru = roundBridgeDouble(u)
                    val rl = roundBridgeDouble(l)
                    if (ru.isFinite() && rl.isFinite()) {
                        pts += JsStudyCloudPoint(time = t, upper = ru, lower = rl)
                    }
                }
            }
            if (pts.size >= 2) {
                out += JsStudyCloud(
                    id = "custom_${studyId}_cloud_$cloudIdx",
                    bullishFillColor = hexToRgba(
                        ThinkScriptSanitizer.sanitizeHexColor(cloud.positiveColorHex, "#22C55E"),
                        0.16
                    ),
                    bearishFillColor = hexToRgba(
                        ThinkScriptSanitizer.sanitizeHexColor(cloud.negativeColorHex, "#EF4444"),
                        0.16
                    ),
                    points = pts
                )
            }
        }
        return out
    }

    private fun mapCustomOverlaysToMarkers(
        eval: ThinkScriptEvalResult,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsChartMarker> {
        val out = mutableListOf<JsChartMarker>()
        for (b in eval.bubbles) {
            val t = barTimestamps.getOrNull(b.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            out += JsChartMarker(
                time = t,
                position = if (b.isUp) "aboveBar" else "belowBar",
                shape = "circle",
                color = ThinkScriptSanitizer.sanitizeHexColor(b.colorHex),
                text = b.text.takeIf { it.isNotBlank() },
                size = 1
            )
        }
        for (om in eval.orderMarkers) {
            val t = barTimestamps.getOrNull(om.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val isBuy = om.side == ThinkScriptOrderSide.BUY_AUTO ||
                om.side == ThinkScriptOrderSide.BUY_TO_OPEN ||
                om.side == ThinkScriptOrderSide.BUY_TO_CLOSE
            out += JsChartMarker(
                time = t,
                position = if (isBuy) "belowBar" else "aboveBar",
                shape = if (isBuy) "arrowUp" else "arrowDown",
                color = ThinkScriptSanitizer.sanitizeHexColor(om.colorHex),
                text = om.label.takeIf { it.isNotBlank() },
                size = 2
            )
        }
        return out
    }

    private fun mapCustomVerticalLines(
        eval: ThinkScriptEvalResult,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsVerticalLine> {
        val out = mutableListOf<JsVerticalLine>()
        for (vl in eval.verticalLines) {
            val t = barTimestamps.getOrNull(vl.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            out += JsVerticalLine(
                time = t,
                color = ThinkScriptSanitizer.sanitizeHexColor(vl.colorHex, "#9CA3AF"),
                label = vl.text.takeIf { it.isNotBlank() },
                dashed = vl.strokeStyle != ThinkScriptCurveStyle.FIRM
            )
        }
        return out
    }

    private fun isDiscreteIntegerSeries(seriesList: List<JsStudySeries>): Boolean {
        if (seriesList.isEmpty()) return false
        var anyPoint = false
        for (s in seriesList) {
            for (pt in s.points) {
                anyPoint = true
                val v = pt.value
                if (!v.isFinite() || v < -100.0 || v > 100.0 || kotlin.math.abs(v - kotlin.math.round(v)) > 1e-6) {
                    return false
                }
            }
        }
        return anyPoint
    }

    private fun customPlotToJsSeries(
        studyId: String,
        plotIndex: Int,
        plot: ThinkScriptPlotOutput,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): JsStudySeries {
        val cleanName = ThinkScriptSanitizer.sanitizePlotName(plot.name).ifBlank { "plot_$plotIndex" }
        val cleanColor = ThinkScriptSanitizer.sanitizeHexColor(
            plot.colorHex,
            ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[plotIndex % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
        )
        val mappedStyle = when (plot.style) {
            ThinkScriptPlotStyle.LINE -> StudyLineStyle.SOLID.name
            ThinkScriptPlotStyle.DASHED -> StudyLineStyle.DASHED.name
            ThinkScriptPlotStyle.HISTOGRAM -> StudyLineStyle.HISTOGRAM.name
            ThinkScriptPlotStyle.POINTS -> StudyLineStyle.DOTS.name
        }
        val rawArr = plot.rawValues
        val useRaw = rawArr.isNotEmpty()
        val valCount = if (useRaw) rawArr.size else plot.values.size
        val count = minOf(barTimestamps.size, valCount)
        val barColors = plot.barColorsArgb
        val pts = ArrayList<JsStudyPoint>(count)
        for (i in 0 until count) {
            val t = barTimestamps[i]
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val v = if (useRaw) rawArr[i] else (plot.values[i] ?: Double.NaN)
            if (v.isFinite()) {
                val rv = roundBridgeDouble(v)
                if (rv.isFinite()) {
                    val argb = barColors?.getOrNull(i) ?: 0
                    val ptColor = if (argb != 0) {
                        val hex = ThinkScriptSanitizer.argbToHex(argb)
                        if (hex == cleanColor) null else hex
                    } else {
                        null
                    }
                    pts += JsStudyPoint(time = t, value = rv, color = ptColor)
                }
            }
        }
        val strategyName = if (plot.paintingStrategy != ThinkScriptPaintingStrategy.LINE) {
            plot.paintingStrategy.name
        } else {
            null
        }
        return JsStudySeries(
            id = "custom_${studyId}_${plotIndex}_${cleanName}",
            plotKey = cleanName,
            label = cleanName,
            color = cleanColor,
            lineWidth = plot.lineWidth.coerceIn(1, 5),
            style = mappedStyle,
            points = pts,
            paintingStrategy = strategyName
        )
    }

    private fun StudySeriesOutput.toJsSeries(
        instanceId: String,
        minEpochSeconds: Long? = null
    ): JsStudySeries = JsStudySeries(
        id = "${instanceId}_${plotKey}",
        plotKey = plotKey,
        label = label,
        color = colorHex,
        lineWidth = lineWidth.coerceIn(1, 4),
        style = style.name,
        points = points.mapNotNull { pt ->
            if ((minEpochSeconds == null || pt.time >= minEpochSeconds) && pt.value.isFinite()) {
                JsStudyPoint(time = pt.time, value = roundBridgeDouble(pt.value), color = pt.colorHex)
            } else {
                null
            }
        }
    )

    private fun hexToRgba(hex: String, alpha: Double): String {
        val clean = hex.trim().removePrefix("#")
        val rgb = when (clean.length) {
            6 -> clean
            8 -> clean.substring(0, 6)
            else -> return "rgba(56, 189, 248, $alpha)"
        }
        val r = rgb.substring(0, 2).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        val g = rgb.substring(2, 4).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        val b = rgb.substring(4, 6).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        return "rgba($r, $g, $b, $alpha)"
    }
}

object ChartThemeMapper {

    fun fromAppTheme(themeType: AppThemeType): ChartThemePayload {
        val scheme = SchwabQuantPalettes.colorSchemeFor(themeType)
        val ext = SchwabQuantPalettes.extendedColorsFor(themeType)
        return ChartThemePayload(
            backgroundColor = scheme.background.toHexRgb(),
            gridColor = scheme.surfaceVariant.toHexRgb(),
            textColor = scheme.onSurfaceVariant.toHexRgb(),
            borderColor = ext.borderSubtle.toHexRgb(),
            upColor = ext.profit.toHexRgb(),
            downColor = ext.loss.toHexRgb(),
            accentColor = scheme.primary.toHexRgb()
        )
    }

    fun buildChartPayload(
        candles: List<ChartCandle>,
        indicators: ChartIndicatorBundle,
        toggles: ChartOverlayToggles,
        theme: ChartThemePayload,
        fitContent: Boolean,
        initialVisibleBars: Int? = null,
        minEpochSeconds: Long? = null
    ): ChartDataPayload {
        val upVol = theme.upColor + "66"
        val downVol = theme.downColor + "66"
        val jsCandles = candles.mapNotNull { bar ->
            if (bar.open.isFinite() && bar.high.isFinite() && bar.low.isFinite() && bar.close.isFinite()) {
                JsCandleBar(
                    time = bar.epochSeconds,
                    open = roundBridgeDouble(bar.open),
                    high = roundBridgeDouble(bar.high),
                    low = roundBridgeDouble(bar.low),
                    close = roundBridgeDouble(bar.close)
                )
            } else {
                null
            }
        }
        val jsVolume = candles.mapNotNull { bar ->
            if (bar.open.isFinite() && bar.close.isFinite()) {
                JsVolumeBar(
                    time = bar.epochSeconds,
                    value = bar.volume.coerceAtLeast(0L).toDouble(),
                    color = if (bar.close >= bar.open) upVol else downVol
                )
            } else {
                null
            }
        }
        val rsiPoints = when (toggles.rsiMode) {
            RsiPaneMode.OFF -> emptyList()
            RsiPaneMode.RSI_14 -> indicators.rsi14.toJsPoints(minEpochSeconds)
            RsiPaneMode.RSI_2 -> indicators.rsi2.toJsPoints(minEpochSeconds)
        }
        return ChartDataPayload(
            candles = jsCandles,
            volume = jsVolume,
            ema9 = if (toggles.ema9) indicators.ema9.toJsPoints(minEpochSeconds) else emptyList(),
            ema21 = if (toggles.ema21) indicators.ema21.toJsPoints(minEpochSeconds) else emptyList(),
            sma50 = if (toggles.sma50) indicators.sma50.toJsPoints(minEpochSeconds) else emptyList(),
            sma200 = if (toggles.sma200) indicators.sma200.toJsPoints(minEpochSeconds) else emptyList(),
            rmaFast = if (toggles.rma) indicators.rmaFast9.toJsPoints(minEpochSeconds) else emptyList(),
            rmaSlow = if (toggles.rma) indicators.rmaSlow21.toJsPoints(minEpochSeconds) else emptyList(),
            vwap = if (toggles.vwap) indicators.sessionVwap.toJsPoints(minEpochSeconds) else emptyList(),
            rsi = rsiPoints,
            rsiMode = toggles.rsiMode.name,
            fitContent = fitContent,
            initialVisibleBars = initialVisibleBars
        )
    }

    fun buildLiveBarUpdate(
        candle: ChartCandle,
        theme: ChartThemePayload
    ): JsLiveBarUpdate? {
        if (!candle.open.isFinite() || !candle.high.isFinite() || !candle.low.isFinite() || !candle.close.isFinite()) {
            return null
        }
        val open = roundBridgeDouble(candle.open)
        val high = roundBridgeDouble(candle.high)
        val low = roundBridgeDouble(candle.low)
        val close = roundBridgeDouble(candle.close)
        if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) {
            return null
        }
        val color = if (candle.close >= candle.open) theme.upColor + "66" else theme.downColor + "66"
        return JsLiveBarUpdate(
            candle = JsCandleBar(
                time = candle.epochSeconds,
                open = open,
                high = high,
                low = low,
                close = close
            ),
            volume = JsVolumeBar(
                time = candle.epochSeconds,
                value = candle.volume.coerceAtLeast(0L).toDouble(),
                color = color
            )
        )
    }

    private fun List<IndicatorPoint>.toJsPoints(minEpochSeconds: Long? = null): List<JsLinePoint> =
        mapNotNull { pt ->
            if ((minEpochSeconds == null || pt.epochSeconds >= minEpochSeconds) && pt.value.isFinite()) {
                JsLinePoint(time = pt.epochSeconds, value = roundBridgeDouble(pt.value))
            } else {
                null
            }
        }

    fun Color.toHexRgb(): String =
        String.format("#%06X", 0xFFFFFF and toArgb())
}

object ChartBridgePayloadBuilder {

    const val MAX_BRIDGE_PAYLOAD_CHARS = 3_000_000

    data class SerializedChartDataResult(
        val json: String,
        val minEpochSeconds: Long?
    )

    fun maxBridgeBarsFor(timeframe: ChartTimeframe): Int? = when (timeframe) {
        ChartTimeframe.M1 -> 2_500
        ChartTimeframe.M5 -> 3_000
        ChartTimeframe.M15,
        ChartTimeframe.M30,
        ChartTimeframe.H1 -> 3_500
        ChartTimeframe.D1,
        ChartTimeframe.W1,
        ChartTimeframe.MO1 -> null
    }

    fun resolveEffectiveCanvasToggles(
        toggles: ChartOverlayToggles,
        computedStudies: List<ComputedStudyOutput>
    ): ChartOverlayToggles {
        val activeUpperTypes = computedStudies
            .filter { !it.intradayOnlySkipped && it.pane == StudyPane.UPPER }
            .mapTo(HashSet()) { it.type }
        return toggles.copy(
            ema9 = toggles.ema9 && StudyType.EMA !in activeUpperTypes,
            ema21 = toggles.ema21 && StudyType.EMA !in activeUpperTypes,
            sma50 = toggles.sma50 && StudyType.SMA !in activeUpperTypes,
            sma200 = toggles.sma200 && StudyType.SMA !in activeUpperTypes,
            rma = toggles.rma && StudyType.RMA !in activeUpperTypes,
            vwap = toggles.vwap && StudyType.VWAP_BANDS !in activeUpperTypes
        )
    }

    fun buildSerializedChartData(
        candles: List<ChartCandle>,
        indicators: ChartIndicatorBundle,
        toggles: ChartOverlayToggles,
        computedStudies: List<ComputedStudyOutput>,
        timeframe: ChartTimeframe,
        theme: ChartThemePayload,
        fitContent: Boolean,
        initialVisibleBars: Int?
    ): SerializedChartDataResult {
        val maxBars = maxBridgeBarsFor(timeframe)
        var visibleCandles = if (maxBars != null && candles.size > maxBars) {
            candles.takeLast(maxBars)
        } else {
            candles
        }
        val effectiveToggles = resolveEffectiveCanvasToggles(toggles, computedStudies)
        var minEpoch = visibleCandles.firstOrNull()?.epochSeconds
        var payload = ChartThemeMapper.buildChartPayload(
            candles = visibleCandles,
            indicators = indicators,
            toggles = effectiveToggles,
            theme = theme,
            fitContent = fitContent,
            initialVisibleBars = initialVisibleBars,
            minEpochSeconds = minEpoch
        )
        var json = ChartBridgeJson.encodeToString(ChartDataPayload.serializer(), payload)
        var guard = 0
        while (json.length > MAX_BRIDGE_PAYLOAD_CHARS && visibleCandles.size > 250 && guard < 24) {
            val nextSize = (visibleCandles.size * 3) / 4
            visibleCandles = visibleCandles.takeLast(nextSize.coerceAtLeast(250))
            minEpoch = visibleCandles.firstOrNull()?.epochSeconds
            payload = ChartThemeMapper.buildChartPayload(
                candles = visibleCandles,
                indicators = indicators,
                toggles = effectiveToggles,
                theme = theme,
                fitContent = fitContent,
                initialVisibleBars = initialVisibleBars,
                minEpochSeconds = minEpoch
            )
            json = ChartBridgeJson.encodeToString(ChartDataPayload.serializer(), payload)
            guard++
        }
        return SerializedChartDataResult(json = json, minEpochSeconds = minEpoch)
    }

    data class SerializedStudiesResult(
        val json: String,
        val skippedLowerCustomStudyNames: List<String> = emptyList()
    )

    fun buildSerializedStudies(
        computedStudies: List<ComputedStudyOutput>,
        indicators: ChartIndicatorBundle,
        rsiMode: RsiPaneMode,
        accentColor: String,
        timeframe: ChartTimeframe,
        minEpochSeconds: Long?
    ): String = buildSerializedStudiesWithMeta(
        computedStudies = computedStudies,
        customStudies = emptyList(),
        barTimestamps = emptyList(),
        indicators = indicators,
        rsiMode = rsiMode,
        accentColor = accentColor,
        timeframe = timeframe,
        minEpochSeconds = minEpochSeconds
    ).json

    fun buildSerializedStudiesWithMeta(
        computedStudies: List<ComputedStudyOutput>,
        customStudies: List<ComputedCustomThinkScriptOutput>,
        barTimestamps: List<Long>,
        indicators: ChartIndicatorBundle,
        rsiMode: RsiPaneMode,
        accentColor: String,
        timeframe: ChartTimeframe,
        minEpochSeconds: Long?
    ): SerializedStudiesResult {
        val legacyRsiPts = when (rsiMode) {
            RsiPaneMode.OFF -> emptyList()
            RsiPaneMode.RSI_14 -> indicators.rsi14
            RsiPaneMode.RSI_2 -> indicators.rsi2
        }
        val buildResult = ChartStudiesBridgeMapper.buildPayloadWithMeta(
            computedStudies = computedStudies,
            customStudies = customStudies,
            barTimestamps = barTimestamps,
            legacyRsiPoints = legacyRsiPts,
            legacyRsiMode = rsiMode,
            accentColor = accentColor,
            minEpochSeconds = minEpochSeconds
        )
        var payload = buildResult.payload
        var json = ChartBridgeJson.encodeToString(ChartStudiesBridgePayload.serializer(), payload)
        var guard = 0
        while (json.length > MAX_BRIDGE_PAYLOAD_CHARS && guard < 24) {
            val nextPayload = trimOldestStudyPoints(payload)
            if (nextPayload == payload) break
            val nextJson = ChartBridgeJson.encodeToString(ChartStudiesBridgePayload.serializer(), nextPayload)
            if (nextJson.length >= json.length) break
            payload = nextPayload
            json = nextJson
            guard++
        }
        return SerializedStudiesResult(
            json = json,
            skippedLowerCustomStudyNames = buildResult.skippedLowerCustomStudyNames
        )
    }

    fun serializeAnalyzerOverlays(payload: AnalyzerChartOverlaysPayload?): String? =
        payload?.let { ChartBridgeJson.encodeToString(AnalyzerChartOverlaysPayload.serializer(), it) }

    fun serializePriceLines(lines: List<JsPriceLine>): String =
        ChartBridgeJson.encodeToString(ListSerializer(JsPriceLine.serializer()), lines)

    private fun trimOldestStudyPoints(payload: ChartStudiesBridgePayload): ChartStudiesBridgePayload =
        payload.copy(
            upperSeries = payload.upperSeries.map { s -> s.copy(points = trimListHead(s.points)) },
            upperClouds = payload.upperClouds.map { c -> c.copy(points = trimListHead(c.points, minKeep = 2)) },
            upperMarkers = trimListHead(payload.upperMarkers, minKeep = 32),
            upperVerticalLines = trimListHead(payload.upperVerticalLines, minKeep = 16),
            barColorOverrides = trimListHead(payload.barColorOverrides, minKeep = 64),
            lowerPanes = payload.lowerPanes.map { pane ->
                pane.copy(
                    series = pane.series.map { s -> s.copy(points = trimListHead(s.points)) },
                    clouds = pane.clouds.map { c -> c.copy(points = trimListHead(c.points, minKeep = 2)) },
                    markers = trimListHead(pane.markers, minKeep = 32),
                    verticalLines = trimListHead(pane.verticalLines, minKeep = 16)
                )
            }
        )

    private fun <T> trimListHead(list: List<T>, minKeep: Int = 64): List<T> {
        if (list.size <= minKeep) return list
        val nextCount = ((list.size * 3) / 4).coerceAtLeast(minKeep)
        return list.takeLast(nextCount)
    }
}

fun buildChandelierStopPriceLine(
    activeStop: Double?,
    enabled: Boolean
): JsPriceLine? {
    if (!enabled || activeStop == null || !activeStop.isFinite() || activeStop <= 0.0) {
        return null
    }
    val rounded = roundBridgeDouble(activeStop)
    if (!rounded.isFinite() || rounded <= 0.0) return null
    return JsPriceLine(
        price = rounded,
        color = "#F59E0B",
        lineWidth = 2,
        dashed = true,
        title = "CHANDELIER STOP"
    )
}

fun resolveEffectiveBasePriceLines(
    baseLines: List<JsPriceLine>,
    analyzerOverlays: AnalyzerChartOverlaysPayload?,
    chandelierStopLine: JsPriceLine? = null
): List<JsPriceLine> {
    val hasAnalyzerPositionCost = analyzerOverlays?.keyLevels?.any {
        it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST
    } == true
    val filteredBase = if (hasAnalyzerPositionCost) {
        baseLines.filterNot { it.title == "AVG" }
    } else {
        baseLines
    }
    return if (chandelierStopLine != null &&
        chandelierStopLine.price.isFinite() &&
        chandelierStopLine.price > 0.0
    ) {
        filteredBase + chandelierStopLine
    } else {
        filteredBase
    }
}
