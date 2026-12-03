package com.schwabquant.app.core.quant.analyzer

import kotlinx.serialization.Serializable

/**
 * Horizontal support/resistance or squeeze zone overlay payload for the chart WebView bridge.
 */
@Serializable
data class ChartZoneBandOverlay(
    val id: String,
    val lowPrice: Double,
    val highPrice: Double,
    val isResistance: Boolean,
    val isFormerPolarityFlip: Boolean,
    val isSqueezeBand: Boolean,
    val label: String
)

/**
 * Single settled daily point along an anchored VWAP curve.
 */
@Serializable
data class ChartAvwapPoint(
    val isoDate: String,
    val epochSeconds: Long,
    val value: Double
)

/**
 * Full anchored VWAP time-series overlay for daily/weekly chart timeframes.
 */
@Serializable
data class ChartAvwapCurveOverlay(
    val anchorType: String,
    val anchorDate: String,
    val latestValue: Double,
    val label: String,
    val points: List<ChartAvwapPoint>
)

/**
 * Horizontal reference/invalidation line overlay (`WRONG_IF`, `POSITION_COST`, `AVWAP_REF`).
 */
@Serializable
data class ChartKeyLevelLine(
    val id: String,
    val price: Double,
    val label: String,
    val style: String
)

/**
 * Converging upper/lower trendline endpoints for an active narrowing-range squeeze.
 */
@Serializable
data class ChartSqueezeLinesOverlay(
    val startDate: String,
    val startEpochSeconds: Long,
    val endDate: String,
    val endEpochSeconds: Long,
    val upperStart: Double,
    val upperNow: Double,
    val lowerStart: Double,
    val lowerNow: Double
)

/**
 * Complete serialized chart overlay bundle derived from a [com.schwabquant.app.domain.model.StockAnalyzerReport].
 */
@Serializable
data class AnalyzerChartOverlaysPayload(
    val symbol: String,
    val isIntradayTimeframe: Boolean,
    val zones: List<ChartZoneBandOverlay>,
    val avwapCurves: List<ChartAvwapCurveOverlay>,
    val keyLevels: List<ChartKeyLevelLine>,
    val squeezeLines: ChartSqueezeLinesOverlay?
)
