package com.schwabquant.app.presentation.market.chart

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartIndicatorBundle
import com.schwabquant.app.core.quant.IndicatorPoint
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.presentation.theme.AppThemeType
import com.schwabquant.app.presentation.theme.SchwabQuantPalettes
import kotlinx.serialization.Serializable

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
    val showAnalyzerLevels: Boolean = false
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
    val points: List<JsStudyPoint>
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
    val guideLines: List<JsGuideLine> = emptyList()
)

@Serializable
data class ChartStudiesBridgePayload(
    val upperSeries: List<JsStudySeries> = emptyList(),
    val upperClouds: List<JsStudyCloud> = emptyList(),
    val upperPriceLines: List<JsPriceLine> = emptyList(),
    val volumeProfile: JsVolumeProfile? = null,
    val lowerPanes: List<LowerSubgraphPanePayload> = emptyList()
)

object ChartStudiesBridgeMapper {

    const val MAX_LOWER_PANES = 3

    fun buildPayload(
        computedStudies: List<ComputedStudyOutput>,
        legacyRsiPoints: List<IndicatorPoint> = emptyList(),
        legacyRsiMode: RsiPaneMode = RsiPaneMode.OFF,
        accentColor: String = "#58A6FF"
    ): ChartStudiesBridgePayload {
        val upperSeries = mutableListOf<JsStudySeries>()
        val upperClouds = mutableListOf<JsStudyCloud>()
        val upperPriceLines = mutableListOf<JsPriceLine>()
        var volumeProfile: JsVolumeProfile? = null
        val lowerPanes = mutableListOf<LowerSubgraphPanePayload>()

        for (study in computedStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.pane == StudyPane.UPPER) {
                study.series.forEach { s ->
                    val js = s.toJsSeries(study.instanceId)
                    if (js.points.isNotEmpty()) {
                        upperSeries += js
                    }
                }
                study.clouds.forEach { c ->
                    val pts = c.points.mapNotNull { pt ->
                        if (pt.upper.isFinite() && pt.lower.isFinite()) {
                            JsStudyCloudPoint(time = pt.time, upper = pt.upper, lower = pt.lower)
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
                            price = pl.price,
                            color = pl.colorHex,
                            lineWidth = 1,
                            dashed = pl.dashed,
                            title = pl.label
                        )
                    }
                }
                if (volumeProfile == null && study.volumeProfile != null && study.volumeProfile.bins.isNotEmpty()) {
                    val vp = study.volumeProfile
                    volumeProfile = JsVolumeProfile(
                        bins = vp.bins.map { b ->
                            JsVolumeProfileBin(
                                lowPrice = b.lowPrice,
                                highPrice = b.highPrice,
                                volume = b.volume
                            )
                        },
                        vpocPrice = vp.vpocPrice,
                        vahPrice = vp.vahPrice,
                        valPrice = vp.valPrice
                    )
                }
            } else if (lowerPanes.size < MAX_LOWER_PANES) {
                val paneSeries = study.series.mapNotNull { s ->
                    s.toJsSeries(study.instanceId).takeIf { it.points.isNotEmpty() }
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
                                    price = gl.price,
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
                        points = legacyRsiPoints.mapNotNull { pt ->
                            if (pt.value.isFinite()) JsStudyPoint(time = pt.epochSeconds, value = pt.value) else null
                        }
                    )
                ),
                guideLines = listOf(
                    JsGuideLine(price = highLevel, label = highLevel.toInt().toString(), color = "#FF525288", dashed = true),
                    JsGuideLine(price = lowLevel, label = lowLevel.toInt().toString(), color = "#00E67688", dashed = true)
                )
            )
        }

        return ChartStudiesBridgePayload(
            upperSeries = upperSeries,
            upperClouds = upperClouds,
            upperPriceLines = upperPriceLines,
            volumeProfile = volumeProfile,
            lowerPanes = lowerPanes.take(MAX_LOWER_PANES)
        )
    }

    private fun StudySeriesOutput.toJsSeries(instanceId: String): JsStudySeries = JsStudySeries(
        id = "${instanceId}_${plotKey}",
        plotKey = plotKey,
        label = label,
        color = colorHex,
        lineWidth = lineWidth.coerceIn(1, 4),
        style = style.name,
        points = points.mapNotNull { pt ->
            if (pt.value.isFinite()) {
                JsStudyPoint(time = pt.time, value = pt.value, color = pt.colorHex)
            } else {
                null
            }
        }
    )

    private fun hexToRgba(hex: String, alpha: Double): String {
        val clean = hex.trim().removePrefix("#")
        val rgb = when (clean.length) {
            6 -> clean
            8 -> clean.substring(2)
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
        initialVisibleBars: Int? = null
    ): ChartDataPayload {
        val upVol = theme.upColor + "66"
        val downVol = theme.downColor + "66"
        val jsCandles = candles.map { bar ->
            JsCandleBar(
                time = bar.epochSeconds,
                open = bar.open,
                high = bar.high,
                low = bar.low,
                close = bar.close
            )
        }
        val jsVolume = candles.map { bar ->
            JsVolumeBar(
                time = bar.epochSeconds,
                value = bar.volume.toDouble(),
                color = if (bar.close >= bar.open) upVol else downVol
            )
        }
        val rsiPoints = when (toggles.rsiMode) {
            RsiPaneMode.OFF -> emptyList()
            RsiPaneMode.RSI_14 -> indicators.rsi14.toJsPoints()
            RsiPaneMode.RSI_2 -> indicators.rsi2.toJsPoints()
        }
        return ChartDataPayload(
            candles = jsCandles,
            volume = jsVolume,
            ema9 = if (toggles.ema9) indicators.ema9.toJsPoints() else emptyList(),
            ema21 = if (toggles.ema21) indicators.ema21.toJsPoints() else emptyList(),
            sma50 = if (toggles.sma50) indicators.sma50.toJsPoints() else emptyList(),
            sma200 = if (toggles.sma200) indicators.sma200.toJsPoints() else emptyList(),
            rmaFast = if (toggles.rma) indicators.rmaFast9.toJsPoints() else emptyList(),
            rmaSlow = if (toggles.rma) indicators.rmaSlow21.toJsPoints() else emptyList(),
            vwap = if (toggles.vwap) indicators.sessionVwap.toJsPoints() else emptyList(),
            rsi = rsiPoints,
            rsiMode = toggles.rsiMode.name,
            fitContent = fitContent,
            initialVisibleBars = initialVisibleBars
        )
    }

    fun buildLiveBarUpdate(
        candle: ChartCandle,
        theme: ChartThemePayload
    ): JsLiveBarUpdate {
        val color = if (candle.close >= candle.open) theme.upColor + "66" else theme.downColor + "66"
        return JsLiveBarUpdate(
            candle = JsCandleBar(
                time = candle.epochSeconds,
                open = candle.open,
                high = candle.high,
                low = candle.low,
                close = candle.close
            ),
            volume = JsVolumeBar(
                time = candle.epochSeconds,
                value = candle.volume.toDouble(),
                color = color
            )
        )
    }

    private fun List<IndicatorPoint>.toJsPoints(): List<JsLinePoint> =
        map { JsLinePoint(time = it.epochSeconds, value = it.value) }

    fun Color.toHexRgb(): String =
        String.format("#%06X", 0xFFFFFF and toArgb())
}

fun resolveEffectiveBasePriceLines(
    baseLines: List<JsPriceLine>,
    analyzerOverlays: AnalyzerChartOverlaysPayload?
): List<JsPriceLine> {
    val hasAnalyzerPositionCost = analyzerOverlays?.keyLevels?.any {
        it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST
    } == true
    if (!hasAnalyzerPositionCost) return baseLines
    return baseLines.filterNot { it.title == "AVG" }
}
