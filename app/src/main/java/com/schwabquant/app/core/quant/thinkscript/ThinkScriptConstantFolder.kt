package com.schwabquant.app.core.quant.thinkscript

import java.util.Locale

/**
 * Shared pure-JVM compile-time and scalar constant folder used by both
 * [ThinkScriptDependencyAnalyzer] and [ThinkScriptEvaluator] so enum matching, boolean overrides,
 * and scalar arithmetic/comparison semantics never drift.
 */
internal object ThinkScriptConstantFolder {

    internal data class FoldedEnum(
        val namespace: String,
        val member: String
    )

    fun isTruthy(value: Double): Boolean = value.isFinite() && value != 0.0

    fun parseBooleanLiteralOrOverride(raw: String): Double? = when (raw.trim().lowercase(Locale.ROOT)) {
        "true", "yes", "1" -> 1.0
        "false", "no", "0" -> 0.0
        else -> null
    }

    fun evalNumericUnaryOp(op: ThinkScriptUnaryOp, value: Double): Double = when (op) {
        ThinkScriptUnaryOp.PLUS -> value
        ThinkScriptUnaryOp.MINUS -> if (value.isFinite()) -value else Double.NaN
        ThinkScriptUnaryOp.NOT -> if (isTruthy(value)) 0.0 else 1.0
    }

    fun evalNumericBinaryOp(op: ThinkScriptBinaryOp, a: Double, b: Double): Double = when (op) {
        ThinkScriptBinaryOp.OR -> if (isTruthy(a) || isTruthy(b)) 1.0 else 0.0
        ThinkScriptBinaryOp.AND -> if (isTruthy(a) && isTruthy(b)) 1.0 else 0.0
        ThinkScriptBinaryOp.EQ -> if (!a.isNaN() && !b.isNaN() && a == b) 1.0 else 0.0
        ThinkScriptBinaryOp.NEQ ->
            if (!a.isNaN() && !b.isNaN()) (if (a != b) 1.0 else 0.0) else (if (a.isNaN() != b.isNaN()) 1.0 else 0.0)
        ThinkScriptBinaryOp.LT -> if (!a.isNaN() && !b.isNaN() && a < b) 1.0 else 0.0
        ThinkScriptBinaryOp.LTE -> if (!a.isNaN() && !b.isNaN() && a <= b) 1.0 else 0.0
        ThinkScriptBinaryOp.GT -> if (!a.isNaN() && !b.isNaN() && a > b) 1.0 else 0.0
        ThinkScriptBinaryOp.GTE -> if (!a.isNaN() && !b.isNaN() && a >= b) 1.0 else 0.0
        ThinkScriptBinaryOp.ADD -> if (a.isFinite() && b.isFinite()) (a + b).takeIfFinite() else Double.NaN
        ThinkScriptBinaryOp.SUB -> if (a.isFinite() && b.isFinite()) (a - b).takeIfFinite() else Double.NaN
        ThinkScriptBinaryOp.MUL -> if (a.isFinite() && b.isFinite()) (a * b).takeIfFinite() else Double.NaN
        ThinkScriptBinaryOp.DIV -> if (a.isFinite() && b.isFinite() && b != 0.0) (a / b).takeIfFinite() else Double.NaN
        ThinkScriptBinaryOp.MOD -> if (a.isFinite() && b.isFinite() && b != 0.0) (a % b).takeIfFinite() else Double.NaN
    }

    fun enumMatchesString(namespace: String, member: String, candidate: String): Boolean =
        member.equals(candidate, ignoreCase = true) ||
            "$namespace.$member".equals(candidate, ignoreCase = true)

    fun constValuesEqual(a: Any, b: Any): Boolean = when {
        a is String && b is String -> a.equals(b, ignoreCase = true)
        a is FoldedEnum && b is FoldedEnum ->
            a.namespace.equals(b.namespace, ignoreCase = true) &&
                a.member.equals(b.member, ignoreCase = true)
        a is FoldedEnum && b is String -> enumMatchesString(a.namespace, a.member, b)
        a is String && b is FoldedEnum -> enumMatchesString(b.namespace, b.member, a)
        a is Number && b is Number -> {
            val da = a.toDouble()
            val db = b.toDouble()
            da.isFinite() && db.isFinite() && da == db
        }
        else -> a == b
    }

    fun foldEnumRef(namespace: String, member: String): Any? {
        val ns = namespace.lowercase(Locale.ROOT)
        val mem = member.lowercase(Locale.ROOT)
        return when (ns) {
            "aggregationperiod" -> ThinkScriptEnums.AGGREGATION_PERIODS_MS[mem]?.toDouble() ?: Double.NaN
            "double" -> ThinkScriptEnums.DOUBLE_CONSTANTS[mem] ?: Double.NaN
            "color", "paintingstrategy", "curve" -> null
            else -> FoldedEnum(ns, mem)
        }
    }

    fun isAggregationPeriodOverride(
        spec: ThinkScriptInputSpec,
        defaultExpr: ThinkScriptExpr,
        trimmedRaw: String
    ): Boolean =
        (defaultExpr is ThinkScriptExpr.EnumRefExpr &&
            defaultExpr.namespace.equals("aggregationperiod", ignoreCase = true)) ||
            (spec.type != ThinkScriptInputType.STRING &&
                trimmedRaw.lowercase(Locale.ROOT).startsWith("aggregationperiod."))

    fun parseAggregationPeriodOverrideMs(trimmedRaw: String): Double? =
        ThinkScriptEnums.parseAggregationPeriodMs(trimmedRaw)?.toDouble()
            ?: trimmedRaw.toDoubleOrNull()?.takeIf { it.isFinite() }

    fun resolveInputOverrideConst(stmt: ThinkScriptStmt.InputStmt, overrideRaw: String): Any? {
        val trimmed = overrideRaw.trim()
        if (isAggregationPeriodOverride(stmt.spec, stmt.defaultExpr, trimmed)) {
            return parseAggregationPeriodOverrideMs(trimmed)
        }
        return when (stmt.spec.type) {
            ThinkScriptInputType.STRING -> {
                if (stmt.defaultExpr is ThinkScriptExpr.IdentifierExpr &&
                    trimmed.lowercase(Locale.ROOT) in ThinkScriptBuiltins.BUILTIN_SERIES
                ) {
                    trimmed.lowercase(Locale.ROOT)
                } else {
                    trimmed.take(256)
                }
            }
            ThinkScriptInputType.BOOLEAN -> parseBooleanLiteralOrOverride(trimmed)
            ThinkScriptInputType.INTEGER ->
                trimmed.toLongOrNull()?.toDouble() ?: trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
            ThinkScriptInputType.DOUBLE -> trimmed.toDoubleOrNull()?.takeIf { it.isFinite() }
        }
    }

    fun foldExpr(
        expr: ThinkScriptExpr,
        scalarEnv: Map<String, Any?>,
        inlineEnumInputs: Map<String, List<String>>,
        primaryPeriodMs: Long,
        primarySymbol: String
    ): Any? = when (expr) {
        is ThinkScriptExpr.NumberLiteral -> expr.value
        is ThinkScriptExpr.DoubleConstLiteral -> expr.value
        is ThinkScriptExpr.NaNLiteral -> Double.NaN
        is ThinkScriptExpr.BooleanLiteral -> if (expr.value) 1.0 else 0.0
        is ThinkScriptExpr.StringLiteral -> expr.value
        is ThinkScriptExpr.EnumRefExpr -> foldEnumRef(expr.namespace, expr.member)
        is ThinkScriptExpr.IdentifierExpr -> scalarEnv[expr.name.lowercase(Locale.ROOT)]
        is ThinkScriptExpr.MemberAccessExpr -> {
            val t = expr.target
            if (t is ThinkScriptExpr.IdentifierExpr &&
                inlineEnumInputs.containsKey(t.name.lowercase(Locale.ROOT))
            ) {
                expr.member
            } else {
                null
            }
        }
        is ThinkScriptExpr.UnaryExpr -> {
            val v = foldExpr(expr.operand, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol) as? Number
                ?: return null
            evalNumericUnaryOp(expr.op, v.toDouble())
        }
        is ThinkScriptExpr.BinaryExpr -> {
            val lVal = foldExpr(expr.left, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol)
            val rVal = foldExpr(expr.right, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol)
            if ((lVal is String || lVal is FoldedEnum) &&
                (rVal is String || rVal is FoldedEnum) &&
                (expr.op == ThinkScriptBinaryOp.EQ || expr.op == ThinkScriptBinaryOp.NEQ)
            ) {
                val eq = constValuesEqual(lVal, rVal)
                if ((expr.op == ThinkScriptBinaryOp.EQ) == eq) 1.0 else 0.0
            } else {
                val l = (lVal as? Number)?.toDouble() ?: return null
                val r = (rVal as? Number)?.toDouble() ?: return null
                evalNumericBinaryOp(expr.op, l, r)
            }
        }
        is ThinkScriptExpr.IfExpr -> {
            val c = foldExpr(expr.condition, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol) as? Number
                ?: return null
            if (isTruthy(c.toDouble())) {
                foldExpr(expr.thenBranch, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol)
            } else {
                foldExpr(expr.elseBranch, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol)
            }
        }
        is ThinkScriptExpr.CallExpr -> when (expr.name.lowercase(Locale.ROOT)) {
            "getaggregationperiod" -> primaryPeriodMs.toDouble()
            "getsymbol", "getunderlyingsymbol" -> primarySymbol
            else -> null
        }
        else -> null
    }

    fun foldCaseExpr(
        expr: ThinkScriptExpr,
        scalarEnv: Map<String, Any?>,
        inlineEnumInputs: Map<String, List<String>>,
        primaryPeriodMs: Long,
        primarySymbol: String
    ): Any? = when (expr) {
        is ThinkScriptExpr.IdentifierExpr -> {
            val lower = expr.name.lowercase(Locale.ROOT)
            if (scalarEnv.containsKey(lower)) {
                scalarEnv[lower]
            } else if (lower !in ThinkScriptBuiltins.BUILTIN_SERIES) {
                expr.name
            } else {
                null
            }
        }
        else -> foldExpr(expr, scalarEnv, inlineEnumInputs, primaryPeriodMs, primarySymbol)
    }
}
