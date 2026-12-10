package com.schwabquant.app.core.quant.thinkscript

import java.util.Locale

internal enum class ThinkScriptAverageType {
    SIMPLE,
    EXPONENTIAL,
    WEIGHTED,
    WILDERS,
    HULL
}

internal enum class ThinkScriptPriceType {
    LAST,
    BID,
    ASK,
    MARK
}

/**
 * Case-folded registries for Desktop thinkorswim enum namespaces, color constants,
 * aggregation periods, painting strategies, and numeric constants.
 */
internal object ThinkScriptEnums {

    const val MIN_MS: Long = 60_000L
    const val TWO_MIN_MS: Long = 2L * MIN_MS
    const val THREE_MIN_MS: Long = 3L * MIN_MS
    const val FOUR_MIN_MS: Long = 4L * MIN_MS
    const val FIVE_MIN_MS: Long = 5L * MIN_MS
    const val TEN_MIN_MS: Long = 10L * MIN_MS
    const val FIFTEEN_MIN_MS: Long = 15L * MIN_MS
    const val TWENTY_MIN_MS: Long = 20L * MIN_MS
    const val THIRTY_MIN_MS: Long = 30L * MIN_MS
    const val HOUR_MS: Long = 60L * MIN_MS
    const val TWO_HOURS_MS: Long = 2L * HOUR_MS
    const val FOUR_HOURS_MS: Long = 4L * HOUR_MS
    const val DAY_MS: Long = 24L * HOUR_MS
    const val TWO_DAYS_MS: Long = 2L * DAY_MS
    const val THREE_DAYS_MS: Long = 3L * DAY_MS
    const val FOUR_DAYS_MS: Long = 4L * DAY_MS
    const val WEEK_MS: Long = 7L * DAY_MS
    const val MONTH_MS: Long = 30L * DAY_MS
    const val OPT_EXP_MS: Long = 30L * DAY_MS
    const val QUARTER_MS: Long = 90L * DAY_MS
    const val YEAR_MS: Long = 365L * DAY_MS

    val AGGREGATION_PERIODS_MS: Map<String, Long> = mapOf(
        "min" to MIN_MS,
        "two_min" to TWO_MIN_MS,
        "three_min" to THREE_MIN_MS,
        "four_min" to FOUR_MIN_MS,
        "five_min" to FIVE_MIN_MS,
        "ten_min" to TEN_MIN_MS,
        "fifteen_min" to FIFTEEN_MIN_MS,
        "twenty_min" to TWENTY_MIN_MS,
        "thirty_min" to THIRTY_MIN_MS,
        "hour" to HOUR_MS,
        "two_hours" to TWO_HOURS_MS,
        "four_hours" to FOUR_HOURS_MS,
        "day" to DAY_MS,
        "two_days" to TWO_DAYS_MS,
        "three_days" to THREE_DAYS_MS,
        "four_days" to FOUR_DAYS_MS,
        "week" to WEEK_MS,
        "month" to MONTH_MS,
        "opt_exp" to OPT_EXP_MS,
        "quarter" to QUARTER_MS,
        "year" to YEAR_MS
    )

    private val STRING_PERIOD_ALIASES: Map<String, Long> = mapOf(
        "1 min" to MIN_MS,
        "1m" to MIN_MS,
        "min" to MIN_MS,
        "2 min" to TWO_MIN_MS,
        "2m" to TWO_MIN_MS,
        "3 min" to THREE_MIN_MS,
        "3m" to THREE_MIN_MS,
        "4 min" to FOUR_MIN_MS,
        "4m" to FOUR_MIN_MS,
        "5 min" to FIVE_MIN_MS,
        "5m" to FIVE_MIN_MS,
        "10 min" to TEN_MIN_MS,
        "10m" to TEN_MIN_MS,
        "15 min" to FIFTEEN_MIN_MS,
        "15m" to FIFTEEN_MIN_MS,
        "20 min" to TWENTY_MIN_MS,
        "20m" to TWENTY_MIN_MS,
        "30 min" to THIRTY_MIN_MS,
        "30m" to THIRTY_MIN_MS,
        "1 hour" to HOUR_MS,
        "1h" to HOUR_MS,
        "hour" to HOUR_MS,
        "60 min" to HOUR_MS,
        "2 hours" to TWO_HOURS_MS,
        "2 hour" to TWO_HOURS_MS,
        "2h" to TWO_HOURS_MS,
        "4 hours" to FOUR_HOURS_MS,
        "4 hour" to FOUR_HOURS_MS,
        "4h" to FOUR_HOURS_MS,
        "day" to DAY_MS,
        "1 day" to DAY_MS,
        "1d" to DAY_MS,
        "d" to DAY_MS,
        "2 days" to TWO_DAYS_MS,
        "2 day" to TWO_DAYS_MS,
        "2d" to TWO_DAYS_MS,
        "3 days" to THREE_DAYS_MS,
        "3 day" to THREE_DAYS_MS,
        "3d" to THREE_DAYS_MS,
        "4 days" to FOUR_DAYS_MS,
        "4 day" to FOUR_DAYS_MS,
        "4d" to FOUR_DAYS_MS,
        "week" to WEEK_MS,
        "1 week" to WEEK_MS,
        "1w" to WEEK_MS,
        "wk" to WEEK_MS,
        "month" to MONTH_MS,
        "1 month" to MONTH_MS,
        "1mo" to MONTH_MS,
        "mnth" to MONTH_MS,
        "opt_exp" to OPT_EXP_MS,
        "quarter" to QUARTER_MS,
        "year" to YEAR_MS,
        "1 year" to YEAR_MS,
        "1y" to YEAR_MS
    )

    val AVERAGE_TYPES: Map<String, ThinkScriptAverageType> = mapOf(
        "simple" to ThinkScriptAverageType.SIMPLE,
        "exponential" to ThinkScriptAverageType.EXPONENTIAL,
        "weighted" to ThinkScriptAverageType.WEIGHTED,
        "wilders" to ThinkScriptAverageType.WILDERS,
        "hull" to ThinkScriptAverageType.HULL
    )

    val PRICE_TYPES: Map<String, ThinkScriptPriceType> = mapOf(
        "last" to ThinkScriptPriceType.LAST,
        "bid" to ThinkScriptPriceType.BID,
        "ask" to ThinkScriptPriceType.ASK,
        "mark" to ThinkScriptPriceType.MARK
    )

    const val COLOR_CURRENT_SENTINEL = "__COLOR_CURRENT__"

    val COLORS: Map<String, String> = mapOf(
        "green" to "#22C55E",
        "dark_green" to "#15803D",
        "light_green" to "#86EFAC",
        "red" to "#EF4444",
        "dark_red" to "#B91C1C",
        "light_red" to "#FCA5A5",
        "cyan" to "#06B6D4",
        "yellow" to "#EAB308",
        "orange" to "#F97316",
        "dark_orange" to "#C2410C",
        "light_orange" to "#FDBA74",
        "magenta" to "#D946EF",
        "white" to "#FFFFFF",
        "black" to "#111827",
        "gray" to "#9CA3AF",
        "dark_gray" to "#4B5563",
        "light_gray" to "#D1D5DB",
        "blue" to "#3B82F6",
        "violet" to "#8B5CF6",
        "plum" to "#A855F7",
        "pink" to "#EC4899",
        "lime" to "#84CC16",
        "gold" to "#FACC15",
        "uptick" to "#22C55E",
        "downtick" to "#EF4444",
        "current" to COLOR_CURRENT_SENTINEL
    )

    private val GET_COLOR_CYCLE: List<String> = listOf(
        "#D946EF", // 0 magenta
        "#06B6D4", // 1 cyan
        "#EC4899", // 2 pink
        "#9CA3AF", // 3 gray
        "#EAB308", // 4 yellow
        "#22C55E", // 5 green
        "#EF4444", // 6 red
        "#FFFFFF", // 7 white
        "#F97316", // 8 orange
        "#3B82F6"  // 9 blue
    )

    val PAINTING_STRATEGIES: Map<String, ThinkScriptPaintingStrategy> = mapOf(
        "line" to ThinkScriptPaintingStrategy.LINE,
        "histogram" to ThinkScriptPaintingStrategy.HISTOGRAM,
        "squared_histogram" to ThinkScriptPaintingStrategy.SQUARED_HISTOGRAM,
        "points" to ThinkScriptPaintingStrategy.POINTS,
        "squares" to ThinkScriptPaintingStrategy.SQUARES,
        "triangles" to ThinkScriptPaintingStrategy.TRIANGLES,
        "dashes" to ThinkScriptPaintingStrategy.DASHES,
        "horizontal" to ThinkScriptPaintingStrategy.HORIZONTAL,
        "boolean_points" to ThinkScriptPaintingStrategy.BOOLEAN_POINTS,
        "boolean_arrow_up" to ThinkScriptPaintingStrategy.BOOLEAN_ARROW_UP,
        "boolean_arrow_down" to ThinkScriptPaintingStrategy.BOOLEAN_ARROW_DOWN,
        "boolean_wedge_up" to ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP,
        "boolean_wedge_down" to ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_DOWN,
        "values_above" to ThinkScriptPaintingStrategy.VALUES_ABOVE,
        "values_below" to ThinkScriptPaintingStrategy.VALUES_BELOW,
        "arrow_up" to ThinkScriptPaintingStrategy.ARROW_UP,
        "arrow_down" to ThinkScriptPaintingStrategy.ARROW_DOWN,
        "line_vs_points" to ThinkScriptPaintingStrategy.LINE_VS_POINTS,
        "line_vs_triangles" to ThinkScriptPaintingStrategy.LINE_VS_TRIANGLES,
        "line_vs_squares" to ThinkScriptPaintingStrategy.LINE_VS_SQUARES
    )

    val CURVES: Map<String, ThinkScriptCurveStyle> = mapOf(
        "firm" to ThinkScriptCurveStyle.FIRM,
        "short_dash" to ThinkScriptCurveStyle.SHORT_DASH,
        "long_dash" to ThinkScriptCurveStyle.LONG_DASH,
        "medium_dash" to ThinkScriptCurveStyle.MEDIUM_DASH,
        "points" to ThinkScriptCurveStyle.POINTS
    )

    val ORDER_TYPES: Map<String, ThinkScriptOrderSide> = mapOf(
        "buy_auto" to ThinkScriptOrderSide.BUY_AUTO,
        "buy_to_open" to ThinkScriptOrderSide.BUY_TO_OPEN,
        "buy_to_close" to ThinkScriptOrderSide.BUY_TO_CLOSE,
        "sell_auto" to ThinkScriptOrderSide.SELL_AUTO,
        "sell_to_open" to ThinkScriptOrderSide.SELL_TO_OPEN,
        "sell_to_close" to ThinkScriptOrderSide.SELL_TO_CLOSE
    )

    val ALERT_TYPES: Set<String> = setOf("once", "bar", "tick")
    val SOUND_TYPES: Set<String> = setOf("bell", "chimes", "ding", "no_sound", "ring")
    val LOCATION_TYPES: Set<String> = setOf(
        "top", "bottom", "top_left", "top_right", "bottom_left", "bottom_right", "auto"
    )
    val NUMBER_FORMATS: Set<String> = setOf("two_decimal_places", "dollar", "percent")
    val CROSSING_DIRECTIONS: Set<String> = setOf("above", "below", "any")

    val DOUBLE_CONSTANTS: Map<String, Double> = mapOf(
        "nan" to Double.NaN,
        "positive_infinity" to Double.POSITIVE_INFINITY,
        "negative_infinity" to Double.NEGATIVE_INFINITY,
        "pi" to kotlin.math.PI,
        "e" to kotlin.math.E
    )

    val DECLARE_FLAGS: Map<String, ThinkScriptDeclareFlag> = mapOf(
        "lower" to ThinkScriptDeclareFlag.LOWER,
        "upper" to ThinkScriptDeclareFlag.UPPER,
        "once_per_bar" to ThinkScriptDeclareFlag.ONCE_PER_BAR,
        "hide_on_intraday" to ThinkScriptDeclareFlag.HIDE_ON_INTRADAY,
        "hide_on_daily" to ThinkScriptDeclareFlag.HIDE_ON_DAILY,
        "real_size" to ThinkScriptDeclareFlag.REAL_SIZE,
        "zerobase" to ThinkScriptDeclareFlag.ZEROBASE,
        "weak_volume_dependency" to ThinkScriptDeclareFlag.WEAK_VOLUME_DEPENDENCY,
        "fullrange" to ThinkScriptDeclareFlag.FULLRANGE,
        "on_volume" to ThinkScriptDeclareFlag.ON_VOLUME,
        "all_data" to ThinkScriptDeclareFlag.ALL_DATA,
        "script_study" to ThinkScriptDeclareFlag.SCRIPT_STUDY
    )

    fun resolveDoubleConstant(namespace: String, member: String): Double? {
        if (!namespace.equals("double", ignoreCase = true)) return null
        return DOUBLE_CONSTANTS[member.lowercase(Locale.ROOT)]
    }

    fun isKnownEnumReference(namespace: String, member: String): Boolean {
        val ns = namespace.lowercase(Locale.ROOT)
        val mem = member.lowercase(Locale.ROOT)
        return when (ns) {
            "color" -> COLORS.containsKey(mem)
            "paintingstrategy" -> PAINTING_STRATEGIES.containsKey(mem)
            "curve" -> CURVES.containsKey(mem)
            "averagetype" -> AVERAGE_TYPES.containsKey(mem)
            "aggregationperiod" -> AGGREGATION_PERIODS_MS.containsKey(mem)
            "pricetype" -> PRICE_TYPES.containsKey(mem)
            "ordertype" -> ORDER_TYPES.containsKey(mem)
            "alert" -> mem in ALERT_TYPES
            "sound" -> mem in SOUND_TYPES
            "location", "chartbubbles" -> mem in LOCATION_TYPES
            "numberformat" -> mem in NUMBER_FORMATS
            "crossingdirection" -> mem in CROSSING_DIRECTIONS
            "double" -> DOUBLE_CONSTANTS.containsKey(mem)
            else -> false
        }
    }

    fun getColorByIndex(index: Double): String {
        if (!index.isFinite()) return GET_COLOR_CYCLE[0]
        val idx = Math.floorMod(index.toInt(), GET_COLOR_CYCLE.size)
        return GET_COLOR_CYCLE[idx]
    }

    fun parseAggregationPeriodMs(raw: Any?): Long? {
        return when (raw) {
            is Number -> {
                val d = raw.toDouble()
                if (d.isFinite() && d >= 1_000.0) d.toLong() else null
            }
            is String -> {
                val trimmed = raw.trim()
                if (trimmed.isEmpty()) return null
                val lowerRaw = trimmed.lowercase(Locale.ROOT)
                val lower = if (lowerRaw.startsWith("aggregationperiod.")) {
                    lowerRaw.removePrefix("aggregationperiod.")
                } else {
                    lowerRaw
                }
                AGGREGATION_PERIODS_MS[lower]
                    ?: STRING_PERIOD_ALIASES[lower]
                    ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 1_000.0 }?.toLong()
            }
            else -> null
        }
    }
}
