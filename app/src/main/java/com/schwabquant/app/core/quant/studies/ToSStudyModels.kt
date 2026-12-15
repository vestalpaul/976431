package com.schwabquant.app.core.quant.studies

import kotlinx.serialization.Serializable

@Serializable
data class StudyBarInput(
    val epochSeconds: Long,
    val isoDate: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
)

@Serializable
enum class StudyPriceSource {
    CLOSE,
    OPEN,
    HIGH,
    LOW,
    HL2,
    HLC3,
    OHLC4
}

@Serializable
enum class StudyPane {
    UPPER,
    LOWER
}

@Serializable
enum class StudyCategory {
    MOVING_AVERAGES,
    VOLATILITY_CHANNELS,
    MOMENTUM,
    VOLUME_STRUCTURE
}

@Serializable
enum class StudyLineStyle {
    SOLID,
    DASHED,
    DOTTED,
    HISTOGRAM,
    DOTS
}

@Serializable
enum class StudyType {
    // Moving Averages & Trend (11)
    SMA,
    EMA,
    WMA,
    RMA,
    HMA,
    VWMA,
    DEMA,
    TEMA,
    EMA_CLOUD,
    LINEAR_REG_CURVE,
    PARABOLIC_SAR,

    // Volatility & Channels (10)
    BOLLINGER_BANDS,
    KELTNER_CHANNELS,
    DONCHIAN_CHANNELS,
    STD_DEV_CHANNEL,
    ATR_TRAILING_STOP,
    SUPERTREND,
    ICHIMOKU,
    PIVOT_POINTS,
    ATR,
    TTM_SQUEEZE,

    // Momentum Oscillators (10)
    RSI,
    MACD,
    STOCHASTIC_FULL,
    STOCHASTIC_SLOW,
    STOCH_RSI,
    CCI,
    WILLIAMS_PERCENT_R,
    ADX_DMI,
    ROC,
    MFI,

    // Volume & Structure (7)
    VWAP_BANDS,
    OPENING_RANGE_BREAKOUT,
    VOLUME_PROFILE,
    OBV,
    ACCUM_DIST,
    CMF,
    RVOL
}

@Serializable
data class StudyPlotStyle(
    val plotKey: String,
    val label: String,
    val colorHex: String,
    val lineWidth: Int = 2,
    val style: StudyLineStyle = StudyLineStyle.SOLID,
    val visible: Boolean = true
)

@Serializable
data class StudyInstance(
    val instanceId: String,
    val type: StudyType,
    val enabled: Boolean = true,
    val pane: StudyPane,
    val priceSource: StudyPriceSource = StudyPriceSource.CLOSE,
    val intParams: Map<String, Int> = emptyMap(),
    val doubleParams: Map<String, Double> = emptyMap(),
    val plotStyles: List<StudyPlotStyle> = emptyList(),
    val customTitle: String? = null
)

@Serializable
data class StudySet(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean = false,
    val studies: List<StudyInstance>
)

@Serializable
data class StudyPoint(
    val time: Long,
    val value: Double,
    val colorHex: String? = null,
    val stateLabel: String? = null
)

@Serializable
data class StudySeriesOutput(
    val plotKey: String,
    val label: String,
    val colorHex: String,
    val lineWidth: Int,
    val style: StudyLineStyle,
    val points: List<StudyPoint>
)

@Serializable
data class StudyCloudPoint(
    val time: Long,
    val upper: Double,
    val lower: Double
)

@Serializable
data class StudyCloudOutput(
    val id: String,
    val upperPlotKey: String,
    val lowerPlotKey: String,
    val bullishFillHex: String,
    val bearishFillHex: String,
    val points: List<StudyCloudPoint>
)

@Serializable
data class StudyHorizontalLine(
    val id: String,
    val price: Double,
    val label: String,
    val colorHex: String,
    val dashed: Boolean = true
)

@Serializable
data class VolumeProfileBin(
    val lowPrice: Double,
    val highPrice: Double,
    val volume: Double
)

@Serializable
data class VolumeProfileOutput(
    val bins: List<VolumeProfileBin>,
    val vpocPrice: Double,
    val vahPrice: Double,
    val valPrice: Double
)

@Serializable
data class ComputedStudyOutput(
    val instanceId: String,
    val type: StudyType,
    val title: String,
    val pane: StudyPane,
    val intradayOnlySkipped: Boolean = false,
    val series: List<StudySeriesOutput> = emptyList(),
    val clouds: List<StudyCloudOutput> = emptyList(),
    val guideLines: List<StudyHorizontalLine> = emptyList(),
    val priceLines: List<StudyHorizontalLine> = emptyList(),
    val volumeProfile: VolumeProfileOutput? = null
)

data class StudyIntParamSpec(
    val key: String,
    val label: String,
    val defaultValue: Int,
    val minValue: Int,
    val maxValue: Int,
    val step: Int = 1
)

data class StudyDoubleParamSpec(
    val key: String,
    val label: String,
    val defaultValue: Double,
    val minValue: Double,
    val maxValue: Double,
    val step: Double = 0.1
)

data class StudyMetadata(
    val type: StudyType,
    val displayName: String,
    val shortName: String,
    val category: StudyCategory,
    val defaultPane: StudyPane,
    val intradayOnly: Boolean = false,
    val supportsPriceSource: Boolean = true,
    val intParams: List<StudyIntParamSpec> = emptyList(),
    val doubleParams: List<StudyDoubleParamSpec> = emptyList(),
    val defaultPlotStyles: List<StudyPlotStyle>,
    val yAxisFormat: String = "price"
)
