package com.schwabquant.app.core.quant.thinkscript

import java.math.BigDecimal
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

@Singleton
class ThinkScriptEvaluator @Inject constructor() {

    private sealed interface TsValue {
        data class Num(val value: Double) : TsValue
        data class Str(val value: String) : TsValue
        data class Style(val style: ThinkScriptPlotStyle) : TsValue
    }

    private sealed class EvalAbortException : RuntimeException() {
        class BudgetExceeded : EvalAbortException()
        class Cancelled : EvalAbortException()
        class RuntimeError(val diagnostic: ThinkScriptDiagnostic) : EvalAbortException()
    }

    private data class PlotMeta(
        val displayName: String,
        var colorHex: String,
        var lineWidth: Int = 2,
        var style: ThinkScriptPlotStyle = ThinkScriptPlotStyle.LINE,
        var isHidden: Boolean = false
    )

    private data class CloudMeta(
        val name: String,
        val s1Expr: ThinkScriptExpr,
        val s2Expr: ThinkScriptExpr,
        val posColorExpr: ThinkScriptExpr?,
        val negColorExpr: ThinkScriptExpr?,
        val series1: DoubleArray,
        val series2: DoubleArray
    )

    fun validate(sourceCode: String): ThinkScriptValidationResult {
        val program = ThinkScriptParser.parse(sourceCode)
        return ThinkScriptValidationResult(
            placement = program.placement,
            hideOnDaily = program.hideOnDaily,
            inputs = program.inputs,
            diagnostics = program.diagnostics
        )
    }

    fun evaluate(
        sourceCode: String,
        bars: List<ThinkScriptBar>,
        isIntraday: Boolean,
        inputOverrides: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult {
        val program = ThinkScriptParser.parse(sourceCode)
        val diagnostics = program.diagnostics.toMutableList()

        if (diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }) {
            return ThinkScriptEvalResult(
                placement = program.placement,
                hideOnDaily = program.hideOnDaily,
                inputs = program.inputs,
                plots = emptyList(),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = diagnostics,
                opsExecuted = 0,
                truncatedByBudget = false,
                abortedByCancellation = false
            )
        }

        if (program.hideOnDaily && !isIntraday) {
            return ThinkScriptEvalResult(
                placement = program.placement,
                hideOnDaily = true,
                inputs = program.inputs,
                plots = emptyList(),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = diagnostics,
                opsExecuted = 0,
                truncatedByBudget = false,
                abortedByCancellation = false
            )
        }

        if (isCancelled()) {
            diagnostics += ThinkScriptDiagnostic(
                line = 1,
                column = 1,
                severity = ThinkScriptDiagnosticSeverity.WARNING,
                message = "Evaluation cancelled"
            )
            return ThinkScriptEvalResult(
                placement = program.placement,
                hideOnDaily = program.hideOnDaily,
                inputs = program.inputs,
                plots = emptyList(),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = diagnostics,
                opsExecuted = 0,
                truncatedByBudget = false,
                abortedByCancellation = true
            )
        }

        val overrideLookup = HashMap<String, String>(inputOverrides.size)
        for ((k, v) in inputOverrides) {
            overrideLookup[k.lowercase(Locale.ROOT)] = v
        }

        val barCount = bars.size
        val vwapSeries = ThinkScriptBuiltins.computeVwapSeries(bars, isIntraday)
        val rollingState = ThinkScriptRollingState(barCount)

        val inputValues = HashMap<String, TsValue>()
        val inputSeriesOverrides = HashMap<String, String>()
        val dynamicInputSeries = HashMap<String, DoubleArray>()
        val seriesMap = HashMap<String, DoubleArray>()

        val plotMetas = LinkedHashMap<String, PlotMeta>()
        val plotNamesCapped = mutableListOf<String>()
        var plotLimitWarned = false

        val cloudMetas = mutableListOf<CloudMeta>()
        var cloudLimitWarned = false

        val labelStmts = mutableListOf<ThinkScriptStmt.AddLabelStmt>()
        var labelLimitWarned = false

        val plotPropertyStmts = mutableListOf<ThinkScriptStmt.PlotPropertyStmt>()

        for (stmt in program.statements) {
            when (stmt) {
                is ThinkScriptStmt.InputStmt -> {
                    val lower = stmt.name.lowercase(Locale.ROOT)
                    val overrideRaw = overrideLookup[lower]
                    if (overrideRaw != null) {
                        val parsed = parseInputOverride(stmt.spec, stmt.defaultExpr, overrideRaw, stmt, diagnostics)
                        if (parsed is TsValue.Str && stmt.defaultExpr is ThinkScriptExpr.IdentifierExpr &&
                            overrideRaw.trim().lowercase(Locale.ROOT) in ThinkScriptBuiltins.BUILTIN_SERIES
                        ) {
                            inputSeriesOverrides[lower] = overrideRaw.trim().lowercase(Locale.ROOT)
                        } else if (parsed != null) {
                            inputValues[lower] = parsed
                        }
                    }
                }
                is ThinkScriptStmt.DefStmt,
                is ThinkScriptStmt.RecStmt -> {
                    val name = if (stmt is ThinkScriptStmt.DefStmt) stmt.name else (stmt as ThinkScriptStmt.RecStmt).name
                    seriesMap[name.lowercase(Locale.ROOT)] = DoubleArray(barCount) { Double.NaN }
                }
                is ThinkScriptStmt.PlotStmt -> {
                    val lower = stmt.name.lowercase(Locale.ROOT)
                    seriesMap[lower] = DoubleArray(barCount) { Double.NaN }
                    if (plotNamesCapped.size < ThinkScriptLimits.MAX_PLOTS_PER_SCRIPT) {
                        val idx = plotNamesCapped.size
                        val defaultColor = ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[idx % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
                        plotNamesCapped += lower
                        plotMetas[lower] = PlotMeta(
                            displayName = ThinkScriptSanitizer.sanitizePlotName(stmt.name).ifEmpty { "Plot ${idx + 1}" },
                            colorHex = defaultColor
                        )
                    } else if (!plotLimitWarned) {
                        plotLimitWarned = true
                        diagnostics += ThinkScriptDiagnostic(
                            line = stmt.line,
                            column = stmt.column,
                            severity = ThinkScriptDiagnosticSeverity.WARNING,
                            message = "Plot limit of ${ThinkScriptLimits.MAX_PLOTS_PER_SCRIPT} exceeded; extra plots ignored"
                        )
                    }
                }
                is ThinkScriptStmt.PlotPropertyStmt -> {
                    plotPropertyStmts += stmt
                }
                is ThinkScriptStmt.AddCloudStmt -> {
                    if (cloudMetas.size < ThinkScriptLimits.MAX_CLOUDS_PER_SCRIPT) {
                        val bound = bindCloudArgs(stmt.args)
                        val s1 = bound.first
                        val s2 = bound.second
                        if (s1 != null && s2 != null) {
                            val idx = cloudMetas.size
                            cloudMetas += CloudMeta(
                                name = "Cloud ${idx + 1}",
                                s1Expr = s1,
                                s2Expr = s2,
                                posColorExpr = bound.third,
                                negColorExpr = bound.fourth,
                                series1 = DoubleArray(barCount) { Double.NaN },
                                series2 = DoubleArray(barCount) { Double.NaN }
                            )
                        }
                    } else if (!cloudLimitWarned) {
                        cloudLimitWarned = true
                        diagnostics += ThinkScriptDiagnostic(
                            line = stmt.line,
                            column = stmt.column,
                            severity = ThinkScriptDiagnosticSeverity.WARNING,
                            message = "Cloud limit of ${ThinkScriptLimits.MAX_CLOUDS_PER_SCRIPT} exceeded; extra clouds ignored"
                        )
                    }
                }
                is ThinkScriptStmt.AddLabelStmt -> {
                    if (labelStmts.size < ThinkScriptLimits.MAX_LABELS_PER_SCRIPT) {
                        labelStmts += stmt
                    } else if (!labelLimitWarned) {
                        labelLimitWarned = true
                        diagnostics += ThinkScriptDiagnostic(
                            line = stmt.line,
                            column = stmt.column,
                            severity = ThinkScriptDiagnosticSeverity.WARNING,
                            message = "Label limit of ${ThinkScriptLimits.MAX_LABELS_PER_SCRIPT} exceeded; extra labels ignored"
                        )
                    }
                }
            }
        }

        val ctx = EvalContext(
            bars = bars,
            vwapSeries = vwapSeries,
            rollingState = rollingState,
            inputValues = inputValues,
            inputSeriesOverrides = inputSeriesOverrides,
            dynamicInputSeries = dynamicInputSeries,
            seriesMap = seriesMap,
            diagnostics = diagnostics,
            isCancelled = isCancelled
        )

        // Resolve non-overridden inputs once if constant/series-alias, or per-bar if dynamic expression
        val dynamicInputStmts = mutableListOf<ThinkScriptStmt.InputStmt>()
        for (stmt in program.statements) {
            if (stmt is ThinkScriptStmt.InputStmt) {
                val lower = stmt.name.lowercase(Locale.ROOT)
                if (!inputValues.containsKey(lower) && !inputSeriesOverrides.containsKey(lower)) {
                    if (stmt.defaultExpr is ThinkScriptExpr.IdentifierExpr) {
                        val refLower = stmt.defaultExpr.name.lowercase(Locale.ROOT)
                        if (refLower in ThinkScriptBuiltins.BUILTIN_SERIES) {
                            inputSeriesOverrides[lower] = refLower
                        } else if (inputSeriesOverrides.containsKey(refLower)) {
                            inputSeriesOverrides[lower] = inputSeriesOverrides[refLower]!!
                        } else if (barCount == 0) {
                            try {
                                inputValues[lower] = ctx.evalExpr(stmt.defaultExpr, -1)
                            } catch (_: EvalAbortException) {
                                // Ignore on empty bars
                            }
                        } else {
                            dynamicInputSeries[lower] = DoubleArray(barCount) { Double.NaN }
                            dynamicInputStmts += stmt
                        }
                    } else if (isConstantLiteralExpr(stmt.defaultExpr) || barCount == 0) {
                        try {
                            inputValues[lower] = ctx.evalExpr(stmt.defaultExpr, -1)
                        } catch (_: EvalAbortException) {
                            // Ignore on empty bars
                        }
                    } else {
                        dynamicInputSeries[lower] = DoubleArray(barCount) { Double.NaN }
                        dynamicInputStmts += stmt
                    }
                }
            }
        }

        var truncatedByBudget = false
        var abortedByCancellation = false
        var runtimeErrorOccurred = false

        try {
            for (barIndex in bars.indices) {
                if (isCancelled()) {
                    throw EvalAbortException.Cancelled()
                }
                for (inStmt in dynamicInputStmts) {
                    val lower = inStmt.name.lowercase(Locale.ROOT)
                    val evaluated = ctx.evalExpr(inStmt.defaultExpr, barIndex)
                    inputValues[lower] = evaluated
                    dynamicInputSeries[lower]?.set(barIndex, asNumber(evaluated))
                }
                for (stmt in program.statements) {
                    when (stmt) {
                        is ThinkScriptStmt.DefStmt -> {
                            val v = asNumber(ctx.evalExpr(stmt.expr, barIndex))
                            seriesMap[stmt.name.lowercase(Locale.ROOT)]!![barIndex] = v
                        }
                        is ThinkScriptStmt.RecStmt -> {
                            val v = asNumber(ctx.evalExpr(stmt.expr, barIndex))
                            seriesMap[stmt.name.lowercase(Locale.ROOT)]!![barIndex] = v
                        }
                        is ThinkScriptStmt.PlotStmt -> {
                            val v = asNumber(ctx.evalExpr(stmt.expr, barIndex))
                            seriesMap[stmt.name.lowercase(Locale.ROOT)]!![barIndex] = v
                        }
                        else -> Unit
                    }
                }
                for (cloud in cloudMetas) {
                    cloud.series1[barIndex] = asNumber(ctx.evalExpr(cloud.s1Expr, barIndex))
                    cloud.series2[barIndex] = asNumber(ctx.evalExpr(cloud.s2Expr, barIndex))
                }
            }

            val lastBarIndex = bars.lastIndex
            for (propStmt in plotPropertyStmts) {
                val meta = plotMetas[propStmt.plotName.lowercase(Locale.ROOT)] ?: continue
                when (propStmt.property) {
                    ThinkScriptPlotPropertyKind.HIDE -> meta.isHidden = true
                    ThinkScriptPlotPropertyKind.SET_DEFAULT_COLOR -> {
                        val expr = propStmt.arg ?: continue
                        val evaluated = ctx.evalExpr(expr, lastBarIndex)
                        if (evaluated is TsValue.Str) {
                            meta.colorHex = ThinkScriptSanitizer.sanitizeHexColor(evaluated.value, meta.colorHex)
                        }
                    }
                    ThinkScriptPlotPropertyKind.SET_LINE_WEIGHT -> {
                        val expr = propStmt.arg ?: continue
                        val weight = asNumber(ctx.evalExpr(expr, lastBarIndex))
                        if (weight.isFinite()) {
                            meta.lineWidth = weight.roundToInt().coerceIn(1, 5)
                        }
                    }
                    ThinkScriptPlotPropertyKind.SET_PAINTING_STRATEGY,
                    ThinkScriptPlotPropertyKind.SET_STYLE -> {
                        val expr = propStmt.arg ?: continue
                        val evaluated = ctx.evalExpr(expr, lastBarIndex)
                        if (evaluated is TsValue.Style) {
                            meta.style = evaluated.style
                        }
                    }
                }
            }
        } catch (_: EvalAbortException.BudgetExceeded) {
            truncatedByBudget = true
            diagnostics += ThinkScriptDiagnostic(
                line = 1,
                column = 1,
                severity = ThinkScriptDiagnosticSeverity.WARNING,
                message = "Evaluation stopped: operation budget (${ThinkScriptLimits.MAX_EVAL_OPS}) exceeded"
            )
        } catch (_: EvalAbortException.Cancelled) {
            abortedByCancellation = true
            diagnostics += ThinkScriptDiagnostic(
                line = 1,
                column = 1,
                severity = ThinkScriptDiagnosticSeverity.WARNING,
                message = "Evaluation cancelled"
            )
        } catch (e: EvalAbortException.RuntimeError) {
            runtimeErrorOccurred = true
            diagnostics += e.diagnostic
        }

        val plotsOut = if (!runtimeErrorOccurred) {
            plotNamesCapped.mapNotNull { lower ->
                val meta = plotMetas[lower] ?: return@mapNotNull null
                val rawSeries = seriesMap[lower] ?: DoubleArray(barCount) { Double.NaN }
                val mappedValues = List<Double?>(rawSeries.size) { idx ->
                    val v = rawSeries[idx]
                    if (v.isFinite()) v else null
                }
                ThinkScriptPlotOutput(
                    name = meta.displayName,
                    values = mappedValues,
                    colorHex = meta.colorHex,
                    lineWidth = meta.lineWidth,
                    style = meta.style,
                    isHidden = meta.isHidden
                )
            }
        } else {
            emptyList()
        }

        val cloudsOut = if (!runtimeErrorOccurred && !truncatedByBudget && !abortedByCancellation) {
            cloudMetas.map { cloud ->
                val lastIdx = bars.lastIndex
                val posHex = cloud.posColorExpr?.let { expr ->
                    try {
                        (ctx.evalExpr(expr, lastIdx) as? TsValue.Str)?.value
                    } catch (_: EvalAbortException) {
                        null
                    }
                }
                val negHex = cloud.negColorExpr?.let { expr ->
                    try {
                        (ctx.evalExpr(expr, lastIdx) as? TsValue.Str)?.value
                    } catch (_: EvalAbortException) {
                        null
                    }
                }
                ThinkScriptCloudOutput(
                    name = cloud.name,
                    series1 = List(cloud.series1.size) { idx ->
                        val v = cloud.series1[idx]
                        if (v.isFinite()) v else null
                    },
                    series2 = List(cloud.series2.size) { idx ->
                        val v = cloud.series2[idx]
                        if (v.isFinite()) v else null
                    },
                    positiveColorHex = ThinkScriptSanitizer.sanitizeHexColor(posHex, "#22C55E"),
                    negativeColorHex = ThinkScriptSanitizer.sanitizeHexColor(negHex, "#EF4444")
                )
            }
        } else {
            emptyList()
        }

        val labelsOut = if (bars.isNotEmpty() && !truncatedByBudget && !abortedByCancellation &&
            diagnostics.none { it.severity == ThinkScriptDiagnosticSeverity.ERROR }
        ) {
            val lastIdx = bars.lastIndex
            labelStmts.mapNotNull { labelStmt ->
                try {
                    val (visExpr, textExpr, colorExpr) = bindLabelArgs(labelStmt.args)
                    if (visExpr == null || textExpr == null) return@mapNotNull null
                    val visVal = ctx.evalExpr(visExpr, lastIdx)
                    if (!isTruthy(visVal)) return@mapNotNull null
                    val textVal = ctx.evalExpr(textExpr, lastIdx)
                    val rawText = toDisplayString(textVal)
                    val safeText = ThinkScriptSanitizer.sanitizeLabelText(rawText)
                    val rawColor = colorExpr?.let { (ctx.evalExpr(it, lastIdx) as? TsValue.Str)?.value }
                    val safeColor = ThinkScriptSanitizer.sanitizeHexColor(rawColor, "#EAB308")
                    ThinkScriptLabelOutput(text = safeText, colorHex = safeColor)
                } catch (_: EvalAbortException) {
                    null
                }
            }
        } else {
            emptyList()
        }

        return ThinkScriptEvalResult(
            placement = program.placement,
            hideOnDaily = program.hideOnDaily,
            inputs = program.inputs,
            plots = plotsOut,
            clouds = cloudsOut,
            labels = labelsOut,
            diagnostics = diagnostics,
            opsExecuted = ctx.opsExecuted,
            truncatedByBudget = truncatedByBudget,
            abortedByCancellation = abortedByCancellation
        )
    }

    private fun isConstantLiteralExpr(expr: ThinkScriptExpr): Boolean = when (expr) {
        is ThinkScriptExpr.NumberLiteral,
        is ThinkScriptExpr.BooleanLiteral,
        is ThinkScriptExpr.StringLiteral,
        is ThinkScriptExpr.NaNLiteral,
        is ThinkScriptExpr.EnumRefExpr -> true
        is ThinkScriptExpr.UnaryExpr ->
            (expr.op == ThinkScriptUnaryOp.MINUS || expr.op == ThinkScriptUnaryOp.PLUS) &&
                expr.operand is ThinkScriptExpr.NumberLiteral
        else -> false
    }

    private fun parseInputOverride(
        spec: ThinkScriptInputSpec,
        defaultExpr: ThinkScriptExpr,
        raw: String,
        stmt: ThinkScriptStmt.InputStmt,
        diagnostics: MutableList<ThinkScriptDiagnostic>
    ): TsValue? {
        val trimmed = raw.trim()
        return when (spec.type) {
            ThinkScriptInputType.INTEGER -> {
                val parsed = trimmed.toLongOrNull()?.toDouble() ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
                if (parsed != null) {
                    TsValue.Num(parsed)
                } else {
                    diagnostics += ThinkScriptDiagnostic(
                        stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                        "Invalid integer override '$raw' for input '${spec.name}'; using default"
                    )
                    null
                }
            }
            ThinkScriptInputType.DOUBLE -> {
                val parsed = trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
                if (parsed != null) {
                    TsValue.Num(parsed)
                } else {
                    diagnostics += ThinkScriptDiagnostic(
                        stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                        "Invalid numeric override '$raw' for input '${spec.name}'; using default"
                    )
                    null
                }
            }
            ThinkScriptInputType.BOOLEAN -> {
                when (trimmed.lowercase(Locale.ROOT)) {
                    "true", "yes", "1" -> TsValue.Num(1.0)
                    "false", "no", "0" -> TsValue.Num(0.0)
                    else -> {
                        diagnostics += ThinkScriptDiagnostic(
                            stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                            "Invalid boolean override '$raw' for input '${spec.name}'; using default"
                        )
                        null
                    }
                }
            }
            ThinkScriptInputType.STRING -> {
                if (defaultExpr is ThinkScriptExpr.IdentifierExpr &&
                    trimmed.lowercase(Locale.ROOT) in ThinkScriptBuiltins.BUILTIN_SERIES
                ) {
                    TsValue.Str(trimmed.lowercase(Locale.ROOT))
                } else {
                    TsValue.Str(trimmed.take(256))
                }
            }
        }
    }

    private data class CloudBoundArgs(
        val first: ThinkScriptExpr?,
        val second: ThinkScriptExpr?,
        val third: ThinkScriptExpr?,
        val fourth: ThinkScriptExpr?
    )

    private fun bindCloudArgs(args: List<ThinkScriptCallArg>): CloudBoundArgs {
        var s1: ThinkScriptExpr? = null
        var s2: ThinkScriptExpr? = null
        var pos: ThinkScriptExpr? = null
        var neg: ThinkScriptExpr? = null
        for ((idx, arg) in args.withIndex()) {
            val name = arg.name?.lowercase(Locale.ROOT)
            if (name == null) {
                when (idx) {
                    0 -> s1 = arg.expr
                    1 -> s2 = arg.expr
                    2 -> pos = arg.expr
                    3 -> neg = arg.expr
                }
            } else {
                when (name) {
                    "data1", "series1" -> s1 = arg.expr
                    "data2", "series2" -> s2 = arg.expr
                    "positivecolor", "poscolor" -> pos = arg.expr
                    "negativecolor", "negcolor" -> neg = arg.expr
                }
            }
        }
        return CloudBoundArgs(s1, s2, pos, neg)
    }

    private fun bindLabelArgs(args: List<ThinkScriptCallArg>): Triple<ThinkScriptExpr?, ThinkScriptExpr?, ThinkScriptExpr?> {
        var vis: ThinkScriptExpr? = null
        var text: ThinkScriptExpr? = null
        var color: ThinkScriptExpr? = null
        for ((idx, arg) in args.withIndex()) {
            val name = arg.name?.lowercase(Locale.ROOT)
            if (name == null) {
                when (idx) {
                    0 -> vis = arg.expr
                    1 -> text = arg.expr
                    2 -> color = arg.expr
                }
            } else {
                when (name) {
                    "visible" -> vis = arg.expr
                    "text" -> text = arg.expr
                    "color" -> color = arg.expr
                }
            }
        }
        return Triple(vis, text, color)
    }

    private inner class EvalContext(
        private val bars: List<ThinkScriptBar>,
        private val vwapSeries: DoubleArray,
        private val rollingState: ThinkScriptRollingState,
        private val inputValues: Map<String, TsValue>,
        private val inputSeriesOverrides: Map<String, String>,
        private val dynamicInputSeries: Map<String, DoubleArray>,
        private val seriesMap: Map<String, DoubleArray>,
        private val diagnostics: MutableList<ThinkScriptDiagnostic>,
        private val isCancelled: () -> Boolean
    ) {
        var opsExecuted: Int = 0
            private set
        private var nextCancelCheckOps: Int = 256

        fun chargeOps(cost: Int) {
            opsExecuted += cost.coerceAtLeast(1)
            if (opsExecuted >= nextCancelCheckOps) {
                nextCancelCheckOps = opsExecuted + 256
                if (isCancelled()) {
                    throw EvalAbortException.Cancelled()
                }
            }
            if (opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS) {
                throw EvalAbortException.BudgetExceeded()
            }
        }

        private fun stepOp() {
            chargeOps(1)
        }

        fun evalExpr(expr: ThinkScriptExpr, barIndex: Int): TsValue {
            stepOp()
            return when (expr) {
                is ThinkScriptExpr.NumberLiteral -> TsValue.Num(expr.value)
                is ThinkScriptExpr.StringLiteral -> TsValue.Str(expr.value.take(256))
                is ThinkScriptExpr.BooleanLiteral -> TsValue.Num(if (expr.value) 1.0 else 0.0)
                is ThinkScriptExpr.NaNLiteral -> TsValue.Num(Double.NaN)
                is ThinkScriptExpr.ErrorExpr -> TsValue.Num(Double.NaN)

                is ThinkScriptExpr.EnumRefExpr -> {
                    val color = ThinkScriptBuiltins.resolveEnumColor(expr.namespace, expr.member)
                    if (color != null) {
                        TsValue.Str(color)
                    } else {
                        val style = ThinkScriptBuiltins.resolveEnumStyle(expr.namespace, expr.member)
                        if (style != null) TsValue.Style(style) else TsValue.Num(Double.NaN)
                    }
                }

                is ThinkScriptExpr.IdentifierExpr -> lookupIdentifier(expr.name, barIndex)

                is ThinkScriptExpr.UnaryExpr -> {
                    val v = evalExpr(expr.operand, barIndex)
                    when (expr.op) {
                        ThinkScriptUnaryOp.PLUS -> TsValue.Num(asNumber(v))
                        ThinkScriptUnaryOp.MINUS -> {
                            val d = asNumber(v)
                            TsValue.Num(if (d.isFinite()) -d else Double.NaN)
                        }
                        ThinkScriptUnaryOp.NOT -> TsValue.Num(if (isTruthy(v)) 0.0 else 1.0)
                    }
                }

                is ThinkScriptExpr.BinaryExpr -> evalBinary(expr, barIndex)

                is ThinkScriptExpr.CrossesExpr -> {
                    val a = asNumber(evalExpr(expr.left, barIndex))
                    val b = asNumber(evalExpr(expr.right, barIndex))
                    TsValue.Num(rollingState.evalCrosses(expr.siteId, barIndex, a, b, expr.isAbove))
                }

                is ThinkScriptExpr.IfExpr -> {
                    val cond = evalExpr(expr.condition, barIndex)
                    if (isTruthy(cond)) {
                        evalExpr(expr.thenBranch, barIndex)
                    } else {
                        evalExpr(expr.elseBranch, barIndex)
                    }
                }

                is ThinkScriptExpr.CallExpr -> evalCall(expr, barIndex)

                is ThinkScriptExpr.IndexExpr -> evalIndex(expr, barIndex)
            }
        }

        private fun lookupIdentifier(name: String, barIndex: Int): TsValue {
            val lower = name.lowercase(Locale.ROOT)
            inputSeriesOverrides[lower]?.let { seriesName ->
                return TsValue.Num(lookupSeriesAt(seriesName, barIndex))
            }
            inputValues[lower]?.let { return it }
            return TsValue.Num(lookupSeriesAt(lower, barIndex))
        }

        private fun lookupSeriesAt(lowerName: String, barIndex: Int): Double {
            if (barIndex < 0 || barIndex >= bars.size) return Double.NaN
            seriesMap[lowerName]?.let { arr ->
                return arr[barIndex]
            }
            val bar = bars[barIndex]
            val v = when (lowerName) {
                "open" -> bar.open
                "high" -> bar.high
                "low" -> bar.low
                "close" -> bar.close
                "volume" -> bar.volume.toDouble()
                "hl2" -> if (bar.high.isFinite() && bar.low.isFinite()) (bar.high + bar.low) / 2.0 else Double.NaN
                "hlc3" -> if (bar.high.isFinite() && bar.low.isFinite() && bar.close.isFinite()) (bar.high + bar.low + bar.close) / 3.0 else Double.NaN
                "ohlc4" -> if (bar.open.isFinite() && bar.high.isFinite() && bar.low.isFinite() && bar.close.isFinite()) (bar.open + bar.high + bar.low + bar.close) / 4.0 else Double.NaN
                "vwap" -> vwapSeries[barIndex]
                else -> Double.NaN
            }
            return v.takeIfFinite()
        }

        private fun evalBinary(expr: ThinkScriptExpr.BinaryExpr, barIndex: Int): TsValue {
            if (expr.op == ThinkScriptBinaryOp.AND) {
                val l = evalExpr(expr.left, barIndex)
                if (!isTruthy(l)) return TsValue.Num(0.0)
                val r = evalExpr(expr.right, barIndex)
                return TsValue.Num(if (isTruthy(r)) 1.0 else 0.0)
            }
            if (expr.op == ThinkScriptBinaryOp.OR) {
                val l = evalExpr(expr.left, barIndex)
                if (isTruthy(l)) return TsValue.Num(1.0)
                val r = evalExpr(expr.right, barIndex)
                return TsValue.Num(if (isTruthy(r)) 1.0 else 0.0)
            }

            val left = evalExpr(expr.left, barIndex)
            val right = evalExpr(expr.right, barIndex)

            if (expr.op == ThinkScriptBinaryOp.ADD && (left is TsValue.Str || right is TsValue.Str)) {
                val joined = (toDisplayString(left) + toDisplayString(right)).take(256)
                return TsValue.Str(joined)
            }

            if ((expr.op == ThinkScriptBinaryOp.EQ || expr.op == ThinkScriptBinaryOp.NEQ) &&
                left is TsValue.Str && right is TsValue.Str
            ) {
                val eq = left.value == right.value
                return TsValue.Num(if ((expr.op == ThinkScriptBinaryOp.EQ) == eq) 1.0 else 0.0)
            }

            val a = asNumber(left)
            val b = asNumber(right)

            return when (expr.op) {
                ThinkScriptBinaryOp.EQ -> TsValue.Num(if (a.isFinite() && b.isFinite() && a == b) 1.0 else 0.0)
                ThinkScriptBinaryOp.NEQ -> TsValue.Num(if (a.isFinite() && b.isFinite()) (if (a != b) 1.0 else 0.0) else (if (a.isFinite() != b.isFinite()) 1.0 else 0.0))
                ThinkScriptBinaryOp.LT -> TsValue.Num(if (a.isFinite() && b.isFinite() && a < b) 1.0 else 0.0)
                ThinkScriptBinaryOp.LTE -> TsValue.Num(if (a.isFinite() && b.isFinite() && a <= b) 1.0 else 0.0)
                ThinkScriptBinaryOp.GT -> TsValue.Num(if (a.isFinite() && b.isFinite() && a > b) 1.0 else 0.0)
                ThinkScriptBinaryOp.GTE -> TsValue.Num(if (a.isFinite() && b.isFinite() && a >= b) 1.0 else 0.0)
                ThinkScriptBinaryOp.ADD -> TsValue.Num(if (a.isFinite() && b.isFinite()) (a + b).takeIfFinite() else Double.NaN)
                ThinkScriptBinaryOp.SUB -> TsValue.Num(if (a.isFinite() && b.isFinite()) (a - b).takeIfFinite() else Double.NaN)
                ThinkScriptBinaryOp.MUL -> TsValue.Num(if (a.isFinite() && b.isFinite()) (a * b).takeIfFinite() else Double.NaN)
                ThinkScriptBinaryOp.DIV -> TsValue.Num(if (a.isFinite() && b.isFinite() && b != 0.0) (a / b).takeIfFinite() else Double.NaN)
                ThinkScriptBinaryOp.MOD -> TsValue.Num(if (a.isFinite() && b.isFinite() && b != 0.0) (a % b).takeIfFinite() else Double.NaN)
                ThinkScriptBinaryOp.AND, ThinkScriptBinaryOp.OR -> TsValue.Num(0.0)
            }
        }

        private fun evalIndex(expr: ThinkScriptExpr.IndexExpr, barIndex: Int): TsValue {
            val offsetNum = asNumber(evalExpr(expr.offset, barIndex))
            if (!offsetNum.isFinite()) {
                return TsValue.Num(Double.NaN)
            }
            if (offsetNum < 0.0) {
                throw EvalAbortException.RuntimeError(
                    ThinkScriptDiagnostic(
                        line = expr.offset.line,
                        column = expr.offset.column,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Negative or look-ahead bar offset ($offsetNum) is not allowed"
                    )
                )
            }
            val offsetInt = if (offsetNum > Int.MAX_VALUE.toDouble()) Int.MAX_VALUE else offsetNum.toInt()
            val targetBar = barIndex - offsetInt

            val target = expr.target
            if (target is ThinkScriptExpr.IdentifierExpr) {
                val lower = target.name.lowercase(Locale.ROOT)
                inputSeriesOverrides[lower]?.let { seriesName ->
                    return TsValue.Num(lookupSeriesAt(seriesName, targetBar))
                }
                dynamicInputSeries[lower]?.let { series ->
                    return TsValue.Num(
                        if (targetBar >= 0 && targetBar <= barIndex && targetBar < series.size) {
                            series[targetBar]
                        } else {
                            Double.NaN
                        }
                    )
                }
                inputValues[lower]?.let { scalar ->
                    return if (targetBar >= 0 && targetBar < bars.size) scalar else TsValue.Num(Double.NaN)
                }
                return TsValue.Num(lookupSeriesAt(lower, targetBar))
            }

            // Evaluate general expression at current bar and read cached history at targetBar
            val currVal = asNumber(evalExpr(target, barIndex))
            rollingState.recordIndexTarget(expr.siteId, barIndex, currVal)
            return TsValue.Num(rollingState.readIndexTarget(expr.siteId, targetBar))
        }

        private fun evalCall(expr: ThinkScriptExpr.CallExpr, barIndex: Int): TsValue {
            val lower = expr.name.lowercase(Locale.ROOT)
            if (lower == "compoundvalue") {
                val boundExprs = ThinkScriptBuiltins.bindArgs("compoundvalue", expr.args.map { it.name to it.expr })
                val lenExpr = boundExprs["length"] ?: return TsValue.Num(Double.NaN)
                val visibleExpr = boundExprs["visibleData"] ?: return TsValue.Num(Double.NaN)
                val histExpr = boundExprs["historicalData"] ?: return TsValue.Num(Double.NaN)

                val lenNum = asNumber(evalExpr(lenExpr, barIndex))
                if (!lenNum.isFinite() || lenNum < 0.0) return TsValue.Num(Double.NaN)
                val len = if (lenNum > Int.MAX_VALUE.toDouble()) Int.MAX_VALUE else lenNum.toInt()
                return if (barIndex < len) {
                    evalExpr(histExpr, barIndex)
                } else {
                    evalExpr(visibleExpr, barIndex)
                }
            }

            val boundExprs = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
            val evaluated = LinkedHashMap<String, TsValue>(boundExprs.size)
            for ((paramName, argExpr) in boundExprs) {
                evaluated[paramName] = evalExpr(argExpr, barIndex)
            }

            fun numArg(name: String, default: Double = Double.NaN): Double =
                evaluated[name]?.let { asNumber(it) } ?: default

            val onLengthExceeded: (Long) -> Unit = { requested ->
                diagnostics += ThinkScriptDiagnostic(
                    line = expr.line,
                    column = expr.column,
                    severity = ThinkScriptDiagnosticSeverity.WARNING,
                    message = "'${expr.name}' window length ($requested) exceeds maximum limit of ${ThinkScriptLimits.MAX_WINDOW_LENGTH}"
                )
            }

            return when (lower) {
                "barnumber" -> TsValue.Num(if (barIndex >= 0) (barIndex + 1).toDouble() else Double.NaN)
                "vwap" -> TsValue.Num(lookupSeriesAt("vwap", barIndex))
                "isnan" -> TsValue.Num(ThinkScriptBuiltins.isNaNValue(numArg("data")))
                "absvalue", "abs" -> TsValue.Num(ThinkScriptBuiltins.absValue(numArg("value")))
                "sqrt" -> TsValue.Num(ThinkScriptBuiltins.sqrtValue(numArg("value")))
                "log" -> TsValue.Num(ThinkScriptBuiltins.logValue(numArg("value")))
                "exp" -> TsValue.Num(ThinkScriptBuiltins.expValue(numArg("value")))
                "power" -> TsValue.Num(ThinkScriptBuiltins.powerValue(numArg("value"), numArg("power")))
                "sqr" -> TsValue.Num(ThinkScriptBuiltins.sqrValue(numArg("value")))
                "max" -> TsValue.Num(ThinkScriptBuiltins.maxValue(numArg("first"), numArg("second")))
                "min" -> TsValue.Num(ThinkScriptBuiltins.minValue(numArg("first"), numArg("second")))
                "round" -> TsValue.Num(ThinkScriptBuiltins.roundValue(numArg("number"), numArg("numberOfDigits", 0.0)))
                "floor" -> TsValue.Num(ThinkScriptBuiltins.floorValue(numArg("value")))
                "ceil" -> TsValue.Num(ThinkScriptBuiltins.ceilValue(numArg("value")))
                "sign" -> TsValue.Num(ThinkScriptBuiltins.signValue(numArg("value")))
                "between" -> TsValue.Num(ThinkScriptBuiltins.betweenValue(numArg("value"), numArg("min"), numArg("max")))

                "sum" -> TsValue.Num(rollingState.evalSum(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "highest" -> TsValue.Num(rollingState.evalHighest(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "lowest" -> TsValue.Num(rollingState.evalLowest(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "stdev" -> TsValue.Num(rollingState.evalStDev(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "average", "simplemovingavg" -> TsValue.Num(rollingState.evalAverage(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "expaverage" -> TsValue.Num(rollingState.evalExpAverage(expr.siteId, numArg("data"), numArg("length"), onLengthExceeded))
                "wildersaverage" -> TsValue.Num(rollingState.evalWildersAverage(expr.siteId, numArg("data"), numArg("length"), onLengthExceeded))
                "wma" -> TsValue.Num(rollingState.evalWma(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "hullmovingavg" -> TsValue.Num(rollingState.evalHullMovingAvg(expr.siteId, numArg("data"), numArg("length"), ::chargeOps, onLengthExceeded))
                "truerange" -> TsValue.Num(rollingState.evalTrueRange(expr.siteId, numArg("high"), numArg("close"), numArg("low")))
                "atr" -> {
                    val high = lookupSeriesAt("high", barIndex)
                    val close = lookupSeriesAt("close", barIndex)
                    val low = lookupSeriesAt("low", barIndex)
                    TsValue.Num(rollingState.evalAtr(expr.siteId, high, close, low, numArg("length", 14.0), onLengthExceeded))
                }
                "rsi" -> {
                    val len = numArg("length", 14.0)
                    val price = evaluated["price"]?.let { asNumber(it) } ?: lookupSeriesAt("close", barIndex)
                    TsValue.Num(rollingState.evalRsi(expr.siteId, len, price, onLengthExceeded))
                }
                "createcolor" -> {
                    val hex = ThinkScriptBuiltins.createColorHex(
                        numArg("red"),
                        numArg("green"),
                        numArg("blue")
                    )
                    TsValue.Str(hex)
                }
                else -> TsValue.Num(Double.NaN)
            }
        }
    }

    private fun asNumber(v: TsValue): Double = when (v) {
        is TsValue.Num -> if (v.value.isFinite()) v.value else Double.NaN
        is TsValue.Str, is TsValue.Style -> Double.NaN
    }

    private fun isTruthy(v: TsValue): Boolean = when (v) {
        is TsValue.Num -> v.value.isFinite() && v.value != 0.0
        is TsValue.Str -> v.value.isNotEmpty()
        is TsValue.Style -> true
    }

    private fun toDisplayString(v: TsValue): String = when (v) {
        is TsValue.Str -> v.value
        is TsValue.Style -> v.style.name
        is TsValue.Num -> {
            val d = v.value
            if (!d.isFinite()) {
                "NaN"
            } else if (d == floor(d) && abs(d) <= 9_007_199_254_740_992.0) {
                d.toLong().toString()
            } else {
                BigDecimal.valueOf(d).stripTrailingZeros().toPlainString()
            }
        }
    }
}
