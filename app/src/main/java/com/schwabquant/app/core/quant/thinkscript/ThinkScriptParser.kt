package com.schwabquant.app.core.quant.thinkscript

import java.util.Locale

internal enum class ThinkScriptUnaryOp {
    PLUS,
    MINUS,
    NOT
}

internal enum class ThinkScriptBinaryOp {
    OR,
    AND,
    EQ,
    NEQ,
    LT,
    LTE,
    GT,
    GTE,
    ADD,
    SUB,
    MUL,
    DIV,
    MOD
}

internal enum class ThinkScriptPlotPropertyKind {
    SET_DEFAULT_COLOR,
    SET_LINE_WEIGHT,
    SET_PAINTING_STRATEGY,
    SET_STYLE,
    HIDE
}

internal data class ThinkScriptCallArg(
    val name: String?,
    val expr: ThinkScriptExpr,
    val line: Int,
    val column: Int
)

internal sealed interface ThinkScriptExpr {
    val line: Int
    val column: Int

    data class NumberLiteral(
        val value: Double,
        val isInteger: Boolean,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class StringLiteral(
        val value: String,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class BooleanLiteral(
        val value: Boolean,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class NaNLiteral(
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class IdentifierExpr(
        val name: String,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class EnumRefExpr(
        val namespace: String,
        val member: String,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class UnaryExpr(
        val op: ThinkScriptUnaryOp,
        val operand: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class BinaryExpr(
        val op: ThinkScriptBinaryOp,
        val left: ThinkScriptExpr,
        val right: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class CrossesExpr(
        val siteId: Int,
        val isAbove: Boolean,
        val left: ThinkScriptExpr,
        val right: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class IfExpr(
        val condition: ThinkScriptExpr,
        val thenBranch: ThinkScriptExpr,
        val elseBranch: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class CallExpr(
        val siteId: Int,
        val name: String,
        val args: List<ThinkScriptCallArg>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class IndexExpr(
        val siteId: Int,
        val target: ThinkScriptExpr,
        val offset: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class ErrorExpr(
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr
}

internal sealed interface ThinkScriptStmt {
    val line: Int
    val column: Int

    data class InputStmt(
        val name: String,
        val spec: ThinkScriptInputSpec,
        val defaultExpr: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class DefStmt(
        val name: String,
        val expr: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class RecStmt(
        val name: String,
        val expr: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class PlotStmt(
        val name: String,
        val expr: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class PlotPropertyStmt(
        val plotName: String,
        val property: ThinkScriptPlotPropertyKind,
        val arg: ThinkScriptExpr?,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class AddCloudStmt(
        val args: List<ThinkScriptCallArg>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class AddLabelStmt(
        val args: List<ThinkScriptCallArg>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt
}

internal data class ThinkScriptProgram(
    val placement: ThinkScriptPlacement,
    val hideOnDaily: Boolean,
    val inputs: List<ThinkScriptInputSpec>,
    val statements: List<ThinkScriptStmt>,
    val plotNamesOrdered: List<String>,
    val diagnostics: List<ThinkScriptDiagnostic>
)

internal class ThinkScriptParser private constructor(
    private val tokens: List<ThinkScriptToken>,
    initialDiagnostics: List<ThinkScriptDiagnostic>
) {
    private enum class VarKind { INPUT, DEF, REC, PLOT }

    private class DepthLimitException(val line: Int, val column: Int) : RuntimeException()

    private val diagnostics = initialDiagnostics.toMutableList()
    private val declaredVars = LinkedHashMap<String, VarKind>()
    private val plotNamesOrdered = mutableListOf<String>()
    private val inputs = mutableListOf<ThinkScriptInputSpec>()
    private val statements = mutableListOf<ThinkScriptStmt>()

    private var placement = ThinkScriptPlacement.UPPER
    private var hideOnDaily = false
    private var pos = 0
    private var nextSiteId = 1

    companion object {
        fun parse(sourceCode: String): ThinkScriptProgram {
            val lex = ThinkScriptLexer.tokenize(sourceCode)
            val parser = ThinkScriptParser(lex.tokens, lex.diagnostics)
            parser.parseProgram()
            return ThinkScriptProgram(
                placement = parser.placement,
                hideOnDaily = parser.hideOnDaily,
                inputs = parser.inputs.toList(),
                statements = parser.statements.toList(),
                plotNamesOrdered = parser.plotNamesOrdered.toList(),
                diagnostics = parser.diagnostics.toList()
            )
        }
    }

    private fun peek(offset: Int = 0): ThinkScriptToken {
        val idx = (pos + offset).coerceAtMost(tokens.lastIndex)
        return tokens[idx]
    }

    private fun advance(): ThinkScriptToken {
        val cur = peek()
        if (cur.type != ThinkScriptTokenType.EOF) {
            pos++
        }
        return cur
    }

    private fun isAtEnd(): Boolean = peek().type == ThinkScriptTokenType.EOF

    private fun errorAt(tok: ThinkScriptToken, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = tok.line,
            column = tok.column,
            severity = ThinkScriptDiagnosticSeverity.ERROR,
            message = message
        )
    }

    private fun warnAt(tok: ThinkScriptToken, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = tok.line,
            column = tok.column,
            severity = ThinkScriptDiagnosticSeverity.WARNING,
            message = message
        )
    }

    private fun synchronizeToNextStatement() {
        while (!isAtEnd()) {
            val cur = peek()
            if (cur.type == ThinkScriptTokenType.SEMICOLON) {
                advance()
                return
            }
            when (cur.type) {
                ThinkScriptTokenType.DECLARE,
                ThinkScriptTokenType.INPUT,
                ThinkScriptTokenType.DEF,
                ThinkScriptTokenType.REC,
                ThinkScriptTokenType.PLOT -> return
                else -> advance()
            }
        }
    }

    private fun consumeSemicolon() {
        if (peek().type == ThinkScriptTokenType.SEMICOLON) {
            advance()
        } else {
            val cur = peek()
            errorAt(cur, "Expected ';' after statement")
            synchronizeToNextStatement()
        }
    }

    private fun parseProgram() {
        while (!isAtEnd()) {
            if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                advance()
                continue
            }
            try {
                parseStatement()
            } catch (e: DepthLimitException) {
                diagnostics += ThinkScriptDiagnostic(
                    line = e.line,
                    column = e.column,
                    severity = ThinkScriptDiagnosticSeverity.ERROR,
                    message = "Expression nesting depth exceeds maximum limit of ${ThinkScriptLimits.MAX_AST_DEPTH}"
                )
                synchronizeToNextStatement()
            }
        }
    }

    private fun parseStatement() {
        val tok = peek()
        when (tok.type) {
            ThinkScriptTokenType.DECLARE -> parseDeclare()
            ThinkScriptTokenType.INPUT -> parseInput()
            ThinkScriptTokenType.DEF -> parseDefOrPlot(isPlot = false)
            ThinkScriptTokenType.REC -> parseRec()
            ThinkScriptTokenType.PLOT -> parseDefOrPlot(isPlot = true)
            ThinkScriptTokenType.IDENTIFIER -> {
                val lower = tok.lexeme.lowercase(Locale.ROOT)
                if ((lower == "addcloud" || lower == "addlabel") && peek(1).type == ThinkScriptTokenType.LPAREN) {
                    if (lower == "addcloud") parseAddCloud() else parseAddLabel()
                } else if (peek(1).type == ThinkScriptTokenType.DOT) {
                    parsePlotProperty()
                } else {
                    errorAt(tok, "Unexpected identifier '${tok.lexeme}' at start of statement")
                    synchronizeToNextStatement()
                }
            }
            else -> {
                errorAt(tok, "Expected statement (declare, input, def, rec, plot, AddCloud, AddLabel), found '${tok.lexeme}'")
                advance()
                synchronizeToNextStatement()
            }
        }
    }

    private fun parseDeclare() {
        advance() // 'declare'
        val argTok = peek()
        if (argTok.type != ThinkScriptTokenType.IDENTIFIER) {
            errorAt(argTok, "Expected declaration directive after 'declare'")
            synchronizeToNextStatement()
            return
        }
        advance()
        when (argTok.lexeme.lowercase(Locale.ROOT)) {
            "upper" -> placement = ThinkScriptPlacement.UPPER
            "lower" -> placement = ThinkScriptPlacement.LOWER
            "hide_on_daily" -> hideOnDaily = true
            else -> warnAt(argTok, "Unknown declare directive '${argTok.lexeme}'")
        }
        consumeSemicolon()
    }

    private fun parseInput() {
        val kw = advance() // 'input'
        val nameTok = peek()
        if (nameTok.type != ThinkScriptTokenType.IDENTIFIER) {
            errorAt(nameTok, "Expected input variable name")
            synchronizeToNextStatement()
            return
        }
        advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' after input '${nameTok.lexeme}'")
            synchronizeToNextStatement()
            return
        }
        advance()
        val defaultExpr = parseExpr(1)
        consumeSemicolon()

        val lower = nameTok.lexeme.lowercase(Locale.ROOT)
        if (declaredVars.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            declaredVars[lower] = VarKind.INPUT
        }
        validateExprSemantics(defaultExpr)
        val spec = inferInputSpec(nameTok.lexeme, defaultExpr)
        inputs += spec
        statements += ThinkScriptStmt.InputStmt(
            name = nameTok.lexeme,
            spec = spec,
            defaultExpr = defaultExpr,
            line = kw.line,
            column = kw.column
        )
    }

    private fun parseDefOrPlot(isPlot: Boolean) {
        val kw = advance()
        val nameTok = peek()
        if (nameTok.type != ThinkScriptTokenType.IDENTIFIER) {
            errorAt(nameTok, "Expected variable name after '${kw.lexeme}'")
            synchronizeToNextStatement()
            return
        }
        advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' after '${nameTok.lexeme}'")
            synchronizeToNextStatement()
            return
        }
        advance()
        val expr = parseExpr(1)
        consumeSemicolon()

        validateExprSemantics(expr)

        val lower = nameTok.lexeme.lowercase(Locale.ROOT)
        if (declaredVars.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            declaredVars[lower] = if (isPlot) VarKind.PLOT else VarKind.DEF
        }

        if (isPlot) {
            plotNamesOrdered += nameTok.lexeme
            statements += ThinkScriptStmt.PlotStmt(nameTok.lexeme, expr, kw.line, kw.column)
        } else {
            statements += ThinkScriptStmt.DefStmt(nameTok.lexeme, expr, kw.line, kw.column)
        }
    }

    private fun parseRec() {
        val kw = advance() // 'rec'
        val nameTok = peek()
        if (nameTok.type != ThinkScriptTokenType.IDENTIFIER) {
            errorAt(nameTok, "Expected variable name after 'rec'")
            synchronizeToNextStatement()
            return
        }
        advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' after '${nameTok.lexeme}'")
            synchronizeToNextStatement()
            return
        }
        advance()

        val lower = nameTok.lexeme.lowercase(Locale.ROOT)
        if (declaredVars.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            declaredVars[lower] = VarKind.REC
        }

        val expr = parseExpr(1)
        consumeSemicolon()

        validateExprSemantics(expr)
        statements += ThinkScriptStmt.RecStmt(nameTok.lexeme, expr, kw.line, kw.column)
    }

    private fun parsePlotProperty() {
        val plotTok = advance()
        advance() // '.'
        val methodTok = peek()
        if (methodTok.type != ThinkScriptTokenType.IDENTIFIER) {
            errorAt(methodTok, "Expected plot property method name after '.'")
            synchronizeToNextStatement()
            return
        }
        advance()
        if (peek().type != ThinkScriptTokenType.LPAREN) {
            errorAt(peek(), "Expected '(' after '${methodTok.lexeme}'")
            synchronizeToNextStatement()
            return
        }
        val args = parseCallArgs(1)
        consumeSemicolon()

        val plotLower = plotTok.lexeme.lowercase(Locale.ROOT)
        if (declaredVars[plotLower] != VarKind.PLOT) {
            errorAt(plotTok, "'${plotTok.lexeme}' is not a declared plot")
        }

        val kind = when (methodTok.lexeme.lowercase(Locale.ROOT)) {
            "setdefaultcolor" -> ThinkScriptPlotPropertyKind.SET_DEFAULT_COLOR
            "setlineweight" -> ThinkScriptPlotPropertyKind.SET_LINE_WEIGHT
            "setpaintingstrategy" -> ThinkScriptPlotPropertyKind.SET_PAINTING_STRATEGY
            "setstyle" -> ThinkScriptPlotPropertyKind.SET_STYLE
            "hide" -> ThinkScriptPlotPropertyKind.HIDE
            else -> {
                errorAt(methodTok, "Unknown plot method '${methodTok.lexeme}'")
                return
            }
        }

        if (kind == ThinkScriptPlotPropertyKind.HIDE) {
            if (args.isNotEmpty()) {
                errorAt(methodTok, "Hide() takes no arguments")
            }
            statements += ThinkScriptStmt.PlotPropertyStmt(
                plotName = plotTok.lexeme,
                property = kind,
                arg = null,
                line = plotTok.line,
                column = plotTok.column
            )
        } else {
            if (args.size != 1) {
                errorAt(methodTok, "${methodTok.lexeme}() requires exactly 1 argument")
                return
            }
            val argExpr = args[0].expr
            validateExprSemantics(argExpr)
            statements += ThinkScriptStmt.PlotPropertyStmt(
                plotName = plotTok.lexeme,
                property = kind,
                arg = argExpr,
                line = plotTok.line,
                column = plotTok.column
            )
        }
    }

    private fun parseAddCloud() {
        val tok = advance() // 'AddCloud'
        val args = parseCallArgs(1)
        consumeSemicolon()
        if (args.size !in 2..4) {
            errorAt(tok, "AddCloud requires 2 to 4 arguments, found ${args.size}")
        }
        for (arg in args) {
            validateExprSemantics(arg.expr)
        }
        statements += ThinkScriptStmt.AddCloudStmt(args, tok.line, tok.column)
    }

    private fun parseAddLabel() {
        val tok = advance() // 'AddLabel'
        val args = parseCallArgs(1)
        consumeSemicolon()
        if (args.size !in 2..3) {
            errorAt(tok, "AddLabel requires 2 to 3 arguments, found ${args.size}")
        }
        for (arg in args) {
            validateExprSemantics(arg.expr)
        }
        statements += ThinkScriptStmt.AddLabelStmt(args, tok.line, tok.column)
    }

    private fun checkDepth(depth: Int, tok: ThinkScriptToken) {
        if (depth > ThinkScriptLimits.MAX_AST_DEPTH) {
            throw DepthLimitException(tok.line, tok.column)
        }
    }

    private fun parseExpr(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        if (tok.type == ThinkScriptTokenType.IF) {
            advance()
            val cond = parseExpr(depth + 1)
            if (peek().type != ThinkScriptTokenType.THEN) {
                errorAt(peek(), "Expected 'then' in if expression")
                return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
            }
            advance()
            val thenBranch = parseExpr(depth + 1)
            if (peek().type != ThinkScriptTokenType.ELSE) {
                errorAt(peek(), "Expected 'else' in if expression")
                return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
            }
            advance()
            val elseBranch = parseExpr(depth + 1)
            return ThinkScriptExpr.IfExpr(cond, thenBranch, elseBranch, tok.line, tok.column)
        }
        return parseOr(depth)
    }

    private fun parseOr(depth: Int): ThinkScriptExpr {
        var left = parseAnd(depth)
        var chain = 0
        while (peek().type == ThinkScriptTokenType.OR || peek().type == ThinkScriptTokenType.PIPE_PIPE) {
            val opTok = advance()
            chain++
            checkDepth(depth + chain, opTok)
            val right = parseAnd(depth + chain)
            left = ThinkScriptExpr.BinaryExpr(ThinkScriptBinaryOp.OR, left, right, opTok.line, opTok.column)
        }
        return left
    }

    private fun parseAnd(depth: Int): ThinkScriptExpr {
        var left = parseNot(depth)
        var chain = 0
        while (peek().type == ThinkScriptTokenType.AND || peek().type == ThinkScriptTokenType.AMP_AMP) {
            val opTok = advance()
            chain++
            checkDepth(depth + chain, opTok)
            val right = parseNot(depth + chain)
            left = ThinkScriptExpr.BinaryExpr(ThinkScriptBinaryOp.AND, left, right, opTok.line, opTok.column)
        }
        return left
    }

    private fun parseNot(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        if (tok.type == ThinkScriptTokenType.NOT || tok.type == ThinkScriptTokenType.BANG) {
            advance()
            val operand = parseNot(depth + 1)
            return ThinkScriptExpr.UnaryExpr(ThinkScriptUnaryOp.NOT, operand, tok.line, tok.column)
        }
        return parseComparison(depth)
    }

    private fun parseComparison(depth: Int): ThinkScriptExpr {
        var left = parseAdditive(depth)
        var chain = 0
        while (true) {
            val tok = peek()
            if (tok.type == ThinkScriptTokenType.CROSSES) {
                advance()
                chain++
                checkDepth(depth + chain, tok)
                val dirTok = peek()
                val isAbove = when (dirTok.type) {
                    ThinkScriptTokenType.ABOVE -> {
                        advance()
                        true
                    }
                    ThinkScriptTokenType.BELOW -> {
                        advance()
                        false
                    }
                    else -> {
                        errorAt(dirTok, "Expected 'above' or 'below' after 'crosses'")
                        return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
                    }
                }
                val right = parseAdditive(depth + chain)
                left = ThinkScriptExpr.CrossesExpr(
                    siteId = nextSiteId++,
                    isAbove = isAbove,
                    left = left,
                    right = right,
                    line = tok.line,
                    column = tok.column
                )
                continue
            }
            val op = when (tok.type) {
                ThinkScriptTokenType.EQ -> ThinkScriptBinaryOp.EQ
                ThinkScriptTokenType.NEQ -> ThinkScriptBinaryOp.NEQ
                ThinkScriptTokenType.LT -> ThinkScriptBinaryOp.LT
                ThinkScriptTokenType.LTE -> ThinkScriptBinaryOp.LTE
                ThinkScriptTokenType.GT -> ThinkScriptBinaryOp.GT
                ThinkScriptTokenType.GTE -> ThinkScriptBinaryOp.GTE
                else -> null
            } ?: break
            advance()
            chain++
            checkDepth(depth + chain, tok)
            val right = parseAdditive(depth + chain)
            left = ThinkScriptExpr.BinaryExpr(op, left, right, tok.line, tok.column)
        }
        return left
    }

    private fun parseAdditive(depth: Int): ThinkScriptExpr {
        var left = parseMultiplicative(depth)
        var chain = 0
        while (peek().type == ThinkScriptTokenType.PLUS || peek().type == ThinkScriptTokenType.MINUS) {
            val tok = advance()
            chain++
            checkDepth(depth + chain, tok)
            val op = if (tok.type == ThinkScriptTokenType.PLUS) ThinkScriptBinaryOp.ADD else ThinkScriptBinaryOp.SUB
            val right = parseMultiplicative(depth + chain)
            left = ThinkScriptExpr.BinaryExpr(op, left, right, tok.line, tok.column)
        }
        return left
    }

    private fun parseMultiplicative(depth: Int): ThinkScriptExpr {
        var left = parseUnary(depth)
        var chain = 0
        while (
            peek().type == ThinkScriptTokenType.STAR ||
            peek().type == ThinkScriptTokenType.SLASH ||
            peek().type == ThinkScriptTokenType.PERCENT
        ) {
            val tok = advance()
            chain++
            checkDepth(depth + chain, tok)
            val op = when (tok.type) {
                ThinkScriptTokenType.STAR -> ThinkScriptBinaryOp.MUL
                ThinkScriptTokenType.SLASH -> ThinkScriptBinaryOp.DIV
                else -> ThinkScriptBinaryOp.MOD
            }
            val right = parseUnary(depth + chain)
            left = ThinkScriptExpr.BinaryExpr(op, left, right, tok.line, tok.column)
        }
        return left
    }

    private fun parseUnary(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        return when (tok.type) {
            ThinkScriptTokenType.PLUS -> {
                advance()
                ThinkScriptExpr.UnaryExpr(ThinkScriptUnaryOp.PLUS, parseUnary(depth + 1), tok.line, tok.column)
            }
            ThinkScriptTokenType.MINUS -> {
                advance()
                ThinkScriptExpr.UnaryExpr(ThinkScriptUnaryOp.MINUS, parseUnary(depth + 1), tok.line, tok.column)
            }
            ThinkScriptTokenType.BANG -> {
                advance()
                ThinkScriptExpr.UnaryExpr(ThinkScriptUnaryOp.NOT, parseUnary(depth + 1), tok.line, tok.column)
            }
            else -> parsePostfix(depth)
        }
    }

    private fun parsePostfix(depth: Int): ThinkScriptExpr {
        var expr = parsePrimary(depth)
        var chain = 0
        while (peek().type == ThinkScriptTokenType.LBRACKET) {
            val lbr = advance()
            chain++
            checkDepth(depth + chain, lbr)
            val offsetExpr = parseExpr(depth + chain)
            if (peek().type != ThinkScriptTokenType.RBRACKET) {
                errorAt(peek(), "Expected ']' after bar offset")
                return ThinkScriptExpr.ErrorExpr(lbr.line, lbr.column)
            }
            advance()
            val constOffset = tryEvalConstantNumber(offsetExpr)
            if (constOffset != null && (!constOffset.isFinite() || constOffset < 0.0)) {
                errorAt(offsetExprTokenPos(offsetExpr).first, offsetExprTokenPos(offsetExpr).second, "Negative or look-ahead bar offset is not allowed")
            }
            expr = ThinkScriptExpr.IndexExpr(
                siteId = nextSiteId++,
                target = expr,
                offset = offsetExpr,
                line = lbr.line,
                column = lbr.column
            )
        }
        return expr
    }

    private fun errorAt(line: Int, column: Int, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = line,
            column = column,
            severity = ThinkScriptDiagnosticSeverity.ERROR,
            message = message
        )
    }

    private fun offsetExprTokenPos(expr: ThinkScriptExpr): Pair<Int, Int> = expr.line to expr.column

    private fun parsePrimary(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        return when (tok.type) {
            ThinkScriptTokenType.NUMBER -> {
                advance()
                ThinkScriptExpr.NumberLiteral(tok.numberValue, tok.isIntegerLiteral, tok.line, tok.column)
            }
            ThinkScriptTokenType.STRING -> {
                advance()
                ThinkScriptExpr.StringLiteral(tok.lexeme, tok.line, tok.column)
            }
            ThinkScriptTokenType.BOOLEAN -> {
                advance()
                ThinkScriptExpr.BooleanLiteral(tok.boolValue, tok.line, tok.column)
            }
            ThinkScriptTokenType.LPAREN -> {
                advance()
                val inner = parseExpr(depth + 1)
                if (peek().type != ThinkScriptTokenType.RPAREN) {
                    errorAt(peek(), "Expected ')'")
                } else {
                    advance()
                }
                inner
            }
            ThinkScriptTokenType.IDENTIFIER -> {
                advance()
                when {
                    peek().type == ThinkScriptTokenType.LPAREN -> {
                        val args = parseCallArgs(depth)
                        ThinkScriptExpr.CallExpr(
                            siteId = nextSiteId++,
                            name = tok.lexeme,
                            args = args,
                            line = tok.line,
                            column = tok.column
                        )
                    }
                    peek().type == ThinkScriptTokenType.DOT -> {
                        advance() // '.'
                        val memberTok = peek()
                        if (memberTok.type != ThinkScriptTokenType.IDENTIFIER) {
                            errorAt(memberTok, "Expected member name after '${tok.lexeme}.'")
                            ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
                        } else {
                            advance()
                            if (ThinkScriptBuiltins.isDoubleNaN(tok.lexeme, memberTok.lexeme)) {
                                ThinkScriptExpr.NaNLiteral(tok.line, tok.column)
                            } else {
                                ThinkScriptExpr.EnumRefExpr(tok.lexeme, memberTok.lexeme, tok.line, tok.column)
                            }
                        }
                    }
                    else -> ThinkScriptExpr.IdentifierExpr(tok.lexeme, tok.line, tok.column)
                }
            }
            else -> {
                errorAt(tok, "Unexpected token '${tok.lexeme.ifEmpty { tok.type.name }}' in expression")
                advance()
                ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
            }
        }
    }

    private fun parseCallArgs(depth: Int): List<ThinkScriptCallArg> {
        val lparen = advance() // '('
        val args = mutableListOf<ThinkScriptCallArg>()
        if (peek().type == ThinkScriptTokenType.RPAREN) {
            advance()
            return args
        }
        while (!isAtEnd()) {
            val argStart = peek()
            checkDepth(depth + 1, argStart)
            var argName: String? = null
            if (argStart.type == ThinkScriptTokenType.IDENTIFIER && peek(1).type == ThinkScriptTokenType.ASSIGN) {
                argName = advance().lexeme
                advance() // '='
            }
            val expr = parseExpr(depth + 1)
            args += ThinkScriptCallArg(argName, expr, argStart.line, argStart.column)
            if (peek().type == ThinkScriptTokenType.COMMA) {
                advance()
            } else {
                break
            }
        }
        if (peek().type != ThinkScriptTokenType.RPAREN) {
            errorAt(peek(), "Expected ')' to close argument list started at ${lparen.line}:${lparen.column}")
        } else {
            advance()
        }
        return args
    }

    private fun validateExprSemantics(expr: ThinkScriptExpr) {
        when (expr) {
            is ThinkScriptExpr.NumberLiteral,
            is ThinkScriptExpr.StringLiteral,
            is ThinkScriptExpr.BooleanLiteral,
            is ThinkScriptExpr.NaNLiteral,
            is ThinkScriptExpr.ErrorExpr -> Unit

            is ThinkScriptExpr.IdentifierExpr -> {
                val lower = expr.name.lowercase(Locale.ROOT)
                if (!declaredVars.containsKey(lower) && lower !in ThinkScriptBuiltins.BUILTIN_SERIES) {
                    errorAt(expr.line, expr.column, "Undefined identifier '${expr.name}'")
                }
            }

            is ThinkScriptExpr.EnumRefExpr -> {
                val isColor = ThinkScriptBuiltins.resolveEnumColor(expr.namespace, expr.member) != null
                val isStyle = ThinkScriptBuiltins.resolveEnumStyle(expr.namespace, expr.member) != null
                if (!isColor && !isStyle) {
                    errorAt(expr.line, expr.column, "Unknown constant '${expr.namespace}.${expr.member}'")
                }
            }

            is ThinkScriptExpr.UnaryExpr -> validateExprSemantics(expr.operand)

            is ThinkScriptExpr.BinaryExpr -> {
                validateExprSemantics(expr.left)
                validateExprSemantics(expr.right)
            }

            is ThinkScriptExpr.CrossesExpr -> {
                validateExprSemantics(expr.left)
                validateExprSemantics(expr.right)
            }

            is ThinkScriptExpr.IfExpr -> {
                validateExprSemantics(expr.condition)
                validateExprSemantics(expr.thenBranch)
                validateExprSemantics(expr.elseBranch)
            }

            is ThinkScriptExpr.CallExpr -> {
                val callDiag = ThinkScriptBuiltins.validateCall(
                    name = expr.name,
                    argNames = expr.args.map { it.name },
                    line = expr.line,
                    column = expr.column
                )
                if (callDiag != null) {
                    diagnostics += callDiag
                }
                for (arg in expr.args) {
                    validateExprSemantics(arg.expr)
                }
            }

            is ThinkScriptExpr.IndexExpr -> {
                validateExprSemantics(expr.target)
                validateExprSemantics(expr.offset)
            }
        }
    }

    private fun inferInputSpec(name: String, expr: ThinkScriptExpr): ThinkScriptInputSpec {
        return when (expr) {
            is ThinkScriptExpr.BooleanLiteral -> ThinkScriptInputSpec(
                name = name,
                type = ThinkScriptInputType.BOOLEAN,
                defaultValue = expr.value.toString()
            )
            is ThinkScriptExpr.StringLiteral -> ThinkScriptInputSpec(
                name = name,
                type = ThinkScriptInputType.STRING,
                defaultValue = expr.value
            )
            is ThinkScriptExpr.IdentifierExpr -> ThinkScriptInputSpec(
                name = name,
                type = ThinkScriptInputType.STRING,
                defaultValue = expr.name
            )
            is ThinkScriptExpr.NumberLiteral -> {
                if (expr.isInteger) {
                    ThinkScriptInputSpec(name, ThinkScriptInputType.INTEGER, expr.value.toLong().toString())
                } else {
                    ThinkScriptInputSpec(name, ThinkScriptInputType.DOUBLE, expr.value.toString())
                }
            }
            is ThinkScriptExpr.UnaryExpr -> {
                val inner = expr.operand
                if ((expr.op == ThinkScriptUnaryOp.MINUS || expr.op == ThinkScriptUnaryOp.PLUS) &&
                    inner is ThinkScriptExpr.NumberLiteral
                ) {
                    val v = if (expr.op == ThinkScriptUnaryOp.MINUS) -inner.value else inner.value
                    if (inner.isInteger) {
                        ThinkScriptInputSpec(name, ThinkScriptInputType.INTEGER, v.toLong().toString())
                    } else {
                        ThinkScriptInputSpec(name, ThinkScriptInputType.DOUBLE, v.toString())
                    }
                } else {
                    val c = tryEvalConstantNumber(expr)
                    ThinkScriptInputSpec(name, ThinkScriptInputType.DOUBLE, (c ?: Double.NaN).toString())
                }
            }
            else -> {
                val c = tryEvalConstantNumber(expr)
                if (c != null && c.isFinite()) {
                    ThinkScriptInputSpec(name, ThinkScriptInputType.DOUBLE, c.toString())
                } else {
                    ThinkScriptInputSpec(name, ThinkScriptInputType.DOUBLE, "0.0")
                }
            }
        }
    }

    private fun tryEvalConstantNumber(expr: ThinkScriptExpr): Double? {
        return when (expr) {
            is ThinkScriptExpr.NumberLiteral -> expr.value
            is ThinkScriptExpr.NaNLiteral -> Double.NaN
            is ThinkScriptExpr.UnaryExpr -> {
                val v = tryEvalConstantNumber(expr.operand) ?: return null
                when (expr.op) {
                    ThinkScriptUnaryOp.PLUS -> v
                    ThinkScriptUnaryOp.MINUS -> -v
                    ThinkScriptUnaryOp.NOT -> null
                }
            }
            is ThinkScriptExpr.BinaryExpr -> {
                val l = tryEvalConstantNumber(expr.left) ?: return null
                val r = tryEvalConstantNumber(expr.right) ?: return null
                if (!l.isFinite() || !r.isFinite()) return Double.NaN
                when (expr.op) {
                    ThinkScriptBinaryOp.ADD -> l + r
                    ThinkScriptBinaryOp.SUB -> l - r
                    ThinkScriptBinaryOp.MUL -> l * r
                    ThinkScriptBinaryOp.DIV -> if (r == 0.0) Double.NaN else l / r
                    ThinkScriptBinaryOp.MOD -> if (r == 0.0) Double.NaN else l % r
                    else -> null
                }
            }
            else -> null
        }
    }
}
