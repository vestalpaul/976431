package com.schwabquant.app.core.quant.thinkscript

import kotlinx.serialization.Serializable
import java.util.Locale

object ThinkScriptLimits {
    const val MAX_SOURCE_CHARS = 32_768
    const val MAX_TOKENS = 16_384
    const val MAX_AST_DEPTH = 64
    const val MAX_EVAL_OPS = 2_000_000
    const val MAX_WINDOW_LENGTH = 1_000
    const val MAX_PLOTS_PER_SCRIPT = 24
    const val MAX_CLOUDS_PER_SCRIPT = 8
    const val MAX_LABELS_PER_SCRIPT = 16
    const val MAX_BUBBLES_PER_SCRIPT = 200
    const val MAX_VERTICAL_LINES_PER_SCRIPT = 100
    const val MAX_ORDER_MARKERS_PER_SCRIPT = 200
    const val MAX_FOLD_ITERATIONS = 500
    const val MAX_SECONDARY_FETCHES_PER_SCRIPT = 8
    const val MAX_TOTAL_SECONDARY_FETCHES = 12
    const val MAX_SCRIPTS = 30
    const val MAX_SCRIPT_CALL_DEPTH = 16
    const val MAX_PLOT_NAME_CHARS = 64
    const val MAX_LABEL_TEXT_CHARS = 120
    const val MAX_SCRIPT_NAME_CHARS = 64
    const val MAX_DEPENDENCY_SCAN_NODES = 10_000
}

@Serializable
data class CustomThinkScriptStudy(
    val id: String,
    val name: String,
    val sourceCode: String,
    val isEnabled: Boolean = true,
    val inputOverrides: Map<String, String> = emptyMap(),
    val updatedAtEpochMillis: Long = 0L
)

@Serializable
data class CustomThinkScriptStorePayload(
    val schemaVersion: Int = 1,
    val studies: List<CustomThinkScriptStudy> = emptyList()
)

data class ThinkScriptBar(
    val epochSeconds: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
)

data class ThinkScriptEvalOptions(
    val allowLookAhead: Boolean = false
)

enum class ThinkScriptPlacement {
    UPPER,
    LOWER
}

enum class ThinkScriptDeclareFlag {
    LOWER,
    UPPER,
    ONCE_PER_BAR,
    HIDE_ON_INTRADAY,
    HIDE_ON_DAILY,
    REAL_SIZE,
    ZEROBASE,
    WEAK_VOLUME_DEPENDENCY,
    FULLRANGE,
    ON_VOLUME,
    ALL_DATA,
    SCRIPT_STUDY
}

enum class ThinkScriptDiagnosticSeverity {
    ERROR,
    WARNING
}

data class ThinkScriptDiagnostic(
    val line: Int,
    val column: Int,
    val severity: ThinkScriptDiagnosticSeverity,
    val message: String
)

enum class ThinkScriptInputType {
    INTEGER,
    DOUBLE,
    BOOLEAN,
    STRING
}

data class ThinkScriptInputSpec(
    val name: String,
    val type: ThinkScriptInputType,
    val defaultValue: String,
    val enumValues: List<String> = emptyList()
)

enum class ThinkScriptPlotStyle {
    LINE,
    HISTOGRAM,
    POINTS,
    DASHED
}

enum class ThinkScriptPaintingStrategy {
    LINE,
    HISTOGRAM,
    POINTS,
    SQUARES,
    TRIANGLES,
    DASHES,
    HORIZONTAL,
    BOOLEAN_POINTS,
    BOOLEAN_ARROW_UP,
    BOOLEAN_ARROW_DOWN,
    BOOLEAN_WEDGE_UP,
    BOOLEAN_WEDGE_DOWN,
    VALUES_ABOVE,
    VALUES_BELOW,
    ARROW_UP,
    ARROW_DOWN,
    LINE_VS_POINTS,
    LINE_VS_TRIANGLES,
    LINE_VS_SQUARES,
    SQUARED_HISTOGRAM;

    fun toLegacyPlotStyle(): ThinkScriptPlotStyle = when (this) {
        HISTOGRAM, SQUARED_HISTOGRAM -> ThinkScriptPlotStyle.HISTOGRAM
        POINTS, BOOLEAN_POINTS, SQUARES, TRIANGLES, BOOLEAN_ARROW_UP, BOOLEAN_ARROW_DOWN,
        BOOLEAN_WEDGE_UP, BOOLEAN_WEDGE_DOWN, ARROW_UP, ARROW_DOWN, VALUES_ABOVE, VALUES_BELOW -> ThinkScriptPlotStyle.POINTS
        DASHES -> ThinkScriptPlotStyle.DASHED
        LINE, HORIZONTAL, LINE_VS_POINTS, LINE_VS_TRIANGLES, LINE_VS_SQUARES -> ThinkScriptPlotStyle.LINE
    }
}

enum class ThinkScriptCurveStyle {
    FIRM,
    SHORT_DASH,
    LONG_DASH,
    MEDIUM_DASH,
    POINTS;

    fun toLegacyPlotStyle(): ThinkScriptPlotStyle = when (this) {
        FIRM -> ThinkScriptPlotStyle.LINE
        SHORT_DASH, LONG_DASH, MEDIUM_DASH -> ThinkScriptPlotStyle.DASHED
        POINTS -> ThinkScriptPlotStyle.POINTS
    }
}

enum class ThinkScriptOrderSide {
    BUY_AUTO,
    BUY_TO_OPEN,
    BUY_TO_CLOSE,
    SELL_AUTO,
    SELL_TO_OPEN,
    SELL_TO_CLOSE
}

data class ThinkScriptPlotOutput(
    val name: String,
    val values: List<Double?>,
    val colorHex: String,
    val lineWidth: Int,
    val style: ThinkScriptPlotStyle,
    val isHidden: Boolean = false,
    val rawValues: DoubleArray = DoubleArray(0),
    val barColorsArgb: IntArray? = null,
    val paintingStrategy: ThinkScriptPaintingStrategy = ThinkScriptPaintingStrategy.LINE,
    val curveStyle: ThinkScriptCurveStyle = ThinkScriptCurveStyle.FIRM,
    val hideBubble: Boolean = false,
    val hideTitle: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ThinkScriptPlotOutput) return false
        return name == other.name &&
            values == other.values &&
            colorHex == other.colorHex &&
            lineWidth == other.lineWidth &&
            style == other.style &&
            isHidden == other.isHidden &&
            rawValues.contentEquals(other.rawValues) &&
            (barColorsArgb?.contentEquals(other.barColorsArgb) ?: (other.barColorsArgb == null)) &&
            paintingStrategy == other.paintingStrategy &&
            curveStyle == other.curveStyle &&
            hideBubble == other.hideBubble &&
            hideTitle == other.hideTitle
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + values.hashCode()
        result = 31 * result + colorHex.hashCode()
        result = 31 * result + lineWidth
        result = 31 * result + style.hashCode()
        result = 31 * result + isHidden.hashCode()
        result = 31 * result + rawValues.contentHashCode()
        result = 31 * result + (barColorsArgb?.contentHashCode() ?: 0)
        result = 31 * result + paintingStrategy.hashCode()
        result = 31 * result + curveStyle.hashCode()
        result = 31 * result + hideBubble.hashCode()
        result = 31 * result + hideTitle.hashCode()
        return result
    }
}

data class ThinkScriptCloudOutput(
    val name: String,
    val series1: List<Double?>,
    val series2: List<Double?>,
    val positiveColorHex: String,
    val negativeColorHex: String
)

data class ThinkScriptLabelOutput(
    val text: String,
    val colorHex: String
)

data class ThinkScriptBubbleOutput(
    val barIndex: Int,
    val price: Double,
    val text: String,
    val colorHex: String,
    val isUp: Boolean
)

data class ThinkScriptVerticalLineOutput(
    val barIndex: Int,
    val text: String,
    val colorHex: String,
    val strokeStyle: ThinkScriptCurveStyle
)

/**
 * Purely analytical read-only marker emitted by AddOrder(...) statements.
 * Hard Execution Firewall: never triggers live or shadow order execution.
 */
data class ThinkScriptOrderMarkerOutput(
    val barIndex: Int,
    val side: ThinkScriptOrderSide,
    val price: Double,
    val tradeSize: Double,
    val label: String,
    val colorHex: String
)

data class ThinkScriptAlertOutput(
    val barIndex: Int,
    val text: String,
    val alertType: String
)

data class ThinkScriptValidationResult(
    val placement: ThinkScriptPlacement,
    val hideOnDaily: Boolean,
    val inputs: List<ThinkScriptInputSpec>,
    val diagnostics: List<ThinkScriptDiagnostic>,
    val hideOnIntraday: Boolean = false,
    val declareFlags: Set<ThinkScriptDeclareFlag> = emptySet()
) {
    val hasErrors: Boolean
        get() = diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }
}

data class ThinkScriptEvalResult(
    val placement: ThinkScriptPlacement,
    val hideOnDaily: Boolean,
    val inputs: List<ThinkScriptInputSpec>,
    val plots: List<ThinkScriptPlotOutput>,
    val clouds: List<ThinkScriptCloudOutput>,
    val labels: List<ThinkScriptLabelOutput>,
    val diagnostics: List<ThinkScriptDiagnostic>,
    val opsExecuted: Int,
    val truncatedByBudget: Boolean,
    val abortedByCancellation: Boolean = false,
    val hideOnIntraday: Boolean = false,
    val declareFlags: Set<ThinkScriptDeclareFlag> = emptySet(),
    val bubbles: List<ThinkScriptBubbleOutput> = emptyList(),
    val verticalLines: List<ThinkScriptVerticalLineOutput> = emptyList(),
    val orderMarkers: List<ThinkScriptOrderMarkerOutput> = emptyList(),
    val barPriceColorsArgb: IntArray? = null,
    val backgroundColorHex: String? = null,
    val alerts: List<ThinkScriptAlertOutput> = emptyList()
) {
    val hasErrors: Boolean
        get() = diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }

    /**
     * Aligns an evaluation result computed on a tailed window (`[offset, targetSize)`) back to
     * the full primary candle series by padding leading bar arrays and shifting bar indices.
     */
    fun padForOffset(offset: Int, targetSize: Int): ThinkScriptEvalResult {
        if (offset <= 0) return this
        val paddedPlots = plots.map { plot ->
            val paddedValues = List<Double?>(targetSize) { idx ->
                if (idx < offset) null else plot.values.getOrNull(idx - offset)
            }
            val paddedRaw = if (plot.rawValues.isNotEmpty()) {
                DoubleArray(targetSize) { idx ->
                    if (idx < offset) Double.NaN else plot.rawValues.getOrElse(idx - offset) { Double.NaN }
                }
            } else {
                plot.rawValues
            }
            val paddedColors = plot.barColorsArgb?.let { cols ->
                IntArray(targetSize) { idx ->
                    if (idx < offset) 0 else cols.getOrElse(idx - offset) { 0 }
                }
            }
            plot.copy(
                values = paddedValues,
                rawValues = paddedRaw,
                barColorsArgb = paddedColors
            )
        }
        val paddedClouds = clouds.map { cloud ->
            cloud.copy(
                series1 = List(targetSize) { idx ->
                    if (idx < offset) null else cloud.series1.getOrNull(idx - offset)
                },
                series2 = List(targetSize) { idx ->
                    if (idx < offset) null else cloud.series2.getOrNull(idx - offset)
                }
            )
        }
        val paddedBarColors = barPriceColorsArgb?.let { cols ->
            IntArray(targetSize) { idx ->
                if (idx < offset) 0 else cols.getOrElse(idx - offset) { 0 }
            }
        }
        return copy(
            plots = paddedPlots,
            clouds = paddedClouds,
            bubbles = bubbles.map { it.copy(barIndex = it.barIndex + offset) },
            verticalLines = verticalLines.map { it.copy(barIndex = it.barIndex + offset) },
            orderMarkers = orderMarkers.map { it.copy(barIndex = it.barIndex + offset) },
            alerts = alerts.map { it.copy(barIndex = it.barIndex + offset) },
            barPriceColorsArgb = paddedBarColors
        )
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ThinkScriptEvalResult) return false
        return placement == other.placement &&
            hideOnDaily == other.hideOnDaily &&
            inputs == other.inputs &&
            plots == other.plots &&
            clouds == other.clouds &&
            labels == other.labels &&
            diagnostics == other.diagnostics &&
            opsExecuted == other.opsExecuted &&
            truncatedByBudget == other.truncatedByBudget &&
            abortedByCancellation == other.abortedByCancellation &&
            hideOnIntraday == other.hideOnIntraday &&
            declareFlags == other.declareFlags &&
            bubbles == other.bubbles &&
            verticalLines == other.verticalLines &&
            orderMarkers == other.orderMarkers &&
            (barPriceColorsArgb?.contentEquals(other.barPriceColorsArgb) ?: (other.barPriceColorsArgb == null)) &&
            backgroundColorHex == other.backgroundColorHex &&
            alerts == other.alerts
    }

    override fun hashCode(): Int {
        var result = placement.hashCode()
        result = 31 * result + hideOnDaily.hashCode()
        result = 31 * result + inputs.hashCode()
        result = 31 * result + plots.hashCode()
        result = 31 * result + clouds.hashCode()
        result = 31 * result + labels.hashCode()
        result = 31 * result + diagnostics.hashCode()
        result = 31 * result + opsExecuted
        result = 31 * result + truncatedByBudget.hashCode()
        result = 31 * result + abortedByCancellation.hashCode()
        result = 31 * result + hideOnIntraday.hashCode()
        result = 31 * result + declareFlags.hashCode()
        result = 31 * result + bubbles.hashCode()
        result = 31 * result + verticalLines.hashCode()
        result = 31 * result + orderMarkers.hashCode()
        result = 31 * result + (barPriceColorsArgb?.contentHashCode() ?: 0)
        result = 31 * result + (backgroundColorHex?.hashCode() ?: 0)
        result = 31 * result + alerts.hashCode()
        return result
    }
}

data class ComputedCustomThinkScriptOutput(
    val studyId: String,
    val studyName: String,
    val result: ThinkScriptEvalResult
)

object ThinkScriptSanitizer {
    private const val SAFE_FALLBACK_HEX = "#38BDF8"
    private const val SAFE_FALLBACK_ARGB = 0xFF38BDF8.toInt()
    private const val MAX_FILE_NAME_CHARS = 48
    private val HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FILE_DISALLOWED_REGEX = Regex("[^A-Za-z0-9._-]+")
    private val SECONDARY_SYMBOL_REGEX = Regex("""^\$?[A-Z0-9](?:[A-Z0-9.\-/]{0,14}[A-Z0-9])?$""")

    val DEFAULT_PLOT_PALETTE: List<String> = listOf(
        "#38BDF8",
        "#22C55E",
        "#F59E0B",
        "#EC4899",
        "#A855F7",
        "#EF4444",
        "#14B8A6",
        "#F97316"
    )

    fun sanitizeHexColor(raw: String?, fallback: String = SAFE_FALLBACK_HEX): String {
        val safeFallback = fallback.trim()
            .takeIf { HEX_COLOR_REGEX.matches(it) }
            ?.uppercase(Locale.ROOT)
            ?: SAFE_FALLBACK_HEX
        val candidate = raw?.trim() ?: return safeFallback
        return if (HEX_COLOR_REGEX.matches(candidate)) {
            candidate.uppercase(Locale.ROOT)
        } else {
            safeFallback
        }
    }

    fun hexToArgb(hex: String?, fallbackArgb: Int = SAFE_FALLBACK_ARGB): Int {
        val clean = hex?.trim() ?: return fallbackArgb
        if (!HEX_COLOR_REGEX.matches(clean)) return fallbackArgb
        val rgb = clean.substring(1).toIntOrNull(16) ?: return fallbackArgb
        return (0xFF shl 24) or (rgb and 0x00FFFFFF)
    }

    fun argbToHex(argb: Int): String {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
    }

    fun sanitizeDisplayText(raw: String, maxChars: Int): String {
        if (maxChars <= 0 || raw.isEmpty()) return ""
        val cleaned = buildString(raw.length) {
            for (ch in raw) {
                val code = ch.code
                when {
                    ch == '\n' || ch == '\r' || ch == '\t' -> append(' ')
                    code >= 0x20 && code != 0x7F -> append(ch)
                }
            }
        }
        val collapsed = WHITESPACE_REGEX.replace(cleaned, " ").trim()
        return if (collapsed.length <= maxChars) collapsed else collapsed.take(maxChars)
    }

    fun sanitizePlotName(raw: String): String =
        sanitizeDisplayText(raw, ThinkScriptLimits.MAX_PLOT_NAME_CHARS)

    fun sanitizeLabelText(raw: String): String =
        sanitizeDisplayText(raw, ThinkScriptLimits.MAX_LABEL_TEXT_CHARS)

    fun sanitizeFileName(raw: String): String {
        val collapsed = FILE_DISALLOWED_REGEX.replace(raw.trim(), "_")
            .replace("..", "_")
            .trim('_', '.')
            .take(MAX_FILE_NAME_CHARS)
        return if (collapsed.isBlank()) "custom_study" else collapsed
    }

    fun normalizeAndValidateSecondarySymbol(raw: String?): String? {
        val normalized = raw?.trim()?.uppercase(Locale.ROOT) ?: return null
        return normalized.takeIf { it.isNotEmpty() && SECONDARY_SYMBOL_REGEX.matches(it) }
    }
}
