package com.schwabquant.app.core.quant.studies

object ToSStudyCatalog {

    const val DEFAULT_SWING_SET_ID = "builtin_default_swing"
    const val INTRADAY_SCALPER_SET_ID = "builtin_intraday_scalper"
    const val MEAN_REVERSION_SET_ID = "builtin_mean_reversion"
    const val TREND_STRUCTURE_SET_ID = "builtin_trend_structure"

    private val metadataList: List<StudyMetadata> = listOf(
        // Moving Averages & Trend (11)
        StudyMetadata(
            type = StudyType.SMA,
            displayName = "Simple Moving Average",
            shortName = "SMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "SMA", "#FFB300", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.EMA,
            displayName = "Exponential Moving Average",
            shortName = "EMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 9, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "EMA", "#29B6F6", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.WMA,
            displayName = "Weighted Moving Average",
            shortName = "WMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "WMA", "#AB47BC", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.RMA,
            displayName = "Wilder Running Moving Average",
            shortName = "RMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 14, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "RMA", "#EC407A", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.HMA,
            displayName = "Hull Moving Average",
            shortName = "HMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 21, 2, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "HMA", "#26C6DA", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.VWMA,
            displayName = "Volume Weighted Moving Average",
            shortName = "VWMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "VWMA", "#66BB6A", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.DEMA,
            displayName = "Double Exponential Moving Average",
            shortName = "DEMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "DEMA", "#FFA726", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.TEMA,
            displayName = "Triple Exponential Moving Average",
            shortName = "TEMA",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "TEMA", "#FFEE58", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.EMA_CLOUD,
            displayName = "EMA Ribbon Cloud",
            shortName = "EMA Cloud",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(
                StudyIntParamSpec("fastPeriod", "Fast Length", 9, 1, 200),
                StudyIntParamSpec("slowPeriod", "Slow Length", 21, 2, 500)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("fast", "Fast EMA", "#26A69A", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("slow", "Slow EMA", "#EF5350", 2, StudyLineStyle.SOLID)
            )
        ),
        StudyMetadata(
            type = StudyType.LINEAR_REG_CURVE,
            displayName = "Linear Regression Curve",
            shortName = "LinReg",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 2, 500)),
            defaultPlotStyles = listOf(StudyPlotStyle("line", "LinReg", "#7E57C2", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.PARABOLIC_SAR,
            displayName = "Parabolic SAR",
            shortName = "PSAR",
            category = StudyCategory.MOVING_AVERAGES,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            doubleParams = listOf(
                StudyDoubleParamSpec("step", "Acceleration Step", 0.02, 0.005, 0.5, 0.005),
                StudyDoubleParamSpec("maxAf", "Max Acceleration", 0.2, 0.05, 1.0, 0.05)
            ),
            defaultPlotStyles = listOf(StudyPlotStyle("sar", "PSAR", "#FFD54F", 2, StudyLineStyle.DOTS))
        ),

        // Volatility & Channels (10)
        StudyMetadata(
            type = StudyType.BOLLINGER_BANDS,
            displayName = "Bollinger Bands",
            shortName = "BB",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 2, 200)),
            doubleParams = listOf(StudyDoubleParamSpec("stdDev", "StdDev Mult", 2.0, 0.5, 5.0, 0.1)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("upper", "Upper Band", "#42A5F5", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("middle", "Basis", "#90CAF9", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("lower", "Lower Band", "#42A5F5", 1, StudyLineStyle.SOLID)
            )
        ),
        StudyMetadata(
            type = StudyType.KELTNER_CHANNELS,
            displayName = "Keltner Channels",
            shortName = "KC",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(
                StudyIntParamSpec("emaPeriod", "EMA Length", 20, 1, 200),
                StudyIntParamSpec("atrPeriod", "ATR Length", 10, 1, 100)
            ),
            doubleParams = listOf(StudyDoubleParamSpec("multiplier", "ATR Multiplier", 1.5, 0.5, 5.0, 0.1)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("upper", "Upper KC", "#26C6DA", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("middle", "EMA Basis", "#80DEEA", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("lower", "Lower KC", "#26C6DA", 1, StudyLineStyle.SOLID)
            )
        ),
        StudyMetadata(
            type = StudyType.DONCHIAN_CHANNELS,
            displayName = "Donchian Channels",
            shortName = "DC",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 200)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("upper", "Upper DC", "#7E57C2", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("middle", "Midline", "#B39DDB", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("lower", "Lower DC", "#7E57C2", 1, StudyLineStyle.SOLID)
            )
        ),
        StudyMetadata(
            type = StudyType.STD_DEV_CHANNEL,
            displayName = "Standard Deviation Channel",
            shortName = "StdDevCh",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 2, 300)),
            doubleParams = listOf(StudyDoubleParamSpec("stdDev", "Deviations", 2.0, 0.5, 5.0, 0.1)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("upper", "Upper Dev", "#FF7043", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("middle", "Regression", "#FFAB91", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("lower", "Lower Dev", "#FF7043", 1, StudyLineStyle.SOLID)
            )
        ),
        StudyMetadata(
            type = StudyType.ATR_TRAILING_STOP,
            displayName = "ATR Trailing Stop",
            shortName = "ATR Stop",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("atrPeriod", "ATR Length", 14, 1, 100)),
            doubleParams = listOf(StudyDoubleParamSpec("multiplier", "ATR Factor", 3.0, 0.5, 10.0, 0.1)),
            defaultPlotStyles = listOf(StudyPlotStyle("stop", "ATR Stop", "#EF5350", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.SUPERTREND,
            displayName = "Supertrend",
            shortName = "Supertrend",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("atrPeriod", "ATR Length", 10, 1, 100)),
            doubleParams = listOf(StudyDoubleParamSpec("multiplier", "Multiplier", 3.0, 0.5, 10.0, 0.1)),
            defaultPlotStyles = listOf(StudyPlotStyle("supertrend", "Supertrend", "#26A69A", 2, StudyLineStyle.SOLID))
        ),
        StudyMetadata(
            type = StudyType.ICHIMOKU,
            displayName = "Ichimoku Cloud",
            shortName = "Ichimoku",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            intParams = listOf(
                StudyIntParamSpec("tenkanPeriod", "Tenkan-sen", 9, 1, 100),
                StudyIntParamSpec("kijunPeriod", "Kijun-sen", 26, 2, 200),
                StudyIntParamSpec("senkouBPeriod", "Senkou Span B", 52, 2, 300),
                StudyIntParamSpec("displacement", "Displacement", 26, 1, 100)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("tenkan", "Tenkan", "#29B6F6", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("kijun", "Kijun", "#EF5350", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("senkouA", "Senkou A", "#26A69A", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("senkouB", "Senkou B", "#FF7043", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("chikou", "Chikou", "#AB47BC", 1, StudyLineStyle.DASHED)
            )
        ),
        StudyMetadata(
            type = StudyType.PIVOT_POINTS,
            displayName = "Classic Pivot Points",
            shortName = "Pivots",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            defaultPlotStyles = listOf(
                StudyPlotStyle("pp", "PP", "#FFD54F", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("r1", "R1", "#EF5350", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("s1", "S1", "#26A69A", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("r2", "R2", "#E53935", 1, StudyLineStyle.DOTTED),
                StudyPlotStyle("s2", "S2", "#00897B", 1, StudyLineStyle.DOTTED)
            )
        ),
        StudyMetadata(
            type = StudyType.ATR,
            displayName = "Average True Range",
            shortName = "ATR",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 14, 1, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("atr", "ATR", "#FFA726", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "price"
        ),
        StudyMetadata(
            type = StudyType.TTM_SQUEEZE,
            displayName = "TTM Squeeze",
            shortName = "TTM Squeeze",
            category = StudyCategory.VOLATILITY_CHANNELS,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(
                StudyIntParamSpec("length", "Length", 20, 2, 100)
            ),
            doubleParams = listOf(
                StudyDoubleParamSpec("bbMult", "BB StdDev", 2.0, 0.5, 5.0, 0.1),
                StudyDoubleParamSpec("kcMult", "KC Mult", 1.5, 0.5, 5.0, 0.1)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("momentum", "Momentum", "#00E5FF", 2, StudyLineStyle.HISTOGRAM),
                StudyPlotStyle("squeeze", "Squeeze Dots", "#FF3B30", 3, StudyLineStyle.DOTS)
            ),
            yAxisFormat = "price"
        ),

        // Momentum Oscillators (10)
        StudyMetadata(
            type = StudyType.RSI,
            displayName = "Relative Strength Index",
            shortName = "RSI",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            intParams = listOf(
                StudyIntParamSpec("period", "Length", 14, 2, 100),
                StudyIntParamSpec("overbought", "Overbought", 70, 50, 95),
                StudyIntParamSpec("oversold", "Oversold", 30, 5, 50)
            ),
            defaultPlotStyles = listOf(StudyPlotStyle("rsi", "RSI", "#AB47BC", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.MACD,
            displayName = "MACD",
            shortName = "MACD",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            intParams = listOf(
                StudyIntParamSpec("fastPeriod", "Fast Length", 12, 1, 100),
                StudyIntParamSpec("slowPeriod", "Slow Length", 26, 2, 200),
                StudyIntParamSpec("signalPeriod", "Signal Length", 9, 1, 100)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("macd", "MACD", "#29B6F6", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("signal", "Signal", "#FFA726", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("histogram", "Histogram", "#26A69A", 2, StudyLineStyle.HISTOGRAM)
            ),
            yAxisFormat = "price"
        ),
        StudyMetadata(
            type = StudyType.STOCHASTIC_FULL,
            displayName = "Stochastic Full",
            shortName = "Stoch Full",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(
                StudyIntParamSpec("kPeriod", "%K Length", 14, 1, 100),
                StudyIntParamSpec("smoothK", "Smooth %K", 3, 1, 50),
                StudyIntParamSpec("dPeriod", "%D Length", 3, 1, 50)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("k", "%K", "#29B6F6", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("d", "%D", "#FFA726", 2, StudyLineStyle.SOLID)
            ),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.STOCHASTIC_SLOW,
            displayName = "Stochastic Slow",
            shortName = "Stoch Slow",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(
                StudyIntParamSpec("kPeriod", "%K Length", 14, 1, 100),
                StudyIntParamSpec("smoothK", "Slowing", 3, 1, 50),
                StudyIntParamSpec("dPeriod", "%D Length", 3, 1, 50)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("slowK", "Slow %K", "#26C6DA", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("slowD", "Slow %D", "#EF5350", 2, StudyLineStyle.SOLID)
            ),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.STOCH_RSI,
            displayName = "Stochastic RSI",
            shortName = "StochRSI",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            intParams = listOf(
                StudyIntParamSpec("rsiPeriod", "RSI Length", 14, 2, 100),
                StudyIntParamSpec("stochPeriod", "Stoch Length", 14, 2, 100),
                StudyIntParamSpec("kSmooth", "%K Smooth", 3, 1, 50),
                StudyIntParamSpec("dSmooth", "%D Smooth", 3, 1, 50)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("k", "%K", "#29B6F6", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("d", "%D", "#FFA726", 2, StudyLineStyle.SOLID)
            ),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.CCI,
            displayName = "Commodity Channel Index",
            shortName = "CCI",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 2, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("cci", "CCI", "#26A69A", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "price"
        ),
        StudyMetadata(
            type = StudyType.WILLIAMS_PERCENT_R,
            displayName = "Williams %R",
            shortName = "W%R",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 14, 1, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("wr", "%R", "#EC407A", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.ADX_DMI,
            displayName = "ADX / DMI",
            shortName = "ADX",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 14, 2, 100)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("adx", "ADX", "#FFEE58", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("plusDi", "+DI", "#26A69A", 1, StudyLineStyle.SOLID),
                StudyPlotStyle("minusDi", "-DI", "#EF5350", 1, StudyLineStyle.SOLID)
            ),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.ROC,
            displayName = "Rate of Change",
            shortName = "ROC",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            intParams = listOf(StudyIntParamSpec("period", "Length", 12, 1, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("roc", "ROC", "#42A5F5", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.MFI,
            displayName = "Money Flow Index",
            shortName = "MFI",
            category = StudyCategory.MOMENTUM,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 14, 2, 100)),
            defaultPlotStyles = listOf(StudyPlotStyle("mfi", "MFI", "#66BB6A", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "percent"
        ),

        // Volume & Structure (7)
        StudyMetadata(
            type = StudyType.VWAP_BANDS,
            displayName = "VWAP & Deviation Bands",
            shortName = "VWAP",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.UPPER,
            intradayOnly = true,
            supportsPriceSource = false,
            doubleParams = listOf(
                StudyDoubleParamSpec("band1", "Inner Band StdDev", 1.0, 0.25, 4.0, 0.25),
                StudyDoubleParamSpec("band2", "Outer Band StdDev", 2.0, 0.5, 6.0, 0.25)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("vwap", "VWAP", "#FFD54F", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("upper1", "+1SD", "#80DEEA", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("lower1", "-1SD", "#80DEEA", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("upper2", "+2SD", "#4DD0E1", 1, StudyLineStyle.DOTTED),
                StudyPlotStyle("lower2", "-2SD", "#4DD0E1", 1, StudyLineStyle.DOTTED)
            ),
            yAxisFormat = "price"
        ),
        StudyMetadata(
            type = StudyType.OPENING_RANGE_BREAKOUT,
            displayName = "Opening Range Breakout",
            shortName = "ORB",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.UPPER,
            intradayOnly = true,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("orbMinutes", "Opening Minutes", 30, 5, 120, 5)),
            defaultPlotStyles = listOf(
                StudyPlotStyle("orbHigh", "ORB High", "#26A69A", 2, StudyLineStyle.DASHED),
                StudyPlotStyle("orbLow", "ORB Low", "#EF5350", 2, StudyLineStyle.DASHED)
            ),
            yAxisFormat = "price"
        ),
        StudyMetadata(
            type = StudyType.VOLUME_PROFILE,
            displayName = "Volume Profile",
            shortName = "VP",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.UPPER,
            supportsPriceSource = false,
            intParams = listOf(
                StudyIntParamSpec("numBins", "Price Rows", 24, 6, 100),
                StudyIntParamSpec("valueAreaPct", "Value Area %", 70, 50, 95, 5)
            ),
            defaultPlotStyles = listOf(
                StudyPlotStyle("vpoc", "VPOC", "#FFCA28", 2, StudyLineStyle.SOLID),
                StudyPlotStyle("vah", "VAH", "#42A5F5", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("val", "VAL", "#42A5F5", 1, StudyLineStyle.DASHED),
                StudyPlotStyle("histogram", "Profile Bins", "#546E7A", 1, StudyLineStyle.HISTOGRAM)
            ),
            yAxisFormat = "volume"
        ),
        StudyMetadata(
            type = StudyType.OBV,
            displayName = "On-Balance Volume",
            shortName = "OBV",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            defaultPlotStyles = listOf(StudyPlotStyle("obv", "OBV", "#26C6DA", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "volume"
        ),
        StudyMetadata(
            type = StudyType.ACCUM_DIST,
            displayName = "Accumulation / Distribution",
            shortName = "A/D",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            defaultPlotStyles = listOf(StudyPlotStyle("ad", "A/D", "#7E57C2", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "volume"
        ),
        StudyMetadata(
            type = StudyType.CMF,
            displayName = "Chaikin Money Flow",
            shortName = "CMF",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Length", 20, 1, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("cmf", "CMF", "#26A69A", 2, StudyLineStyle.SOLID)),
            yAxisFormat = "percent"
        ),
        StudyMetadata(
            type = StudyType.RVOL,
            displayName = "Relative Volume",
            shortName = "RVOL",
            category = StudyCategory.VOLUME_STRUCTURE,
            defaultPane = StudyPane.LOWER,
            supportsPriceSource = false,
            intParams = listOf(StudyIntParamSpec("period", "Average Length", 20, 1, 200)),
            defaultPlotStyles = listOf(StudyPlotStyle("rvol", "RVOL", "#FFA726", 2, StudyLineStyle.HISTOGRAM)),
            yAxisFormat = "price"
        )
    )

    private val metadataByType: Map<StudyType, StudyMetadata> = metadataList.associateBy { it.type }

    fun allMetadata(): List<StudyMetadata> = metadataList

    fun metadataFor(type: StudyType): StudyMetadata =
        metadataByType[type] ?: error("Missing catalog metadata for $type")

    fun resolveIntParam(instance: StudyInstance, spec: StudyIntParamSpec): Int {
        val raw = if (instance.type == StudyType.TTM_SQUEEZE && spec.key == "length") {
            instance.intParams["length"]
                ?: instance.intParams["bbPeriod"]
                ?: instance.intParams["kcPeriod"]
                ?: instance.intParams["momPeriod"]
                ?: spec.defaultValue
        } else {
            instance.intParams[spec.key] ?: spec.defaultValue
        }
        return raw.coerceIn(spec.minValue, spec.maxValue)
    }

    fun resolveDoubleParam(instance: StudyInstance, spec: StudyDoubleParamSpec): Double {
        val raw = if (instance.type == StudyType.TTM_SQUEEZE && spec.key == "bbMult") {
            instance.doubleParams["bbMult"]
                ?: instance.doubleParams["bbStdDev"]
                ?: spec.defaultValue
        } else {
            instance.doubleParams[spec.key] ?: spec.defaultValue
        }
        val safe = if (raw.isFinite()) raw else spec.defaultValue
        return safe.coerceIn(spec.minValue, spec.maxValue)
    }

    fun createDefaultInstance(
        type: StudyType,
        instanceId: String = "study_${type.name.lowercase()}_default"
    ): StudyInstance {
        val meta = metadataFor(type)
        return StudyInstance(
            instanceId = instanceId,
            type = type,
            enabled = true,
            pane = meta.defaultPane,
            priceSource = StudyPriceSource.CLOSE,
            intParams = meta.intParams.associate { it.key to it.defaultValue },
            doubleParams = meta.doubleParams.associate { it.key to it.defaultValue },
            plotStyles = meta.defaultPlotStyles
        )
    }

    fun defaultSwingStudies(): List<StudyInstance> = listOf(
        createDefaultInstance(StudyType.EMA, "builtin_swing_ema_9").copy(
            intParams = mapOf("period" to 9),
            plotStyles = listOf(StudyPlotStyle("line", "EMA(9)", "#29B6F6", 2, StudyLineStyle.SOLID))
        ),
        createDefaultInstance(StudyType.EMA, "builtin_swing_ema_21").copy(
            intParams = mapOf("period" to 21),
            plotStyles = listOf(StudyPlotStyle("line", "EMA(21)", "#FFA726", 2, StudyLineStyle.SOLID))
        ),
        createDefaultInstance(StudyType.BOLLINGER_BANDS, "builtin_swing_bb_20"),
        createDefaultInstance(StudyType.RSI, "builtin_swing_rsi_14"),
        createDefaultInstance(StudyType.MACD, "builtin_swing_macd")
    )

    fun builtInStudySets(): List<StudySet> = listOf(
        StudySet(
            id = DEFAULT_SWING_SET_ID,
            name = "Default Swing",
            isBuiltIn = true,
            studies = defaultSwingStudies()
        ),
        StudySet(
            id = INTRADAY_SCALPER_SET_ID,
            name = "Intraday Scalper",
            isBuiltIn = true,
            studies = listOf(
                createDefaultInstance(StudyType.VWAP_BANDS, "builtin_scalp_vwap"),
                createDefaultInstance(StudyType.OPENING_RANGE_BREAKOUT, "builtin_scalp_orb"),
                createDefaultInstance(StudyType.EMA_CLOUD, "builtin_scalp_ema_cloud"),
                createDefaultInstance(StudyType.TTM_SQUEEZE, "builtin_scalp_squeeze"),
                createDefaultInstance(StudyType.RVOL, "builtin_scalp_rvol")
            )
        ),
        StudySet(
            id = MEAN_REVERSION_SET_ID,
            name = "Mean Reversion",
            isBuiltIn = true,
            studies = listOf(
                createDefaultInstance(StudyType.BOLLINGER_BANDS, "builtin_mr_bb"),
                createDefaultInstance(StudyType.KELTNER_CHANNELS, "builtin_mr_kc"),
                createDefaultInstance(StudyType.RSI, "builtin_mr_rsi"),
                createDefaultInstance(StudyType.CCI, "builtin_mr_cci"),
                createDefaultInstance(StudyType.STOCHASTIC_SLOW, "builtin_mr_stoch_slow")
            )
        ),
        StudySet(
            id = TREND_STRUCTURE_SET_ID,
            name = "Trend & Structure",
            isBuiltIn = true,
            studies = listOf(
                createDefaultInstance(StudyType.SUPERTREND, "builtin_trend_supertrend"),
                createDefaultInstance(StudyType.ICHIMOKU, "builtin_trend_ichimoku"),
                createDefaultInstance(StudyType.VOLUME_PROFILE, "builtin_trend_vp"),
                createDefaultInstance(StudyType.ADX_DMI, "builtin_trend_adx"),
                createDefaultInstance(StudyType.MACD, "builtin_trend_macd")
            )
        )
    )

    fun enforceLowerPaneCap(
        studies: List<StudyInstance>,
        maxLowerPanes: Int = 3
    ): List<StudyInstance> {
        val cap = maxLowerPanes.coerceAtLeast(0)
        var enabledLowerCount = 0
        return studies.map { study ->
            if (study.pane == StudyPane.UPPER || !study.enabled) {
                study
            } else if (enabledLowerCount < cap) {
                enabledLowerCount++
                study
            } else {
                study.copy(enabled = false)
            }
        }
    }

    fun mergeWithQuickToggles(
        activeStudies: List<StudyInstance>,
        quickToggles: QuickToggleStudiesConfig,
        maxLowerPanes: Int = 3,
        customLowerPaneCount: Int = 0
    ): List<StudyInstance> {
        val result = activeStudies.toMutableList()
        val enabledUpperTypes = activeStudies
            .filter { it.enabled && it.pane == StudyPane.UPPER }
            .mapTo(HashSet()) { it.type }
        val enabledLowerStudies = activeStudies.filter { it.enabled && it.pane == StudyPane.LOWER }
        val hasEnabledLowerRsi = enabledLowerStudies.any { it.type == StudyType.RSI }

        if (StudyType.EMA !in enabledUpperTypes) {
            if (quickToggles.ema9) {
                result += createDefaultInstance(StudyType.EMA, "quick_ema9").copy(
                    intParams = mapOf("period" to 9),
                    plotStyles = listOf(StudyPlotStyle("line", "EMA9", "#38BDF8", 2, StudyLineStyle.SOLID)),
                    customTitle = "EMA9"
                )
            }
            if (quickToggles.ema21) {
                result += createDefaultInstance(StudyType.EMA, "quick_ema21").copy(
                    intParams = mapOf("period" to 21),
                    plotStyles = listOf(StudyPlotStyle("line", "EMA21", "#F59E0B", 2, StudyLineStyle.SOLID)),
                    customTitle = "EMA21"
                )
            }
        }

        if (StudyType.SMA !in enabledUpperTypes) {
            if (quickToggles.sma50) {
                result += createDefaultInstance(StudyType.SMA, "quick_sma50").copy(
                    intParams = mapOf("period" to 50),
                    plotStyles = listOf(StudyPlotStyle("line", "SMA50", "#A78BFA", 2, StudyLineStyle.SOLID)),
                    customTitle = "SMA50"
                )
            }
            if (quickToggles.sma200) {
                result += createDefaultInstance(StudyType.SMA, "quick_sma200").copy(
                    intParams = mapOf("period" to 200),
                    plotStyles = listOf(StudyPlotStyle("line", "SMA200", "#EC4899", 2, StudyLineStyle.SOLID)),
                    customTitle = "SMA200"
                )
            }
        }

        if (StudyType.RMA !in enabledUpperTypes && quickToggles.rma) {
            result += createDefaultInstance(StudyType.RMA, "quick_rma9").copy(
                intParams = mapOf("period" to 9),
                plotStyles = listOf(StudyPlotStyle("line", "RMA9", "#2DD4BF", 2, StudyLineStyle.SOLID)),
                customTitle = "RMA9"
            )
            result += createDefaultInstance(StudyType.RMA, "quick_rma21").copy(
                intParams = mapOf("period" to 21),
                plotStyles = listOf(StudyPlotStyle("line", "RMA21", "#FB7185", 2, StudyLineStyle.SOLID)),
                customTitle = "RMA21"
            )
        }

        if (StudyType.VWAP_BANDS !in enabledUpperTypes && quickToggles.vwap) {
            result += createDefaultInstance(StudyType.VWAP_BANDS, "quick_vwap").copy(
                plotStyles = listOf(
                    StudyPlotStyle("vwap", "VWAP", "#FBBF24", 2, StudyLineStyle.SOLID, visible = true),
                    StudyPlotStyle("upper1", "+1SD", "#80DEEA", 1, StudyLineStyle.DASHED, visible = false),
                    StudyPlotStyle("lower1", "-1SD", "#80DEEA", 1, StudyLineStyle.DASHED, visible = false),
                    StudyPlotStyle("upper2", "+2SD", "#4DD0E1", 1, StudyLineStyle.DOTTED, visible = false),
                    StudyPlotStyle("lower2", "-2SD", "#4DD0E1", 1, StudyLineStyle.DOTTED, visible = false)
                ),
                customTitle = "VWAP"
            )
        }

        val rsiMode = quickToggles.rsiMode
        val enabledActiveLowerCount = enabledLowerStudies.size
        val safeCustomLowerCount = customLowerPaneCount.coerceAtLeast(0)
        val safeMaxLowerPanes = maxLowerPanes.coerceAtLeast(0)
        if (!hasEnabledLowerRsi &&
            rsiMode != QuickToggleRsiMode.OFF &&
            (enabledActiveLowerCount + safeCustomLowerCount) < safeMaxLowerPanes
        ) {
            val rsiColor = quickToggles.rsiAccentColorHex.trim().ifBlank { "#58A6FF" }
            result += createDefaultInstance(StudyType.RSI, "quick_rsi_${rsiMode.name}").copy(
                intParams = mapOf(
                    "period" to rsiMode.period,
                    "overbought" to rsiMode.overbought,
                    "oversold" to rsiMode.oversold
                ),
                plotStyles = listOf(StudyPlotStyle("rsi", rsiMode.label, rsiColor, 2, StudyLineStyle.SOLID)),
                customTitle = rsiMode.label
            )
        }

        return result
    }
}
