package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.studies.QuickToggleRsiMode
import com.schwabquant.app.core.quant.studies.QuickToggleStudiesConfig
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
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

fun RsiPaneMode.toQuickToggleRsiMode(): QuickToggleRsiMode = when (this) {
    RsiPaneMode.OFF -> QuickToggleRsiMode.OFF
    RsiPaneMode.RSI_14 -> QuickToggleRsiMode.RSI_14
    RsiPaneMode.RSI_2 -> QuickToggleRsiMode.RSI_2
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

fun ChartOverlayToggles.toQuickToggleConfig(accentColorHex: String): QuickToggleStudiesConfig =
    QuickToggleStudiesConfig(
        ema9 = ema9,
        ema21 = ema21,
        sma50 = sma50,
        sma200 = sma200,
        rma = rma,
        vwap = vwap,
        rsiMode = rsiMode.toQuickToggleRsiMode(),
        rsiAccentColorHex = accentColorHex
    )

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

data class StudiesBridgeBuildResult(
    val payload: ChartStudiesBridgePayload,
    val skippedLowerCustomStudyNames: List<String> = emptyList()
)

data class ChartLegendItem(
    val key: String,
    val label: String,
    val formattedValue: String,
    val colorHex: String
)

data class ChartLegendSnapshot(
    val timestampLabel: String?,
    val isHovering: Boolean,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val close: Double?,
    val volume: Long?,
    val items: List<ChartLegendItem>
)

data class ChandelierTelemetryUiModel(
    val side: PositionSide,
    val anchorMode: ChandelierAnchorMode,
    val phase: ChandelierPhase,
    val activeStop: Double,
    val entryReferencePrice: Double,
    val initialStop: Double,
    val peakR: Double,
    val activeK: Double,
    val atr: Double?,
    val atrReady: Boolean,
    val atrPeriod: Int,
    val stopDistancePct: Double?,
    val isPositionAnchored: Boolean,
    val triggered: Boolean
)
