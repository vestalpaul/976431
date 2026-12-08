package com.schwabquant.app.core.quant.thinkscript

import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sqrt

internal data class ThinkScriptParamSpec(
    val canonicalName: String,
    val aliases: Set<String>,
    val required: Boolean
)

internal data class ThinkScriptFunctionSpec(
    val canonicalName: String,
    val params: List<ThinkScriptParamSpec>
)

internal object ThinkScriptBuiltins {
    private val NY_ZONE: ZoneId = ZoneId.of("America/New_York")

    val BUILTIN_SERIES: Set<String> = setOf(
        "open", "high", "low", "close", "volume", "hl2", "hlc3", "ohlc4", "vwap"
    )

    val COLORS: Map<String, String> = mapOf(
        "green" to "#22C55E",
        "red" to "#EF4444",
        "cyan" to "#06B6D4",
        "yellow" to "#EAB308",
        "orange" to "#F97316",
        "magenta" to "#D946EF",
        "white" to "#FFFFFF",
        "gray" to "#9CA3AF",
        "dark_gray" to "#4B5563",
        "light_gray" to "#D1D5DB",
        "blue" to "#3B82F6",
        "plum" to "#A855F7",
        "pink" to "#EC4899",
        "uptick" to "#22C55E",
        "downtick" to "#EF4444"
    )

    val PAINTING_STRATEGIES: Map<String, ThinkScriptPlotStyle> = mapOf(
        "line" to ThinkScriptPlotStyle.LINE,
        "histogram" to ThinkScriptPlotStyle.HISTOGRAM,
        "points" to ThinkScriptPlotStyle.POINTS,
        "boolean_points" to ThinkScriptPlotStyle.POINTS,
        "dashes" to ThinkScriptPlotStyle.DASHED
    )

    val CURVES: Map<String, ThinkScriptPlotStyle> = mapOf(
        "firm" to ThinkScriptPlotStyle.LINE,
        "short_dash" to ThinkScriptPlotStyle.DASHED,
        "long_dash" to ThinkScriptPlotStyle.DASHED,
        "points" to ThinkScriptPlotStyle.POINTS
    )

    private fun p(name: String, required: Boolean = true, vararg aliases: String) =
        ThinkScriptParamSpec(
            canonicalName = name,
            aliases = (listOf(name) + aliases).map { it.lowercase(Locale.ROOT) }.toSet(),
            required = required
        )

    private val FUNCTIONS: Map<String, ThinkScriptFunctionSpec> = listOf(
        ThinkScriptFunctionSpec("barNumber", emptyList()),
        ThinkScriptFunctionSpec("vwap", emptyList()),
        ThinkScriptFunctionSpec("IsNaN", listOf(p("data", true, "value", "x"))),
        ThinkScriptFunctionSpec(
            "CompoundValue",
            listOf(
                p("length", true),
                p("visibleData", true),
                p("historicalData", true)
            )
        ),
        ThinkScriptFunctionSpec("AbsValue", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Abs", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Sqrt", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Log", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Exp", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Power", listOf(p("value", true, "x"), p("power", true, "p"))),
        ThinkScriptFunctionSpec("Sqr", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Max", listOf(p("first", true, "a"), p("second", true, "b"))),
        ThinkScriptFunctionSpec("Min", listOf(p("first", true, "a"), p("second", true, "b"))),
        ThinkScriptFunctionSpec(
            "Round",
            listOf(p("number", true, "value", "x"), p("numberOfDigits", false, "digits", "n"))
        ),
        ThinkScriptFunctionSpec("Floor", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Ceil", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec("Sign", listOf(p("value", true, "data", "x"))),
        ThinkScriptFunctionSpec(
            "Between",
            listOf(p("value", true, "x"), p("min", true), p("max", true))
        ),
        ThinkScriptFunctionSpec("Sum", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("Highest", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("Lowest", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("StDev", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("Average", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("SimpleMovingAvg", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("ExpAverage", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("WildersAverage", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("WMA", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec("HullMovingAvg", listOf(p("data", true, "price"), p("length", true))),
        ThinkScriptFunctionSpec(
            "TrueRange",
            listOf(p("high", true), p("close", true), p("low", true))
        ),
        ThinkScriptFunctionSpec("ATR", listOf(p("length", false))),
        ThinkScriptFunctionSpec("RSI", listOf(p("length", false), p("price", false))),
        ThinkScriptFunctionSpec(
            "CreateColor",
            listOf(p("red", true, "r"), p("green", true, "g"), p("blue", true, "b"))
        )
    ).associateBy { it.canonicalName.lowercase(Locale.ROOT) }

    fun resolveEnumColor(namespace: String, member: String): String? {
        if (!namespace.equals("color", ignoreCase = true)) return null
        return COLORS[member.lowercase(Locale.ROOT)]
    }

    fun resolveEnumStyle(namespace: String, member: String): ThinkScriptPlotStyle? {
        val ns = namespace.lowercase(Locale.ROOT)
        val mem = member.lowercase(Locale.ROOT)
        return when (ns) {
            "paintingstrategy" -> PAINTING_STRATEGIES[mem]
            "curve" -> CURVES[mem]
            else -> null
        }
    }

    fun isDoubleNaN(namespace: String, member: String): Boolean =
        namespace.equals("double", ignoreCase = true) && member.equals("nan", ignoreCase = true)

    fun validateCall(
        name: String,
        argNames: List<String?>,
        line: Int,
        column: Int
    ): ThinkScriptDiagnostic? {
        val lower = name.lowercase(Locale.ROOT)
        if (lower == "addcloud" || lower == "addlabel") {
            return ThinkScriptDiagnostic(
                line = line,
                column = column,
                severity = ThinkScriptDiagnosticSeverity.ERROR,
                message = "'$name' can only be used as a top-level statement"
            )
        }
        val spec = FUNCTIONS[lower] ?: return ThinkScriptDiagnostic(
            line = line,
            column = column,
            severity = ThinkScriptDiagnosticSeverity.ERROR,
            message = "Unknown function '$name'"
        )

        if (argNames.size > spec.params.size) {
            return ThinkScriptDiagnostic(
                line = line,
                column = column,
                severity = ThinkScriptDiagnosticSeverity.ERROR,
                message = "Too many arguments for '${spec.canonicalName}' (expected at most ${spec.params.size}, got ${argNames.size})"
            )
        }

        val assignedIndices = BooleanArray(spec.params.size)
        var seenNamed = false
        for ((idx, argName) in argNames.withIndex()) {
            if (argName == null) {
                if (seenNamed) {
                    return ThinkScriptDiagnostic(
                        line = line,
                        column = column,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Positional argument cannot follow named argument in '${spec.canonicalName}'"
                    )
                }
                assignedIndices[idx] = true
            } else {
                seenNamed = true
                val argLower = argName.lowercase(Locale.ROOT)
                val paramIdx = spec.params.indexOfFirst { argLower in it.aliases }
                if (paramIdx < 0) {
                    return ThinkScriptDiagnostic(
                        line = line,
                        column = column,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Unknown named argument '$argName' in '${spec.canonicalName}'"
                    )
                }
                if (assignedIndices[paramIdx]) {
                    return ThinkScriptDiagnostic(
                        line = line,
                        column = column,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Duplicate argument '${spec.params[paramIdx].canonicalName}' in '${spec.canonicalName}'"
                    )
                }
                assignedIndices[paramIdx] = true
            }
        }

        for (i in spec.params.indices) {
            if (spec.params[i].required && !assignedIndices[i]) {
                return ThinkScriptDiagnostic(
                    line = line,
                    column = column,
                    severity = ThinkScriptDiagnosticSeverity.ERROR,
                    message = "Missing required argument '${spec.params[i].canonicalName}' in '${spec.canonicalName}'"
                )
            }
        }
        return null
    }

    fun <T> bindArgs(functionName: String, args: List<Pair<String?, T>>): Map<String, T> {
        val spec = FUNCTIONS[functionName.lowercase(Locale.ROOT)] ?: return emptyMap()
        val bound = LinkedHashMap<String, T>(spec.params.size)
        for ((idx, pair) in args.withIndex()) {
            val (argName, value) = pair
            if (argName == null) {
                if (idx < spec.params.size) {
                    bound[spec.params[idx].canonicalName] = value
                }
            } else {
                val argLower = argName.lowercase(Locale.ROOT)
                val param = spec.params.firstOrNull { argLower in it.aliases }
                if (param != null) {
                    bound[param.canonicalName] = value
                }
            }
        }
        return bound
    }

    fun isNaNValue(x: Double): Double = if (x.isFinite()) 0.0 else 1.0

    fun absValue(x: Double): Double = if (x.isFinite()) abs(x) else Double.NaN

    fun sqrtValue(x: Double): Double = if (x.isFinite() && x >= 0.0) sqrt(x) else Double.NaN

    fun logValue(x: Double): Double = if (x.isFinite() && x > 0.0) ln(x) else Double.NaN

    fun expValue(x: Double): Double {
        if (!x.isFinite()) return Double.NaN
        val res = exp(x)
        return if (res.isFinite()) res else Double.NaN
    }

    fun powerValue(x: Double, p: Double): Double {
        if (!x.isFinite() || !p.isFinite()) return Double.NaN
        val res = x.pow(p)
        return if (res.isFinite()) res else Double.NaN
    }

    fun sqrValue(x: Double): Double {
        if (!x.isFinite()) return Double.NaN
        val res = x * x
        return if (res.isFinite()) res else Double.NaN
    }

    fun maxValue(a: Double, b: Double): Double =
        if (a.isFinite() && b.isFinite()) max(a, b) else Double.NaN

    fun minValue(a: Double, b: Double): Double =
        if (a.isFinite() && b.isFinite()) min(a, b) else Double.NaN

    fun roundValue(x: Double, n: Double = 0.0): Double {
        if (!x.isFinite() || !n.isFinite()) return Double.NaN
        val digits = n.toInt().coerceIn(-12, 12)
        return try {
            val res = BigDecimal.valueOf(x).setScale(digits, RoundingMode.HALF_UP).toDouble()
            if (res.isFinite()) res else Double.NaN
        } catch (_: ArithmeticException) {
            Double.NaN
        } catch (_: NumberFormatException) {
            Double.NaN
        }
    }

    fun floorValue(x: Double): Double = if (x.isFinite()) floor(x) else Double.NaN

    fun ceilValue(x: Double): Double = if (x.isFinite()) ceil(x) else Double.NaN

    fun signValue(x: Double): Double = if (x.isFinite()) sign(x) else Double.NaN

    fun betweenValue(x: Double, minVal: Double, maxVal: Double): Double =
        if (x.isFinite() && minVal.isFinite() && maxVal.isFinite()) {
            if (x >= minVal && x <= maxVal) 1.0 else 0.0
        } else {
            0.0
        }

    fun createColorHex(r: Double, g: Double, b: Double): String {
        if (!r.isFinite() || !g.isFinite() || !b.isFinite()) {
            return "#38BDF8"
        }
        val ri = r.roundToInt().coerceIn(0, 255)
        val gi = g.roundToInt().coerceIn(0, 255)
        val bi = b.roundToInt().coerceIn(0, 255)
        return String.format(Locale.ROOT, "#%02X%02X%02X", ri, gi, bi)
    }

    fun computeVwapSeries(bars: List<ThinkScriptBar>, isIntraday: Boolean): DoubleArray {
        val result = DoubleArray(bars.size) { Double.NaN }
        if (!isIntraday || bars.isEmpty()) return result

        var currentDate: LocalDate? = null
        var cumPv = 0.0
        var cumVol = 0.0

        for (i in bars.indices) {
            val bar = bars[i]
            val barDate = Instant.ofEpochSecond(bar.epochSeconds).atZone(NY_ZONE).toLocalDate()
            if (currentDate == null || barDate != currentDate) {
                currentDate = barDate
                cumPv = 0.0
                cumVol = 0.0
            }
            val tp = if (bar.high.isFinite() && bar.low.isFinite() && bar.close.isFinite()) {
                (bar.high + bar.low + bar.close) / 3.0
            } else {
                Double.NaN
            }
            val vol = bar.volume.toDouble()
            if (tp.isFinite() && vol.isFinite() && vol > 0.0) {
                cumPv += tp * vol
                cumVol += vol
            }
            result[i] = if (cumVol > 0.0 && cumPv.isFinite() && cumVol.isFinite()) {
                val vwap = cumPv / cumVol
                if (vwap.isFinite()) vwap else Double.NaN
            } else {
                Double.NaN
            }
        }
        return result
    }
}

internal class ThinkScriptRollingState(private val maxBars: Int) {
    private val windowStates = HashMap<Int, WindowState>()
    private val emaStates = HashMap<Int, EmaState>()
    private val wildersStates = HashMap<Int, WildersState>()
    private val hullStates = HashMap<Int, HullState>()
    private val trStates = HashMap<Int, TrueRangeState>()
    private val atrStates = HashMap<Int, AtrState>()
    private val rsiStates = HashMap<Int, RsiState>()
    private val crossStates = HashMap<Int, CrossState>()
    private val indexTargetHistories = HashMap<Int, DoubleArray>()
    private val warnedOversizedSites = HashSet<Int>()

    fun evalSum(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        return state.sumOrNaN(len)
    }

    fun evalAverage(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        val sum = state.sumOrNaN(len)
        return if (sum.isFinite()) (sum / len).takeIfFinite() else Double.NaN
    }

    fun evalHighest(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        return state.maxOrNaN(len)
    }

    fun evalLowest(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        return state.minOrNaN(len)
    }

    fun evalStDev(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len * 2)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        return state.stDevOrNaN(len)
    }

    fun evalWma(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        chargeOps(len)
        val state = windowStates.getOrPut(siteId) { WindowState(len) }
        state.push(data, len)
        return state.wmaOrNaN(len)
    }

    fun evalExpAverage(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        val state = emaStates.getOrPut(siteId) { EmaState() }
        return state.next(data, len)
    }

    fun evalWildersAverage(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        val state = wildersStates.getOrPut(siteId) { WildersState() }
        return state.next(data, len)
    }

    fun evalHullMovingAvg(
        siteId: Int,
        data: Double,
        lengthVal: Double,
        chargeOps: (Int) -> Unit = {},
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        val state = hullStates.getOrPut(siteId) { HullState() }
        return state.next(data, len, maxBars, chargeOps)
    }

    fun evalTrueRange(siteId: Int, high: Double, close: Double, low: Double): Double {
        val state = trStates.getOrPut(siteId) { TrueRangeState() }
        return state.next(high, close, low)
    }

    fun evalAtr(
        siteId: Int,
        high: Double,
        close: Double,
        low: Double,
        lengthVal: Double,
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        val state = atrStates.getOrPut(siteId) { AtrState() }
        return state.next(high, close, low, len)
    }

    fun evalRsi(
        siteId: Int,
        lengthVal: Double,
        price: Double,
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Double {
        val len = parseLength(siteId, lengthVal, onLengthExceeded) ?: return Double.NaN
        val state = rsiStates.getOrPut(siteId) { RsiState() }
        return state.next(price, len)
    }

    fun evalCrosses(
        siteId: Int,
        barIndex: Int,
        currA: Double,
        currB: Double,
        isAbove: Boolean
    ): Double {
        val state = crossStates.getOrPut(siteId) { CrossState() }
        val res = if (
            state.lastBarIndex == barIndex - 1 &&
            state.prevA.isFinite() &&
            state.prevB.isFinite() &&
            currA.isFinite() &&
            currB.isFinite()
        ) {
            if (isAbove) {
                if (state.prevA <= state.prevB && currA > currB) 1.0 else 0.0
            } else {
                if (state.prevA >= state.prevB && currA < currB) 1.0 else 0.0
            }
        } else {
            0.0
        }
        state.lastBarIndex = barIndex
        state.prevA = currA
        state.prevB = currB
        return res
    }

    fun recordIndexTarget(siteId: Int, barIndex: Int, value: Double) {
        if (barIndex < 0 || barIndex >= maxBars) return
        val arr = indexTargetHistories.getOrPut(siteId) { DoubleArray(maxBars) { Double.NaN } }
        arr[barIndex] = value
    }

    fun readIndexTarget(siteId: Int, targetBar: Int): Double {
        if (targetBar < 0 || targetBar >= maxBars) return Double.NaN
        val arr = indexTargetHistories[siteId] ?: return Double.NaN
        return arr[targetBar]
    }

    private fun parseLength(
        siteId: Int,
        lengthVal: Double,
        onLengthExceeded: ((Long) -> Unit)? = null
    ): Int? {
        if (!lengthVal.isFinite() || lengthVal < 1.0) return null
        val lenLong = lengthVal.toLong()
        if (lenLong > ThinkScriptLimits.MAX_WINDOW_LENGTH.toLong()) {
            if (warnedOversizedSites.add(siteId)) {
                onLengthExceeded?.invoke(lenLong)
            }
            return null
        }
        if (lenLong > maxBars.toLong() || lenLong > Int.MAX_VALUE.toLong()) return null
        return lenLong.toInt()
    }

    private class WindowState(initialLen: Int) {
        private var currentLen = initialLen
        private val deque = ArrayDeque<Double>(initialLen.coerceAtLeast(1))
        private var nonFiniteCount = 0

        fun push(value: Double, targetLen: Int) {
            if (targetLen != currentLen) {
                currentLen = targetLen
                while (deque.size > targetLen) {
                    val removed = deque.removeFirst()
                    if (!removed.isFinite()) nonFiniteCount--
                }
            }
            if (deque.size == targetLen) {
                val removed = deque.removeFirst()
                if (!removed.isFinite()) nonFiniteCount--
            }
            deque.addLast(value)
            if (!value.isFinite()) nonFiniteCount++
        }

        fun sumOrNaN(targetLen: Int): Double {
            if (deque.size < targetLen || nonFiniteCount > 0) return Double.NaN
            var sum = 0.0
            for (v in deque) sum += v
            return sum.takeIfFinite()
        }

        fun maxOrNaN(targetLen: Int): Double {
            if (deque.size < targetLen || nonFiniteCount > 0) return Double.NaN
            var m = Double.NEGATIVE_INFINITY
            for (v in deque) if (v > m) m = v
            return m.takeIfFinite()
        }

        fun minOrNaN(targetLen: Int): Double {
            if (deque.size < targetLen || nonFiniteCount > 0) return Double.NaN
            var m = Double.POSITIVE_INFINITY
            for (v in deque) if (v < m) m = v
            return m.takeIfFinite()
        }

        fun stDevOrNaN(targetLen: Int): Double {
            if (deque.size < targetLen || nonFiniteCount > 0) return Double.NaN
            var sum = 0.0
            for (v in deque) sum += v
            val mean = sum / targetLen
            if (!mean.isFinite()) return Double.NaN
            var sqDiffSum = 0.0
            for (v in deque) {
                val d = v - mean
                sqDiffSum += d * d
            }
            val variance = sqDiffSum / targetLen
            return if (variance.isFinite() && variance >= 0.0) sqrt(variance).takeIfFinite() else Double.NaN
        }

        fun wmaOrNaN(targetLen: Int): Double {
            if (deque.size < targetLen || nonFiniteCount > 0) return Double.NaN
            var weightedSum = 0.0
            var weight = 1
            for (v in deque) {
                weightedSum += v * weight
                weight++
            }
            val weightTotal = targetLen.toDouble() * (targetLen + 1) / 2.0
            return (weightedSum / weightTotal).takeIfFinite()
        }
    }

    private class EmaState {
        private var seeded = false
        private var ema = Double.NaN
        private var activeLen = -1
        private val seedQueue = ArrayDeque<Double>()
        private var seedSum = 0.0

        fun next(value: Double, len: Int): Double {
            if (len != activeLen) {
                activeLen = len
                seeded = false
                ema = Double.NaN
                seedQueue.clear()
                seedSum = 0.0
            }
            if (!value.isFinite()) {
                seeded = false
                ema = Double.NaN
                seedQueue.clear()
                seedSum = 0.0
                return Double.NaN
            }
            if (!seeded) {
                seedQueue.addLast(value)
                seedSum += value
                if (seedQueue.size == len) {
                    val avg = seedSum / len
                    seedQueue.clear()
                    seedSum = 0.0
                    if (avg.isFinite()) {
                        ema = avg
                        seeded = true
                        return ema
                    }
                    return Double.NaN
                }
                return Double.NaN
            }
            val k = 2.0 / (len + 1.0)
            val nextEma = value * k + ema * (1.0 - k)
            return if (nextEma.isFinite()) {
                ema = nextEma
                ema
            } else {
                Double.NaN
            }
        }
    }

    private class WildersState {
        private var seeded = false
        private var rma = Double.NaN
        private var activeLen = -1
        private val seedQueue = ArrayDeque<Double>()
        private var seedSum = 0.0

        fun next(value: Double, len: Int): Double {
            if (len != activeLen) {
                activeLen = len
                seeded = false
                rma = Double.NaN
                seedQueue.clear()
                seedSum = 0.0
            }
            if (!value.isFinite()) {
                seeded = false
                rma = Double.NaN
                seedQueue.clear()
                seedSum = 0.0
                return Double.NaN
            }
            if (!seeded) {
                seedQueue.addLast(value)
                seedSum += value
                if (seedQueue.size == len) {
                    val avg = seedSum / len
                    seedQueue.clear()
                    seedSum = 0.0
                    if (avg.isFinite()) {
                        rma = avg
                        seeded = true
                        return rma
                    }
                    return Double.NaN
                }
                return Double.NaN
            }
            val nextRma = (rma * (len - 1) + value) / len
            return if (nextRma.isFinite()) {
                rma = nextRma
                rma
            } else {
                Double.NaN
            }
        }
    }

    private class HullState {
        private var wmaHalf = WindowState(1)
        private var wmaFull = WindowState(1)
        private var wmaFinal = WindowState(1)
        private var activeLen = -1

        fun next(value: Double, len: Int, maxBars: Int, chargeOps: (Int) -> Unit): Double {
            val halfLen = max(1, len / 2)
            val sqrtLen = max(1, sqrt(len.toDouble()).roundToInt())
            if (len > maxBars || sqrtLen > maxBars) return Double.NaN
            val scanCost = len + halfLen + sqrtLen
            if (len != activeLen) {
                chargeOps(scanCost)
                activeLen = len
                wmaHalf = WindowState(halfLen)
                wmaFull = WindowState(len)
                wmaFinal = WindowState(sqrtLen)
            }
            chargeOps(scanCost)
            wmaHalf.push(value, halfLen)
            wmaFull.push(value, len)
            val h = wmaHalf.wmaOrNaN(halfLen)
            val f = wmaFull.wmaOrNaN(len)
            val diff = if (h.isFinite() && f.isFinite()) (2.0 * h - f).takeIfFinite() else Double.NaN
            wmaFinal.push(diff, sqrtLen)
            return wmaFinal.wmaOrNaN(sqrtLen)
        }
    }

    private class TrueRangeState {
        private var prevClose = Double.NaN

        fun next(high: Double, close: Double, low: Double): Double {
            if (!high.isFinite() || !close.isFinite() || !low.isFinite()) {
                prevClose = close
                return Double.NaN
            }
            val tr = if (!prevClose.isFinite()) {
                high - low
            } else {
                max(high, prevClose) - min(low, prevClose)
            }
            prevClose = close
            return tr.takeIfFinite()
        }
    }

    private class AtrState {
        private val trState = TrueRangeState()
        private val wilders = WildersState()

        fun next(high: Double, close: Double, low: Double, len: Int): Double {
            val tr = trState.next(high, close, low)
            return wilders.next(tr, len)
        }
    }

    private class RsiState {
        private var activeLen = -1
        private var prevPrice = Double.NaN
        private var seeded = false
        private var deltaCount = 0
        private var sumGain = 0.0
        private var sumLoss = 0.0
        private var avgGain = Double.NaN
        private var avgLoss = Double.NaN

        fun next(price: Double, len: Int): Double {
            if (len != activeLen) {
                activeLen = len
                reset()
            }
            if (!price.isFinite()) {
                reset()
                return Double.NaN
            }
            if (!prevPrice.isFinite()) {
                prevPrice = price
                return Double.NaN
            }
            val delta = price - prevPrice
            prevPrice = price
            val gain = if (delta > 0.0) delta else 0.0
            val loss = if (delta < 0.0) -delta else 0.0

            if (!seeded) {
                sumGain += gain
                sumLoss += loss
                deltaCount++
                if (deltaCount == len) {
                    avgGain = sumGain / len
                    avgLoss = sumLoss / len
                    seeded = true
                    return computeRsi()
                }
                return Double.NaN
            }

            avgGain = (avgGain * (len - 1) + gain) / len
            avgLoss = (avgLoss * (len - 1) + loss) / len
            return computeRsi()
        }

        private fun computeRsi(): Double {
            if (!avgGain.isFinite() || !avgLoss.isFinite()) return Double.NaN
            if (avgLoss == 0.0 && avgGain == 0.0) return 50.0
            if (avgLoss == 0.0) return 100.0
            val rs = avgGain / avgLoss
            val rsi = 100.0 - (100.0 / (1.0 + rs))
            return rsi.takeIfFinite()
        }

        private fun reset() {
            prevPrice = Double.NaN
            seeded = false
            deltaCount = 0
            sumGain = 0.0
            sumLoss = 0.0
            avgGain = Double.NaN
            avgLoss = Double.NaN
        }
    }

    private class CrossState {
        var lastBarIndex: Int = -2
        var prevA: Double = Double.NaN
        var prevB: Double = Double.NaN
    }
}

internal fun Double.takeIfFinite(): Double = if (this.isFinite()) this else Double.NaN
