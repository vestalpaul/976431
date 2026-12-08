package com.schwabquant.app.core.quant.thinkscript

import kotlinx.serialization.Serializable
import java.util.Locale

object ThinkScriptLimits {
    const val MAX_SOURCE_CHARS = 32_768
    const val MAX_TOKENS = 4_096
    const val MAX_AST_DEPTH = 64
    const val MAX_EVAL_OPS = 2_000_000
    const val MAX_WINDOW_LENGTH = 1_000
    const val MAX_PLOTS_PER_SCRIPT = 8
    const val MAX_CLOUDS_PER_SCRIPT = 4
    const val MAX_LABELS_PER_SCRIPT = 4
    const val MAX_SCRIPTS = 30
    const val MAX_PLOT_NAME_CHARS = 64
    const val MAX_LABEL_TEXT_CHARS = 120
    const val MAX_SCRIPT_NAME_CHARS = 64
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

enum class ThinkScriptPlacement {
    UPPER,
    LOWER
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
    val defaultValue: String
)

enum class ThinkScriptPlotStyle {
    LINE,
    HISTOGRAM,
    POINTS,
    DASHED
}

data class ThinkScriptPlotOutput(
    val name: String,
    val values: List<Double?>,
    val colorHex: String,
    val lineWidth: Int,
    val style: ThinkScriptPlotStyle,
    val isHidden: Boolean = false
)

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

data class ThinkScriptValidationResult(
    val placement: ThinkScriptPlacement,
    val hideOnDaily: Boolean,
    val inputs: List<ThinkScriptInputSpec>,
    val diagnostics: List<ThinkScriptDiagnostic>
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
    val abortedByCancellation: Boolean = false
) {
    val hasErrors: Boolean
        get() = diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }
}

object ThinkScriptSanitizer {
    private const val SAFE_FALLBACK_HEX = "#38BDF8"
    private const val MAX_FILE_NAME_CHARS = 48
    private val HEX_COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")
    private val WHITESPACE_REGEX = Regex("\\s+")
    private val FILE_DISALLOWED_REGEX = Regex("[^A-Za-z0-9._-]+")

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
}
