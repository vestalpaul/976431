package com.schwabquant.app.presentation.market.chart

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

data class ChartLegendInput(
    val isHovering: Boolean,
    val timestampLabel: String?,
    val open: Double?,
    val high: Double?,
    val low: Double?,
    val close: Double?,
    val volume: Long?,
    val showEma9: Boolean,
    val ema9: Double?,
    val showEma21: Boolean,
    val ema21: Double?,
    val showSma50: Boolean,
    val sma50: Double?,
    val showSma200: Boolean,
    val sma200: Double?,
    val showRma: Boolean,
    val rmaFast: Double?,
    val rmaSlow: Double?,
    val showVwap: Boolean,
    val isIntradayTimeframe: Boolean,
    val vwap: Double?,
    val showRsi: Boolean,
    val rsi14: Double?,
    val showAvwap: Boolean,
    val avwapLevels: List<Pair<String, Double>>,
    val showLevels: Boolean,
    val wrongIfPrice: Double?,
    val positionAvgCost: Double?,
    val rsiLabel: String = "RSI(14)",
    val wrongIfLabel: String = "Wrong If",
    val studyItems: List<ChartLegendItem> = emptyList()
)
