package com.schwabquant.app.core.quant.thinkscript

import kotlinx.coroutines.CancellationException
import java.util.Locale

/**
 * Static pre-scanner that determines only the *reachable* secondary `(symbol, periodMs, priceType)`
 * series required by a script for a given [primaryPeriodMs], folding `GetAggregationPeriod()` and
 * `input` overrides so dead branches (e.g. `1m`/`5m`/`15m` blocks on a `30m` chart) trigger zero fetches.
 */
internal data class ThinkScriptDependencyAnalysisResult(
    val keys: List<SecondarySeriesKey>,
    val warnings: List<ThinkScriptDiagnostic>
)

internal object ThinkScriptDependencyAnalyzer {

    private object NaNSentinel

    private data class ScriptMemoKey(
        val scriptNameLower: String,
        val resolvedArgs: List<Any?>
    )

    private fun normalizeMemoArg(value: Any?): Any? = when (value) {
        is Number -> {
            val d = value.toDouble()
            when {
                d.isNaN() -> NaNSentinel
                d == 0.0 -> 0.0
                else -> d
            }
        }
        is String -> value.lowercase(Locale.ROOT)
        is ThinkScriptConstantFolder.FoldedEnum -> ThinkScriptConstantFolder.FoldedEnum(
            namespace = value.namespace.lowercase(Locale.ROOT),
            member = value.member.lowercase(Locale.ROOT)
        )
        else -> value
    }

    fun analyze(
        sourceCode: String,
        primaryPeriodMs: Long,
        primarySymbol: String,
        inputOverrides: Map<String, String> = emptyMap(),
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = true),
        isCancelled: () -> Boolean = { false }
    ): List<SecondarySeriesKey> = analyzeDetailed(
        sourceCode = sourceCode,
        primaryPeriodMs = primaryPeriodMs,
        primarySymbol = primarySymbol,
        inputOverrides = inputOverrides,
        options = options,
        isCancelled = isCancelled
    ).keys

    fun analyzeDetailed(
        sourceCode: String,
        primaryPeriodMs: Long,
        primarySymbol: String,
        inputOverrides: Map<String, String> = emptyMap(),
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = true),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptDependencyAnalysisResult {
        if (isCancelled()) {
            throw CancellationException("ThinkScript dependency analysis cancelled")
        }
        val compiled = CompiledThinkScript(ThinkScriptParser.parse(sourceCode, options), options)
        return analyzeCompiled(
            compiled = compiled,
            primaryPeriodMs = primaryPeriodMs,
            primarySymbol = primarySymbol,
            inputOverrides = inputOverrides,
            isCancelled = isCancelled
        )
    }

    fun analyzeCompiled(
        compiled: CompiledThinkScript,
        primaryPeriodMs: Long,
        primarySymbol: String,
        inputOverrides: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptDependencyAnalysisResult {
        if (isCancelled()) {
            throw CancellationException("ThinkScript dependency analysis cancelled")
        }
        val program = compiled.program
        if (compiled.hasErrors) {
            return ThinkScriptDependencyAnalysisResult(emptyList(), emptyList())
        }

        val overrideLookup = HashMap<String, String>(inputOverrides.size)
        for ((k, v) in inputOverrides) {
            overrideLookup[k.lowercase(Locale.ROOT)] = v
        }

        val inlineEnumInputs = HashMap<String, List<String>>()
        for (inp in program.inputs) {
            if (inp.enumValues.isNotEmpty()) {
                inlineEnumInputs[inp.name.lowercase(Locale.ROOT)] = inp.enumValues
            }
        }

        val scalarEnv = HashMap<String, Any?>()
        val collected = LinkedHashSet<SecondarySeriesKey>()
        val warnings = mutableListOf<ThinkScriptDiagnostic>()
        val activeScripts = HashSet<String>()
        val memoizedScripts = HashSet<ScriptMemoKey>()
        var scriptDepth = 0
        var scanNodesVisited = 0
        var scanTruncated = false

        fun visitNode(line: Int, column: Int): Boolean {
            if (scanTruncated) return false
            scanNodesVisited++
            if ((scanNodesVisited and 63) == 0 && isCancelled()) {
                throw CancellationException("ThinkScript dependency analysis cancelled")
            }
            if (scanNodesVisited > ThinkScriptLimits.MAX_DEPENDENCY_SCAN_NODES) {
                scanTruncated = true
                warnings += ThinkScriptDiagnostic(
                    line = line,
                    column = column,
                    severity = ThinkScriptDiagnosticSeverity.WARNING,
                    message = "Dependency scan truncated after ${ThinkScriptLimits.MAX_DEPENDENCY_SCAN_NODES} AST nodes"
                )
                return false
            }
            return true
        }

        lateinit var scanStmtsBlock: (List<ThinkScriptStmt>) -> Unit

        fun evalConst(expr: ThinkScriptExpr): Any? = ThinkScriptConstantFolder.foldExpr(
            expr = expr,
            scalarEnv = scalarEnv,
            inlineEnumInputs = inlineEnumInputs,
            primaryPeriodMs = primaryPeriodMs,
            primarySymbol = primarySymbol
        )

        fun scanExpr(expr: ThinkScriptExpr) {
            if (!visitNode(expr.line, expr.column)) return
            when (expr) {
                is ThinkScriptExpr.NumberLiteral,
                is ThinkScriptExpr.StringLiteral,
                is ThinkScriptExpr.BooleanLiteral,
                is ThinkScriptExpr.NaNLiteral,
                is ThinkScriptExpr.DoubleConstLiteral,
                is ThinkScriptExpr.IdentifierExpr,
                is ThinkScriptExpr.EnumRefExpr,
                is ThinkScriptExpr.ErrorExpr -> Unit

                is ThinkScriptExpr.MemberAccessExpr -> scanExpr(expr.target)
                is ThinkScriptExpr.MethodCallExpr -> {
                    scanExpr(expr.target)
                    expr.args.forEach { scanExpr(it.expr) }
                }
                is ThinkScriptExpr.UnaryExpr -> scanExpr(expr.operand)
                is ThinkScriptExpr.BinaryExpr -> {
                    scanExpr(expr.left)
                    scanExpr(expr.right)
                }
                is ThinkScriptExpr.BetweenExpr -> {
                    scanExpr(expr.value)
                    scanExpr(expr.low)
                    scanExpr(expr.high)
                }
                is ThinkScriptExpr.CrossesExpr -> {
                    scanExpr(expr.left)
                    scanExpr(expr.right)
                }
                is ThinkScriptExpr.WithinExpr -> {
                    scanExpr(expr.condition)
                    scanExpr(expr.barsExpr)
                }
                is ThinkScriptExpr.IfExpr -> {
                    scanExpr(expr.condition)
                    val condVal = evalConst(expr.condition) as? Number
                    if (condVal != null) {
                        val d = condVal.toDouble()
                        if (d.isFinite() && d != 0.0) scanExpr(expr.thenBranch) else scanExpr(expr.elseBranch)
                    } else {
                        scanExpr(expr.thenBranch)
                        scanExpr(expr.elseBranch)
                    }
                }
                is ThinkScriptExpr.FoldExpr -> {
                    scanExpr(expr.startExpr)
                    scanExpr(expr.endExpr)
                    expr.initExpr?.let { scanExpr(it) }
                    expr.whileCond?.let { scanExpr(it) }
                    scanExpr(expr.bodyExpr)
                }
                is ThinkScriptExpr.IndexExpr -> {
                    scanExpr(expr.target)
                    scanExpr(expr.offset)
                }
                is ThinkScriptExpr.ReferenceCallExpr -> {
                    expr.args.forEach { scanExpr(it.expr) }
                }
                is ThinkScriptExpr.CallExpr -> {
                    val lower = expr.name.lowercase(Locale.ROOT)
                    if (lower in ThinkScriptBuiltins.BUILTIN_SERIES && expr.args.isNotEmpty()) {
                        val bound = ThinkScriptBuiltins.bindArgs(lower, expr.args.map { it.name to it.expr })
                        val symConst = bound["symbol"]?.let { evalConst(it) as? String }
                        val periodConst = bound["period"]?.let { evalConst(it) }
                        val periodMs = if (bound.containsKey("period")) {
                            ThinkScriptEnums.parseAggregationPeriodMs(periodConst) ?: primaryPeriodMs
                        } else {
                            primaryPeriodMs
                        }
                        val ptVal = bound["priceType"]?.let { evalConst(it) }
                        val ptMem = when (ptVal) {
                            is ThinkScriptConstantFolder.FoldedEnum -> ptVal.member.lowercase(Locale.ROOT)
                            is String -> ptVal.substringAfterLast('.').lowercase(Locale.ROOT)
                            else -> null
                        }
                        val priceType = ThinkScriptEnums.PRICE_TYPES[ptMem] ?: ThinkScriptPriceType.LAST
                        val symDiffers = symConst != null && !symConst.equals(primarySymbol, ignoreCase = true)
                        val validatedSym = if (symDiffers) {
                            val normalizedSym = ThinkScriptSanitizer.normalizeAndValidateSecondarySymbol(symConst)
                            if (normalizedSym == null) {
                                warnings += ThinkScriptDiagnostic(
                                    line = expr.line,
                                    column = expr.column,
                                    severity = ThinkScriptDiagnosticSeverity.WARNING,
                                    message = "Ignoring invalid secondary symbol '${ThinkScriptSanitizer.sanitizeDisplayText(symConst, 32)}'"
                                )
                            } else if (periodMs >= primaryPeriodMs) {
                                collected += SecondarySeriesKey.normalize(
                                    symbol = normalizedSym,
                                    periodMs = periodMs,
                                    priceType = priceType
                                )
                            }
                            normalizedSym != null
                        } else {
                            if (periodMs >= primaryPeriodMs && (periodMs != primaryPeriodMs || priceType != ThinkScriptPriceType.LAST)) {
                                collected += SecondarySeriesKey.normalize(
                                    symbol = null,
                                    periodMs = periodMs,
                                    priceType = priceType
                                )
                            }
                            true
                        }
                        if (!validatedSym && periodMs >= primaryPeriodMs) Unit
                    } else {
                        program.scripts[lower]?.let { scriptDecl ->
                            if (lower !in activeScripts && scriptDepth < ThinkScriptLimits.MAX_SCRIPT_CALL_DEPTH) {
                                // Evaluate call-site arguments in caller's scalarEnv before switching scope
                                val inputNames = scriptDecl.inputs.map { it.name.lowercase(Locale.ROOT) }
                                val evaluatedArgs = HashMap<String, Any?>()
                                for ((idx, arg) in expr.args.withIndex()) {
                                    val targetKey = arg.name?.lowercase(Locale.ROOT)
                                        ?: inputNames.getOrNull(idx)
                                    if (targetKey != null) {
                                        evaluatedArgs[targetKey] = evalConst(arg.expr)
                                    }
                                }
                                val savedEnv = HashMap(scalarEnv)
                                val savedEnums = HashMap(inlineEnumInputs)
                                activeScripts += lower
                                scriptDepth++
                                try {
                                    scalarEnv.clear()
                                    inlineEnumInputs.clear()
                                    val normalizedArgs = ArrayList<Any?>(scriptDecl.inputs.size)
                                    for (inStmt in scriptDecl.inputs) {
                                        val inLower = inStmt.name.lowercase(Locale.ROOT)
                                        if (inStmt.spec.enumValues.isNotEmpty()) {
                                            inlineEnumInputs[inLower] = inStmt.spec.enumValues
                                        }
                                        val resolved = if (evaluatedArgs.containsKey(inLower)) {
                                            evaluatedArgs[inLower]
                                        } else {
                                            evalConst(inStmt.defaultExpr)
                                        }
                                        scalarEnv[inLower] = resolved
                                        normalizedArgs += normalizeMemoArg(resolved)
                                    }
                                    val memoKey = ScriptMemoKey(lower, normalizedArgs)
                                    if (!memoizedScripts.contains(memoKey)) {
                                        scanStmtsBlock(scriptDecl.statements)
                                        if (!scanTruncated && memoizedScripts.size < ThinkScriptLimits.MAX_DEPENDENCY_SCAN_NODES) {
                                            memoizedScripts += memoKey
                                        }
                                    }
                                } finally {
                                    scriptDepth--
                                    activeScripts -= lower
                                    scalarEnv.clear()
                                    scalarEnv.putAll(savedEnv)
                                    inlineEnumInputs.clear()
                                    inlineEnumInputs.putAll(savedEnums)
                                }
                            }
                        }
                    }
                    expr.args.forEach { scanExpr(it.expr) }
                }
            }
        }

        // Pre-seed all inputs first
        for (stmt in program.statements) {
            if (stmt is ThinkScriptStmt.InputStmt) {
                val lower = stmt.name.lowercase(Locale.ROOT)
                val ov = overrideLookup[lower]
                if (ov != null) {
                    scalarEnv[lower] = ThinkScriptConstantFolder.resolveInputOverrideConst(stmt, ov)
                } else {
                    scalarEnv[lower] = evalConst(stmt.defaultExpr)
                }
            }
        }

        fun evalCaseConst(expr: ThinkScriptExpr): Any? = ThinkScriptConstantFolder.foldCaseExpr(
            expr = expr,
            scalarEnv = scalarEnv,
            inlineEnumInputs = inlineEnumInputs,
            primaryPeriodMs = primaryPeriodMs,
            primarySymbol = primarySymbol
        )

        fun scanStmts(stmts: List<ThinkScriptStmt>) {
            for (stmt in stmts) {
                if (!visitNode(stmt.line, stmt.column)) return
                when (stmt) {
                    is ThinkScriptStmt.InputStmt -> Unit
                    is ThinkScriptStmt.DefStmt -> {
                        val expr = stmt.expr
                        if (expr != null) {
                            scanExpr(expr)
                            scalarEnv[stmt.name.lowercase(Locale.ROOT)] = evalConst(expr)
                        }
                    }
                    is ThinkScriptStmt.RecStmt -> {
                        stmt.expr?.let { scanExpr(it) }
                    }
                    is ThinkScriptStmt.AssignStmt -> {
                        scanExpr(stmt.expr)
                        scalarEnv[stmt.name.lowercase(Locale.ROOT)] = evalConst(stmt.expr)
                    }
                    is ThinkScriptStmt.PlotStmt -> stmt.expr?.let { scanExpr(it) }
                    is ThinkScriptStmt.PlotPropertyStmt -> stmt.args.forEach { scanExpr(it.expr) }
                    is ThinkScriptStmt.OverlayCallStmt -> stmt.args.forEach { scanExpr(it.expr) }
                    is ThinkScriptStmt.ScriptDeclStmt -> Unit
                    is ThinkScriptStmt.IfStmt -> {
                        var decided = false
                        for (branch in stmt.branches) {
                            scanExpr(branch.condition)
                            val c = evalConst(branch.condition) as? Number
                            if (c != null) {
                                val d = c.toDouble()
                                if (d.isFinite() && d != 0.0) {
                                    scanStmts(branch.statements)
                                    decided = true
                                    break
                                }
                            } else {
                                // Runtime condition: isolate scalarEnv across uncertain branches
                                val baseEnv = HashMap(scalarEnv)
                                val dirtyKeys = HashSet<String>()
                                fun scanIsolatedBranch(branchStmts: List<ThinkScriptStmt>) {
                                    scalarEnv.clear()
                                    scalarEnv.putAll(baseEnv)
                                    scanStmts(branchStmts)
                                    for ((k, v) in scalarEnv) {
                                        if (!baseEnv.containsKey(k) || baseEnv[k] != v) dirtyKeys += k
                                    }
                                    for (k in baseEnv.keys) {
                                        if (!scalarEnv.containsKey(k)) dirtyKeys += k
                                    }
                                }
                                scanIsolatedBranch(branch.statements)
                                for (remIdx in stmt.branches.indexOf(branch) + 1 until stmt.branches.size) {
                                    scanExpr(stmt.branches[remIdx].condition)
                                    scanIsolatedBranch(stmt.branches[remIdx].statements)
                                }
                                scanIsolatedBranch(stmt.elseStatements)
                                scalarEnv.clear()
                                scalarEnv.putAll(baseEnv)
                                for (k in dirtyKeys) scalarEnv.remove(k)
                                decided = true
                                break
                            }
                        }
                        if (!decided) {
                            scanStmts(stmt.elseStatements)
                        }
                    }
                    is ThinkScriptStmt.SwitchStmt -> {
                        scanExpr(stmt.subject)
                        val subj = evalConst(stmt.subject)
                        if (subj != null) {
                            var matched = false
                            for ((idx, c) in stmt.cases.withIndex()) {
                                val caseVal = evalCaseConst(c.matchExpr)
                                if (caseVal == null) {
                                    // Unresolved case label: isolate scalarEnv across remaining cases and default
                                    val baseEnv = HashMap(scalarEnv)
                                    val dirtyKeys = HashSet<String>()
                                    fun scanIsolatedCase(caseStmts: List<ThinkScriptStmt>) {
                                        scalarEnv.clear()
                                        scalarEnv.putAll(baseEnv)
                                        scanStmts(caseStmts)
                                        for ((k, v) in scalarEnv) {
                                            if (!baseEnv.containsKey(k) || baseEnv[k] != v) dirtyKeys += k
                                        }
                                        for (k in baseEnv.keys) {
                                            if (!scalarEnv.containsKey(k)) dirtyKeys += k
                                        }
                                    }
                                    for (remIdx in idx until stmt.cases.size) {
                                        scanIsolatedCase(stmt.cases[remIdx].statements)
                                    }
                                    scanIsolatedCase(stmt.defaultStatements)
                                    scalarEnv.clear()
                                    scalarEnv.putAll(baseEnv)
                                    for (k in dirtyKeys) scalarEnv.remove(k)
                                    matched = true
                                    break
                                } else if (ThinkScriptConstantFolder.constValuesEqual(caseVal, subj)) {
                                    scanStmts(c.statements)
                                    matched = true
                                    break
                                }
                            }
                            if (!matched) {
                                scanStmts(stmt.defaultStatements)
                            }
                        } else {
                            val baseEnv = HashMap(scalarEnv)
                            val dirtyKeys = HashSet<String>()
                            fun scanIsolatedCase(caseStmts: List<ThinkScriptStmt>) {
                                scalarEnv.clear()
                                scalarEnv.putAll(baseEnv)
                                scanStmts(caseStmts)
                                for ((k, v) in scalarEnv) {
                                    if (!baseEnv.containsKey(k) || baseEnv[k] != v) dirtyKeys += k
                                }
                                for (k in baseEnv.keys) {
                                    if (!scalarEnv.containsKey(k)) dirtyKeys += k
                                }
                            }
                            stmt.cases.forEach { scanIsolatedCase(it.statements) }
                            scanIsolatedCase(stmt.defaultStatements)
                            scalarEnv.clear()
                            scalarEnv.putAll(baseEnv)
                            for (k in dirtyKeys) scalarEnv.remove(k)
                        }
                    }
                }
            }
        }

        scanStmtsBlock = ::scanStmts
        scanStmts(program.statements)
        return ThinkScriptDependencyAnalysisResult(collected.toList(), warnings)
    }
}
