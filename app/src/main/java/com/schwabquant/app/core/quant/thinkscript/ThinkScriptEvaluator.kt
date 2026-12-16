package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.studies.ToSStudyMath
import java.math.RoundingMode
import java.util.Collections
import java.util.IdentityHashMap
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Singleton
class ThinkScriptEvaluator @Inject constructor() {

    private sealed interface TsVal {
        data class ScalarNum(val value: Double) : TsVal
        data class ScalarStr(val value: String) : TsVal
        data class ScalarColor(val argb: Int, val hex: String) : TsVal
        data class ScalarEnum(val namespace: String, val member: String) : TsVal
        data class ScalarStyle(
            val paintingStrategy: ThinkScriptPaintingStrategy? = null,
            val curveStyle: ThinkScriptCurveStyle? = null
        ) : TsVal

        data class SeriesNum(val values: DoubleArray, val context: AggregationContext) : TsVal
        data class SeriesStr(val values: Array<String>, val context: AggregationContext) : TsVal
        data class SeriesColor(val argbs: IntArray, val context: AggregationContext) : TsVal
        data class RefPlots(
            val defaultPlotName: String,
            val plots: Map<String, DoubleArray>,
            val context: AggregationContext
        ) : TsVal
    }

    private sealed class EvalAbortException : RuntimeException() {
        class BudgetExceeded : EvalAbortException()
        class Cancelled : EvalAbortException()
        class RuntimeError(val diagnostic: ThinkScriptDiagnostic) : EvalAbortException()
    }

    private data class PlotMeta(
        val displayName: String,
        var colorHex: String,
        var colorArgb: Int,
        var lineWidth: Int = 2,
        var paintingStrategy: ThinkScriptPaintingStrategy = ThinkScriptPaintingStrategy.LINE,
        var curveStyle: ThinkScriptCurveStyle = ThinkScriptCurveStyle.FIRM,
        var style: ThinkScriptPlotStyle = ThinkScriptPlotStyle.LINE,
        var isHidden: Boolean = false,
        var hidingMask: BooleanArray? = null,
        var hideBubble: Boolean = false,
        var hideTitle: Boolean = false,
        var barColorsArgb: IntArray? = null,
        val definedColors: MutableMap<String, Pair<Int, String>> = HashMap()
    )

    private data class CloudMeta(
        val name: String,
        val s1Expr: ThinkScriptExpr,
        val s2Expr: ThinkScriptExpr,
        val posColorExpr: ThinkScriptExpr?,
        val negColorExpr: ThinkScriptExpr?,
        var series1: DoubleArray,
        var series2: DoubleArray
    )

    private data class UnifiedColorOperands(
        val thenArr: IntArray,
        val elseArr: IntArray,
        val context: AggregationContext,
        val size: Int
    )

    private data class CloudBoundArgs(
        val first: ThinkScriptExpr?,
        val second: ThinkScriptExpr?,
        val third: ThinkScriptExpr?,
        val fourth: ThinkScriptExpr?,
        val showBorder: ThinkScriptExpr? = null
    )

    private data class BubbleBoundArgs(
        val cond: ThinkScriptExpr?,
        val price: ThinkScriptExpr?,
        val text: ThinkScriptExpr?,
        val color: ThinkScriptExpr?,
        val up: ThinkScriptExpr?
    )

    private data class AddOrderBoundArgs(
        val type: ThinkScriptExpr?,
        val condition: ThinkScriptExpr?,
        val price: ThinkScriptExpr?,
        val tradeSize: ThinkScriptExpr?,
        val tickColor: ThinkScriptExpr?,
        val arrowColor: ThinkScriptExpr?,
        val name: ThinkScriptExpr?
    )

    private data class VerticalLineBoundArgs(
        val visible: ThinkScriptExpr?,
        val text: ThinkScriptExpr?,
        val color: ThinkScriptExpr?,
        val stroke: ThinkScriptExpr?
    )

    fun validate(sourceCode: String): ThinkScriptValidationResult =
        validate(sourceCode, ThinkScriptEvalOptions(allowLookAhead = false))

    fun validate(sourceCode: String, options: ThinkScriptEvalOptions): ThinkScriptValidationResult =
        CompiledThinkScript(ThinkScriptParser.parse(sourceCode, options), options).toValidationResult()

    fun evaluate(
        sourceCode: String,
        bars: List<ThinkScriptBar>,
        isIntraday: Boolean,
        inputOverrides: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult {
        val periodMs = BarSeriesData.inferPeriodMs(bars, isIntraday)
        val primary = BarSeriesData.fromThinkScriptBars(bars, periodMs)
        val context = MultiTimeframeBarContext(
            symbol = "CHART",
            primary = primary,
            isIntraday = isIntraday
        )
        return evaluateMultiTimeframe(
            sourceCode = sourceCode,
            context = context,
            inputOverrides = inputOverrides,
            options = ThinkScriptEvalOptions(allowLookAhead = false),
            isCancelled = isCancelled
        )
    }

    fun evaluateMultiTimeframe(
        sourceCode: String,
        context: MultiTimeframeBarContext,
        inputOverrides: Map<String, String> = emptyMap(),
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = false),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult {
        val compiled = CompiledThinkScript(ThinkScriptParser.parse(sourceCode, options), options)
        return evaluateCompiled(
            compiled = compiled,
            context = context,
            inputOverrides = inputOverrides,
            isCancelled = isCancelled
        )
    }

    fun evaluateCompiled(
        compiled: CompiledThinkScript,
        context: MultiTimeframeBarContext,
        inputOverrides: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult {
        val program = compiled.program
        val diagnostics = program.diagnostics.toMutableList()

        if (diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }) {
            return emptyEvalResult(program, diagnostics, opsExecuted = 0, truncatedByBudget = false, abortedByCancellation = false)
        }

        if ((program.hideOnDaily && !context.isIntraday) || (program.hideOnIntraday && context.isIntraday)) {
            return emptyEvalResult(program, diagnostics, opsExecuted = 0, truncatedByBudget = false, abortedByCancellation = false)
        }

        if (isCancelled()) {
            diagnostics += ThinkScriptDiagnostic(
                line = 1,
                column = 1,
                severity = ThinkScriptDiagnosticSeverity.WARNING,
                message = "Evaluation cancelled"
            )
            return emptyEvalResult(program, diagnostics, opsExecuted = 0, truncatedByBudget = false, abortedByCancellation = true)
        }

        val session = EvalSession(
            program = program,
            mtfContext = context,
            inputOverrides = inputOverrides,
            options = compiled.options,
            diagnostics = diagnostics,
            isCancelled = isCancelled
        )
        return session.run()
    }

    private fun emptyEvalResult(
        program: ThinkScriptProgram,
        diagnostics: List<ThinkScriptDiagnostic>,
        opsExecuted: Int,
        truncatedByBudget: Boolean,
        abortedByCancellation: Boolean
    ): ThinkScriptEvalResult = ThinkScriptEvalResult(
        placement = program.placement,
        hideOnDaily = program.hideOnDaily,
        inputs = program.inputs,
        plots = emptyList(),
        clouds = emptyList(),
        labels = emptyList(),
        diagnostics = diagnostics,
        opsExecuted = opsExecuted,
        truncatedByBudget = truncatedByBudget,
        abortedByCancellation = abortedByCancellation,
        hideOnIntraday = program.hideOnIntraday,
        declareFlags = program.declareFlags
    )

    private inner class EvalSession(
        private val program: ThinkScriptProgram,
        private val mtfContext: MultiTimeframeBarContext,
        inputOverrides: Map<String, String>,
        private val options: ThinkScriptEvalOptions,
        private val diagnostics: MutableList<ThinkScriptDiagnostic>,
        private val isCancelled: () -> Boolean
    ) {
        private val primary = mtfContext.primary
        private val barCount = primary.size
        private val overrideLookup = HashMap<String, String>(inputOverrides.size).apply {
            for ((k, v) in inputOverrides) put(k.lowercase(Locale.ROOT), v)
        }

        private val cachedResampled = HashMap<SecondarySeriesKey, BarSeriesData>()
        private val vwapCache = HashMap<AggregationContext, DoubleArray>()
        private val projectedCache = HashMap<Pair<DoubleArray, SecondarySeriesKey>, DoubleArray>()
        private val activeRecArrays = Collections.newSetFromMap(IdentityHashMap<DoubleArray, Boolean>())

        private val env = HashMap<String, TsVal>()
        private val inputSeriesAlias = HashMap<String, String>()
        private val plotMetas = LinkedHashMap<String, PlotMeta>()
        private val plotNamesOrderedCapped = mutableListOf<String>()
        private val cloudMetas = mutableListOf<CloudMeta>()
        private val labelsOut = mutableListOf<ThinkScriptLabelOutput>()
        private val bubblesOut = mutableListOf<ThinkScriptBubbleOutput>()
        private val verticalLinesOut = mutableListOf<ThinkScriptVerticalLineOutput>()
        private val orderMarkersOut = mutableListOf<ThinkScriptOrderMarkerOutput>()
        private val alertsOut = mutableListOf<ThinkScriptAlertOutput>()
        private val globalColors = HashMap<String, Pair<Int, String>>()
        private val activeScripts = HashSet<String>()
        private var scriptCallDepth = 0
        private var barPriceColorsArgb: IntArray? = null
        private var backgroundColorHex: String? = null

        private val overlayStmts = mutableListOf<ThinkScriptStmt.OverlayCallStmt>()

        private var plotLimitWarned = false
        private var cloudLimitWarned = false
        private var labelLimitWarned = false
        private val warnedOversizedSites = HashSet<Int>()

        var opsExecuted: Int = 0
            private set
        private var nextCancelCheckOps: Int = 256

        fun chargeOps(cost: Int) {
            chargeOps(cost.toLong())
        }

        fun chargeOps(cost: Long) {
            var remaining = cost.coerceAtLeast(1L)
            while (remaining > 0L) {
                val step = min(remaining, 256L).toInt()
                opsExecuted = (opsExecuted.toLong() + step).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                remaining -= step.toLong()
                if (opsExecuted >= nextCancelCheckOps) {
                    nextCancelCheckOps = (opsExecuted.toLong() + 256L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
                    if (isCancelled()) {
                        throw EvalAbortException.Cancelled()
                    }
                }
                if (opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS) {
                    throw EvalAbortException.BudgetExceeded()
                }
            }
        }

        fun chargeScaledOps(bars: Int, opsPerBar: Int) {
            if (bars <= 0) {
                chargeOps(1L)
                return
            }
            val safePerBar = opsPerBar.coerceAtLeast(1).toLong()
            val barsLong = bars.toLong()
            val total = if (barsLong > Long.MAX_VALUE / safePerBar) {
                Long.MAX_VALUE
            } else {
                barsLong * safePerBar
            }
            chargeOps(total)
        }

        fun run(): ThinkScriptEvalResult {
            var truncatedByBudget = false
            var abortedByCancellation = false
            var runtimeErrorOccurred = false

            try {
                preRegisterInputsAndPlots(program.statements)
                executeStatements(program.statements, localScope = env, activeSeries = primary, activeContext = AggregationContext.Primary)
                for (ovStmt in overlayStmts) {
                    applyOverlayStmt(ovStmt)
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
                plotNamesOrderedCapped.mapNotNull { lower ->
                    val meta = plotMetas[lower] ?: return@mapNotNull null
                    val rawArr = toPrimaryDoubleArray(env[lower], barCount)
                    val mask = meta.hidingMask
                    val mappedValues = List<Double?>(rawArr.size) { idx ->
                        if (mask != null && idx < mask.size && mask[idx]) {
                            null
                        } else {
                            val v = rawArr[idx]
                            if (v.isFinite()) v else null
                        }
                    }
                    ThinkScriptPlotOutput(
                        name = meta.displayName,
                        values = mappedValues,
                        colorHex = meta.colorHex,
                        lineWidth = meta.lineWidth,
                        style = meta.style,
                        isHidden = meta.isHidden,
                        rawValues = rawArr,
                        barColorsArgb = meta.barColorsArgb,
                        paintingStrategy = meta.paintingStrategy,
                        curveStyle = meta.curveStyle,
                        hideBubble = meta.hideBubble,
                        hideTitle = meta.hideTitle
                    )
                }
            } else {
                emptyList()
            }

            val cloudsOut = if (!runtimeErrorOccurred && !truncatedByBudget && !abortedByCancellation) {
                cloudMetas.map { cloud ->
                    val posHex = cloud.posColorExpr?.let { resolveColorHexAtLast(it) }
                    val negHex = cloud.negColorExpr?.let { resolveColorHexAtLast(it) }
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

            val canEmitOverlays = !runtimeErrorOccurred && !truncatedByBudget && !abortedByCancellation
            return ThinkScriptEvalResult(
                placement = program.placement,
                hideOnDaily = program.hideOnDaily,
                inputs = program.inputs,
                plots = plotsOut,
                clouds = cloudsOut,
                labels = if (canEmitOverlays) labelsOut.toList() else emptyList(),
                diagnostics = diagnostics,
                opsExecuted = opsExecuted,
                truncatedByBudget = truncatedByBudget,
                abortedByCancellation = abortedByCancellation,
                hideOnIntraday = program.hideOnIntraday,
                declareFlags = program.declareFlags,
                bubbles = if (canEmitOverlays) bubblesOut.toList() else emptyList(),
                verticalLines = if (canEmitOverlays) verticalLinesOut.toList() else emptyList(),
                orderMarkers = if (canEmitOverlays) orderMarkersOut.toList() else emptyList(),
                barPriceColorsArgb = if (canEmitOverlays) barPriceColorsArgb else null,
                backgroundColorHex = if (canEmitOverlays) backgroundColorHex else null,
                alerts = if (canEmitOverlays) alertsOut.toList() else emptyList()
            )
        }

        private fun preRegisterInputsAndPlots(stmts: List<ThinkScriptStmt>) {
            for (stmt in stmts) {
                when (stmt) {
                    is ThinkScriptStmt.InputStmt -> resolveInputStmt(stmt, env, primary, AggregationContext.Primary)
                    is ThinkScriptStmt.PlotStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        if (plotNamesOrderedCapped.size < ThinkScriptLimits.MAX_PLOTS_PER_SCRIPT) {
                            val idx = plotNamesOrderedCapped.size
                            val defaultColor = ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[idx % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
                            plotNamesOrderedCapped += lower
                            plotMetas[lower] = PlotMeta(
                                displayName = ThinkScriptSanitizer.sanitizePlotName(stmt.name).ifEmpty { "Plot ${idx + 1}" },
                                colorHex = defaultColor,
                                colorArgb = ThinkScriptSanitizer.hexToArgb(defaultColor)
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
                    else -> Unit
                }
            }
        }

        private fun resolveInputStmt(
            stmt: ThinkScriptStmt.InputStmt,
            scope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            val lower = stmt.name.lowercase(Locale.ROOT)
            val overrideRaw = overrideLookup[lower]
            if (overrideRaw != null) {
                val parsed = parseInputOverride(stmt.spec, stmt.defaultExpr, overrideRaw, stmt)
                if (parsed is TsVal.ScalarStr &&
                    stmt.defaultExpr is ThinkScriptExpr.IdentifierExpr &&
                    overrideRaw.trim().lowercase(Locale.ROOT) in ThinkScriptBuiltins.BUILTIN_SERIES
                ) {
                    val seriesLower = overrideRaw.trim().lowercase(Locale.ROOT)
                    inputSeriesAlias[lower] = seriesLower
                    scope[lower] = TsVal.SeriesNum(lookupBuiltinSeriesArray(seriesLower, activeSeries, activeContext), activeContext)
                } else if (parsed != null) {
                    scope[lower] = parsed
                }
                return
            }

            if (stmt.defaultExpr is ThinkScriptExpr.IdentifierExpr) {
                val refLower = stmt.defaultExpr.name.lowercase(Locale.ROOT)
                if (refLower in ThinkScriptBuiltins.BUILTIN_SERIES) {
                    inputSeriesAlias[lower] = refLower
                    scope[lower] = TsVal.SeriesNum(lookupBuiltinSeriesArray(refLower, activeSeries, activeContext), activeContext)
                    return
                }
                inputSeriesAlias[lower]?.let {
                    scope[lower] = TsVal.SeriesNum(lookupBuiltinSeriesArray(it, activeSeries, activeContext), activeContext)
                    return
                }
                inputSeriesAlias[refLower]?.let { aliased ->
                    inputSeriesAlias[lower] = aliased
                    scope[lower] = TsVal.SeriesNum(lookupBuiltinSeriesArray(aliased, activeSeries, activeContext), activeContext)
                    return
                }
            }

            scope[lower] = evalExprSeries(stmt.defaultExpr, scope, activeSeries, activeContext)
        }

        private fun executeStatements(
            stmts: List<ThinkScriptStmt>,
            localScope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            for (stmt in stmts) {
                if (isCancelled()) throw EvalAbortException.Cancelled()
                when (stmt) {
                    is ThinkScriptStmt.InputStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        if (!localScope.containsKey(lower)) {
                            resolveInputStmt(stmt, localScope, activeSeries, activeContext)
                        }
                    }
                    is ThinkScriptStmt.DefStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        val rhs = stmt.expr
                        if (rhs == null) {
                            localScope.putIfAbsent(lower, TsVal.ScalarNum(Double.NaN))
                        } else if (referencesVar(rhs, lower)) {
                            val (recCtx, recSeries) = inferPureSecondaryContext(rhs, localScope, activeSeries, activeContext)
                            localScope[lower] = evalRecursiveVariable(lower, rhs, localScope, recSeries, recCtx)
                        } else {
                            localScope[lower] = evalExprSeries(rhs, localScope, activeSeries, activeContext)
                        }
                    }
                    is ThinkScriptStmt.RecStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        val rhs = stmt.expr
                        if (rhs == null) {
                            localScope.putIfAbsent(lower, TsVal.ScalarNum(Double.NaN))
                        } else if (referencesVar(rhs, lower)) {
                            val (recCtx, recSeries) = inferPureSecondaryContext(rhs, localScope, activeSeries, activeContext)
                            localScope[lower] = evalRecursiveVariable(lower, rhs, localScope, recSeries, recCtx)
                        } else {
                            localScope[lower] = evalExprSeries(rhs, localScope, activeSeries, activeContext)
                        }
                    }
                    is ThinkScriptStmt.AssignStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        if (referencesVar(stmt.expr, lower)) {
                            val (recCtx, recSeries) = inferPureSecondaryContext(stmt.expr, localScope, activeSeries, activeContext)
                            localScope[lower] = evalRecursiveVariable(lower, stmt.expr, localScope, recSeries, recCtx)
                        } else {
                            localScope[lower] = evalExprSeries(stmt.expr, localScope, activeSeries, activeContext)
                        }
                    }
                    is ThinkScriptStmt.PlotStmt -> {
                        val lower = stmt.name.lowercase(Locale.ROOT)
                        val rhs = stmt.expr
                        if (rhs == null) {
                            localScope.putIfAbsent(lower, TsVal.ScalarNum(Double.NaN))
                        } else {
                            val evaluated = evalExprSeries(rhs, localScope, activeSeries, activeContext)
                            if (!(evaluated is TsVal.ScalarNum && !evaluated.value.isFinite())) {
                                chargeOps(activeSeries.size)
                            }
                            localScope[lower] = evaluated
                        }
                    }
                    is ThinkScriptStmt.PlotPropertyStmt -> {
                        applyPlotProperty(stmt, localScope, activeSeries, activeContext)
                    }
                    is ThinkScriptStmt.OverlayCallStmt -> {
                        if (stmt.kind == "defineglobalcolor") {
                            applyDefineGlobalColor(stmt, localScope, activeSeries, activeContext)
                        } else {
                            overlayStmts += stmt
                        }
                    }
                    is ThinkScriptStmt.ScriptDeclStmt -> Unit
                    is ThinkScriptStmt.IfStmt -> {
                        executeIfStmt(stmt, localScope, activeSeries, activeContext)
                    }
                    is ThinkScriptStmt.SwitchStmt -> {
                        executeSwitchStmt(stmt, localScope, activeSeries, activeContext)
                    }
                }
            }
        }

        private fun executeIfStmt(
            stmt: ThinkScriptStmt.IfStmt,
            localScope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            val allScalarConds = stmt.branches.all { isCheapScalarOnlyExpr(it.condition, localScope) }
            if (!allScalarConds && isStatefulConditional(stmt)) {
                executeStatefulConditionalBarByBar(stmt, localScope, activeSeries, activeContext)
                return
            }
            var idx = 0
            while (idx < stmt.branches.size) {
                val branch = stmt.branches[idx]
                val condVal = evalExprSeries(branch.condition, localScope, activeSeries, activeContext)
                when (condVal) {
                    is TsVal.ScalarNum, is TsVal.ScalarStr, is TsVal.ScalarColor, is TsVal.ScalarEnum, is TsVal.ScalarStyle -> {
                        if (isScalarTruthy(condVal)) {
                            executeStatements(branch.statements, localScope, activeSeries, activeContext)
                            return
                        }
                        idx++
                    }
                    is TsVal.SeriesNum, is TsVal.SeriesStr, is TsVal.SeriesColor, is TsVal.RefPlots -> {
                        val condArr = if (condVal is TsVal.SeriesStr) {
                            val aligned = if (condVal.context == activeContext && condVal.values.size == activeSeries.size) {
                                condVal.values
                            } else {
                                alignStrArrayToPrimary(condVal.values, condVal.context)
                            }
                            DoubleArray(activeSeries.size) { i ->
                                if (i < aligned.size && aligned[i].isNotEmpty()) 1.0 else 0.0
                            }
                        } else {
                            toDoubleArrayInContext(condVal, activeSeries, activeContext)
                        }
                        val branchScope = HashMap(localScope)
                        executeStatements(branch.statements, branchScope, activeSeries, activeContext)

                        val elseScope = HashMap(localScope)
                        if (idx + 1 < stmt.branches.size) {
                            val tailIf = ThinkScriptStmt.IfStmt(
                                branches = stmt.branches.subList(idx + 1, stmt.branches.size),
                                elseStatements = stmt.elseStatements,
                                line = stmt.branches[idx + 1].line,
                                column = stmt.branches[idx + 1].column
                            )
                            executeIfStmt(tailIf, elseScope, activeSeries, activeContext)
                        } else if (stmt.elseStatements.isNotEmpty()) {
                            executeStatements(stmt.elseStatements, elseScope, activeSeries, activeContext)
                        }

                        val modifiedKeys = (branchScope.keys + elseScope.keys).toSet()
                        for (k in modifiedKeys) {
                            val tVal = branchScope[k]
                            val eVal = elseScope[k]
                            if (tVal === localScope[k] && eVal === localScope[k]) continue
                            localScope[k] = blendValues(condArr, tVal, eVal, activeSeries, activeContext)
                        }
                        return
                    }
                }
            }
            if (stmt.elseStatements.isNotEmpty()) {
                executeStatements(stmt.elseStatements, localScope, activeSeries, activeContext)
            }
        }

        private fun executeSwitchStmt(
            stmt: ThinkScriptStmt.SwitchStmt,
            localScope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            if (!isCheapScalarOnlyExpr(stmt.subject, localScope) && isStatefulConditional(stmt)) {
                executeStatefulConditionalBarByBar(stmt, localScope, activeSeries, activeContext)
                return
            }
            val subjectVal = evalExprSeries(stmt.subject, localScope, activeSeries, activeContext)
            if (subjectVal !is TsVal.SeriesNum && subjectVal !is TsVal.RefPlots) {
                for (c in stmt.cases) {
                    val caseVal = evalCaseExpr(c.matchExpr, localScope, activeSeries, activeContext)
                    if (valuesEqual(subjectVal, caseVal)) {
                        executeStatements(c.statements, localScope, activeSeries, activeContext)
                        return
                    }
                }
                if (stmt.defaultStatements.isNotEmpty()) {
                    executeStatements(stmt.defaultStatements, localScope, activeSeries, activeContext)
                }
                return
            }

            val caseScopes = stmt.cases.map { c ->
                val cScope = HashMap(localScope)
                executeStatements(c.statements, cScope, activeSeries, activeContext)
                val matchV = evalCaseExpr(c.matchExpr, localScope, activeSeries, activeContext)
                Triple(matchV, cScope, c)
            }
            val defScope = HashMap(localScope)
            if (stmt.defaultStatements.isNotEmpty()) {
                executeStatements(stmt.defaultStatements, defScope, activeSeries, activeContext)
            }

            val allKeys = (caseScopes.flatMap { it.second.keys } + defScope.keys).toSet()
            for (k in allKeys) {
                val baseVal = localScope[k]
                val defVal = defScope[k]
                val anyModified = defVal !== baseVal || caseScopes.any { it.second[k] !== baseVal }
                if (!anyModified) continue

                val branchVals = caseScopes.mapNotNull { it.second[k] } + listOfNotNull(defVal)
                val (outCtx, outSeries) = resolveContext(listOf(subjectVal) + branchVals, activeSeries, activeContext)
                val n = outSeries.size
                chargeOps(n)
                val subjArr = toDoubleArrayInContext(subjectVal, outSeries, outCtx)

                if (branchVals.any { it is TsVal.ScalarColor || it is TsVal.SeriesColor }) {
                    val defArr = toColorArrayInContext(defVal, outSeries, outCtx)
                    val caseArrs = caseScopes.map { (mv, cs, _) ->
                        val matchNum = (mv as? TsVal.ScalarNum)?.value ?: Double.NaN
                        matchNum to toColorArrayInContext(cs[k], outSeries, outCtx)
                    }
                    val out = IntArray(n)
                    for (i in 0 until n) {
                        val sv = subjArr[i]
                        var picked = defArr[i]
                        if (sv.isFinite()) {
                            for ((m, arr) in caseArrs) {
                                if (m.isFinite() && sv == m) {
                                    picked = arr[i]
                                    break
                                }
                            }
                        }
                        out[i] = picked
                    }
                    localScope[k] = TsVal.SeriesColor(out, outCtx)
                } else if (branchVals.any { it is TsVal.ScalarStr || it is TsVal.SeriesStr }) {
                    val defArr = toStringArrayInContext(defVal, outSeries, outCtx)
                    val caseArrs = caseScopes.map { (mv, cs, _) ->
                        val matchNum = (mv as? TsVal.ScalarNum)?.value ?: Double.NaN
                        matchNum to toStringArrayInContext(cs[k], outSeries, outCtx)
                    }
                    val out = Array(n) { i ->
                        val sv = subjArr[i]
                        var picked = defArr[i]
                        if (sv.isFinite()) {
                            for ((m, arr) in caseArrs) {
                                if (m.isFinite() && sv == m) {
                                    picked = arr[i]
                                    break
                                }
                            }
                        }
                        picked
                    }
                    localScope[k] = TsVal.SeriesStr(out, outCtx)
                } else {
                    val defArr = toDoubleArrayInContext(defVal, outSeries, outCtx)
                    val caseArrs = caseScopes.map { (mv, cs, _) ->
                        val matchNum = (mv as? TsVal.ScalarNum)?.value ?: Double.NaN
                        matchNum to toDoubleArrayInContext(cs[k], outSeries, outCtx)
                    }
                    val out = DoubleArray(n) { i ->
                        val sv = subjArr[i]
                        var picked = defArr[i]
                        if (sv.isFinite()) {
                            for ((m, arr) in caseArrs) {
                                if (m.isFinite() && sv == m) {
                                    picked = arr[i]
                                    break
                                }
                            }
                        }
                        picked
                    }
                    localScope[k] = TsVal.SeriesNum(out, outCtx)
                }
            }
        }

        private fun evalCaseExpr(
            expr: ThinkScriptExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            if (expr is ThinkScriptExpr.IdentifierExpr) {
                val lower = expr.name.lowercase(Locale.ROOT)
                if (!scope.containsKey(lower) && lower !in ThinkScriptBuiltins.BUILTIN_SERIES) {
                    return TsVal.ScalarStr(expr.name)
                }
            }
            return evalExprSeries(expr, scope, activeSeries, activeContext)
        }

        private fun isEqualityComparableScalar(v: TsVal): Boolean =
            v is TsVal.ScalarStr || v is TsVal.ScalarEnum || v is TsVal.ScalarColor || v is TsVal.ScalarStyle

        private fun valuesEqual(a: TsVal, b: TsVal): Boolean = when {
            a is TsVal.ScalarStr && b is TsVal.ScalarStr -> a.value.equals(b.value, ignoreCase = true)
            a is TsVal.ScalarEnum && b is TsVal.ScalarEnum ->
                a.namespace.equals(b.namespace, true) && a.member.equals(b.member, true)
            a is TsVal.ScalarEnum && b is TsVal.ScalarStr ->
                ThinkScriptConstantFolder.enumMatchesString(a.namespace, a.member, b.value)
            a is TsVal.ScalarStr && b is TsVal.ScalarEnum ->
                ThinkScriptConstantFolder.enumMatchesString(b.namespace, b.member, a.value)
            a is TsVal.ScalarColor && b is TsVal.ScalarColor ->
                a.argb == b.argb && a.hex.equals(b.hex, ignoreCase = true)
            a is TsVal.ScalarStyle && b is TsVal.ScalarStyle ->
                (a.paintingStrategy != null && a.paintingStrategy == b.paintingStrategy) ||
                    (a.curveStyle != null && a.curveStyle == b.curveStyle)
            a is TsVal.ScalarNum && b is TsVal.ScalarNum ->
                a.value.isFinite() && b.value.isFinite() && a.value == b.value
            else -> false
        }

        private fun blendValues(
            condArr: DoubleArray,
            thenVal: TsVal?,
            elseVal: TsVal?,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            if (thenVal is TsVal.ScalarColor || thenVal is TsVal.SeriesColor ||
                elseVal is TsVal.ScalarColor || elseVal is TsVal.SeriesColor
            ) {
                val (tArr, eArr, ctx, len) = unifyTwoColorOperands(thenVal, elseVal, activeSeries, activeContext)
                val cArr = alignArrayToContext(condArr, activeContext, ctx, len)
                val out = IntArray(len)
                for (i in 0 until len) {
                    val c = cArr[i]
                    out[i] = if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
                }
                return TsVal.SeriesColor(out, ctx)
            }
            if (thenVal is TsVal.ScalarStr || thenVal is TsVal.SeriesStr ||
                elseVal is TsVal.ScalarStr || elseVal is TsVal.SeriesStr
            ) {
                val condSeriesVal = TsVal.SeriesNum(condArr, activeContext)
                val (ctx, seriesForCtx) = resolveContext(
                    listOfNotNull(condSeriesVal, thenVal, elseVal),
                    activeSeries,
                    activeContext
                )
                val n = seriesForCtx.size
                val cArr = alignArrayToContext(condArr, activeContext, ctx, n)
                val tArr = toStringArrayInContext(thenVal, seriesForCtx, ctx)
                val eArr = toStringArrayInContext(elseVal, seriesForCtx, ctx)
                val out = Array(n) { i ->
                    val c = cArr[i]
                    if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
                }
                return TsVal.SeriesStr(out, ctx)
            }
            val tNum = thenVal ?: TsVal.ScalarNum(Double.NaN)
            val eNum = elseVal ?: TsVal.ScalarNum(Double.NaN)
            val (ctx, seriesForCtx) = resolveContext(listOf(TsVal.SeriesNum(condArr, activeContext), tNum, eNum), activeSeries, activeContext)
            val n = seriesForCtx.size
            val cArr = alignArrayToContext(condArr, activeContext, ctx, n)
            val tArr = toDoubleArrayInContext(tNum, seriesForCtx, ctx)
            val eArr = toDoubleArrayInContext(eNum, seriesForCtx, ctx)
            val out = DoubleArray(n) { i ->
                val c = cArr[i]
                if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
            }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun evalRecursiveVariable(
            varLower: String,
            expr: ThinkScriptExpr,
            scope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val n = activeSeries.size
            val targetArr = DoubleArray(n) { Double.NaN }
            val tempScope = HashMap(scope)
            tempScope[varLower] = TsVal.SeriesNum(targetArr, activeContext)
            val rolling = ThinkScriptRollingState(n)
            rolling.volatileVars += varLower
            activeRecArrays += targetArr
            try {
                for (barIndex in 0 until n) {
                    if (isCancelled()) throw EvalAbortException.Cancelled()
                    val v = evalExprAtBar(expr, barIndex, tempScope, activeSeries, activeContext, rolling)
                    targetArr[barIndex] = scalarAsNumber(v)
                }
            } finally {
                activeRecArrays -= targetArr
            }
            return TsVal.SeriesNum(targetArr, activeContext)
        }

        private fun isStatefulConditional(stmt: ThinkScriptStmt): Boolean {
            val assigned = HashSet<String>()
            fun collectAssigned(s: ThinkScriptStmt) {
                when (s) {
                    is ThinkScriptStmt.AssignStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.DefStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.RecStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.IfStmt -> {
                        s.branches.forEach { b -> b.statements.forEach(::collectAssigned) }
                        s.elseStatements.forEach(::collectAssigned)
                    }
                    is ThinkScriptStmt.SwitchStmt -> {
                        s.cases.forEach { c -> c.statements.forEach(::collectAssigned) }
                        s.defaultStatements.forEach(::collectAssigned)
                    }
                    else -> Unit
                }
            }
            collectAssigned(stmt)
            if (assigned.isEmpty()) return false

            fun hasIndexedAssignedRef(e: ThinkScriptExpr): Boolean = when (e) {
                is ThinkScriptExpr.IndexExpr ->
                    assigned.any { referencesVar(e.target, it) } || hasIndexedAssignedRef(e.offset)
                is ThinkScriptExpr.UnaryExpr -> hasIndexedAssignedRef(e.operand)
                is ThinkScriptExpr.BinaryExpr -> hasIndexedAssignedRef(e.left) || hasIndexedAssignedRef(e.right)
                is ThinkScriptExpr.IfExpr -> hasIndexedAssignedRef(e.condition) ||
                    hasIndexedAssignedRef(e.thenBranch) ||
                    hasIndexedAssignedRef(e.elseBranch)
                is ThinkScriptExpr.BetweenExpr -> hasIndexedAssignedRef(e.value) ||
                    hasIndexedAssignedRef(e.low) ||
                    hasIndexedAssignedRef(e.high)
                is ThinkScriptExpr.CrossesExpr -> hasIndexedAssignedRef(e.left) || hasIndexedAssignedRef(e.right)
                is ThinkScriptExpr.WithinExpr -> hasIndexedAssignedRef(e.condition) || hasIndexedAssignedRef(e.barsExpr)
                is ThinkScriptExpr.MemberAccessExpr -> hasIndexedAssignedRef(e.target)
                is ThinkScriptExpr.MethodCallExpr -> hasIndexedAssignedRef(e.target) ||
                    e.args.any { hasIndexedAssignedRef(it.expr) }
                is ThinkScriptExpr.CallExpr -> e.args.any { hasIndexedAssignedRef(it.expr) }
                is ThinkScriptExpr.FoldExpr -> hasIndexedAssignedRef(e.startExpr) ||
                    hasIndexedAssignedRef(e.endExpr) ||
                    (e.initExpr != null && hasIndexedAssignedRef(e.initExpr)) ||
                    (e.whileCond != null && hasIndexedAssignedRef(e.whileCond)) ||
                    hasIndexedAssignedRef(e.bodyExpr)
                else -> false
            }

            fun readsAssigned(s: ThinkScriptStmt, definiteAssigned: MutableSet<String>): Boolean = when (s) {
                is ThinkScriptStmt.AssignStmt -> {
                    val hit = hasIndexedAssignedRef(s.expr) ||
                        assigned.any { it !in definiteAssigned && referencesVar(s.expr, it) }
                    definiteAssigned += s.name.lowercase(Locale.ROOT)
                    hit
                }
                is ThinkScriptStmt.DefStmt -> {
                    val rhs = s.expr
                    val hit = rhs != null && (
                        hasIndexedAssignedRef(rhs) ||
                            assigned.any { it !in definiteAssigned && referencesVar(rhs, it) }
                        )
                    if (rhs != null) definiteAssigned += s.name.lowercase(Locale.ROOT)
                    hit
                }
                is ThinkScriptStmt.RecStmt -> {
                    val rhs = s.expr
                    val hit = rhs != null && (
                        hasIndexedAssignedRef(rhs) ||
                            assigned.any { it !in definiteAssigned && referencesVar(rhs, it) }
                        )
                    if (rhs != null) definiteAssigned += s.name.lowercase(Locale.ROOT)
                    hit
                }
                is ThinkScriptStmt.IfStmt -> {
                    val condHit = s.branches.any { b ->
                        assigned.any { referencesVar(b.condition, it) } || hasIndexedAssignedRef(b.condition)
                    }
                    if (condHit) {
                        true
                    } else {
                        val branchHit = s.branches.any { b ->
                            val branchScope = HashSet(definiteAssigned)
                            b.statements.any { readsAssigned(it, branchScope) }
                        }
                        val elseScope = HashSet(definiteAssigned)
                        val elseHit = s.elseStatements.any { readsAssigned(it, elseScope) }
                        branchHit || elseHit
                    }
                }
                is ThinkScriptStmt.SwitchStmt -> {
                    val subjHit = assigned.any { referencesVar(s.subject, it) } || hasIndexedAssignedRef(s.subject)
                    if (subjHit) {
                        true
                    } else {
                        val caseHit = s.cases.any { c ->
                            val caseScope = HashSet(definiteAssigned)
                            c.statements.any { readsAssigned(it, caseScope) }
                        }
                        val defScope = HashSet(definiteAssigned)
                        val defHit = s.defaultStatements.any { readsAssigned(it, defScope) }
                        caseHit || defHit
                    }
                }
                else -> false
            }
            return readsAssigned(stmt, HashSet())
        }

        private fun executeStatefulConditionalBarByBar(
            stmt: ThinkScriptStmt,
            localScope: MutableMap<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            val assigned = LinkedHashSet<String>()
            fun collectAssigned(s: ThinkScriptStmt) {
                when (s) {
                    is ThinkScriptStmt.AssignStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.DefStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.RecStmt -> assigned += s.name.lowercase(Locale.ROOT)
                    is ThinkScriptStmt.IfStmt -> {
                        s.branches.forEach { b -> b.statements.forEach(::collectAssigned) }
                        s.elseStatements.forEach(::collectAssigned)
                    }
                    is ThinkScriptStmt.SwitchStmt -> {
                        s.cases.forEach { c -> c.statements.forEach(::collectAssigned) }
                        s.defaultStatements.forEach(::collectAssigned)
                    }
                    else -> Unit
                }
            }
            collectAssigned(stmt)
            val n = activeSeries.size
            val arrays = HashMap<String, DoubleArray>(assigned.size)
            for (v in assigned) {
                val initArr = when (val prev = localScope[v]) {
                    is TsVal.SeriesNum -> toDoubleArrayInContext(prev, activeSeries, activeContext).copyOf()
                    is TsVal.ScalarNum -> DoubleArray(n) { prev.value }
                    else -> DoubleArray(n) { Double.NaN }
                }
                arrays[v] = initArr
                localScope[v] = TsVal.SeriesNum(initArr, activeContext)
                activeRecArrays += initArr
            }
            val rolling = ThinkScriptRollingState(n)
            rolling.volatileVars.addAll(assigned)

            fun execAtBar(s: ThinkScriptStmt, barIndex: Int) {
                when (s) {
                    is ThinkScriptStmt.AssignStmt -> {
                        val lower = s.name.lowercase(Locale.ROOT)
                        val v = evalExprAtBar(s.expr, barIndex, localScope, activeSeries, activeContext, rolling)
                        arrays[lower]?.set(barIndex, scalarAsNumber(v))
                    }
                    is ThinkScriptStmt.DefStmt -> {
                        val lower = s.name.lowercase(Locale.ROOT)
                        val rhs = s.expr
                        if (rhs != null) {
                            val v = evalExprAtBar(rhs, barIndex, localScope, activeSeries, activeContext, rolling)
                            arrays[lower]?.set(barIndex, scalarAsNumber(v))
                        }
                    }
                    is ThinkScriptStmt.RecStmt -> {
                        val lower = s.name.lowercase(Locale.ROOT)
                        val rhs = s.expr
                        if (rhs != null) {
                            val v = evalExprAtBar(rhs, barIndex, localScope, activeSeries, activeContext, rolling)
                            arrays[lower]?.set(barIndex, scalarAsNumber(v))
                        }
                    }
                    is ThinkScriptStmt.IfStmt -> {
                        var matched = false
                        for (b in s.branches) {
                            val c = evalExprAtBar(b.condition, barIndex, localScope, activeSeries, activeContext, rolling)
                            if (isScalarTruthy(c)) {
                                b.statements.forEach { execAtBar(it, barIndex) }
                                matched = true
                                break
                            }
                        }
                        if (!matched) {
                            s.elseStatements.forEach { execAtBar(it, barIndex) }
                        }
                    }
                    is ThinkScriptStmt.SwitchStmt -> {
                        val subj = evalExprAtBar(s.subject, barIndex, localScope, activeSeries, activeContext, rolling)
                        var matched = false
                        for (c in s.cases) {
                            val caseV = if (c.matchExpr is ThinkScriptExpr.IdentifierExpr) {
                                val cl = c.matchExpr.name.lowercase(Locale.ROOT)
                                if (!localScope.containsKey(cl) && cl !in ThinkScriptBuiltins.BUILTIN_SERIES) {
                                    TsVal.ScalarStr(c.matchExpr.name)
                                } else {
                                    evalExprAtBar(c.matchExpr, barIndex, localScope, activeSeries, activeContext, rolling)
                                }
                            } else {
                                evalExprAtBar(c.matchExpr, barIndex, localScope, activeSeries, activeContext, rolling)
                            }
                            if (valuesEqual(subj, caseV)) {
                                c.statements.forEach { execAtBar(it, barIndex) }
                                matched = true
                                break
                            }
                        }
                        if (!matched) {
                            s.defaultStatements.forEach { execAtBar(it, barIndex) }
                        }
                    }
                    else -> Unit
                }
            }

            try {
                for (barIndex in 0 until n) {
                    if (isCancelled()) throw EvalAbortException.Cancelled()
                    execAtBar(stmt, barIndex)
                }
            } finally {
                for (arr in arrays.values) activeRecArrays -= arr
            }
        }

        private fun inferPureSecondaryContext(
            expr: ThinkScriptExpr,
            scope: Map<String, TsVal>,
            fallbackSeries: BarSeriesData,
            fallbackContext: AggregationContext
        ): Pair<AggregationContext, BarSeriesData> {
            val contexts = LinkedHashSet<AggregationContext>()
            fun walk(e: ThinkScriptExpr) {
                when (e) {
                    is ThinkScriptExpr.IdentifierExpr -> {
                        val lower = e.name.lowercase(Locale.ROOT)
                        if (lower in ThinkScriptBuiltins.BUILTIN_SERIES && !(scope === env && inputSeriesAlias.containsKey(lower))) {
                            contexts += fallbackContext
                        } else {
                            when (val v = scope[lower]) {
                                is TsVal.SeriesNum -> contexts += v.context
                                is TsVal.SeriesColor -> contexts += v.context
                                is TsVal.SeriesStr -> contexts += v.context
                                is TsVal.RefPlots -> contexts += v.context
                                else -> Unit
                            }
                        }
                    }
                    is ThinkScriptExpr.CallExpr -> {
                        val lower = e.name.lowercase(Locale.ROOT)
                        if (lower in ThinkScriptBuiltins.BUILTIN_SERIES && e.args.isNotEmpty()) {
                            val res = evalFundamentalCall(lower, e.args, scope, fallbackSeries, fallbackContext)
                            when (res) {
                                is TsVal.SeriesNum -> contexts += res.context
                                else -> contexts += fallbackContext
                            }
                        } else {
                            e.args.forEach { walk(it.expr) }
                        }
                    }
                    is ThinkScriptExpr.UnaryExpr -> walk(e.operand)
                    is ThinkScriptExpr.BinaryExpr -> { walk(e.left); walk(e.right) }
                    is ThinkScriptExpr.IfExpr -> { walk(e.condition); walk(e.thenBranch); walk(e.elseBranch) }
                    is ThinkScriptExpr.BetweenExpr -> { walk(e.value); walk(e.low); walk(e.high) }
                    is ThinkScriptExpr.CrossesExpr -> { walk(e.left); walk(e.right) }
                    is ThinkScriptExpr.WithinExpr -> { walk(e.condition); walk(e.barsExpr) }
                    is ThinkScriptExpr.IndexExpr -> { walk(e.target); walk(e.offset) }
                    is ThinkScriptExpr.MemberAccessExpr -> walk(e.target)
                    is ThinkScriptExpr.MethodCallExpr -> { walk(e.target); e.args.forEach { walk(it.expr) } }
                    is ThinkScriptExpr.FoldExpr -> {
                        walk(e.startExpr); walk(e.endExpr)
                        e.initExpr?.let(::walk); e.whileCond?.let(::walk); walk(e.bodyExpr)
                    }
                    is ThinkScriptExpr.ReferenceCallExpr -> e.args.forEach { walk(it.expr) }
                    else -> Unit
                }
            }
            walk(expr)
            if (contexts.size == 1) {
                val single = contexts.first()
                if (single is AggregationContext.Secondary) {
                    return single to seriesForContext(single)
                }
            }
            return fallbackContext to fallbackSeries
        }

        private fun evalExprSeries(
            expr: ThinkScriptExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            chargeOps(1)
            return when (expr) {
                is ThinkScriptExpr.NumberLiteral -> TsVal.ScalarNum(expr.value)
                is ThinkScriptExpr.DoubleConstLiteral -> TsVal.ScalarNum(expr.value)
                is ThinkScriptExpr.NaNLiteral -> TsVal.ScalarNum(Double.NaN)
                is ThinkScriptExpr.BooleanLiteral -> TsVal.ScalarNum(if (expr.value) 1.0 else 0.0)
                is ThinkScriptExpr.StringLiteral -> TsVal.ScalarStr(expr.value.take(256))
                is ThinkScriptExpr.ErrorExpr -> TsVal.ScalarNum(Double.NaN)

                is ThinkScriptExpr.EnumRefExpr -> resolveEnumRef(expr.namespace, expr.member)

                is ThinkScriptExpr.IdentifierExpr -> {
                    val lower = expr.name.lowercase(Locale.ROOT)
                    if (scope === env) {
                        inputSeriesAlias[lower]?.let { aliased ->
                            return TsVal.SeriesNum(lookupBuiltinSeriesArray(aliased, activeSeries, activeContext), activeContext)
                        }
                    }
                    scope[lower]?.let { return it }
                    if (lower in ThinkScriptBuiltins.BUILTIN_SERIES) {
                        return TsVal.SeriesNum(lookupBuiltinSeriesArray(lower, activeSeries, activeContext), activeContext)
                    }
                    TsVal.ScalarNum(Double.NaN)
                }

                is ThinkScriptExpr.MemberAccessExpr -> evalMemberAccess(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.MethodCallExpr -> evalMethodCall(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.UnaryExpr -> {
                    val v = evalExprSeries(expr.operand, scope, activeSeries, activeContext)
                    when (v) {
                        is TsVal.ScalarNum, is TsVal.ScalarStr, is TsVal.ScalarColor, is TsVal.ScalarEnum, is TsVal.ScalarStyle -> {
                            val d = scalarAsNumber(v)
                            when (expr.op) {
                                ThinkScriptUnaryOp.PLUS -> TsVal.ScalarNum(d)
                                ThinkScriptUnaryOp.MINUS -> TsVal.ScalarNum(if (d.isFinite()) -d else Double.NaN)
                                ThinkScriptUnaryOp.NOT -> TsVal.ScalarNum(if (isScalarTruthy(v)) 0.0 else 1.0)
                            }
                        }
                        is TsVal.SeriesNum, is TsVal.RefPlots -> {
                            val (ctx, seriesForCtx) = resolveContext(listOf(v), activeSeries, activeContext)
                            val arr = toDoubleArrayInContext(v, seriesForCtx, ctx)
                            chargeOps(arr.size)
                            val out = DoubleArray(arr.size) { i ->
                                val d = arr[i]
                                when (expr.op) {
                                    ThinkScriptUnaryOp.PLUS -> d.takeIfFinite()
                                    ThinkScriptUnaryOp.MINUS -> if (d.isFinite()) -d else Double.NaN
                                    ThinkScriptUnaryOp.NOT -> if (d.isFinite() && d != 0.0) 0.0 else 1.0
                                }
                            }
                            TsVal.SeriesNum(out, ctx)
                        }
                        is TsVal.SeriesColor -> TsVal.ScalarNum(Double.NaN)
                        is TsVal.SeriesStr -> when (expr.op) {
                            ThinkScriptUnaryOp.NOT -> {
                                chargeOps(v.values.size)
                                TsVal.SeriesNum(
                                    DoubleArray(v.values.size) { i -> if (v.values[i].isNotEmpty()) 0.0 else 1.0 },
                                    v.context
                                )
                            }
                            ThinkScriptUnaryOp.PLUS, ThinkScriptUnaryOp.MINUS -> TsVal.ScalarNum(Double.NaN)
                        }
                    }
                }

                is ThinkScriptExpr.BinaryExpr -> evalBinarySeries(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.BetweenExpr -> {
                    val vVal = evalExprSeries(expr.value, scope, activeSeries, activeContext)
                    val lVal = evalExprSeries(expr.low, scope, activeSeries, activeContext)
                    val hVal = evalExprSeries(expr.high, scope, activeSeries, activeContext)
                    if (isAllScalar(vVal, lVal, hVal)) {
                        TsVal.ScalarNum(
                            ThinkScriptBuiltins.betweenValue(
                                scalarAsNumber(vVal),
                                scalarAsNumber(lVal),
                                scalarAsNumber(hVal)
                            )
                        )
                    } else {
                        val (ctx, s) = resolveContext(listOf(vVal, lVal, hVal), activeSeries, activeContext)
                        val vArr = toDoubleArrayInContext(vVal, s, ctx)
                        val lArr = toDoubleArrayInContext(lVal, s, ctx)
                        val hArr = toDoubleArrayInContext(hVal, s, ctx)
                        chargeOps(s.size)
                        val out = DoubleArray(s.size) { i ->
                            ThinkScriptBuiltins.betweenValue(vArr[i], lArr[i], hArr[i])
                        }
                        TsVal.SeriesNum(out, ctx)
                    }
                }

                is ThinkScriptExpr.CrossesExpr -> {
                    val lVal = evalExprSeries(expr.left, scope, activeSeries, activeContext)
                    val rVal = evalExprSeries(expr.right, scope, activeSeries, activeContext)
                    val (ctx, s) = resolveContext(listOf(lVal, rVal), activeSeries, activeContext)
                    val lArr = toDoubleArrayInContext(lVal, s, ctx)
                    val rArr = toDoubleArrayInContext(rVal, s, ctx)
                    val n = s.size
                    chargeOps(n)
                    val out = DoubleArray(n)
                    for (i in 1 until n) {
                        val pa = lArr[i - 1]
                        val pb = rArr[i - 1]
                        val ca = lArr[i]
                        val cb = rArr[i]
                        if (pa.isFinite() && pb.isFinite() && ca.isFinite() && cb.isFinite()) {
                            val up = pa <= pb && ca > cb
                            val down = pa >= pb && ca < cb
                            out[i] = when (expr.isAbove) {
                                true -> if (up) 1.0 else 0.0
                                false -> if (down) 1.0 else 0.0
                                null -> if (up || down) 1.0 else 0.0
                            }
                        }
                    }
                    TsVal.SeriesNum(out, ctx)
                }

                is ThinkScriptExpr.WithinExpr -> {
                    val cVal = evalExprSeries(expr.condition, scope, activeSeries, activeContext)
                    val bVal = evalExprSeries(expr.barsExpr, scope, activeSeries, activeContext)
                    val (ctx, s) = resolveContext(listOf(cVal, bVal), activeSeries, activeContext)
                    val cArr = toDoubleArrayInContext(cVal, s, ctx)
                    val bArr = toDoubleArrayInContext(bVal, s, ctx)
                    val n = s.size
                    val out = DoubleArray(n)
                    for (i in 0 until n) {
                        val rawLen = bArr[i]
                        if (!rawLen.isFinite() || rawLen < 1.0) continue
                        val len = rawLen.toInt().coerceAtMost(ThinkScriptLimits.MAX_WINDOW_LENGTH)
                        chargeOps(len)
                        val start = max(0, i - len + 1)
                        var hit = false
                        for (j in start..i) {
                            val cv = cArr[j]
                            if (cv.isFinite() && cv != 0.0) {
                                hit = true
                                break
                            }
                        }
                        if (hit) out[i] = 1.0
                    }
                    TsVal.SeriesNum(out, ctx)
                }

                is ThinkScriptExpr.IfExpr -> {
                    val condVal = evalExprSeries(expr.condition, scope, activeSeries, activeContext)
                    if (condVal !is TsVal.SeriesNum && condVal !is TsVal.RefPlots) {
                        return if (isScalarTruthy(condVal)) {
                            evalExprSeries(expr.thenBranch, scope, activeSeries, activeContext)
                        } else {
                            evalExprSeries(expr.elseBranch, scope, activeSeries, activeContext)
                        }
                    }
                    val thenVal = evalExprSeries(expr.thenBranch, scope, activeSeries, activeContext)
                    val elseVal = evalExprSeries(expr.elseBranch, scope, activeSeries, activeContext)

                    if (thenVal is TsVal.ScalarColor || thenVal is TsVal.SeriesColor ||
                        elseVal is TsVal.ScalarColor || elseVal is TsVal.SeriesColor
                    ) {
                        val condCtx = (condVal as? TsVal.SeriesNum)?.context
                            ?: (condVal as? TsVal.RefPlots)?.context
                            ?: (condVal as? TsVal.SeriesColor)?.context
                            ?: activeContext
                        val condSeries = seriesForContext(condCtx)
                        val (tArr, eArr, ctx, len) = unifyTwoColorOperands(thenVal, elseVal, condSeries, condCtx)
                        val cArr = toDoubleArrayInContext(condVal, seriesForContext(ctx), ctx)
                        chargeOps(len)
                        val out = IntArray(len)
                        for (i in 0 until len) {
                            val c = cArr[i]
                            out[i] = if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
                        }
                        return TsVal.SeriesColor(out, ctx)
                    }

                    if (thenVal is TsVal.ScalarStr || thenVal is TsVal.SeriesStr ||
                        elseVal is TsVal.ScalarStr || elseVal is TsVal.SeriesStr
                    ) {
                        val (ctx, s) = resolveContext(listOf(condVal, thenVal, elseVal), activeSeries, activeContext)
                        val cArr = toDoubleArrayInContext(condVal, s, ctx)
                        val tArr = toStringArrayInContext(thenVal, s, ctx)
                        val eArr = toStringArrayInContext(elseVal, s, ctx)
                        chargeOps(s.size)
                        val out = Array(s.size) { i ->
                            val c = cArr[i]
                            if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
                        }
                        return TsVal.SeriesStr(out, ctx)
                    }

                    val (ctx, s) = resolveContext(listOf(condVal, thenVal, elseVal), activeSeries, activeContext)
                    val cArr = toDoubleArrayInContext(condVal, s, ctx)
                    val tArr = toDoubleArrayInContext(thenVal, s, ctx)
                    val eArr = toDoubleArrayInContext(elseVal, s, ctx)
                    chargeOps(s.size)
                    val out = DoubleArray(s.size) { i ->
                        val c = cArr[i]
                        if (c.isFinite() && c != 0.0) tArr[i] else eArr[i]
                    }
                    TsVal.SeriesNum(out, ctx)
                }

                is ThinkScriptExpr.IndexExpr -> evalIndexSeries(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.FoldExpr -> evalFoldSeries(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.CallExpr -> evalCallSeries(expr, scope, activeSeries, activeContext)

                is ThinkScriptExpr.ReferenceCallExpr -> evalReferenceCall(
                    studyName = expr.studyName,
                    args = expr.args,
                    scope = scope,
                    activeSeries = activeSeries,
                    activeContext = activeContext
                )
            }
        }

        private fun resolveEnumRef(namespace: String, member: String): TsVal {
            val ns = namespace.lowercase(Locale.ROOT)
            val mem = member.lowercase(Locale.ROOT)
            return when (ns) {
                "color" -> {
                    val hex = ThinkScriptEnums.COLORS[mem] ?: "#38BDF8"
                    if (hex == ThinkScriptEnums.COLOR_CURRENT_SENTINEL) {
                        TsVal.ScalarColor(COLOR_CURRENT_SENTINEL_ARGB, ThinkScriptEnums.COLOR_CURRENT_SENTINEL)
                    } else {
                        TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb(hex), hex)
                    }
                }
                "paintingstrategy" -> {
                    val ps = ThinkScriptEnums.PAINTING_STRATEGIES[mem]
                    TsVal.ScalarStyle(paintingStrategy = ps)
                }
                "curve" -> {
                    val cs = ThinkScriptEnums.CURVES[mem]
                    TsVal.ScalarStyle(curveStyle = cs)
                }
                "aggregationperiod" -> {
                    val ms = ThinkScriptEnums.AGGREGATION_PERIODS_MS[mem]?.toDouble() ?: Double.NaN
                    TsVal.ScalarNum(ms)
                }
                "double" -> {
                    val d = ThinkScriptEnums.DOUBLE_CONSTANTS[mem] ?: Double.NaN
                    TsVal.ScalarNum(d)
                }
                else -> TsVal.ScalarEnum(ns, mem)
            }
        }

        private fun evalMemberAccess(
            expr: ThinkScriptExpr.MemberAccessExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            if (expr.target is ThinkScriptExpr.IdentifierExpr) {
                val targetLower = expr.target.name.lowercase(Locale.ROOT)
                val targetVal = scope[targetLower]
                if (targetVal is TsVal.ScalarStr &&
                    program.inputs.any { it.name.equals(expr.target.name, ignoreCase = true) && it.enumValues.isNotEmpty() }
                ) {
                    return TsVal.ScalarStr(expr.member)
                }
            }
            val targetVal = evalExprSeries(expr.target, scope, activeSeries, activeContext)
            if (targetVal is TsVal.RefPlots) {
                val memLower = expr.member.lowercase(Locale.ROOT)
                val plotArr = targetVal.plots[memLower]
                    ?: targetVal.plots[targetVal.defaultPlotName]
                    ?: DoubleArray(seriesForContext(targetVal.context).size) { Double.NaN }
                return TsVal.SeriesNum(plotArr, targetVal.context)
            }
            return targetVal
        }

        private fun evalMethodCall(
            expr: ThinkScriptExpr.MethodCallExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val methodLower = expr.method.lowercase(Locale.ROOT)
            if (expr.target is ThinkScriptExpr.IdentifierExpr) {
                val plotLower = expr.target.name.lowercase(Locale.ROOT)
                val meta = plotMetas[plotLower]
                if (meta != null) {
                    when (methodLower) {
                        "color" -> {
                            val colorName = expr.args.firstOrNull()?.let {
                                toDisplayString(evalExprSeries(it.expr, scope, activeSeries, activeContext))
                            }?.lowercase(Locale.ROOT)
                            val pair = colorName?.let { meta.definedColors[it] }
                            if (pair != null) return TsVal.ScalarColor(pair.first, pair.second)
                            return TsVal.ScalarColor(meta.colorArgb, meta.colorHex)
                        }
                        "takevaluecolor" -> {
                            val barColors = meta.barColorsArgb
                            return if (barColors != null) {
                                TsVal.SeriesColor(barColors, AggregationContext.Primary)
                            } else {
                                TsVal.ScalarColor(meta.colorArgb, meta.colorHex)
                            }
                        }
                    }
                }
            }
            return TsVal.ScalarNum(Double.NaN)
        }

        private fun evalBinarySeries(
            expr: ThinkScriptExpr.BinaryExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            if (expr.op == ThinkScriptBinaryOp.AND) {
                if (isCheapScalarOnlyExpr(expr.right, scope)) {
                    val rightPre = evalExprSeries(expr.right, scope, activeSeries, activeContext)
                    if (rightPre !is TsVal.SeriesNum && rightPre !is TsVal.RefPlots && !isScalarTruthy(rightPre)) {
                        return TsVal.ScalarNum(0.0)
                    }
                    val leftPre = evalExprSeries(expr.left, scope, activeSeries, activeContext)
                    if (leftPre !is TsVal.SeriesNum && leftPre !is TsVal.RefPlots && !isScalarTruthy(leftPre)) {
                        return TsVal.ScalarNum(0.0)
                    }
                    if (isAllScalar(leftPre, rightPre)) {
                        return TsVal.ScalarNum(if (isScalarTruthy(leftPre) && isScalarTruthy(rightPre)) 1.0 else 0.0)
                    }
                    val (ctx, s) = resolveContext(listOf(leftPre, rightPre), activeSeries, activeContext)
                    val lArr = toDoubleArrayInContext(leftPre, s, ctx)
                    val rArr = toDoubleArrayInContext(rightPre, s, ctx)
                    chargeOps(s.size)
                    return TsVal.SeriesNum(
                        DoubleArray(s.size) { i ->
                            if (lArr[i].isFinite() && lArr[i] != 0.0 && rArr[i].isFinite() && rArr[i] != 0.0) 1.0 else 0.0
                        },
                        ctx
                    )
                }
                val left = evalExprSeries(expr.left, scope, activeSeries, activeContext)
                if (left !is TsVal.SeriesNum && left !is TsVal.RefPlots && !isScalarTruthy(left)) {
                    return TsVal.ScalarNum(0.0)
                }
                val right = evalExprSeries(expr.right, scope, activeSeries, activeContext)
                if (right !is TsVal.SeriesNum && right !is TsVal.RefPlots && !isScalarTruthy(right)) {
                    return TsVal.ScalarNum(0.0)
                }
                if (isAllScalar(left, right)) {
                    return TsVal.ScalarNum(if (isScalarTruthy(left) && isScalarTruthy(right)) 1.0 else 0.0)
                }
                val (ctx, s) = resolveContext(listOf(left, right), activeSeries, activeContext)
                val lArr = toDoubleArrayInContext(left, s, ctx)
                val rArr = toDoubleArrayInContext(right, s, ctx)
                chargeOps(s.size)
                return TsVal.SeriesNum(
                    DoubleArray(s.size) { i ->
                        if (lArr[i].isFinite() && lArr[i] != 0.0 && rArr[i].isFinite() && rArr[i] != 0.0) 1.0 else 0.0
                    },
                    ctx
                )
            }

            if (expr.op == ThinkScriptBinaryOp.OR) {
                val left = evalExprSeries(expr.left, scope, activeSeries, activeContext)
                if (left !is TsVal.SeriesNum && left !is TsVal.RefPlots && isScalarTruthy(left)) {
                    return TsVal.ScalarNum(1.0)
                }
                val right = evalExprSeries(expr.right, scope, activeSeries, activeContext)
                if (right !is TsVal.SeriesNum && right !is TsVal.RefPlots && isScalarTruthy(right)) {
                    return TsVal.ScalarNum(1.0)
                }
                if (isAllScalar(left, right)) {
                    return TsVal.ScalarNum(if (isScalarTruthy(left) || isScalarTruthy(right)) 1.0 else 0.0)
                }
                val (ctx, s) = resolveContext(listOf(left, right), activeSeries, activeContext)
                val lArr = toDoubleArrayInContext(left, s, ctx)
                val rArr = toDoubleArrayInContext(right, s, ctx)
                chargeOps(s.size)
                return TsVal.SeriesNum(
                    DoubleArray(s.size) { i ->
                        if ((lArr[i].isFinite() && lArr[i] != 0.0) || (rArr[i].isFinite() && rArr[i] != 0.0)) 1.0 else 0.0
                    },
                    ctx
                )
            }

            val left = evalExprSeries(expr.left, scope, activeSeries, activeContext)
            val right = evalExprSeries(expr.right, scope, activeSeries, activeContext)

            if (expr.op == ThinkScriptBinaryOp.ADD &&
                (left is TsVal.ScalarStr || left is TsVal.SeriesStr || right is TsVal.ScalarStr || right is TsVal.SeriesStr)
            ) {
                if (isAllScalar(left, right)) {
                    val joined = (toDisplayString(left) + toDisplayString(right)).take(256)
                    return TsVal.ScalarStr(joined)
                }
                val (ctx, s) = resolveContext(listOf(left, right), activeSeries, activeContext)
                val lArr = toStringArrayInContext(left, s, ctx)
                val rArr = toStringArrayInContext(right, s, ctx)
                chargeOps(s.size)
                return TsVal.SeriesStr(Array(s.size) { i -> (lArr[i] + rArr[i]).take(256) }, ctx)
            }

            if ((expr.op == ThinkScriptBinaryOp.EQ || expr.op == ThinkScriptBinaryOp.NEQ) &&
                isEqualityComparableScalar(left) &&
                isEqualityComparableScalar(right)
            ) {
                val eq = valuesEqual(left, right)
                return TsVal.ScalarNum(if ((expr.op == ThinkScriptBinaryOp.EQ) == eq) 1.0 else 0.0)
            }

            if (isAllScalar(left, right)) {
                val a = scalarAsNumber(left)
                val b = scalarAsNumber(right)
                return TsVal.ScalarNum(evalNumericBinaryOp(expr.op, a, b))
            }

            val (ctx, s) = resolveContext(listOf(left, right), activeSeries, activeContext)
            val lArr = toDoubleArrayInContext(left, s, ctx)
            val rArr = toDoubleArrayInContext(right, s, ctx)
            chargeOps(s.size)
            val out = DoubleArray(s.size) { i -> evalNumericBinaryOp(expr.op, lArr[i], rArr[i]) }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun evalNumericBinaryOp(op: ThinkScriptBinaryOp, a: Double, b: Double): Double =
            ThinkScriptConstantFolder.evalNumericBinaryOp(op, a, b)

        private fun evalIndexSeries(
            expr: ThinkScriptExpr.IndexExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val targetVal = evalExprSeries(expr.target, scope, activeSeries, activeContext)
            val offsetVal = evalExprSeries(expr.offset, scope, activeSeries, activeContext)

            if (offsetVal !is TsVal.SeriesNum && offsetVal !is TsVal.RefPlots) {
                val offsetNum = scalarAsNumber(offsetVal)
                if (!offsetNum.isFinite()) return TsVal.ScalarNum(Double.NaN)
                checkLookAheadAllowed(offsetNum, expr.offset)
                val offsetInt = if (offsetNum > Int.MAX_VALUE.toDouble()) Int.MAX_VALUE
                else if (offsetNum < Int.MIN_VALUE.toDouble()) Int.MIN_VALUE
                else offsetNum.toInt()

                if (targetVal !is TsVal.SeriesNum && targetVal !is TsVal.RefPlots) {
                    val s = activeSeries
                    val out = DoubleArray(s.size) { i ->
                        val targetBar = i - offsetInt
                        if (targetBar in 0 until s.size) scalarAsNumber(targetVal) else Double.NaN
                    }
                    return TsVal.SeriesNum(out, activeContext)
                }

                val (ctx, s) = resolveContext(listOf(targetVal), activeSeries, activeContext)
                val tArr = toDoubleArrayInContext(targetVal, s, ctx)
                val n = tArr.size
                chargeOps(n)
                val out = DoubleArray(n) { i ->
                    val targetBar = i - offsetInt
                    if (targetBar in 0 until n) tArr[targetBar] else Double.NaN
                }
                return TsVal.SeriesNum(out, ctx)
            }

            val (ctx, s) = resolveContext(listOf(targetVal, offsetVal), activeSeries, activeContext)
            val tArr = toDoubleArrayInContext(targetVal, s, ctx)
            val oArr = toDoubleArrayInContext(offsetVal, s, ctx)
            val n = s.size
            chargeOps(n)
            val out = DoubleArray(n) { i ->
                val off = oArr[i]
                if (!off.isFinite()) {
                    Double.NaN
                } else {
                    checkLookAheadAllowed(off, expr.offset)
                    val offsetInt = off.toInt()
                    val targetBar = i - offsetInt
                    if (targetBar in 0 until n) tArr[targetBar] else Double.NaN
                }
            }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun checkLookAheadAllowed(offsetNum: Double, offsetExpr: ThinkScriptExpr) {
            if (offsetNum < 0.0 && !options.allowLookAhead) {
                throw EvalAbortException.RuntimeError(
                    ThinkScriptDiagnostic(
                        line = offsetExpr.line,
                        column = offsetExpr.column,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Negative or look-ahead bar offset ($offsetNum) is not allowed"
                    )
                )
            }
        }

        private fun evalFoldSeries(
            expr: ThinkScriptExpr.FoldExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val (foldCtx, foldSeries) = inferPureSecondaryContext(expr, scope, activeSeries, activeContext)
            val n = foldSeries.size
            val out = DoubleArray(n) { Double.NaN }
            val rolling = ThinkScriptRollingState(n)
            val idxLower = expr.indexVar.lowercase(Locale.ROOT)
            val accLower = expr.accVar.lowercase(Locale.ROOT)
            rolling.volatileVars += idxLower
            rolling.volatileVars += accLower
            val loopScope = HashMap(scope)

            for (barIndex in 0 until n) {
                if (isCancelled()) throw EvalAbortException.Cancelled()
                val startD = scalarAsNumber(evalExprAtBar(expr.startExpr, barIndex, scope, foldSeries, foldCtx, rolling))
                val endD = scalarAsNumber(evalExprAtBar(expr.endExpr, barIndex, scope, foldSeries, foldCtx, rolling))
                var acc: TsVal = if (expr.initExpr != null) {
                    evalExprAtBar(expr.initExpr, barIndex, scope, foldSeries, foldCtx, rolling)
                } else {
                    TsVal.ScalarNum(0.0)
                }
                if (startD.isFinite() && endD.isFinite()) {
                    val startI = startD.toInt()
                    val endI = endD.toInt()
                    var iter = 0
                    var i = startI
                    while (i < endI && iter < ThinkScriptLimits.MAX_FOLD_ITERATIONS) {
                        chargeOps(1)
                        loopScope[idxLower] = TsVal.ScalarNum(i.toDouble())
                        loopScope[accLower] = acc
                        if (expr.whileCond != null) {
                            val w = evalExprAtBar(expr.whileCond, barIndex, loopScope, foldSeries, foldCtx, rolling)
                            if (!isScalarTruthy(w)) break
                        }
                        acc = evalExprAtBar(expr.bodyExpr, barIndex, loopScope, foldSeries, foldCtx, rolling)
                        i++
                        iter++
                    }
                }
                out[barIndex] = scalarAsNumber(acc)
            }
            return TsVal.SeriesNum(out, foldCtx)
        }

        private fun evalCallSeries(
            expr: ThinkScriptExpr.CallExpr,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val lower = expr.name.lowercase(Locale.ROOT)

            program.scripts[lower]?.let { scriptDecl ->
                return evalInlineScript(scriptDecl, expr.args, scope, activeSeries, activeContext)
            }

            if (lower in ThinkScriptBuiltins.BUILTIN_SERIES) {
                return evalFundamentalCall(lower, expr.args, scope, activeSeries, activeContext)
            }

            if (!ThinkScriptBuiltins.hasBuiltinFunction(lower)) {
                if (ThinkScriptReferenceStudies.isSupportedStudy(lower)) {
                    return evalReferenceCall(lower, expr.args, scope, activeSeries, activeContext)
                }
                return TsVal.ScalarNum(Double.NaN)
            }

            if (lower == "compoundvalue") {
                val bound = ThinkScriptBuiltins.bindArgs("compoundvalue", expr.args.map { it.name to it.expr })
                val lenExpr = bound["length"] ?: return TsVal.ScalarNum(Double.NaN)
                val visExpr = bound["visibleData"] ?: return TsVal.ScalarNum(Double.NaN)
                val histExpr = bound["historicalData"] ?: return TsVal.ScalarNum(Double.NaN)
                val lenVal = evalExprSeries(lenExpr, scope, activeSeries, activeContext)
                val visVal = evalExprSeries(visExpr, scope, activeSeries, activeContext)
                val histVal = evalExprSeries(histExpr, scope, activeSeries, activeContext)
                val (ctx, s) = resolveContext(listOf(lenVal, visVal, histVal), activeSeries, activeContext)
                val lenArr = toDoubleArrayInContext(lenVal, s, ctx)
                val visArr = toDoubleArrayInContext(visVal, s, ctx)
                val histArr = toDoubleArrayInContext(histVal, s, ctx)
                chargeOps(s.size)
                return TsVal.SeriesNum(
                    DoubleArray(s.size) { i ->
                        val lenD = lenArr[i]
                        if (!lenD.isFinite() || lenD < 0.0) Double.NaN
                        else if (i < lenD.toInt()) histArr[i] else visArr[i]
                    },
                    ctx
                )
            }

            val boundExprs = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
            val evalArgs = LinkedHashMap<String, TsVal>(boundExprs.size)
            for ((pName, argExpr) in boundExprs) {
                evalArgs[pName] = evalExprSeries(argExpr, scope, activeSeries, activeContext)
            }

            return when (lower) {
                "getaggregationperiod" -> TsVal.ScalarNum(activeSeries.aggregationPeriodMs.toDouble())
                "getsymbol", "getunderlyingsymbol" -> TsVal.ScalarStr(mtfContext.symbol)
                "ticksize" -> TsVal.ScalarNum(mtfContext.tickSize)
                "tickvalue" -> TsVal.ScalarNum(mtfContext.tickValue)
                "barnumber" -> {
                    val n = activeSeries.size
                    chargeOps(n)
                    TsVal.SeriesNum(DoubleArray(n) { (it + 1).toDouble() }, activeContext)
                }
                "getyyyymmdd" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.yyyymmddForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getyear" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.yearForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getmonth" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.monthForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getdayofmonth" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.dayOfMonthForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getday" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.dayOfYearForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getweek" -> {
                    val ts = activeSeries.timestampsMs
                    val periodMs = activeSeries.aggregationPeriodMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.weekOfYearForEpochMs(ts[it], periodMs) }, activeContext)
                }
                "getdayofweek" -> {
                    val argVal = evalArgs["yyyyMmDd"]
                    if (argVal == null) {
                        val ts = activeSeries.timestampsMs
                        val periodMs = activeSeries.aggregationPeriodMs
                        chargeOps(ts.size)
                        TsVal.SeriesNum(DoubleArray(ts.size) {
                            val d = ThinkScriptBuiltins.yyyymmddForEpochMs(ts[it], periodMs).toInt()
                            ThinkScriptBuiltins.dayOfWeekForYyyyMmDd(d)
                        }, activeContext)
                    } else if (argVal !is TsVal.SeriesNum) {
                        TsVal.ScalarNum(ThinkScriptBuiltins.dayOfWeekForYyyyMmDd(scalarAsNumber(argVal).toInt()))
                    } else {
                        val (ctx, s) = resolveContext(listOf(argVal), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(argVal, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesNum(DoubleArray(s.size) { ThinkScriptBuiltins.dayOfWeekForYyyyMmDd(arr[it].toInt()) }, ctx)
                    }
                }
                "gettime" -> {
                    val ts = activeSeries.timestampsMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ts[it].toDouble() }, activeContext)
                }
                "secondsfromtime" -> {
                    val hhmm = scalarAsNumber(evalArgs["fromTime"] ?: TsVal.ScalarNum(Double.NaN))
                    val ts = activeSeries.timestampsMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.secondsFromTime(ts[it], hhmm) }, activeContext)
                }
                "secondstilltime" -> {
                    val hhmm = scalarAsNumber(evalArgs["tillTime"] ?: TsVal.ScalarNum(Double.NaN))
                    val ts = activeSeries.timestampsMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.secondsTillTime(ts[it], hhmm) }, activeContext)
                }
                "regulartradingstart" -> {
                    val argVal = evalArgs["yyyyMmDd"] ?: TsVal.ScalarNum(Double.NaN)
                    evalUnaryMath(argVal, activeSeries, activeContext) { ThinkScriptBuiltins.regularTradingStartMs(it.toInt()) }
                }
                "regulartradingend" -> {
                    val argVal = evalArgs["yyyyMmDd"] ?: TsVal.ScalarNum(Double.NaN)
                    evalUnaryMath(argVal, activeSeries, activeContext) { ThinkScriptBuiltins.regularTradingEndMs(it.toInt()) }
                }
                "isregulartradinghours" -> {
                    val ts = activeSeries.timestampsMs
                    chargeOps(ts.size)
                    TsVal.SeriesNum(DoubleArray(ts.size) { ThinkScriptBuiltins.isRegularTradingHours(ts[it]) }, activeContext)
                }
                "getlastday" -> {
                    val lastTs = activeSeries.timestampsMs.lastOrNull()
                    val periodMs = activeSeries.aggregationPeriodMs
                    TsVal.ScalarNum(if (lastTs != null) ThinkScriptBuiltins.dayOfYearForEpochMs(lastTs, periodMs) else Double.NaN)
                }
                "getlastyear" -> {
                    val lastTs = activeSeries.timestampsMs.lastOrNull()
                    val periodMs = activeSeries.aggregationPeriodMs
                    TsVal.ScalarNum(if (lastTs != null) ThinkScriptBuiltins.yearForEpochMs(lastTs, periodMs) else Double.NaN)
                }
                "counttradingdays" -> {
                    val fromV = evalArgs["fromDate"] ?: TsVal.ScalarNum(Double.NaN)
                    val tillV = evalArgs["tillDate"] ?: TsVal.ScalarNum(Double.NaN)
                    evalBinaryMath(fromV, tillV, activeSeries, activeContext) { a, b ->
                        ThinkScriptBuiltins.countTradingDays(a.toInt(), b.toInt())
                    }
                }
                "createcolor" -> {
                    val rV = evalArgs["red"] ?: TsVal.ScalarNum(Double.NaN)
                    val gV = evalArgs["green"] ?: TsVal.ScalarNum(Double.NaN)
                    val bV = evalArgs["blue"] ?: TsVal.ScalarNum(Double.NaN)
                    if (isAllScalar(rV, gV, bV)) {
                        val hex = ThinkScriptBuiltins.createColorHex(scalarAsNumber(rV), scalarAsNumber(gV), scalarAsNumber(bV))
                        TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb(hex), hex)
                    } else {
                        val (ctx, s) = resolveContext(listOf(rV, gV, bV), activeSeries, activeContext)
                        val rA = toDoubleArrayInContext(rV, s, ctx)
                        val gA = toDoubleArrayInContext(gV, s, ctx)
                        val bA = toDoubleArrayInContext(bV, s, ctx)
                        chargeOps(s.size)
                        val out = IntArray(s.size) { i ->
                            val hex = ThinkScriptBuiltins.createColorHex(rA[i], gA[i], bA[i])
                            ThinkScriptSanitizer.hexToArgb(hex)
                        }
                        TsVal.SeriesColor(out, ctx)
                    }
                }
                "getcolor" -> {
                    val idxV = evalArgs["index"] ?: TsVal.ScalarNum(0.0)
                    if (idxV is TsVal.SeriesNum || idxV is TsVal.RefPlots) {
                        val (ctx, s) = resolveContext(listOf(idxV), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(idxV, s, ctx)
                        chargeOps(s.size)
                        val out = IntArray(s.size) { i ->
                            ThinkScriptSanitizer.hexToArgb(ThinkScriptEnums.getColorByIndex(arr[i]))
                        }
                        TsVal.SeriesColor(out, ctx)
                    } else {
                        val hex = ThinkScriptEnums.getColorByIndex(scalarAsNumber(idxV))
                        TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb(hex), hex)
                    }
                }
                "globalcolor" -> {
                    val nameStr = toDisplayString(evalArgs["name"] ?: TsVal.ScalarStr("")).lowercase(Locale.ROOT)
                    val pair = globalColors[nameStr]
                    if (pair != null) {
                        TsVal.ScalarColor(pair.first, pair.second)
                    } else {
                        TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb("#38BDF8"), "#38BDF8")
                    }
                }
                "crosses" -> {
                    val d1 = evalArgs["data1"] ?: TsVal.ScalarNum(Double.NaN)
                    val d2 = evalArgs["data2"] ?: TsVal.ScalarNum(Double.NaN)
                    val dirV = evalArgs["direction"]
                    val isAbove: Boolean? = when (dirV) {
                        is TsVal.ScalarEnum -> when (dirV.member.lowercase(Locale.ROOT)) {
                            "above" -> true
                            "below" -> false
                            else -> null
                        }
                        is TsVal.ScalarStr -> when (dirV.value.substringAfterLast('.').lowercase(Locale.ROOT)) {
                            "above" -> true
                            "below" -> false
                            else -> null
                        }
                        else -> null
                    }
                    val (ctx, s) = resolveContext(listOf(d1, d2), activeSeries, activeContext)
                    val lArr = toDoubleArrayInContext(d1, s, ctx)
                    val rArr = toDoubleArrayInContext(d2, s, ctx)
                    val n = s.size
                    chargeOps(n)
                    val out = DoubleArray(n)
                    for (i in 1 until n) {
                        val pa = lArr[i - 1]
                        val pb = rArr[i - 1]
                        val ca = lArr[i]
                        val cb = rArr[i]
                        if (pa.isFinite() && pb.isFinite() && ca.isFinite() && cb.isFinite()) {
                            val up = pa <= pb && ca > cb
                            val down = pa >= pb && ca < cb
                            out[i] = when (isAbove) {
                                true -> if (up) 1.0 else 0.0
                                false -> if (down) 1.0 else 0.0
                                null -> if (up || down) 1.0 else 0.0
                            }
                        }
                    }
                    TsVal.SeriesNum(out, ctx)
                }
                "astext" -> {
                    val numV = evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN)
                    val fmt = evalArgs["format"]?.let { toDisplayString(it) }
                    if (numV is TsVal.SeriesNum || numV is TsVal.RefPlots) {
                        val (ctx, s) = resolveContext(listOf(numV), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(numV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesStr(Array(s.size) { ThinkScriptBuiltins.asTextValue(arr[it], fmt) }, ctx)
                    } else {
                        TsVal.ScalarStr(ThinkScriptBuiltins.asTextValue(scalarAsNumber(numV), fmt))
                    }
                }
                "asdollars" -> {
                    val numV = evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN)
                    if (numV is TsVal.SeriesNum || numV is TsVal.RefPlots) {
                        val (ctx, s) = resolveContext(listOf(numV), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(numV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesStr(Array(s.size) { ThinkScriptBuiltins.asDollarsValue(arr[it]) }, ctx)
                    } else {
                        TsVal.ScalarStr(ThinkScriptBuiltins.asDollarsValue(scalarAsNumber(numV)))
                    }
                }
                "aspercent" -> {
                    val numV = evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN)
                    if (numV is TsVal.SeriesNum || numV is TsVal.RefPlots) {
                        val (ctx, s) = resolveContext(listOf(numV), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(numV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesStr(Array(s.size) { ThinkScriptBuiltins.asPercentValue(arr[it]) }, ctx)
                    } else {
                        TsVal.ScalarStr(ThinkScriptBuiltins.asPercentValue(scalarAsNumber(numV)))
                    }
                }
                "asprice" -> {
                    val numV = evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN)
                    if (numV is TsVal.SeriesNum || numV is TsVal.RefPlots) {
                        val (ctx, s) = resolveContext(listOf(numV), activeSeries, activeContext)
                        val arr = toDoubleArrayInContext(numV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesStr(Array(s.size) { ThinkScriptBuiltins.asPriceValue(arr[it]) }, ctx)
                    } else {
                        TsVal.ScalarStr(ThinkScriptBuiltins.asPriceValue(scalarAsNumber(numV)))
                    }
                }
                "concat" -> {
                    val fV = evalArgs["first"] ?: TsVal.ScalarStr("")
                    val sV = evalArgs["second"] ?: TsVal.ScalarStr("")
                    if (isAllScalar(fV, sV)) {
                        TsVal.ScalarStr((toDisplayString(fV) + toDisplayString(sV)).take(256))
                    } else {
                        val (ctx, s) = resolveContext(listOf(fV, sV), activeSeries, activeContext)
                        val a1 = toStringArrayInContext(fV, s, ctx)
                        val a2 = toStringArrayInContext(sV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesStr(Array(s.size) { (a1[it] + a2[it]).take(256) }, ctx)
                    }
                }

                "isnan" -> evalUnaryMath(evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::isNaNValue)
                "isinfinite" -> evalUnaryMath(evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::isInfiniteValue)
                "absvalue", "abs" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::absValue)
                "sqrt" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::sqrtValue)
                "log" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::logValue)
                "lg" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::lgValue)
                "exp" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::expValue)
                "sin" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::sinValue)
                "cos" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::cosValue)
                "tan" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::tanValue)
                "atan" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::atanValue)
                "sqr" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::sqrValue)
                "floor" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::floorValue)
                "ceil" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::ceilValue)
                "sign" -> evalUnaryMath(evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN), activeSeries, activeContext, ThinkScriptBuiltins::signValue)

                "power" -> evalBinaryMath(
                    evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["power"] ?: TsVal.ScalarNum(Double.NaN),
                    activeSeries, activeContext, ThinkScriptBuiltins::powerValue
                )
                "max" -> evalBinaryMath(
                    evalArgs["first"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["second"] ?: TsVal.ScalarNum(Double.NaN),
                    activeSeries, activeContext, ThinkScriptBuiltins::maxValue
                )
                "min" -> evalBinaryMath(
                    evalArgs["first"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["second"] ?: TsVal.ScalarNum(Double.NaN),
                    activeSeries, activeContext, ThinkScriptBuiltins::minValue
                )
                "round" -> evalBinaryMath(
                    evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["numberOfDigits"] ?: TsVal.ScalarNum(0.0),
                    activeSeries, activeContext
                ) { x, d -> ThinkScriptBuiltins.roundValue(x, d, RoundingMode.HALF_UP) }
                "rounddown" -> evalBinaryMath(
                    evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["numberOfDigits"] ?: TsVal.ScalarNum(0.0),
                    activeSeries, activeContext
                ) { x, d -> ThinkScriptBuiltins.roundValue(x, d, RoundingMode.DOWN) }
                "roundup" -> evalBinaryMath(
                    evalArgs["number"] ?: TsVal.ScalarNum(Double.NaN),
                    evalArgs["numberOfDigits"] ?: TsVal.ScalarNum(0.0),
                    activeSeries, activeContext
                ) { x, d -> ThinkScriptBuiltins.roundValue(x, d, RoundingMode.UP) }
                "between" -> {
                    val vVal = evalArgs["value"] ?: TsVal.ScalarNum(Double.NaN)
                    val minV = evalArgs["min"] ?: TsVal.ScalarNum(Double.NaN)
                    val maxV = evalArgs["max"] ?: TsVal.ScalarNum(Double.NaN)
                    if (isAllScalar(vVal, minV, maxV)) {
                        TsVal.ScalarNum(ThinkScriptBuiltins.betweenValue(scalarAsNumber(vVal), scalarAsNumber(minV), scalarAsNumber(maxV)))
                    } else {
                        val (ctx, s) = resolveContext(listOf(vVal, minV, maxV), activeSeries, activeContext)
                        val vA = toDoubleArrayInContext(vVal, s, ctx)
                        val miA = toDoubleArrayInContext(minV, s, ctx)
                        val maA = toDoubleArrayInContext(maxV, s, ctx)
                        chargeOps(s.size)
                        TsVal.SeriesNum(DoubleArray(s.size) { ThinkScriptBuiltins.betweenValue(vA[it], miA[it], maA[it]) }, ctx)
                    }
                }

                "getvalue" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val offV = evalArgs["dynamicOffset"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV, offV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val oA = toDoubleArrayInContext(offV, s, ctx)
                    val n = s.size
                    chargeOps(n)
                    val offExpr = boundExprs["dynamicOffset"] ?: expr
                    val out = DoubleArray(n) { i ->
                        val off = oA[i]
                        if (!off.isFinite()) {
                            Double.NaN
                        } else {
                            checkLookAheadAllowed(off, offExpr)
                            val targetBar = i - off.toInt()
                            if (targetBar in 0 until n) dA[targetBar] else Double.NaN
                        }
                    }
                    TsVal.SeriesNum(out, ctx)
                }

                "sum", "highest", "lowest", "stdev", "average", "simplemovingavg", "wma" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(9.0)
                    evalRollingWindowFunction(expr, lower, dataV, lenV, activeSeries, activeContext)
                }
                "expaverage", "wildersaverage" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(9.0)
                    evalEmaOrWilders(expr, lower == "wildersaverage", dataV, lenV, activeSeries, activeContext)
                }
                "hullmovingavg" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(9.0)
                    evalHull(expr, dataV, lenV, activeSeries, activeContext)
                }
                "vwma" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(9.0)
                    val (ctx, s) = resolveContext(listOf(dataV, lenV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val lenD = scalarAsNumber(lenV)
                    val len = parseWindowLength(expr, lenD, s.size) ?: return TsVal.SeriesNum(DoubleArray(s.size) { Double.NaN }, ctx)
                    chargeScaledOps(s.size, len)
                    TsVal.SeriesNum(ToSStudyMath.vwmaArray(dA, s.volumes, len), ctx)
                }
                "movingaverage" -> {
                    val avgTypeVal = evalArgs["averageType"]
                    val avgType = parseAverageType(avgTypeVal)
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(9.0)
                    when (avgType) {
                        ThinkScriptAverageType.SIMPLE -> evalRollingWindowFunction(expr, "average", dataV, lenV, activeSeries, activeContext)
                        ThinkScriptAverageType.EXPONENTIAL -> evalEmaOrWilders(expr, isWilders = false, dataV, lenV, activeSeries, activeContext)
                        ThinkScriptAverageType.WILDERS -> evalEmaOrWilders(expr, isWilders = true, dataV, lenV, activeSeries, activeContext)
                        ThinkScriptAverageType.WEIGHTED -> evalRollingWindowFunction(expr, "wma", dataV, lenV, activeSeries, activeContext)
                        ThinkScriptAverageType.HULL -> evalHull(expr, dataV, lenV, activeSeries, activeContext)
                    }
                }
                "truerange" -> {
                    val hV = evalArgs["high"] ?: TsVal.ScalarNum(Double.NaN)
                    val cV = evalArgs["close"] ?: TsVal.ScalarNum(Double.NaN)
                    val lV = evalArgs["low"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(hV, cV, lV), activeSeries, activeContext)
                    val hA = toDoubleArrayInContext(hV, s, ctx)
                    val cA = toDoubleArrayInContext(cV, s, ctx)
                    val lA = toDoubleArrayInContext(lV, s, ctx)
                    chargeOps(s.size)
                    TsVal.SeriesNum(ToSStudyMath.trueRangeArray(hA, lA, cA), ctx)
                }
                "atr" -> {
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(14.0)
                    val avgType = parseAverageType(evalArgs["averageType"], defaultType = ThinkScriptAverageType.WILDERS)
                    val len = parseWindowLength(expr, scalarAsNumber(lenV), activeSeries.size)
                        ?: return TsVal.SeriesNum(DoubleArray(activeSeries.size) { Double.NaN }, activeContext)
                    val opMultiplier = if (avgType == ThinkScriptAverageType.WEIGHTED || avgType == ThinkScriptAverageType.HULL) len else 1
                    chargeScaledOps(activeSeries.size, opMultiplier)
                    val tr = ToSStudyMath.trueRangeArray(activeSeries.highs, activeSeries.lows, activeSeries.closes)
                    TsVal.SeriesNum(ThinkScriptReferenceStudies.movingAverageArray(avgType, tr, len), activeContext)
                }
                "rsi" -> {
                    evalReferenceCall("rsi", expr.args, scope, activeSeries, activeContext)
                }
                "totalsum" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    chargeOps(s.size)
                    var sum = 0.0
                    val out = DoubleArray(s.size) { i ->
                        val v = dA[i]
                        if (v.isFinite()) sum += v
                        if (sum.isFinite()) sum else Double.NaN
                    }
                    TsVal.SeriesNum(out, ctx)
                }
                "highestall" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    chargeOps(s.size)
                    var best = Double.NEGATIVE_INFINITY
                    for (v in dA) if (v.isFinite() && v > best) best = v
                    TsVal.ScalarNum(if (best.isFinite()) best else Double.NaN)
                }
                "lowestall" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    chargeOps(s.size)
                    var best = Double.POSITIVE_INFINITY
                    for (v in dA) if (v.isFinite() && v < best) best = v
                    TsVal.ScalarNum(if (best.isFinite()) best else Double.NaN)
                }
                "stdevall" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    chargeOps(s.size)
                    var sum = 0.0
                    var count = 0
                    for (v in dA) {
                        if (v.isFinite()) {
                            sum += v
                            count++
                        }
                    }
                    if (count == 0) {
                        TsVal.ScalarNum(Double.NaN)
                    } else {
                        val mean = sum / count
                        var sq = 0.0
                        for (v in dA) {
                            if (v.isFinite()) {
                                val d = v - mean
                                sq += d * d
                            }
                        }
                        TsVal.ScalarNum(sqrt(max(0.0, sq / count)).takeIfFinite())
                    }
                }
                "inertia", "linearregvalue" -> {
                    val dataV = evalArgs["data"] ?: evalArgs["price"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(20.0)
                    val offsetD = scalarAsNumber(evalArgs["offset"] ?: TsVal.ScalarNum(0.0))
                    if (offsetD.isFinite() && offsetD < 0.0) {
                        checkLookAheadAllowed(offsetD, boundExprs["offset"] ?: expr)
                    }
                    val (ctx, s) = resolveContext(listOf(dataV, lenV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val len = parseWindowLength(expr, scalarAsNumber(lenV), s.size)
                        ?: return TsVal.SeriesNum(DoubleArray(s.size) { Double.NaN }, ctx)
                    chargeScaledOps(s.size, len)
                    val reg = ToSStudyMath.linRegEndpointArray(dA, len)
                    val offInt = if (offsetD.isFinite()) offsetD.toInt() else 0
                    val shifted = if (offInt == 0) reg else DoubleArray(s.size) { i ->
                        val idx = i - offInt
                        if (idx in 0 until s.size) reg[idx] else Double.NaN
                    }
                    TsVal.SeriesNum(shifted, ctx)
                }
                "inertiaall" -> {
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val (ctx, s) = resolveContext(listOf(dataV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val n = dA.size
                    if (n < 2) return TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                    chargeOps(n)
                    var count = 0
                    var sumX = 0.0
                    var sumY = 0.0
                    for (i in 0 until n) {
                        val y = dA[i]
                        if (y.isFinite()) {
                            sumX += i.toDouble()
                            sumY += y
                            count++
                        }
                    }
                    if (count < 2) {
                        return TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                    }
                    val meanX = sumX / count
                    val meanY = sumY / count
                    var num = 0.0
                    var den = 0.0
                    for (i in 0 until n) {
                        val y = dA[i]
                        if (y.isFinite()) {
                            val dx = i.toDouble() - meanX
                            num += dx * (y - meanY)
                            den += dx * dx
                        }
                    }
                    val slope = if (den > 0.0) num / den else 0.0
                    val intercept = meanY - slope * meanX
                    if (!slope.isFinite() || !intercept.isFinite()) {
                        TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                    } else {
                        TsVal.SeriesNum(DoubleArray(n) { i -> intercept + slope * i }, ctx)
                    }
                }
                "linearregslope" -> {
                    val dataV = evalArgs["price"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"] ?: TsVal.ScalarNum(20.0)
                    val (ctx, s) = resolveContext(listOf(dataV, lenV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val len = parseWindowLength(expr, scalarAsNumber(lenV), s.size)
                        ?: return TsVal.SeriesNum(DoubleArray(s.size) { Double.NaN }, ctx)
                    chargeScaledOps(s.size, len)
                    TsVal.SeriesNum(ToSStudyMath.linRegSlopeArray(dA, len), ctx)
                }
                "getmaxvalueoffset", "getminvalueoffset" -> {
                    val isMax = lower == "getmaxvalueoffset"
                    val dataV = evalArgs["data"] ?: TsVal.ScalarNum(Double.NaN)
                    val lenV = evalArgs["length"]
                    val (ctx, s) = resolveContext(listOfNotNull(dataV, lenV), activeSeries, activeContext)
                    val dA = toDoubleArrayInContext(dataV, s, ctx)
                    val len = if (lenV != null) {
                        parseWindowLength(expr, scalarAsNumber(lenV), s.size)
                            ?: return TsVal.SeriesNum(DoubleArray(s.size) { Double.NaN }, ctx)
                    } else {
                        s.size
                    }
                    chargeScaledOps(s.size, len)
                    val out = DoubleArray(s.size) { i ->
                        val start = max(0, i - len + 1)
                        var bestIdx = -1
                        var bestVal = if (isMax) Double.NEGATIVE_INFINITY else Double.POSITIVE_INFINITY
                        for (j in i downTo start) {
                            val v = dA[j]
                            if (v.isFinite() && ((isMax && v > bestVal) || (!isMax && v < bestVal))) {
                                bestVal = v
                                bestIdx = j
                            }
                        }
                        if (bestIdx >= 0) (i - bestIdx).toDouble() else Double.NaN
                    }
                    TsVal.SeriesNum(out, ctx)
                }

                else -> TsVal.ScalarNum(Double.NaN)
            }
        }

        private fun evalFundamentalCall(
            kindLower: String,
            args: List<ThinkScriptCallArg>,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            if (args.isEmpty()) {
                return TsVal.SeriesNum(lookupBuiltinSeriesArray(kindLower, activeSeries, activeContext), activeContext)
            }
            val bound = ThinkScriptBuiltins.bindArgs(kindLower, args.map { it.name to it.expr })
            val symStr = bound["symbol"]?.let {
                val v = evalExprSeries(it, scope, activeSeries, activeContext)
                (v as? TsVal.ScalarStr)?.value?.trim()?.takeIf { s -> s.isNotEmpty() }
            }
            val periodMs = if (bound.containsKey("period")) {
                val pVal = evalExprSeries(bound["period"]!!, scope, activeSeries, activeContext)
                val parsed = when (pVal) {
                    is TsVal.ScalarNum -> ThinkScriptEnums.parseAggregationPeriodMs(pVal.value)
                    is TsVal.ScalarStr -> ThinkScriptEnums.parseAggregationPeriodMs(pVal.value)
                    else -> null
                } ?: return TsVal.ScalarNum(Double.NaN)
                parsed
            } else {
                activeSeries.aggregationPeriodMs
            }
            val priceType = bound["priceType"]?.let {
                val ptVal = evalExprSeries(it, scope, activeSeries, activeContext)
                val mem = when (ptVal) {
                    is TsVal.ScalarEnum -> ptVal.member
                    is TsVal.ScalarStr -> ptVal.value.substringAfterLast('.').lowercase(Locale.ROOT)
                    else -> "last"
                }
                ThinkScriptEnums.PRICE_TYPES[mem] ?: ThinkScriptPriceType.LAST
            } ?: ThinkScriptPriceType.LAST

            if (periodMs < primary.aggregationPeriodMs) {
                return TsVal.ScalarNum(Double.NaN)
            }

            val symDiffers = symStr != null && !symStr.equals(mtfContext.symbol, ignoreCase = true)
            if (!symDiffers && periodMs == primary.aggregationPeriodMs && priceType == ThinkScriptPriceType.LAST) {
                return TsVal.SeriesNum(lookupBuiltinSeriesArray(kindLower, primary, AggregationContext.Primary), AggregationContext.Primary)
            }

            val key = SecondarySeriesKey.normalize(
                symbol = if (symDiffers) symStr else null,
                periodMs = periodMs,
                priceType = priceType
            )
            val secSeries = resolveSecondarySeries(key) ?: return TsVal.ScalarNum(Double.NaN)
            val secCtx = AggregationContext.Secondary(key)
            return TsVal.SeriesNum(lookupBuiltinSeriesArray(kindLower, secSeries, secCtx), secCtx)
        }

        private fun resolveSecondarySeries(key: SecondarySeriesKey): BarSeriesData? {
            mtfContext.secondarySeries[key]?.let { return it }
            if (key.priceType != ThinkScriptPriceType.LAST) {
                val lastKey = key.copy(priceType = ThinkScriptPriceType.LAST)
                mtfContext.secondarySeries[lastKey]?.let { return it }
            }
            return cachedResampled[key] ?: run {
                val base = if (key.symbol == null || key.symbol.equals(mtfContext.symbol, ignoreCase = true)) {
                    primary
                } else {
                    mtfContext.secondarySeries.entries
                        .filter { it.key.symbol.equals(key.symbol, ignoreCase = true) && it.key.periodMs <= key.periodMs }
                        .minByOrNull { it.key.periodMs }
                        ?.value ?: return null
                }
                val resampled = ThinkScriptBarResampler.resample(base, key.periodMs)
                cachedResampled[key] = resampled
                resampled
            }
        }

        private fun evalReferenceCall(
            studyName: String,
            args: List<ThinkScriptCallArg>,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val positional = mutableListOf<Any?>()
            val named = HashMap<String, Any?>()
            val argValues = mutableListOf<TsVal>()
            for (arg in args) {
                val v = evalExprSeries(arg.expr, scope, activeSeries, activeContext)
                argValues += v
            }
            val (ctx, targetSeries) = resolveContext(argValues, activeSeries, activeContext)
            for ((idx, arg) in args.withIndex()) {
                val v = argValues[idx]
                val rawObj: Any? = when (v) {
                    is TsVal.ScalarNum -> v.value
                    is TsVal.ScalarStr -> v.value
                    is TsVal.ScalarEnum -> v.member
                    is TsVal.SeriesNum -> toDoubleArrayInContext(v, targetSeries, ctx)
                    else -> null
                }
                if (arg.name != null) {
                    named[arg.name.lowercase(Locale.ROOT)] = rawObj
                } else {
                    positional += rawObj
                }
            }
            chargeScaledOps(
                targetSeries.size,
                ThinkScriptReferenceStudies.estimateOpsPerBar(studyName, positional, named)
            )
            val refRes = ThinkScriptReferenceStudies.evaluate(
                studyName = studyName,
                series = targetSeries,
                isIntraday = mtfContext.isIntraday && targetSeries.aggregationPeriodMs < ThinkScriptEnums.DAY_MS,
                positionalArgs = positional,
                namedArgs = named,
                allowLookAhead = options.allowLookAhead
            )
            return TsVal.RefPlots(refRes.defaultPlotName, refRes.plots, ctx)
        }

        private fun evalInlineScript(
            decl: ThinkScriptStmt.ScriptDeclStmt,
            args: List<ThinkScriptCallArg>,
            outerScope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val scriptLower = decl.name.lowercase(Locale.ROOT)
            if (scriptLower in activeScripts || scriptCallDepth >= ThinkScriptLimits.MAX_SCRIPT_CALL_DEPTH) {
                return TsVal.ScalarNum(Double.NaN)
            }
            activeScripts += scriptLower
            scriptCallDepth++
            try {
                val evaluatedArgs = args.map { it.name to evalExprSeries(it.expr, outerScope, activeSeries, activeContext) }
                val (ctx, targetSeries) = resolveContext(evaluatedArgs.map { it.second }, activeSeries, activeContext)

                val scriptScope = HashMap<String, TsVal>()
                var positionalIdx = 0
                val boundInputVals = HashMap<String, TsVal>()
                for ((argName, argVal) in evaluatedArgs) {
                    if (argName == null) {
                        val inStmt = decl.inputs.getOrNull(positionalIdx++)
                        if (inStmt != null) {
                            boundInputVals[inStmt.name.lowercase(Locale.ROOT)] = argVal
                        }
                    } else {
                        val match = decl.inputs.firstOrNull { it.name.equals(argName, ignoreCase = true) }
                        if (match != null) {
                            boundInputVals[match.name.lowercase(Locale.ROOT)] = argVal
                        }
                    }
                }
                for (inStmt in decl.inputs) {
                    val lower = inStmt.name.lowercase(Locale.ROOT)
                    scriptScope[lower] = boundInputVals[lower] ?: evalExprSeries(inStmt.defaultExpr, scriptScope, targetSeries, ctx)
                }

                for (s in decl.statements) {
                    when (s) {
                        is ThinkScriptStmt.InputStmt -> Unit
                        is ThinkScriptStmt.PlotPropertyStmt, is ThinkScriptStmt.OverlayCallStmt -> Unit
                        else -> executeStatements(listOf(s), scriptScope, targetSeries, ctx)
                    }
                }

                val plotsMap = LinkedHashMap<String, DoubleArray>()
                var firstPlotLower = "value"
                for ((idx, pName) in decl.plotNamesOrdered.withIndex()) {
                    val pLower = pName.lowercase(Locale.ROOT)
                    if (idx == 0) firstPlotLower = pLower
                    plotsMap[pLower] = toDoubleArrayInContext(scriptScope[pLower], targetSeries, ctx)
                }
                return TsVal.RefPlots(firstPlotLower, plotsMap, ctx)
            } finally {
                scriptCallDepth--
                activeScripts -= scriptLower
            }
        }

        private fun evalRollingWindowFunction(
            expr: ThinkScriptExpr.CallExpr,
            fnLower: String,
            dataVal: TsVal,
            lenVal: TsVal,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val (ctx, s) = resolveContext(listOf(dataVal, lenVal), activeSeries, activeContext)
            val dA = toDoubleArrayInContext(dataVal, s, ctx)
            val n = s.size

            if (lenVal !is TsVal.SeriesNum && lenVal !is TsVal.RefPlots) {
                val len = parseWindowLength(expr, scalarAsNumber(lenVal), n)
                    ?: return TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                val opCostPerBar = when (fnLower) {
                    "stdev" -> len * 2
                    "average", "simplemovingavg", "sum" -> 2
                    else -> len
                }
                chargeScaledOps(n, opCostPerBar)
                val out = when (fnLower) {
                    "average", "simplemovingavg" -> ToSStudyMath.smaArray(dA, len)
                    "stdev" -> ToSStudyMath.popStdDevArray(dA, len)
                    "wma" -> ToSStudyMath.wmaArray(dA, len)
                    "highest" -> ToSStudyMath.rollingMaxArray(dA, len)
                    "lowest" -> ToSStudyMath.rollingMinArray(dA, len)
                    "sum" -> {
                        val res = DoubleArray(n) { Double.NaN }
                        if (n >= len) {
                            var finiteCount = 0
                            var sum = 0.0
                            for (i in 0 until n) {
                                val v = dA[i]
                                if (!v.isFinite()) {
                                    finiteCount = 0
                                    sum = 0.0
                                    continue
                                }
                                sum += v
                                finiteCount++
                                if (finiteCount > len) {
                                    sum -= dA[i - len]
                                    finiteCount = len
                                }
                                if (finiteCount == len) res[i] = sum.takeIfFinite()
                            }
                        }
                        res
                    }
                    else -> DoubleArray(n) { Double.NaN }
                }
                return TsVal.SeriesNum(out, ctx)
            }

            val lA = toDoubleArrayInContext(lenVal, s, ctx)
            val rolling = ThinkScriptRollingState(n)
            val out = DoubleArray(n) { i ->
                val onExceed: (Long) -> Unit = { req -> reportOversizedWindow(expr, req) }
                when (fnLower) {
                    "sum" -> rolling.evalSum(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    "average", "simplemovingavg" -> rolling.evalAverage(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    "highest" -> rolling.evalHighest(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    "lowest" -> rolling.evalLowest(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    "stdev" -> rolling.evalStDev(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    "wma" -> rolling.evalWma(expr.siteId, dA[i], lA[i], ::chargeOps, onExceed)
                    else -> Double.NaN
                }
            }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun evalEmaOrWilders(
            expr: ThinkScriptExpr.CallExpr,
            isWilders: Boolean,
            dataVal: TsVal,
            lenVal: TsVal,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val (ctx, s) = resolveContext(listOf(dataVal, lenVal), activeSeries, activeContext)
            val dA = toDoubleArrayInContext(dataVal, s, ctx)
            val n = s.size
            if (lenVal !is TsVal.SeriesNum && lenVal !is TsVal.RefPlots) {
                val len = parseWindowLength(expr, scalarAsNumber(lenVal), n)
                    ?: return TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                chargeOps(n)
                val out = if (isWilders) ToSStudyMath.rmaArray(dA, len) else ToSStudyMath.emaArray(dA, len)
                return TsVal.SeriesNum(out, ctx)
            }
            val lA = toDoubleArrayInContext(lenVal, s, ctx)
            val rolling = ThinkScriptRollingState(n)
            val out = DoubleArray(n) { i ->
                chargeOps(1)
                val onExceed: (Long) -> Unit = { req -> reportOversizedWindow(expr, req) }
                if (isWilders) rolling.evalWildersAverage(expr.siteId, dA[i], lA[i], onExceed)
                else rolling.evalExpAverage(expr.siteId, dA[i], lA[i], onExceed)
            }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun evalHull(
            expr: ThinkScriptExpr.CallExpr,
            dataVal: TsVal,
            lenVal: TsVal,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal {
            val (ctx, s) = resolveContext(listOf(dataVal, lenVal), activeSeries, activeContext)
            val dA = toDoubleArrayInContext(dataVal, s, ctx)
            val n = s.size
            if (lenVal !is TsVal.SeriesNum && lenVal !is TsVal.RefPlots) {
                val len = parseWindowLength(expr, scalarAsNumber(lenVal), n)
                    ?: return TsVal.SeriesNum(DoubleArray(n) { Double.NaN }, ctx)
                val halfLen = max(1, len / 2)
                val sqrtLen = max(1, sqrt(len.toDouble()).roundToInt())
                chargeScaledOps(n, len + halfLen + sqrtLen)
                return TsVal.SeriesNum(ToSStudyMath.hmaArray(dA, len), ctx)
            }
            val lA = toDoubleArrayInContext(lenVal, s, ctx)
            val rolling = ThinkScriptRollingState(n)
            val out = DoubleArray(n) { i ->
                rolling.evalHullMovingAvg(expr.siteId, dA[i], lA[i], ::chargeOps) { req ->
                    reportOversizedWindow(expr, req)
                }
            }
            return TsVal.SeriesNum(out, ctx)
        }

        private fun evalUnaryMath(
            argVal: TsVal,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext,
            fn: (Double) -> Double
        ): TsVal {
            if (argVal !is TsVal.SeriesNum && argVal !is TsVal.RefPlots) {
                return TsVal.ScalarNum(fn(scalarAsNumber(argVal)))
            }
            val (ctx, s) = resolveContext(listOf(argVal), activeSeries, activeContext)
            val arr = toDoubleArrayInContext(argVal, s, ctx)
            chargeOps(arr.size)
            return TsVal.SeriesNum(DoubleArray(arr.size) { fn(arr[it]) }, ctx)
        }

        private fun evalBinaryMath(
            left: TsVal,
            right: TsVal,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext,
            fn: (Double, Double) -> Double
        ): TsVal {
            if (isAllScalar(left, right)) {
                return TsVal.ScalarNum(fn(scalarAsNumber(left), scalarAsNumber(right)))
            }
            val (ctx, s) = resolveContext(listOf(left, right), activeSeries, activeContext)
            val lA = toDoubleArrayInContext(left, s, ctx)
            val rA = toDoubleArrayInContext(right, s, ctx)
            chargeOps(s.size)
            return TsVal.SeriesNum(DoubleArray(s.size) { fn(lA[it], rA[it]) }, ctx)
        }

        private fun evalExprAtBar(
            expr: ThinkScriptExpr,
            barIndex: Int,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext,
            rolling: ThinkScriptRollingState
        ): TsVal {
            chargeOps(1)
            return when (expr) {
                is ThinkScriptExpr.NumberLiteral -> TsVal.ScalarNum(expr.value)
                is ThinkScriptExpr.DoubleConstLiteral -> TsVal.ScalarNum(expr.value)
                is ThinkScriptExpr.NaNLiteral -> TsVal.ScalarNum(Double.NaN)
                is ThinkScriptExpr.BooleanLiteral -> TsVal.ScalarNum(if (expr.value) 1.0 else 0.0)
                is ThinkScriptExpr.StringLiteral -> TsVal.ScalarStr(expr.value.take(256))
                is ThinkScriptExpr.ErrorExpr -> TsVal.ScalarNum(Double.NaN)
                is ThinkScriptExpr.EnumRefExpr -> resolveEnumRef(expr.namespace, expr.member)
                is ThinkScriptExpr.IdentifierExpr -> {
                    val lower = expr.name.lowercase(Locale.ROOT)
                    if (scope === env) {
                        inputSeriesAlias[lower]?.let {
                            val arr = lookupBuiltinSeriesArray(it, activeSeries, activeContext)
                            return TsVal.ScalarNum(if (barIndex in arr.indices) arr[barIndex] else Double.NaN)
                        }
                    }
                    when (val v = scope[lower]) {
                        is TsVal.SeriesNum, is TsVal.RefPlots -> {
                            val arr = toDoubleArrayInContext(v, activeSeries, activeContext)
                            TsVal.ScalarNum(if (barIndex in arr.indices) arr[barIndex] else Double.NaN)
                        }
                        is TsVal.SeriesStr -> {
                            val arr = toStringArrayInContext(v, activeSeries, activeContext)
                            TsVal.ScalarStr(if (barIndex in arr.indices) arr[barIndex] else "NaN")
                        }
                        is TsVal.SeriesColor -> {
                            val arr = toColorArrayInContext(v, activeSeries, activeContext)
                            val argb = if (barIndex in arr.indices) arr[barIndex] else 0
                            TsVal.ScalarColor(argb, ThinkScriptSanitizer.argbToHex(argb))
                        }
                        null -> {
                            if (lower in ThinkScriptBuiltins.BUILTIN_SERIES) {
                                val arr = lookupBuiltinSeriesArray(lower, activeSeries, activeContext)
                                TsVal.ScalarNum(if (barIndex in arr.indices) arr[barIndex] else Double.NaN)
                            } else {
                                TsVal.ScalarNum(Double.NaN)
                            }
                        }
                        else -> v
                    }
                }
                is ThinkScriptExpr.UnaryExpr -> {
                    val v = evalExprAtBar(expr.operand, barIndex, scope, activeSeries, activeContext, rolling)
                    when (expr.op) {
                        ThinkScriptUnaryOp.PLUS -> TsVal.ScalarNum(scalarAsNumber(v))
                        ThinkScriptUnaryOp.MINUS -> {
                            val d = scalarAsNumber(v)
                            TsVal.ScalarNum(if (d.isFinite()) -d else Double.NaN)
                        }
                        ThinkScriptUnaryOp.NOT -> TsVal.ScalarNum(if (isScalarTruthy(v)) 0.0 else 1.0)
                    }
                }
                is ThinkScriptExpr.BinaryExpr -> {
                    if (expr.op == ThinkScriptBinaryOp.AND) {
                        val l = evalExprAtBar(expr.left, barIndex, scope, activeSeries, activeContext, rolling)
                        if (!isScalarTruthy(l)) return TsVal.ScalarNum(0.0)
                        val r = evalExprAtBar(expr.right, barIndex, scope, activeSeries, activeContext, rolling)
                        return TsVal.ScalarNum(if (isScalarTruthy(r)) 1.0 else 0.0)
                    }
                    if (expr.op == ThinkScriptBinaryOp.OR) {
                        val l = evalExprAtBar(expr.left, barIndex, scope, activeSeries, activeContext, rolling)
                        if (isScalarTruthy(l)) return TsVal.ScalarNum(1.0)
                        val r = evalExprAtBar(expr.right, barIndex, scope, activeSeries, activeContext, rolling)
                        return TsVal.ScalarNum(if (isScalarTruthy(r)) 1.0 else 0.0)
                    }
                    val l = evalExprAtBar(expr.left, barIndex, scope, activeSeries, activeContext, rolling)
                    val r = evalExprAtBar(expr.right, barIndex, scope, activeSeries, activeContext, rolling)
                    if (expr.op == ThinkScriptBinaryOp.ADD && (l is TsVal.ScalarStr || r is TsVal.ScalarStr)) {
                        return TsVal.ScalarStr((toDisplayString(l) + toDisplayString(r)).take(256))
                    }
                    if ((expr.op == ThinkScriptBinaryOp.EQ || expr.op == ThinkScriptBinaryOp.NEQ) &&
                        isEqualityComparableScalar(l) &&
                        isEqualityComparableScalar(r)
                    ) {
                        val eq = valuesEqual(l, r)
                        return TsVal.ScalarNum(if ((expr.op == ThinkScriptBinaryOp.EQ) == eq) 1.0 else 0.0)
                    }
                    TsVal.ScalarNum(evalNumericBinaryOp(expr.op, scalarAsNumber(l), scalarAsNumber(r)))
                }
                is ThinkScriptExpr.IfExpr -> {
                    val c = evalExprAtBar(expr.condition, barIndex, scope, activeSeries, activeContext, rolling)
                    if (isScalarTruthy(c)) {
                        evalExprAtBar(expr.thenBranch, barIndex, scope, activeSeries, activeContext, rolling)
                    } else {
                        evalExprAtBar(expr.elseBranch, barIndex, scope, activeSeries, activeContext, rolling)
                    }
                }
                is ThinkScriptExpr.BetweenExpr -> {
                    val v = scalarAsNumber(evalExprAtBar(expr.value, barIndex, scope, activeSeries, activeContext, rolling))
                    val lo = scalarAsNumber(evalExprAtBar(expr.low, barIndex, scope, activeSeries, activeContext, rolling))
                    val hi = scalarAsNumber(evalExprAtBar(expr.high, barIndex, scope, activeSeries, activeContext, rolling))
                    TsVal.ScalarNum(ThinkScriptBuiltins.betweenValue(v, lo, hi))
                }
                is ThinkScriptExpr.FoldExpr -> {
                    val startD = scalarAsNumber(evalExprAtBar(expr.startExpr, barIndex, scope, activeSeries, activeContext, rolling))
                    val endD = scalarAsNumber(evalExprAtBar(expr.endExpr, barIndex, scope, activeSeries, activeContext, rolling))
                    var acc: TsVal = if (expr.initExpr != null) {
                        evalExprAtBar(expr.initExpr, barIndex, scope, activeSeries, activeContext, rolling)
                    } else {
                        TsVal.ScalarNum(0.0)
                    }
                    if (startD.isFinite() && endD.isFinite()) {
                        val idxLower = expr.indexVar.lowercase(Locale.ROOT)
                        val accLower = expr.accVar.lowercase(Locale.ROOT)
                        val loopScope = HashMap(scope)
                        val startI = startD.toInt()
                        val endI = endD.toInt()
                        var iter = 0
                        var i = startI
                        while (i < endI && iter < ThinkScriptLimits.MAX_FOLD_ITERATIONS) {
                            chargeOps(1)
                            loopScope[idxLower] = TsVal.ScalarNum(i.toDouble())
                            loopScope[accLower] = acc
                            if (expr.whileCond != null) {
                                val w = evalExprAtBar(expr.whileCond, barIndex, loopScope, activeSeries, activeContext, rolling)
                                if (!isScalarTruthy(w)) break
                            }
                            acc = evalExprAtBar(expr.bodyExpr, barIndex, loopScope, activeSeries, activeContext, rolling)
                            i++
                            iter++
                        }
                    }
                    acc
                }
                is ThinkScriptExpr.IndexExpr -> {
                    val offNum = scalarAsNumber(evalExprAtBar(expr.offset, barIndex, scope, activeSeries, activeContext, rolling))
                    if (!offNum.isFinite()) return TsVal.ScalarNum(Double.NaN)
                    checkLookAheadAllowed(offNum, expr.offset)
                    val targetBar = barIndex - offNum.toInt()
                    val t = expr.target
                    if (t is ThinkScriptExpr.IdentifierExpr) {
                        val lower = t.name.lowercase(Locale.ROOT)
                        if (scope === env) {
                            inputSeriesAlias[lower]?.let {
                                val arr = lookupBuiltinSeriesArray(it, activeSeries, activeContext)
                                return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                            }
                        }
                        when (val sv = scope[lower]) {
                            is TsVal.SeriesNum, is TsVal.RefPlots -> {
                                val arr = toDoubleArrayInContext(sv, activeSeries, activeContext)
                                return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                            }
                            null -> {
                                val arr = lookupBuiltinSeriesArray(lower, activeSeries, activeContext)
                                return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                            }
                            else -> return if (targetBar in 0 until activeSeries.size) sv else TsVal.ScalarNum(Double.NaN)
                        }
                    }
                    val curV = scalarAsNumber(evalExprAtBar(t, barIndex, scope, activeSeries, activeContext, rolling))
                    rolling.recordIndexTarget(expr.siteId, barIndex, curV)
                    TsVal.ScalarNum(rolling.readIndexTarget(expr.siteId, targetBar))
                }
                is ThinkScriptExpr.CallExpr -> {
                    val lower = expr.name.lowercase(Locale.ROOT)
                    if (lower == "compoundvalue") {
                        val bound = ThinkScriptBuiltins.bindArgs("compoundvalue", expr.args.map { it.name to it.expr })
                        val lenExpr = bound["length"] ?: return TsVal.ScalarNum(Double.NaN)
                        val visExpr = bound["visibleData"] ?: return TsVal.ScalarNum(Double.NaN)
                        val histExpr = bound["historicalData"] ?: return TsVal.ScalarNum(Double.NaN)
                        val lenNum = scalarAsNumber(evalExprAtBar(lenExpr, barIndex, scope, activeSeries, activeContext, rolling))
                        if (!lenNum.isFinite() || lenNum < 0.0) return TsVal.ScalarNum(Double.NaN)
                        val len = if (lenNum > Int.MAX_VALUE.toDouble()) Int.MAX_VALUE else lenNum.toInt()
                        return if (barIndex < len) {
                            evalExprAtBar(histExpr, barIndex, scope, activeSeries, activeContext, rolling)
                        } else {
                            evalExprAtBar(visExpr, barIndex, scope, activeSeries, activeContext, rolling)
                        }
                    }

                    val tsMs = if (barIndex in activeSeries.timestampsMs.indices) {
                        activeSeries.timestampsMs[barIndex]
                    } else {
                        Long.MIN_VALUE
                    }

                    fun boundBarArg(bound: Map<String, ThinkScriptExpr>, key: String, defaultNum: Double = Double.NaN): Double {
                        val e = bound[key] ?: return defaultNum
                        return scalarAsNumber(evalExprAtBar(e, barIndex, scope, activeSeries, activeContext, rolling))
                    }

                    when (lower) {
                        "getaggregationperiod" -> return TsVal.ScalarNum(activeSeries.aggregationPeriodMs.toDouble())
                        "ticksize" -> return TsVal.ScalarNum(mtfContext.tickSize)
                        "tickvalue" -> return TsVal.ScalarNum(mtfContext.tickValue)
                        "barnumber" -> return TsVal.ScalarNum((barIndex + 1).toDouble())
                        "getyyyymmdd" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.yyyymmddForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getyear" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.yearForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getmonth" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.monthForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getdayofmonth" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.dayOfMonthForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getday" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.dayOfYearForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getweek" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.weekOfYearForEpochMs(tsMs, activeSeries.aggregationPeriodMs) else Double.NaN
                        )
                        "getlastday" -> {
                            val lastTs = activeSeries.timestampsMs.lastOrNull()
                            return TsVal.ScalarNum(
                                if (lastTs != null) ThinkScriptBuiltins.dayOfYearForEpochMs(lastTs, activeSeries.aggregationPeriodMs) else Double.NaN
                            )
                        }
                        "getlastyear" -> {
                            val lastTs = activeSeries.timestampsMs.lastOrNull()
                            return TsVal.ScalarNum(
                                if (lastTs != null) ThinkScriptBuiltins.yearForEpochMs(lastTs, activeSeries.aggregationPeriodMs) else Double.NaN
                            )
                        }
                        "getsymbol", "getunderlyingsymbol" -> return TsVal.ScalarStr(mtfContext.symbol)
                        "globalcolor" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val nameStr = bound["name"]?.let {
                                toDisplayString(evalExprAtBar(it, barIndex, scope, activeSeries, activeContext, rolling))
                            }?.lowercase(Locale.ROOT).orEmpty()
                            val pair = globalColors[nameStr]
                            return if (pair != null) {
                                TsVal.ScalarColor(pair.first, pair.second)
                            } else {
                                TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb("#38BDF8"), "#38BDF8")
                            }
                        }
                        "getcolor" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val idx = boundBarArg(bound, "index", 0.0)
                            val hex = ThinkScriptEnums.getColorByIndex(idx)
                            return TsVal.ScalarColor(ThinkScriptSanitizer.hexToArgb(hex), hex)
                        }
                        "astext" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val num = boundBarArg(bound, "number")
                            val fmt = bound["format"]?.let {
                                toDisplayString(evalExprAtBar(it, barIndex, scope, activeSeries, activeContext, rolling))
                            }
                            return TsVal.ScalarStr(ThinkScriptBuiltins.asTextValue(num, fmt))
                        }
                        "asdollars" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarStr(ThinkScriptBuiltins.asDollarsValue(boundBarArg(bound, "number")))
                        }
                        "aspercent" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarStr(ThinkScriptBuiltins.asPercentValue(boundBarArg(bound, "number")))
                        }
                        "asprice" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarStr(ThinkScriptBuiltins.asPriceValue(boundBarArg(bound, "number")))
                        }
                        "concat" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val s1 = bound["first"]?.let {
                                toDisplayString(evalExprAtBar(it, barIndex, scope, activeSeries, activeContext, rolling))
                            }.orEmpty()
                            val s2 = bound["second"]?.let {
                                toDisplayString(evalExprAtBar(it, barIndex, scope, activeSeries, activeContext, rolling))
                            }.orEmpty()
                            return TsVal.ScalarStr((s1 + s2).take(256))
                        }
                        "getdayofweek" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val ymd = if (bound.containsKey("yyyyMmDd")) {
                                boundBarArg(bound, "yyyyMmDd").toInt()
                            } else if (tsMs != Long.MIN_VALUE) {
                                ThinkScriptBuiltins.yyyymmddForEpochMs(tsMs, activeSeries.aggregationPeriodMs).toInt()
                            } else {
                                return TsVal.ScalarNum(Double.NaN)
                            }
                            return TsVal.ScalarNum(ThinkScriptBuiltins.dayOfWeekForYyyyMmDd(ymd))
                        }
                        "gettime" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) tsMs.toDouble() else Double.NaN
                        )
                        "secondsfromtime" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val hhmm = boundBarArg(bound, "fromTime")
                            return TsVal.ScalarNum(
                                if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.secondsFromTime(tsMs, hhmm) else Double.NaN
                            )
                        }
                        "secondstilltime" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val hhmm = boundBarArg(bound, "tillTime")
                            return TsVal.ScalarNum(
                                if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.secondsTillTime(tsMs, hhmm) else Double.NaN
                            )
                        }
                        "regulartradingstart" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val ymd = boundBarArg(bound, "yyyyMmDd").toInt()
                            return TsVal.ScalarNum(ThinkScriptBuiltins.regularTradingStartMs(ymd))
                        }
                        "regulartradingend" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val ymd = boundBarArg(bound, "yyyyMmDd").toInt()
                            return TsVal.ScalarNum(ThinkScriptBuiltins.regularTradingEndMs(ymd))
                        }
                        "isregulartradinghours" -> return TsVal.ScalarNum(
                            if (tsMs != Long.MIN_VALUE) ThinkScriptBuiltins.isRegularTradingHours(tsMs) else Double.NaN
                        )
                        "isnan" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(ThinkScriptBuiltins.isNaNValue(boundBarArg(bound, "data")))
                        }
                        "isinfinite" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(ThinkScriptBuiltins.isInfiniteValue(boundBarArg(bound, "data")))
                        }
                        "absvalue", "abs", "sqrt", "log", "lg", "exp", "sin", "cos", "tan", "atan",
                        "sqr", "floor", "ceil", "sign" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val v = boundBarArg(bound, "value")
                            val res = when (lower) {
                                "absvalue", "abs" -> ThinkScriptBuiltins.absValue(v)
                                "sqrt" -> ThinkScriptBuiltins.sqrtValue(v)
                                "log" -> ThinkScriptBuiltins.logValue(v)
                                "lg" -> ThinkScriptBuiltins.lgValue(v)
                                "exp" -> ThinkScriptBuiltins.expValue(v)
                                "sin" -> ThinkScriptBuiltins.sinValue(v)
                                "cos" -> ThinkScriptBuiltins.cosValue(v)
                                "tan" -> ThinkScriptBuiltins.tanValue(v)
                                "atan" -> ThinkScriptBuiltins.atanValue(v)
                                "sqr" -> ThinkScriptBuiltins.sqrValue(v)
                                "floor" -> ThinkScriptBuiltins.floorValue(v)
                                "ceil" -> ThinkScriptBuiltins.ceilValue(v)
                                else -> ThinkScriptBuiltins.signValue(v)
                            }
                            return TsVal.ScalarNum(res)
                        }
                        "power" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(
                                ThinkScriptBuiltins.powerValue(
                                    boundBarArg(bound, "value"),
                                    boundBarArg(bound, "power")
                                )
                            )
                        }
                        "max" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(
                                ThinkScriptBuiltins.maxValue(
                                    boundBarArg(bound, "first"),
                                    boundBarArg(bound, "second")
                                )
                            )
                        }
                        "min" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(
                                ThinkScriptBuiltins.minValue(
                                    boundBarArg(bound, "first"),
                                    boundBarArg(bound, "second")
                                )
                            )
                        }
                        "round", "rounddown", "roundup" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val mode = when (lower) {
                                "rounddown" -> RoundingMode.DOWN
                                "roundup" -> RoundingMode.UP
                                else -> RoundingMode.HALF_UP
                            }
                            return TsVal.ScalarNum(
                                ThinkScriptBuiltins.roundValue(
                                    boundBarArg(bound, "number"),
                                    boundBarArg(bound, "numberOfDigits", 0.0),
                                    mode
                                )
                            )
                        }
                        "between" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            return TsVal.ScalarNum(
                                ThinkScriptBuiltins.betweenValue(
                                    boundBarArg(bound, "value"),
                                    boundBarArg(bound, "min"),
                                    boundBarArg(bound, "max")
                                )
                            )
                        }
                        "getvalue" -> {
                            val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                            val dataExpr = bound["data"] ?: return TsVal.ScalarNum(Double.NaN)
                            val offExpr = bound["dynamicOffset"] ?: return TsVal.ScalarNum(Double.NaN)
                            val offNum = scalarAsNumber(evalExprAtBar(offExpr, barIndex, scope, activeSeries, activeContext, rolling))
                            if (!offNum.isFinite()) return TsVal.ScalarNum(Double.NaN)
                            checkLookAheadAllowed(offNum, offExpr)
                            val targetBar = barIndex - offNum.toInt()
                            if (dataExpr is ThinkScriptExpr.IdentifierExpr) {
                                val dLower = dataExpr.name.lowercase(Locale.ROOT)
                                if (scope === env) {
                                    inputSeriesAlias[dLower]?.let {
                                        val arr = lookupBuiltinSeriesArray(it, activeSeries, activeContext)
                                        return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                                    }
                                }
                                when (val sv = scope[dLower]) {
                                    is TsVal.SeriesNum, is TsVal.RefPlots -> {
                                        val arr = toDoubleArrayInContext(sv, activeSeries, activeContext)
                                        return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                                    }
                                    null -> {
                                        val arr = lookupBuiltinSeriesArray(dLower, activeSeries, activeContext)
                                        return TsVal.ScalarNum(if (targetBar in arr.indices) arr[targetBar] else Double.NaN)
                                    }
                                    else -> return if (targetBar in 0 until activeSeries.size) sv else TsVal.ScalarNum(Double.NaN)
                                }
                            }
                            val curV = scalarAsNumber(evalExprAtBar(dataExpr, barIndex, scope, activeSeries, activeContext, rolling))
                            rolling.recordIndexTarget(expr.siteId, barIndex, curV)
                            return TsVal.ScalarNum(rolling.readIndexTarget(expr.siteId, targetBar))
                        }
                    }

                    val whole = evalSeriesMemoized(expr, rolling) {
                        evalCallSeries(expr, scope, activeSeries, activeContext)
                    }
                    extractBarValue(whole, barIndex, activeSeries, activeContext)
                }
                else -> {
                    val whole = evalSeriesMemoized(expr, rolling) {
                        evalExprSeries(expr, scope, activeSeries, activeContext)
                    }
                    extractBarValue(whole, barIndex, activeSeries, activeContext)
                }
            }
        }

        private fun applyPlotProperty(
            stmt: ThinkScriptStmt.PlotPropertyStmt,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            val meta = plotMetas[stmt.plotName.lowercase(Locale.ROOT)] ?: return
            when (stmt.property) {
                ThinkScriptPlotPropertyKind.HIDE -> meta.isHidden = true
                ThinkScriptPlotPropertyKind.HIDE_BUBBLE -> meta.hideBubble = true
                ThinkScriptPlotPropertyKind.HIDE_TITLE -> meta.hideTitle = true
                ThinkScriptPlotPropertyKind.SET_DEFAULT_COLOR -> {
                    val argExpr = stmt.arg ?: return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    val hex = extractLastColorHex(v)
                    if (hex != null) {
                        meta.colorHex = ThinkScriptSanitizer.sanitizeHexColor(hex, meta.colorHex)
                        meta.colorArgb = ThinkScriptSanitizer.hexToArgb(meta.colorHex)
                    }
                }
                ThinkScriptPlotPropertyKind.ASSIGN_VALUE_COLOR -> {
                    val argExpr = stmt.arg ?: return
                    val plotVal = scope[stmt.plotName.lowercase(Locale.ROOT)]
                    if (plotVal is TsVal.ScalarNum && !plotVal.value.isFinite()) return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    when (v) {
                        is TsVal.ScalarColor -> {
                            val resolved = if (v.argb == COLOR_CURRENT_SENTINEL_ARGB) meta.colorArgb else v.argb
                            meta.barColorsArgb = IntArray(barCount) { resolved }
                        }
                        is TsVal.SeriesColor -> {
                            val projected = projectColorArrayToPrimary(v.argbs, v.context)
                            for (i in projected.indices) {
                                if (projected[i] == COLOR_CURRENT_SENTINEL_ARGB) projected[i] = meta.colorArgb
                            }
                            meta.barColorsArgb = projected
                        }
                        else -> Unit
                    }
                }
                ThinkScriptPlotPropertyKind.SET_LINE_WEIGHT -> {
                    val argExpr = stmt.arg ?: return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    val w = extractLastNumber(v)
                    if (w.isFinite()) {
                        meta.lineWidth = w.roundToInt().coerceIn(1, 5)
                    }
                }
                ThinkScriptPlotPropertyKind.SET_PAINTING_STRATEGY -> {
                    val argExpr = stmt.arg ?: return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    if (v is TsVal.ScalarStyle && v.paintingStrategy != null) {
                        meta.paintingStrategy = v.paintingStrategy
                        meta.style = v.paintingStrategy.toLegacyPlotStyle()
                    }
                }
                ThinkScriptPlotPropertyKind.SET_STYLE -> {
                    val argExpr = stmt.arg ?: return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    if (v is TsVal.ScalarStyle && v.curveStyle != null) {
                        meta.curveStyle = v.curveStyle
                        if (meta.paintingStrategy == ThinkScriptPaintingStrategy.LINE) {
                            meta.style = v.curveStyle.toLegacyPlotStyle()
                        }
                    }
                }
                ThinkScriptPlotPropertyKind.SET_HIDING -> {
                    val argExpr = stmt.arg ?: return
                    val v = evalExprSeries(argExpr, scope, activeSeries, activeContext)
                    if (v !is TsVal.SeriesNum && v !is TsVal.RefPlots) {
                        meta.isHidden = isScalarTruthy(v)
                    } else {
                        val mask = toPrimaryDoubleArray(v, barCount)
                        val hiddenArr = BooleanArray(barCount) { i -> mask[i].isFinite() && mask[i] != 0.0 }
                        meta.hidingMask = hiddenArr
                        meta.isHidden = hiddenArr.all { it }
                    }
                }
                ThinkScriptPlotPropertyKind.ENABLE_APPROXIMATION -> Unit
                ThinkScriptPlotPropertyKind.DEFINE_COLOR -> {
                    if (stmt.args.size >= 2) {
                        val nameStr = toDisplayString(evalExprSeries(stmt.args[0].expr, scope, activeSeries, activeContext)).lowercase(Locale.ROOT)
                        val colorVal = evalExprSeries(stmt.args[1].expr, scope, activeSeries, activeContext)
                        val hex = extractLastColorHex(colorVal)
                        if (nameStr.isNotEmpty() && hex != null) {
                            val clean = ThinkScriptSanitizer.sanitizeHexColor(hex)
                            meta.definedColors[nameStr] = ThinkScriptSanitizer.hexToArgb(clean) to clean
                        }
                    }
                }
            }
        }

        private fun applyDefineGlobalColor(
            stmt: ThinkScriptStmt.OverlayCallStmt,
            scope: Map<String, TsVal>,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ) {
            if (stmt.args.size < 2) return
            val nameStr = toDisplayString(evalExprSeries(stmt.args[0].expr, scope, activeSeries, activeContext))
                .lowercase(Locale.ROOT)
            val colorVal = evalExprSeries(stmt.args[1].expr, scope, activeSeries, activeContext)
            val hex = extractLastColorHex(colorVal)
            if (nameStr.isNotEmpty() && hex != null) {
                val clean = ThinkScriptSanitizer.sanitizeHexColor(hex)
                globalColors[nameStr] = ThinkScriptSanitizer.hexToArgb(clean) to clean
            }
        }

        private fun applyOverlayStmt(stmt: ThinkScriptStmt.OverlayCallStmt) {
            when (stmt.kind) {
                "addcloud" -> {
                    if (cloudMetas.size < ThinkScriptLimits.MAX_CLOUDS_PER_SCRIPT) {
                        val bound = bindCloudArgs(stmt.args)
                        val s1 = bound.first
                        val s2 = bound.second
                        if (s1 != null && s2 != null) {
                            val idx = cloudMetas.size
                            val arr1 = toPrimaryDoubleArray(evalExprSeries(s1, env, primary, AggregationContext.Primary), barCount)
                            val arr2 = toPrimaryDoubleArray(evalExprSeries(s2, env, primary, AggregationContext.Primary), barCount)
                            cloudMetas += CloudMeta(
                                name = "Cloud ${idx + 1}",
                                s1Expr = s1,
                                s2Expr = s2,
                                posColorExpr = bound.third,
                                negColorExpr = bound.fourth,
                                series1 = arr1,
                                series2 = arr2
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
                "addlabel" -> {
                    if (barCount == 0) return
                    if (labelsOut.size >= ThinkScriptLimits.MAX_LABELS_PER_SCRIPT) {
                        if (!labelLimitWarned) {
                            labelLimitWarned = true
                            diagnostics += ThinkScriptDiagnostic(
                                line = stmt.line,
                                column = stmt.column,
                                severity = ThinkScriptDiagnosticSeverity.WARNING,
                                message = "Label limit of ${ThinkScriptLimits.MAX_LABELS_PER_SCRIPT} exceeded; extra labels ignored"
                            )
                        }
                        return
                    }
                    val (visExpr, textExpr, colorExpr) = bindLabelArgs(stmt.args)
                    if (visExpr == null || textExpr == null) return
                    val visVal = evalExprSeries(visExpr, env, primary, AggregationContext.Primary)
                    val isVis = extractLastNumber(visVal).let { it.isFinite() && it != 0.0 }
                    if (!isVis) return
                    val textVal = evalExprSeries(textExpr, env, primary, AggregationContext.Primary)
                    val safeText = ThinkScriptSanitizer.sanitizeLabelText(toDisplayStringAtLast(textVal))
                    val rawHex = colorExpr?.let { resolveColorHexAtLast(it) }
                    val safeHex = ThinkScriptSanitizer.sanitizeHexColor(rawHex, "#EAB308")
                    labelsOut += ThinkScriptLabelOutput(text = safeText, colorHex = safeHex)
                }
                "addchartbubble" -> {
                    if (barCount == 0) return
                    val (condExpr, priceExpr, textExpr, colorExpr, upExpr) = bindBubbleArgs(stmt.args)
                    if (condExpr == null || priceExpr == null || textExpr == null) return
                    val condArr = toPrimaryDoubleArray(evalExprSeries(condExpr, env, primary, AggregationContext.Primary), barCount)
                    val priceArr = toPrimaryDoubleArray(evalExprSeries(priceExpr, env, primary, AggregationContext.Primary), barCount)
                    val textVal = evalExprSeries(textExpr, env, primary, AggregationContext.Primary)
                    val colorVal = colorExpr?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val colorArr = if (colorVal is TsVal.SeriesColor) projectColorArrayToPrimary(colorVal.argbs, colorVal.context) else null
                    val fallbackColorHex = colorVal?.let { extractLastColorHex(it) } ?: "#38BDF8"
                    val upVal = upExpr?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val upSeriesArr = if (upVal is TsVal.SeriesNum || upVal is TsVal.RefPlots) {
                        toPrimaryDoubleArray(upVal, barCount)
                    } else {
                        null
                    }
                    val upScalar = when (upVal) {
                        is TsVal.ScalarEnum -> !upVal.member.equals("bottom", ignoreCase = true)
                        is TsVal.ScalarNum -> upVal.value.isFinite() && upVal.value != 0.0
                        else -> true
                    }
                    for (i in 0 until barCount) {
                        if (bubblesOut.size >= ThinkScriptLimits.MAX_BUBBLES_PER_SCRIPT) break
                        val c = condArr[i]
                        val p = priceArr[i]
                        if (c.isFinite() && c != 0.0 && p.isFinite()) {
                            val txt = ThinkScriptSanitizer.sanitizeLabelText(toDisplayStringAtIndex(textVal, i))
                            val barHex = if (colorArr != null && colorArr[i] != 0 && colorArr[i] != COLOR_CURRENT_SENTINEL_ARGB) {
                                ThinkScriptSanitizer.argbToHex(colorArr[i])
                            } else {
                                fallbackColorHex
                            }
                            val isUp = if (upSeriesArr != null) {
                                upSeriesArr[i].isFinite() && upSeriesArr[i] != 0.0
                            } else {
                                upScalar
                            }
                            bubblesOut += ThinkScriptBubbleOutput(
                                barIndex = i,
                                price = p,
                                text = txt,
                                colorHex = ThinkScriptSanitizer.sanitizeHexColor(barHex),
                                isUp = isUp
                            )
                        }
                    }
                }
                "addverticalline" -> {
                    if (barCount == 0) return
                    val (visibleExpr, textExpr, colorExpr, strokeExpr) = bindVerticalLineArgs(stmt.args)
                    if (visibleExpr == null) return
                    val visArr = toPrimaryDoubleArray(evalExprSeries(visibleExpr, env, primary, AggregationContext.Primary), barCount)
                    val textVal = textExpr?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val colorVal = colorExpr?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val colorArr = if (colorVal is TsVal.SeriesColor) projectColorArrayToPrimary(colorVal.argbs, colorVal.context) else null
                    val fallbackColorHex = colorVal?.let { extractLastColorHex(it) } ?: "#9CA3AF"
                    val stroke = strokeExpr?.let {
                        val sv = evalExprSeries(it, env, primary, AggregationContext.Primary)
                        (sv as? TsVal.ScalarStyle)?.curveStyle
                    } ?: ThinkScriptCurveStyle.SHORT_DASH
                    for (i in 0 until barCount) {
                        if (verticalLinesOut.size >= ThinkScriptLimits.MAX_VERTICAL_LINES_PER_SCRIPT) break
                        val v = visArr[i]
                        if (v.isFinite() && v != 0.0) {
                            val txt = textVal?.let { ThinkScriptSanitizer.sanitizeLabelText(toDisplayStringAtIndex(it, i)) }.orEmpty()
                            val barHex = if (colorArr != null && colorArr[i] != 0 && colorArr[i] != COLOR_CURRENT_SENTINEL_ARGB) {
                                ThinkScriptSanitizer.argbToHex(colorArr[i])
                            } else {
                                fallbackColorHex
                            }
                            verticalLinesOut += ThinkScriptVerticalLineOutput(
                                barIndex = i,
                                text = txt,
                                colorHex = ThinkScriptSanitizer.sanitizeHexColor(barHex, "#9CA3AF"),
                                strokeStyle = stroke
                            )
                        }
                    }
                }
                "assignpricecolor" -> {
                    val expr = stmt.args.firstOrNull()?.expr ?: return
                    val v = evalExprSeries(expr, env, primary, AggregationContext.Primary)
                    barPriceColorsArgb = when (v) {
                        is TsVal.ScalarColor -> {
                            if (v.argb == COLOR_CURRENT_SENTINEL_ARGB) null
                            else IntArray(barCount) { v.argb }
                        }
                        is TsVal.SeriesColor -> {
                            val projected = projectColorArrayToPrimary(v.argbs, v.context)
                            for (i in projected.indices) {
                                if (projected[i] == COLOR_CURRENT_SENTINEL_ARGB) projected[i] = 0
                            }
                            projected
                        }
                        else -> null
                    }
                }
                "assignbackgroundcolor" -> {
                    val expr = stmt.args.firstOrNull()?.expr ?: return
                    backgroundColorHex = resolveColorHexAtLast(expr)
                }
                "alert" -> {
                    if (barCount == 0) return
                    val (condExpr, textExpr, typeExpr) = bindAlertArgs(stmt.args)
                    if (condExpr == null || textExpr == null) return
                    val condArr = toPrimaryDoubleArray(evalExprSeries(condExpr, env, primary, AggregationContext.Primary), barCount)
                    val lastIdx = barCount - 1
                    val condVal = condArr[lastIdx]
                    if (condVal.isFinite() && condVal != 0.0) {
                        val txt = ThinkScriptSanitizer.sanitizeLabelText(
                            toDisplayStringAtLast(evalExprSeries(textExpr, env, primary, AggregationContext.Primary))
                        )
                        val alertType = typeExpr?.let {
                            toDisplayString(evalExprSeries(it, env, primary, AggregationContext.Primary))
                        } ?: "ONCE"
                        alertsOut += ThinkScriptAlertOutput(barIndex = lastIdx, text = txt, alertType = alertType)
                    }
                }
                "addorder" -> {
                    // Hard Execution Firewall: emit read-only analytical chart marker ONLY.
                    if (barCount == 0) return
                    val bound = bindAddOrderArgs(stmt.args)
                    val typeExpr = bound.type ?: return
                    val condExpr = bound.condition ?: return
                    val typeVal = evalExprSeries(typeExpr, env, primary, AggregationContext.Primary)
                    val side = when (typeVal) {
                        is TsVal.ScalarEnum -> ThinkScriptEnums.ORDER_TYPES[typeVal.member.lowercase(Locale.ROOT)]
                        is TsVal.ScalarStr -> ThinkScriptEnums.ORDER_TYPES[typeVal.value.substringAfterLast('.').lowercase(Locale.ROOT)]
                        else -> null
                    } ?: ThinkScriptOrderSide.BUY_AUTO

                    val condArr = toPrimaryDoubleArray(evalExprSeries(condExpr, env, primary, AggregationContext.Primary), barCount)
                    val priceArr = bound.price?.let {
                        toPrimaryDoubleArray(evalExprSeries(it, env, primary, AggregationContext.Primary), barCount)
                    } ?: primary.closes
                    val sizeVal = bound.tradeSize?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val sizeArr = if (sizeVal is TsVal.SeriesNum || sizeVal is TsVal.RefPlots) {
                        toPrimaryDoubleArray(sizeVal, barCount)
                    } else {
                        null
                    }
                    val scalarSize = sizeVal?.let { scalarAsNumber(it) }?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0
                    val defaultHex = when (side) {
                        ThinkScriptOrderSide.BUY_AUTO,
                        ThinkScriptOrderSide.BUY_TO_OPEN,
                        ThinkScriptOrderSide.BUY_TO_CLOSE -> "#22C55E"
                        ThinkScriptOrderSide.SELL_AUTO,
                        ThinkScriptOrderSide.SELL_TO_OPEN,
                        ThinkScriptOrderSide.SELL_TO_CLOSE -> "#EF4444"
                    }
                    val colorExpr = bound.tickColor ?: bound.arrowColor
                    val colorVal = colorExpr?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }
                    val colorArr = if (colorVal is TsVal.SeriesColor) projectColorArrayToPrimary(colorVal.argbs, colorVal.context) else null
                    val fallbackHex = colorVal?.let { extractLastColorHex(it) } ?: defaultHex
                    val labelTextVal = bound.name?.let { evalExprSeries(it, env, primary, AggregationContext.Primary) }

                    for (i in 0 until barCount) {
                        if (orderMarkersOut.size >= ThinkScriptLimits.MAX_ORDER_MARKERS_PER_SCRIPT) break
                        val c = condArr[i]
                        val p = priceArr[i]
                        if (c.isFinite() && c != 0.0 && p.isFinite()) {
                            val lbl = labelTextVal?.let {
                                ThinkScriptSanitizer.sanitizeLabelText(toDisplayStringAtIndex(it, i))
                            }.orEmpty().ifBlank { side.name }
                            val barSize = sizeArr?.getOrNull(i)?.takeIf { it.isFinite() && it > 0.0 } ?: scalarSize
                            val barHex = if (colorArr != null && colorArr[i] != 0 && colorArr[i] != COLOR_CURRENT_SENTINEL_ARGB) {
                                ThinkScriptSanitizer.argbToHex(colorArr[i])
                            } else {
                                fallbackHex
                            }
                            orderMarkersOut += ThinkScriptOrderMarkerOutput(
                                barIndex = i,
                                side = side,
                                price = p,
                                tradeSize = barSize,
                                label = lbl,
                                colorHex = ThinkScriptSanitizer.sanitizeHexColor(barHex, defaultHex)
                            )
                        }
                    }
                }
            }
        }

        private fun isAllScalar(vararg vals: TsVal): Boolean =
            vals.none { it is TsVal.SeriesNum || it is TsVal.SeriesColor || it is TsVal.SeriesStr || it is TsVal.RefPlots }

        private fun isCheapScalarOnlyExpr(expr: ThinkScriptExpr, scope: Map<String, TsVal>): Boolean = when (expr) {
            is ThinkScriptExpr.NumberLiteral,
            is ThinkScriptExpr.DoubleConstLiteral,
            is ThinkScriptExpr.NaNLiteral,
            is ThinkScriptExpr.BooleanLiteral,
            is ThinkScriptExpr.StringLiteral,
            is ThinkScriptExpr.EnumRefExpr -> true
            is ThinkScriptExpr.IdentifierExpr -> {
                val lower = expr.name.lowercase(Locale.ROOT)
                if (lower in ThinkScriptBuiltins.BUILTIN_SERIES) false
                else {
                    val bound = scope[lower]
                    bound != null && isAllScalar(bound)
                }
            }
            is ThinkScriptExpr.UnaryExpr -> isCheapScalarOnlyExpr(expr.operand, scope)
            is ThinkScriptExpr.BinaryExpr ->
                isCheapScalarOnlyExpr(expr.left, scope) && isCheapScalarOnlyExpr(expr.right, scope)
            is ThinkScriptExpr.CallExpr -> {
                val lower = expr.name.lowercase(Locale.ROOT)
                lower in CHEAP_SCALAR_BUILTINS && expr.args.all { isCheapScalarOnlyExpr(it.expr, scope) }
            }
            else -> false
        }

        private fun seriesForContext(ctx: AggregationContext): BarSeriesData = when (ctx) {
            AggregationContext.Primary -> primary
            is AggregationContext.Secondary -> resolveSecondarySeries(ctx.key) ?: primary
        }

        private fun resolveContext(
            operands: List<TsVal>,
            fallbackSeries: BarSeriesData,
            fallbackContext: AggregationContext
        ): Pair<AggregationContext, BarSeriesData> {
            var seen: AggregationContext? = null
            for (op in operands) {
                val c = when (op) {
                    is TsVal.SeriesNum -> op.context
                    is TsVal.SeriesColor -> op.context
                    is TsVal.SeriesStr -> op.context
                    is TsVal.RefPlots -> op.context
                    else -> null
                } ?: continue
                if (seen == null) {
                    seen = c
                } else if (seen != c) {
                    return AggregationContext.Primary to primary
                }
            }
            val chosen = seen ?: fallbackContext
            val s = if (chosen is AggregationContext.Secondary) {
                seriesForContext(chosen)
            } else if (chosen == fallbackContext) {
                fallbackSeries
            } else {
                primary
            }
            return chosen to s
        }

        private fun toDoubleArrayInContext(
            v: TsVal?,
            targetSeries: BarSeriesData,
            targetContext: AggregationContext
        ): DoubleArray {
            val n = targetSeries.size
            if (v == null) return DoubleArray(n) { Double.NaN }
            return when (v) {
                is TsVal.ScalarNum -> DoubleArray(n) { v.value }
                is TsVal.ScalarStr, is TsVal.ScalarColor, is TsVal.ScalarEnum, is TsVal.ScalarStyle ->
                    DoubleArray(n) { Double.NaN }
                is TsVal.SeriesNum -> alignArrayToContext(v.values, v.context, targetContext, n)
                is TsVal.RefPlots -> {
                    val arr = v.plots[v.defaultPlotName] ?: return DoubleArray(n) { Double.NaN }
                    alignArrayToContext(arr, v.context, targetContext, n)
                }
                is TsVal.SeriesColor, is TsVal.SeriesStr -> DoubleArray(n) { Double.NaN }
            }
        }

        private fun toPrimaryDoubleArray(v: TsVal?, priSize: Int): DoubleArray =
            toDoubleArrayInContext(v, primary, AggregationContext.Primary).let { arr ->
                if (arr.size == priSize) arr else DoubleArray(priSize) { if (it < arr.size) arr[it] else Double.NaN }
            }

        private fun alignArrayToContext(
            arr: DoubleArray,
            fromCtx: AggregationContext,
            toCtx: AggregationContext,
            targetLen: Int
        ): DoubleArray {
            if (fromCtx == toCtx && arr.size == targetLen) return arr
            if (toCtx == AggregationContext.Primary && fromCtx is AggregationContext.Secondary) {
                val compute: () -> DoubleArray = {
                    val secSeries = resolveSecondarySeries(fromCtx.key)
                    if (secSeries == null) {
                        DoubleArray(targetLen) { Double.NaN }
                    } else {
                        ThinkScriptBarResampler.projectSecondaryToPrimary(
                            secondaryTimestampsMs = secSeries.timestampsMs,
                            secondaryValues = arr,
                            primaryTimestampsMs = primary.timestampsMs,
                            secondaryPeriodMs = fromCtx.key.periodMs,
                            primaryPeriodMs = primary.aggregationPeriodMs
                        )
                    }
                }
                return if (arr in activeRecArrays) {
                    compute()
                } else {
                    projectedCache.getOrPut(arr to fromCtx.key, compute)
                }
            }
            if (fromCtx is AggregationContext.Secondary && toCtx is AggregationContext.Secondary && fromCtx != toCtx) {
                val asPrimary = alignArrayToContext(arr, fromCtx, AggregationContext.Primary, barCount)
                return DoubleArray(targetLen) { if (it < asPrimary.size) asPrimary[it] else Double.NaN }
            }
            return if (arr.size == targetLen) arr else DoubleArray(targetLen) { if (it < arr.size) arr[it] else Double.NaN }
        }

        private fun toColorArrayInContext(
            v: TsVal?,
            targetSeries: BarSeriesData,
            targetContext: AggregationContext
        ): IntArray {
            val n = targetSeries.size
            return when (v) {
                is TsVal.ScalarColor -> IntArray(n) { v.argb }
                is TsVal.SeriesColor -> {
                    if (v.context == targetContext && v.argbs.size == n) v.argbs
                    else if (targetContext == AggregationContext.Primary) projectColorArrayToPrimary(v.argbs, v.context)
                    else {
                        val asPrimary = projectColorArrayToPrimary(v.argbs, v.context)
                        IntArray(n) { if (it < asPrimary.size) asPrimary[it] else 0 }
                    }
                }
                else -> IntArray(n)
            }
        }

        private fun toStringArrayInContext(
            v: TsVal?,
            targetSeries: BarSeriesData,
            targetContext: AggregationContext
        ): Array<String> {
            val n = targetSeries.size
            return when (v) {
                is TsVal.ScalarStr -> Array(n) { v.value }
                is TsVal.SeriesStr -> {
                    if (v.context == targetContext && v.values.size == n) v.values
                    else if (targetContext == AggregationContext.Primary && v.context is AggregationContext.Secondary) {
                        alignStrArrayToPrimary(v.values, v.context)
                    } else {
                        Array(n) { if (it < v.values.size) v.values[it] else "NaN" }
                    }
                }
                is TsVal.SeriesNum, is TsVal.RefPlots -> {
                    val arr = toDoubleArrayInContext(v, targetSeries, targetContext)
                    Array(n) { i -> ThinkScriptBuiltins.asTextValue(arr[i], null) }
                }
                null -> Array(n) { "NaN" }
                else -> {
                    val s = toDisplayString(v)
                    Array(n) { s }
                }
            }
        }

        private fun alignStrArrayToPrimary(arr: Array<String>, fromCtx: AggregationContext): Array<String> {
            if (fromCtx == AggregationContext.Primary && arr.size == barCount) return arr
            if (fromCtx is AggregationContext.Secondary) {
                val secSeries = resolveSecondarySeries(fromCtx.key) ?: return Array(barCount) { "NaN" }
                val idxDoubles = DoubleArray(arr.size) { it.toDouble() }
                val projected = ThinkScriptBarResampler.projectSecondaryToPrimary(
                    secondaryTimestampsMs = secSeries.timestampsMs,
                    secondaryValues = idxDoubles,
                    primaryTimestampsMs = primary.timestampsMs,
                    secondaryPeriodMs = fromCtx.key.periodMs,
                    primaryPeriodMs = primary.aggregationPeriodMs
                )
                return Array(barCount) { i ->
                    val idxD = projected[i]
                    val idx = if (idxD.isFinite()) idxD.toInt() else -1
                    if (idx in arr.indices) arr[idx] else "NaN"
                }
            }
            return Array(barCount) { if (it < arr.size) arr[it] else "NaN" }
        }

        private fun evalSeriesMemoized(
            expr: ThinkScriptExpr,
            rolling: ThinkScriptRollingState,
            compute: () -> TsVal
        ): TsVal {
            val canMemo = rolling.volatileVars.none { referencesVar(expr, it) }
            if (!canMemo) return compute()
            if (rolling.hasCachedSeries(expr)) {
                (rolling.getCachedSeries(expr) as? TsVal)?.let { return it }
            }
            val computed = compute()
            rolling.putCachedSeries(expr, computed)
            return computed
        }

        private fun extractBarValue(
            whole: TsVal,
            barIndex: Int,
            activeSeries: BarSeriesData,
            activeContext: AggregationContext
        ): TsVal = when (whole) {
            is TsVal.SeriesNum, is TsVal.RefPlots -> {
                val arr = toDoubleArrayInContext(whole, activeSeries, activeContext)
                TsVal.ScalarNum(if (barIndex in arr.indices) arr[barIndex] else Double.NaN)
            }
            is TsVal.SeriesStr -> {
                val arr = toStringArrayInContext(whole, activeSeries, activeContext)
                TsVal.ScalarStr(if (barIndex in arr.indices) arr[barIndex] else "NaN")
            }
            is TsVal.SeriesColor -> {
                val arr = toColorArrayInContext(whole, activeSeries, activeContext)
                val argb = if (barIndex in arr.indices) arr[barIndex] else 0
                TsVal.ScalarColor(argb, ThinkScriptSanitizer.argbToHex(argb))
            }
            else -> whole
        }

        private fun projectColorArrayToPrimary(argbs: IntArray, fromCtx: AggregationContext): IntArray {
            if (fromCtx == AggregationContext.Primary && argbs.size == barCount) return argbs
            if (fromCtx is AggregationContext.Secondary) {
                val secSeries = resolveSecondarySeries(fromCtx.key) ?: return IntArray(barCount)
                val asDoubles = DoubleArray(argbs.size) { idx ->
                    if (argbs[idx] == 0) Double.NaN else argbs[idx].toDouble()
                }
                val projected = ThinkScriptBarResampler.projectSecondaryToPrimary(
                    secondaryTimestampsMs = secSeries.timestampsMs,
                    secondaryValues = asDoubles,
                    primaryTimestampsMs = primary.timestampsMs,
                    secondaryPeriodMs = fromCtx.key.periodMs,
                    primaryPeriodMs = primary.aggregationPeriodMs
                )
                return IntArray(barCount) { i ->
                    val d = projected[i]
                    if (d.isFinite()) d.toInt() else 0
                }
            }
            return IntArray(barCount) { if (it < argbs.size) argbs[it] else 0 }
        }

        private fun unifyTwoColorOperands(
            tVal: TsVal?,
            eVal: TsVal?,
            fallbackSeries: BarSeriesData,
            fallbackContext: AggregationContext
        ): UnifiedColorOperands {
            val (ctx, s) = resolveContext(listOfNotNull(tVal, eVal), fallbackSeries, fallbackContext)
            val n = s.size
            fun toColorArr(v: TsVal?): IntArray = when (v) {
                is TsVal.ScalarColor -> IntArray(n) { v.argb }
                is TsVal.SeriesColor -> {
                    if (v.context == ctx && v.argbs.size == n) v.argbs
                    else if (ctx == AggregationContext.Primary) projectColorArrayToPrimary(v.argbs, v.context)
                    else IntArray(n) { if (it < v.argbs.size) v.argbs[it] else 0 }
                }
                else -> IntArray(n)
            }
            return UnifiedColorOperands(toColorArr(tVal), toColorArr(eVal), ctx, n)
        }

        private fun lookupBuiltinSeriesArray(
            lowerName: String,
            series: BarSeriesData,
            ctx: AggregationContext
        ): DoubleArray {
            val n = series.size
            return when (lowerName) {
                "open" -> series.opens
                "high" -> series.highs
                "low" -> series.lows
                "close" -> series.closes
                "volume" -> series.volumes
                "hl2" -> {
                    chargeOps(n)
                    DoubleArray(n) { i ->
                        val h = series.highs[i]
                        val l = series.lows[i]
                        if (h.isFinite() && l.isFinite()) (h + l) / 2.0 else Double.NaN
                    }
                }
                "hlc3" -> {
                    chargeOps(n)
                    DoubleArray(n) { i ->
                        val h = series.highs[i]
                        val l = series.lows[i]
                        val c = series.closes[i]
                        if (h.isFinite() && l.isFinite() && c.isFinite()) (h + l + c) / 3.0 else Double.NaN
                    }
                }
                "ohlc4" -> {
                    chargeOps(n)
                    DoubleArray(n) { i ->
                        val o = series.opens[i]
                        val h = series.highs[i]
                        val l = series.lows[i]
                        val c = series.closes[i]
                        if (o.isFinite() && h.isFinite() && l.isFinite() && c.isFinite()) (o + h + l + c) / 4.0 else Double.NaN
                    }
                }
                "vwap" -> vwapCache.getOrPut(ctx) {
                    chargeOps(n)
                    val intradaySeries = mtfContext.isIntraday &&
                        (ctx == AggregationContext.Primary || series.aggregationPeriodMs < ThinkScriptEnums.DAY_MS)
                    ThinkScriptBuiltins.computeVwapSeries(
                        timestampsMs = series.timestampsMs,
                        highs = series.highs,
                        lows = series.lows,
                        closes = series.closes,
                        volumes = series.volumes,
                        isIntraday = intradaySeries
                    )
                }
                else -> DoubleArray(n) { Double.NaN }
            }
        }

        private fun parseWindowLength(expr: ThinkScriptExpr, lengthVal: Double, maxBars: Int): Int? {
            if (!lengthVal.isFinite() || lengthVal < 1.0) return null
            val lenLong = lengthVal.toLong()
            if (lenLong > ThinkScriptLimits.MAX_WINDOW_LENGTH.toLong()) {
                reportOversizedWindow(expr, lenLong)
                return null
            }
            if (lenLong > maxBars.toLong() || lenLong > Int.MAX_VALUE.toLong()) return null
            return lenLong.toInt()
        }

        private fun reportOversizedWindow(expr: ThinkScriptExpr, requested: Long) {
            val siteId = (expr as? ThinkScriptExpr.CallExpr)?.siteId ?: (expr.line * 10_000 + expr.column)
            if (warnedOversizedSites.add(siteId)) {
                val fnName = (expr as? ThinkScriptExpr.CallExpr)?.name ?: "Window"
                diagnostics += ThinkScriptDiagnostic(
                    line = expr.line,
                    column = expr.column,
                    severity = ThinkScriptDiagnosticSeverity.WARNING,
                    message = "'$fnName' window length ($requested) exceeds maximum limit of ${ThinkScriptLimits.MAX_WINDOW_LENGTH}"
                )
            }
        }

        private fun parseAverageType(
            v: TsVal?,
            defaultType: ThinkScriptAverageType = ThinkScriptAverageType.SIMPLE
        ): ThinkScriptAverageType = when (v) {
            is TsVal.ScalarEnum -> ThinkScriptEnums.AVERAGE_TYPES[v.member.lowercase(Locale.ROOT)] ?: defaultType
            is TsVal.ScalarStr -> ThinkScriptEnums.AVERAGE_TYPES[v.value.substringAfterLast('.').lowercase(Locale.ROOT)] ?: defaultType
            else -> defaultType
        }

        private fun resolveColorHexAtLast(expr: ThinkScriptExpr): String? {
            val v = evalExprSeries(expr, env, primary, AggregationContext.Primary)
            return extractLastColorHex(v)
        }

        private fun extractLastColorHex(v: TsVal): String? = when (v) {
            is TsVal.ScalarColor -> if (v.hex == ThinkScriptEnums.COLOR_CURRENT_SENTINEL) null else v.hex
            is TsVal.ScalarStr -> ThinkScriptSanitizer.sanitizeHexColor(v.value)
            is TsVal.SeriesColor -> {
                val arr = projectColorArrayToPrimary(v.argbs, v.context)
                val last = arr.lastOrNull { it != 0 && it != COLOR_CURRENT_SENTINEL_ARGB } ?: 0
                if (last != 0) ThinkScriptSanitizer.argbToHex(last) else null
            }
            else -> null
        }

        private fun extractLastNumber(v: TsVal): Double = when (v) {
            is TsVal.SeriesNum, is TsVal.RefPlots -> {
                val arr = toPrimaryDoubleArray(v, barCount)
                if (arr.isNotEmpty()) arr.last() else Double.NaN
            }
            else -> scalarAsNumber(v)
        }

        private fun scalarAsNumber(v: TsVal): Double = when (v) {
            is TsVal.ScalarNum -> v.value
            else -> Double.NaN
        }

        private fun isScalarTruthy(v: TsVal): Boolean = when (v) {
            is TsVal.ScalarNum -> v.value.isFinite() && v.value != 0.0
            is TsVal.ScalarStr -> v.value.isNotEmpty()
            is TsVal.ScalarColor, is TsVal.ScalarEnum, is TsVal.ScalarStyle -> true
            is TsVal.SeriesNum, is TsVal.SeriesColor, is TsVal.SeriesStr, is TsVal.RefPlots -> false
        }

        private fun toDisplayString(v: TsVal): String = when (v) {
            is TsVal.ScalarStr -> v.value
            is TsVal.ScalarColor -> v.hex
            is TsVal.ScalarEnum -> "${v.namespace}.${v.member}"
            is TsVal.ScalarStyle -> (v.paintingStrategy?.name ?: v.curveStyle?.name).orEmpty()
            is TsVal.ScalarNum -> ThinkScriptBuiltins.asTextValue(v.value, null)
            is TsVal.SeriesNum, is TsVal.RefPlots -> {
                val arr = toPrimaryDoubleArray(v, barCount)
                ThinkScriptBuiltins.asTextValue(if (arr.isNotEmpty()) arr.last() else Double.NaN, null)
            }
            is TsVal.SeriesStr -> {
                val arr = alignStrArrayToPrimary(v.values, v.context)
                arr.lastOrNull() ?: "NaN"
            }
            is TsVal.SeriesColor -> "#38BDF8"
        }

        private fun toDisplayStringAtLast(v: TsVal): String = toDisplayString(v)

        private fun toDisplayStringAtIndex(v: TsVal, barIndex: Int): String = when (v) {
            is TsVal.SeriesNum, is TsVal.RefPlots -> {
                val arr = toPrimaryDoubleArray(v, barCount)
                ThinkScriptBuiltins.asTextValue(if (barIndex in arr.indices) arr[barIndex] else Double.NaN, null)
            }
            is TsVal.SeriesStr -> {
                val arr = alignStrArrayToPrimary(v.values, v.context)
                if (barIndex in arr.indices) arr[barIndex] else "NaN"
            }
            else -> toDisplayString(v)
        }

        private fun referencesVar(expr: ThinkScriptExpr, targetLower: String): Boolean = when (expr) {
            is ThinkScriptExpr.IdentifierExpr -> expr.name.equals(targetLower, ignoreCase = true)
            is ThinkScriptExpr.MemberAccessExpr -> referencesVar(expr.target, targetLower)
            is ThinkScriptExpr.MethodCallExpr ->
                referencesVar(expr.target, targetLower) || expr.args.any { referencesVar(it.expr, targetLower) }
            is ThinkScriptExpr.UnaryExpr -> referencesVar(expr.operand, targetLower)
            is ThinkScriptExpr.BinaryExpr -> referencesVar(expr.left, targetLower) || referencesVar(expr.right, targetLower)
            is ThinkScriptExpr.BetweenExpr ->
                referencesVar(expr.value, targetLower) || referencesVar(expr.low, targetLower) || referencesVar(expr.high, targetLower)
            is ThinkScriptExpr.CrossesExpr -> referencesVar(expr.left, targetLower) || referencesVar(expr.right, targetLower)
            is ThinkScriptExpr.WithinExpr -> referencesVar(expr.condition, targetLower) || referencesVar(expr.barsExpr, targetLower)
            is ThinkScriptExpr.IfExpr ->
                referencesVar(expr.condition, targetLower) || referencesVar(expr.thenBranch, targetLower) || referencesVar(expr.elseBranch, targetLower)
            is ThinkScriptExpr.FoldExpr ->
                referencesVar(expr.startExpr, targetLower) || referencesVar(expr.endExpr, targetLower) ||
                    (expr.initExpr?.let { referencesVar(it, targetLower) } == true) ||
                    (expr.whileCond?.let { referencesVar(it, targetLower) } == true) ||
                    referencesVar(expr.bodyExpr, targetLower)
            is ThinkScriptExpr.CallExpr -> expr.args.any { referencesVar(it.expr, targetLower) }
            is ThinkScriptExpr.ReferenceCallExpr -> expr.args.any { referencesVar(it.expr, targetLower) }
            is ThinkScriptExpr.IndexExpr -> referencesVar(expr.target, targetLower) || referencesVar(expr.offset, targetLower)
            else -> false
        }

        private fun parseInputOverride(
            spec: ThinkScriptInputSpec,
            defaultExpr: ThinkScriptExpr,
            raw: String,
            stmt: ThinkScriptStmt.InputStmt
        ): TsVal? {
            val trimmed = raw.trim()
            if (ThinkScriptConstantFolder.isAggregationPeriodOverride(spec, defaultExpr, trimmed)) {
                val parsedMs = ThinkScriptConstantFolder.parseAggregationPeriodOverrideMs(trimmed)
                return if (parsedMs != null) {
                    TsVal.ScalarNum(parsedMs)
                } else {
                    diagnostics += ThinkScriptDiagnostic(
                        stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                        "Invalid aggregation period override '$raw' for input '${spec.name}'; using default"
                    )
                    null
                }
            }
            return when (spec.type) {
                ThinkScriptInputType.INTEGER -> {
                    val parsed = trimmed.toLongOrNull()?.toDouble() ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
                    if (parsed != null) {
                        TsVal.ScalarNum(parsed)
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
                        TsVal.ScalarNum(parsed)
                    } else {
                        diagnostics += ThinkScriptDiagnostic(
                            stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                            "Invalid numeric override '$raw' for input '${spec.name}'; using default"
                        )
                        null
                    }
                }
                ThinkScriptInputType.BOOLEAN -> {
                    val parsed = ThinkScriptConstantFolder.parseBooleanLiteralOrOverride(trimmed)
                    if (parsed != null) {
                        TsVal.ScalarNum(parsed)
                    } else {
                        diagnostics += ThinkScriptDiagnostic(
                            stmt.line, stmt.column, ThinkScriptDiagnosticSeverity.WARNING,
                            "Invalid boolean override '$raw' for input '${spec.name}'; using default"
                        )
                        null
                    }
                }
                ThinkScriptInputType.STRING -> {
                    if (defaultExpr is ThinkScriptExpr.IdentifierExpr &&
                        trimmed.lowercase(Locale.ROOT) in ThinkScriptBuiltins.BUILTIN_SERIES
                    ) {
                        TsVal.ScalarStr(trimmed.lowercase(Locale.ROOT))
                    } else {
                        TsVal.ScalarStr(trimmed.take(256))
                    }
                }
            }
        }

        private fun bindCloudArgs(args: List<ThinkScriptCallArg>): CloudBoundArgs {
            var s1: ThinkScriptExpr? = null
            var s2: ThinkScriptExpr? = null
            var pos: ThinkScriptExpr? = null
            var neg: ThinkScriptExpr? = null
            var showBorder: ThinkScriptExpr? = null
            for ((idx, arg) in args.withIndex()) {
                val name = arg.name?.lowercase(Locale.ROOT)
                if (name == null) {
                    when (idx) {
                        0 -> s1 = arg.expr
                        1 -> s2 = arg.expr
                        2 -> pos = arg.expr
                        3 -> neg = arg.expr
                        4 -> showBorder = arg.expr
                    }
                } else {
                    when (name) {
                        "data1", "series1" -> s1 = arg.expr
                        "data2", "series2" -> s2 = arg.expr
                        "positivecolor", "poscolor", "color1" -> pos = arg.expr
                        "negativecolor", "negcolor", "color2" -> neg = arg.expr
                        "showborder", "show_border" -> showBorder = arg.expr
                    }
                }
            }
            return CloudBoundArgs(s1, s2, pos, neg, showBorder)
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
                        "location" -> Unit
                    }
                }
            }
            return Triple(vis, text, color)
        }

        private fun bindBubbleArgs(args: List<ThinkScriptCallArg>): BubbleBoundArgs {
            var cond: ThinkScriptExpr? = null
            var price: ThinkScriptExpr? = null
            var text: ThinkScriptExpr? = null
            var color: ThinkScriptExpr? = null
            var up: ThinkScriptExpr? = null
            for ((idx, arg) in args.withIndex()) {
                val name = arg.name?.lowercase(Locale.ROOT)
                if (name == null) {
                    when (idx) {
                        0 -> cond = arg.expr
                        1 -> price = arg.expr
                        2 -> text = arg.expr
                        3 -> color = arg.expr
                        4 -> up = arg.expr
                    }
                } else {
                    when (name) {
                        "timecondition", "condition", "visible" -> cond = arg.expr
                        "pricelocation", "price" -> price = arg.expr
                        "text" -> text = arg.expr
                        "color" -> color = arg.expr
                        "up", "location" -> up = arg.expr
                    }
                }
            }
            return BubbleBoundArgs(cond, price, text, color, up)
        }

        private fun bindAddOrderArgs(args: List<ThinkScriptCallArg>): AddOrderBoundArgs {
            var type: ThinkScriptExpr? = null
            var cond: ThinkScriptExpr? = null
            var price: ThinkScriptExpr? = null
            var size: ThinkScriptExpr? = null
            var tickColor: ThinkScriptExpr? = null
            var arrowColor: ThinkScriptExpr? = null
            var name: ThinkScriptExpr? = null
            for ((idx, arg) in args.withIndex()) {
                val n = arg.name?.lowercase(Locale.ROOT)
                if (n == null) {
                    when (idx) {
                        0 -> type = arg.expr
                        1 -> cond = arg.expr
                        2 -> price = arg.expr
                        3 -> size = arg.expr
                        4 -> tickColor = arg.expr
                        5 -> arrowColor = arg.expr
                        6 -> name = arg.expr
                    }
                } else {
                    when (n) {
                        "type" -> type = arg.expr
                        "condition" -> cond = arg.expr
                        "price" -> price = arg.expr
                        "tradesize", "trade_size" -> size = arg.expr
                        "tickcolor", "tick_color" -> tickColor = arg.expr
                        "arrowcolor", "arrow_color" -> arrowColor = arg.expr
                        "name" -> name = arg.expr
                    }
                }
            }
            return AddOrderBoundArgs(type, cond, price, size, tickColor, arrowColor, name)
        }

        private fun bindVerticalLineArgs(args: List<ThinkScriptCallArg>): VerticalLineBoundArgs {
            var vis: ThinkScriptExpr? = null
            var text: ThinkScriptExpr? = null
            var color: ThinkScriptExpr? = null
            var stroke: ThinkScriptExpr? = null
            for ((idx, arg) in args.withIndex()) {
                val name = arg.name?.lowercase(Locale.ROOT)
                if (name == null) {
                    when (idx) {
                        0 -> vis = arg.expr
                        1 -> text = arg.expr
                        2 -> color = arg.expr
                        3 -> stroke = arg.expr
                    }
                } else {
                    when (name) {
                        "visible", "timecondition", "condition" -> vis = arg.expr
                        "text" -> text = arg.expr
                        "color" -> color = arg.expr
                        "stroke", "curve" -> stroke = arg.expr
                    }
                }
            }
            return VerticalLineBoundArgs(vis, text, color, stroke)
        }

        private fun bindAlertArgs(args: List<ThinkScriptCallArg>): Triple<ThinkScriptExpr?, ThinkScriptExpr?, ThinkScriptExpr?> {
            var cond: ThinkScriptExpr? = null
            var text: ThinkScriptExpr? = null
            var type: ThinkScriptExpr? = null
            for ((idx, arg) in args.withIndex()) {
                val name = arg.name?.lowercase(Locale.ROOT)
                if (name == null) {
                    when (idx) {
                        0 -> cond = arg.expr
                        1 -> text = arg.expr
                        2 -> type = arg.expr
                    }
                } else {
                    when (name) {
                        "condition", "visible" -> cond = arg.expr
                        "text" -> text = arg.expr
                        "alert_type", "alerttype", "type" -> type = arg.expr
                    }
                }
            }
            return Triple(cond, text, type)
        }
    }

    private companion object {
        const val COLOR_CURRENT_SENTINEL_ARGB: Int = 0x01000001
        val CHEAP_SCALAR_BUILTINS: Set<String> = setOf(
            "getaggregationperiod",
            "getsymbol",
            "getunderlyingsymbol",
            "ticksize",
            "tickvalue",
            "getlastday",
            "getlastyear"
        )
    }
}
