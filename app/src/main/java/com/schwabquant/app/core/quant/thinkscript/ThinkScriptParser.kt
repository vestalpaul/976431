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
    ASSIGN_VALUE_COLOR,
    SET_LINE_WEIGHT,
    SET_PAINTING_STRATEGY,
    SET_STYLE,
    SET_HIDING,
    HIDE,
    HIDE_BUBBLE,
    HIDE_TITLE,
    DEFINE_COLOR,
    ENABLE_APPROXIMATION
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

    data class DoubleConstLiteral(
        val value: Double,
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

    data class MemberAccessExpr(
        val target: ThinkScriptExpr,
        val member: String,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class MethodCallExpr(
        val target: ThinkScriptExpr,
        val method: String,
        val args: List<ThinkScriptCallArg>,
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

    data class BetweenExpr(
        val value: ThinkScriptExpr,
        val low: ThinkScriptExpr,
        val high: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class CrossesExpr(
        val siteId: Int,
        val isAbove: Boolean?, // null = crosses in either direction
        val left: ThinkScriptExpr,
        val right: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptExpr

    data class WithinExpr(
        val siteId: Int,
        val condition: ThinkScriptExpr,
        val barsExpr: ThinkScriptExpr,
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

    data class FoldExpr(
        val siteId: Int,
        val indexVar: String,
        val startExpr: ThinkScriptExpr,
        val endExpr: ThinkScriptExpr,
        val accVar: String,
        val initExpr: ThinkScriptExpr?,
        val whileCond: ThinkScriptExpr?,
        val bodyExpr: ThinkScriptExpr,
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

    data class ReferenceCallExpr(
        val siteId: Int,
        val studyName: String,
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

internal data class ThinkScriptIfBranch(
    val condition: ThinkScriptExpr,
    val statements: List<ThinkScriptStmt>,
    val line: Int,
    val column: Int
)

internal data class ThinkScriptSwitchCase(
    val matchExpr: ThinkScriptExpr,
    val statements: List<ThinkScriptStmt>,
    val line: Int,
    val column: Int
)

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
        val expr: ThinkScriptExpr?,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class RecStmt(
        val name: String,
        val expr: ThinkScriptExpr?,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class AssignStmt(
        val name: String,
        val expr: ThinkScriptExpr,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class PlotStmt(
        val name: String,
        val expr: ThinkScriptExpr?,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class PlotPropertyStmt(
        val plotName: String,
        val property: ThinkScriptPlotPropertyKind,
        val args: List<ThinkScriptCallArg>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt {
        val arg: ThinkScriptExpr? get() = args.firstOrNull()?.expr
    }

    data class IfStmt(
        val branches: List<ThinkScriptIfBranch>,
        val elseStatements: List<ThinkScriptStmt>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class SwitchStmt(
        val subject: ThinkScriptExpr,
        val cases: List<ThinkScriptSwitchCase>,
        val defaultStatements: List<ThinkScriptStmt>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class ScriptDeclStmt(
        val name: String,
        val inputs: List<InputStmt>,
        val statements: List<ThinkScriptStmt>,
        val plotNamesOrdered: List<String>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt

    data class OverlayCallStmt(
        val kind: String, // lowercase: addcloud, addlabel, addchartbubble, addverticalline, assignpricecolor, assignbackgroundcolor, alert, addorder
        val args: List<ThinkScriptCallArg>,
        override val line: Int,
        override val column: Int
    ) : ThinkScriptStmt
}

internal data class ThinkScriptProgram(
    val placement: ThinkScriptPlacement,
    val hideOnDaily: Boolean,
    val hideOnIntraday: Boolean,
    val declareFlags: Set<ThinkScriptDeclareFlag>,
    val inputs: List<ThinkScriptInputSpec>,
    val scripts: Map<String, ThinkScriptStmt.ScriptDeclStmt>,
    val statements: List<ThinkScriptStmt>,
    val plotNamesOrdered: List<String>,
    val diagnostics: List<ThinkScriptDiagnostic>
)

internal class ThinkScriptParser private constructor(
    private val tokens: List<ThinkScriptToken>,
    initialDiagnostics: List<ThinkScriptDiagnostic>,
    private val options: ThinkScriptEvalOptions
) {
    private enum class VarKind { INPUT, DEF, REC, PLOT }

    private data class VarMeta(
        val displayName: String,
        val kind: VarKind,
        val line: Int,
        val column: Int,
        val enumValues: List<String> = emptyList()
    )

    private class DepthLimitException(val line: Int, val column: Int) : RuntimeException()

    private val diagnostics = initialDiagnostics.toMutableList()
    private val declaredVars = LinkedHashMap<String, VarMeta>()
    private val declaredScripts = LinkedHashMap<String, ThinkScriptStmt.ScriptDeclStmt>()
    private val plotNamesOrdered = mutableListOf<String>()
    private val inputs = mutableListOf<ThinkScriptInputSpec>()
    private val statements = mutableListOf<ThinkScriptStmt>()
    private val declareFlags = linkedSetOf<ThinkScriptDeclareFlag>()
    private val referencedVars = HashSet<String>()

    private var placement = ThinkScriptPlacement.UPPER
    private var hideOnDaily = false
    private var hideOnIntraday = false
    private var activePlotOrder: MutableList<String> = plotNamesOrdered
    private var inScriptBody = false
    private var pos = 0
    private var nextSiteId = 1

    companion object {
        private val CONTEXTUAL_NAME_TOKENS = setOf(
            ThinkScriptTokenType.IDENTIFIER,
            ThinkScriptTokenType.ABOVE,
            ThinkScriptTokenType.BELOW,
            ThinkScriptTokenType.BETWEEN,
            ThinkScriptTokenType.WITHIN,
            ThinkScriptTokenType.BAR,
            ThinkScriptTokenType.BARS,
            ThinkScriptTokenType.DEFAULT,
            ThinkScriptTokenType.TO,
            ThinkScriptTokenType.WITH,
            ThinkScriptTokenType.WHILE,
            ThinkScriptTokenType.DO,
            ThinkScriptTokenType.REFERENCE,
            ThinkScriptTokenType.CROSSES
        )

        private val ENUM_NAMESPACES = setOf(
            "color",
            "paintingstrategy",
            "curve",
            "averagetype",
            "aggregationperiod",
            "pricetype",
            "ordertype",
            "alert",
            "sound",
            "location",
            "chartbubbles",
            "double",
            "numberformat",
            "crossingdirection"
        )

        fun parse(
            sourceCode: String,
            options: ThinkScriptEvalOptions = ThinkScriptEvalOptions()
        ): ThinkScriptProgram {
            val lex = ThinkScriptLexer.tokenize(sourceCode)
            val parser = ThinkScriptParser(lex.tokens, lex.diagnostics, options)
            parser.parseProgram()
            return ThinkScriptProgram(
                placement = parser.placement,
                hideOnDaily = parser.hideOnDaily,
                hideOnIntraday = parser.hideOnIntraday,
                declareFlags = parser.declareFlags.toSet(),
                inputs = parser.inputs.toList(),
                scripts = parser.declaredScripts.toMap(),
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

    private fun isIdentifierLike(tok: ThinkScriptToken): Boolean =
        tok.type in CONTEXTUAL_NAME_TOKENS

    private fun errorAt(tok: ThinkScriptToken, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = tok.line,
            column = tok.column,
            severity = ThinkScriptDiagnosticSeverity.ERROR,
            message = message
        )
    }

    private fun errorAt(line: Int, column: Int, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = line,
            column = column,
            severity = ThinkScriptDiagnosticSeverity.ERROR,
            message = message
        )
    }

    private fun warnAt(tok: ThinkScriptToken, message: String) {
        warnAt(tok.line, tok.column, message)
    }

    private fun warnAt(line: Int, column: Int, message: String) {
        diagnostics += ThinkScriptDiagnostic(
            line = line,
            column = column,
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
            if (cur.type == ThinkScriptTokenType.RBRACE) {
                return
            }
            when (cur.type) {
                ThinkScriptTokenType.DECLARE,
                ThinkScriptTokenType.INPUT,
                ThinkScriptTokenType.DEF,
                ThinkScriptTokenType.REC,
                ThinkScriptTokenType.PLOT,
                ThinkScriptTokenType.SCRIPT,
                ThinkScriptTokenType.IF,
                ThinkScriptTokenType.SWITCH -> return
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
                parseStatement()?.let { statements += it }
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

        // Semantic validation pass (supports def-before-input and hoisted script declarations)
        val localScope = HashSet<String>()
        for (stmt in statements) {
            validateStmtSemantics(stmt, localScope, insideScript = null, localEnumVars = emptyMap())
        }
        detectScriptCycles()

        // Emit non-fatal warnings for unused top-level def variables
        for ((lower, meta) in declaredVars) {
            if (meta.kind == VarKind.DEF && lower !in referencedVars) {
                warnAt(meta.line, meta.column, "Unused variable '${meta.displayName}'")
            }
        }
    }

    private fun parseStatement(): ThinkScriptStmt? {
        val tok = peek()
        return when (tok.type) {
            ThinkScriptTokenType.DECLARE -> {
                parseDeclare()
                null
            }
            ThinkScriptTokenType.INPUT -> parseInput()
            ThinkScriptTokenType.DEF -> parseDefOrRec(isRec = false)
            ThinkScriptTokenType.REC -> parseDefOrRec(isRec = true)
            ThinkScriptTokenType.PLOT -> parsePlot()
            ThinkScriptTokenType.IF -> parseIfStatement()
            ThinkScriptTokenType.SWITCH -> parseSwitchStatement()
            ThinkScriptTokenType.SCRIPT -> parseScriptDeclaration()
            else -> if (isIdentifierLike(tok)) {
                val lower = tok.lower
                when {
                    lower in ThinkScriptBuiltins.TOP_LEVEL_STATEMENT_FUNCTIONS && peek(1).type == ThinkScriptTokenType.LPAREN ->
                        parseOverlayCall(lower)
                    peek(1).type == ThinkScriptTokenType.DOT ->
                        parsePlotProperty()
                    peek(1).type == ThinkScriptTokenType.ASSIGN ->
                        parseAssignStatement()
                    else -> {
                        errorAt(tok, "Unexpected identifier '${tok.lexeme}' at start of statement")
                        synchronizeToNextStatement()
                        null
                    }
                }
            } else {
                errorAt(tok, "Expected statement (declare, input, def, rec, plot, if, switch, script), found '${tok.lexeme}'")
                advance()
                synchronizeToNextStatement()
                null
            }
        }
    }

    private fun parseDeclare() {
        advance() // 'declare'
        val argTok = peek()
        if (!isIdentifierLike(argTok)) {
            errorAt(argTok, "Expected declaration directive after 'declare'")
            synchronizeToNextStatement()
            return
        }
        advance()
        val flag = ThinkScriptEnums.DECLARE_FLAGS[argTok.lower]
        if (flag != null) {
            if (!inScriptBody) {
                declareFlags += flag
                when (flag) {
                    ThinkScriptDeclareFlag.UPPER -> placement = ThinkScriptPlacement.UPPER
                    ThinkScriptDeclareFlag.LOWER -> placement = ThinkScriptPlacement.LOWER
                    ThinkScriptDeclareFlag.HIDE_ON_DAILY -> hideOnDaily = true
                    ThinkScriptDeclareFlag.HIDE_ON_INTRADAY -> hideOnIntraday = true
                    else -> Unit
                }
            }
        } else {
            warnAt(argTok, "Unknown declare directive '${argTok.lexeme}'")
        }
        consumeSemicolon()
    }

    private fun parseInput(targetList: MutableList<ThinkScriptInputSpec> = inputs, scopeMap: MutableMap<String, VarMeta> = declaredVars): ThinkScriptStmt.InputStmt? {
        val kw = advance() // 'input'
        val nameTok = peek()
        if (!isIdentifierLike(nameTok)) {
            errorAt(nameTok, "Expected input variable name")
            synchronizeToNextStatement()
            return null
        }
        advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' after input '${nameTok.lexeme}'")
            synchronizeToNextStatement()
            return null
        }
        advance()

        val spec: ThinkScriptInputSpec
        val defaultExpr: ThinkScriptExpr

        if (peek().type == ThinkScriptTokenType.LBRACE) {
            // Inline enum input: input mode = {default "Fast", "Slow"}; or {default Fast, Slow};
            advance() // '{'
            val enumItems = mutableListOf<String>()
            var defaultItem: String? = null
            while (!isAtEnd() && peek().type != ThinkScriptTokenType.RBRACE) {
                var isDefaultItem = false
                if (peek().type == ThinkScriptTokenType.DEFAULT) {
                    isDefaultItem = true
                    advance()
                }
                val itemTok = peek()
                val itemName = when {
                    itemTok.type == ThinkScriptTokenType.STRING -> {
                        advance()
                        itemTok.lexeme
                    }
                    isIdentifierLike(itemTok) -> {
                        advance()
                        itemTok.lexeme
                    }
                    itemTok.type == ThinkScriptTokenType.NUMBER -> {
                        advance()
                        itemTok.lexeme
                    }
                    itemTok.type == ThinkScriptTokenType.BOOLEAN -> {
                        advance()
                        itemTok.lexeme
                    }
                    else -> {
                        errorAt(itemTok, "Expected enum option inside '{...}'")
                        break
                    }
                }
                enumItems += itemName
                if (isDefaultItem || defaultItem == null) {
                    defaultItem = itemName
                }
                if (peek().type == ThinkScriptTokenType.COMMA) {
                    advance()
                } else {
                    break
                }
            }
            if (peek().type != ThinkScriptTokenType.RBRACE) {
                errorAt(peek(), "Expected '}' to close inline enum input")
            } else {
                advance()
            }
            consumeSemicolon()
            val chosen = defaultItem.orEmpty()
            spec = ThinkScriptInputSpec(
                name = nameTok.lexeme,
                type = ThinkScriptInputType.STRING,
                defaultValue = chosen,
                enumValues = enumItems.toList()
            )
            defaultExpr = ThinkScriptExpr.StringLiteral(chosen, kw.line, kw.column)
        } else {
            defaultExpr = parseExpr(1)
            consumeSemicolon()
            spec = inferInputSpec(nameTok.lexeme, defaultExpr)
        }

        val lower = nameTok.lower
        if (scopeMap.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            scopeMap[lower] = VarMeta(nameTok.lexeme, VarKind.INPUT, nameTok.line, nameTok.column, spec.enumValues)
        }
        targetList += spec
        return ThinkScriptStmt.InputStmt(
            name = nameTok.lexeme,
            spec = spec,
            defaultExpr = defaultExpr,
            line = kw.line,
            column = kw.column
        )
    }

    private fun parseDefOrRec(
        isRec: Boolean,
        scopeMap: MutableMap<String, VarMeta> = declaredVars
    ): ThinkScriptStmt? {
        val kw = advance()
        val nameTok = peek()
        if (!isIdentifierLike(nameTok)) {
            errorAt(nameTok, "Expected variable name after '${kw.lexeme}'")
            synchronizeToNextStatement()
            return null
        }
        advance()

        val lower = nameTok.lower
        if (scopeMap.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            scopeMap[lower] = VarMeta(
                displayName = nameTok.lexeme,
                kind = if (isRec) VarKind.REC else VarKind.DEF,
                line = nameTok.line,
                column = nameTok.column
            )
        }

        val expr: ThinkScriptExpr? = if (peek().type == ThinkScriptTokenType.ASSIGN) {
            advance()
            parseExpr(1)
        } else {
            null
        }
        consumeSemicolon()

        return if (isRec) {
            ThinkScriptStmt.RecStmt(nameTok.lexeme, expr, kw.line, kw.column)
        } else {
            ThinkScriptStmt.DefStmt(nameTok.lexeme, expr, kw.line, kw.column)
        }
    }

    private fun parseAssignStatement(): ThinkScriptStmt.AssignStmt? {
        val nameTok = advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' in assignment to '${nameTok.lexeme}'")
            synchronizeToNextStatement()
            return null
        }
        advance()
        val expr = parseExpr(1)
        consumeSemicolon()
        val lower = nameTok.lower
        if (!declaredVars.containsKey(lower)) {
            // Allow implicit def if not previously declared in strict ToS edge cases, or require prior def/rec.
            // Wait: ToS allows branch assignment to declared def/rec. If undeclared, record as error for strictness.
            errorAt(nameTok, "Undefined variable '${nameTok.lexeme}' in assignment")
        }
        return ThinkScriptStmt.AssignStmt(nameTok.lexeme, expr, nameTok.line, nameTok.column)
    }

    private fun parsePlot(
        scopeMap: MutableMap<String, VarMeta> = declaredVars,
        plotOrder: MutableList<String> = activePlotOrder
    ): ThinkScriptStmt.PlotStmt? {
        val kw = advance()
        val nameTok = peek()
        if (!isIdentifierLike(nameTok)) {
            errorAt(nameTok, "Expected variable name after '${kw.lexeme}'")
            synchronizeToNextStatement()
            return null
        }
        advance()
        val expr: ThinkScriptExpr? = if (peek().type == ThinkScriptTokenType.ASSIGN) {
            advance()
            parseExpr(1)
        } else {
            null
        }
        consumeSemicolon()

        val lower = nameTok.lower
        if (scopeMap.containsKey(lower)) {
            errorAt(nameTok, "Duplicate declaration of '${nameTok.lexeme}'")
        } else {
            scopeMap[lower] = VarMeta(nameTok.lexeme, VarKind.PLOT, nameTok.line, nameTok.column)
        }
        plotOrder += nameTok.lexeme
        return ThinkScriptStmt.PlotStmt(nameTok.lexeme, expr, kw.line, kw.column)
    }

    private fun parseIfStatement(): ThinkScriptStmt.IfStmt {
        val ifTok = advance() // 'if'
        val branches = mutableListOf<ThinkScriptIfBranch>()

        val firstCond = parseExpr(1)
        val firstStmts = parseBlockOrSingleStatement()
        branches += ThinkScriptIfBranch(firstCond, firstStmts, ifTok.line, ifTok.column)

        var elseStmts: List<ThinkScriptStmt> = emptyList()
        while (peek().type == ThinkScriptTokenType.ELSE) {
            val elseTok = advance()
            if (peek().type == ThinkScriptTokenType.IF) {
                val elifTok = advance()
                val cond = parseExpr(1)
                val body = parseBlockOrSingleStatement()
                branches += ThinkScriptIfBranch(cond, body, elifTok.line, elifTok.column)
            } else {
                elseStmts = parseBlockOrSingleStatement()
                break
            }
        }
        return ThinkScriptStmt.IfStmt(branches, elseStmts, ifTok.line, ifTok.column)
    }

    private fun parseSwitchStatement(): ThinkScriptStmt.SwitchStmt {
        val swTok = advance() // 'switch'
        val hasParen = peek().type == ThinkScriptTokenType.LPAREN
        if (hasParen) advance()
        val subject = parseExpr(1)
        if (hasParen) {
            if (peek().type != ThinkScriptTokenType.RPAREN) {
                errorAt(peek(), "Expected ')' after switch subject")
            } else {
                advance()
            }
        }
        if (peek().type != ThinkScriptTokenType.LBRACE) {
            errorAt(peek(), "Expected '{' to open switch statement")
            synchronizeToNextStatement()
            return ThinkScriptStmt.SwitchStmt(subject, emptyList(), emptyList(), swTok.line, swTok.column)
        }
        advance() // '{'

        val cases = mutableListOf<ThinkScriptSwitchCase>()
        val pendingEmptyCaseIndices = mutableListOf<Int>()
        var defaultStmts: List<ThinkScriptStmt> = emptyList()

        while (!isAtEnd() && peek().type != ThinkScriptTokenType.RBRACE) {
            when (peek().type) {
                ThinkScriptTokenType.CASE -> {
                    val caseTok = advance()
                    val matchExpr = parseCaseLabelExpr()
                    if (peek().type != ThinkScriptTokenType.COLON) {
                        errorAt(peek(), "Expected ':' after case label")
                    } else {
                        advance()
                    }
                    val body = parseCaseBodyStatements()
                    if (body.isEmpty()) {
                        pendingEmptyCaseIndices += cases.size
                        cases += ThinkScriptSwitchCase(matchExpr, body, caseTok.line, caseTok.column)
                    } else {
                        for (idx in pendingEmptyCaseIndices) {
                            cases[idx] = cases[idx].copy(statements = body)
                        }
                        pendingEmptyCaseIndices.clear()
                        cases += ThinkScriptSwitchCase(matchExpr, body, caseTok.line, caseTok.column)
                    }
                }
                ThinkScriptTokenType.DEFAULT -> {
                    advance()
                    if (peek().type != ThinkScriptTokenType.COLON) {
                        errorAt(peek(), "Expected ':' after default")
                    } else {
                        advance()
                    }
                    defaultStmts = parseCaseBodyStatements()
                    if (defaultStmts.isNotEmpty() && pendingEmptyCaseIndices.isNotEmpty()) {
                        for (idx in pendingEmptyCaseIndices) {
                            cases[idx] = cases[idx].copy(statements = defaultStmts)
                        }
                        pendingEmptyCaseIndices.clear()
                    }
                }
                ThinkScriptTokenType.SEMICOLON -> advance()
                else -> {
                    errorAt(peek(), "Expected 'case' or 'default' inside switch block")
                    advance()
                }
            }
        }
        if (peek().type != ThinkScriptTokenType.RBRACE) {
            errorAt(peek(), "Expected '}' to close switch statement")
        } else {
            advance()
        }
        if (peek().type == ThinkScriptTokenType.SEMICOLON) advance()
        return ThinkScriptStmt.SwitchStmt(subject, cases, defaultStmts, swTok.line, swTok.column)
    }

    private fun parseCaseLabelExpr(): ThinkScriptExpr {
        val tok = peek()
        if (tok.type == ThinkScriptTokenType.STRING) {
            advance()
            return ThinkScriptExpr.StringLiteral(tok.lexeme, tok.line, tok.column)
        }
        if (isIdentifierLike(tok) && peek(1).type == ThinkScriptTokenType.COLON) {
            // Bare case label matching inline enum or string/identifier
            advance()
            return ThinkScriptExpr.IdentifierExpr(tok.lexeme, tok.line, tok.column)
        }
        return parseExpr(1)
    }

    private fun parseCaseBodyStatements(): List<ThinkScriptStmt> {
        val out = mutableListOf<ThinkScriptStmt>()
        while (!isAtEnd() &&
            peek().type != ThinkScriptTokenType.CASE &&
            peek().type != ThinkScriptTokenType.DEFAULT &&
            peek().type != ThinkScriptTokenType.RBRACE
        ) {
            if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                advance()
                continue
            }
            parseStatement()?.let { out += it }
        }
        return out
    }

    private fun parseBlockOrSingleStatement(): List<ThinkScriptStmt> {
        if (peek().type == ThinkScriptTokenType.LBRACE) {
            advance() // '{'
            val stmts = mutableListOf<ThinkScriptStmt>()
            while (!isAtEnd() && peek().type != ThinkScriptTokenType.RBRACE) {
                if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                    advance()
                    continue
                }
                parseStatement()?.let { stmts += it }
            }
            if (peek().type != ThinkScriptTokenType.RBRACE) {
                errorAt(peek(), "Expected '}' to close block")
            } else {
                advance()
            }
            if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                advance()
            }
            return stmts
        }
        val single = parseStatement()
        return if (single != null) listOf(single) else emptyList()
    }

    private fun parseScriptDeclaration(): ThinkScriptStmt.ScriptDeclStmt? {
        val kw = advance() // 'script'
        val nameTok = peek()
        if (!isIdentifierLike(nameTok)) {
            errorAt(nameTok, "Expected script name after 'script'")
            synchronizeToNextStatement()
            return null
        }
        advance()
        if (peek().type != ThinkScriptTokenType.LBRACE) {
            errorAt(peek(), "Expected '{' to start script '${nameTok.lexeme}' body")
            synchronizeToNextStatement()
            return null
        }
        advance() // '{'

        // Script has isolated local scope
        val savedVars = LinkedHashMap(declaredVars)
        val savedPlotOrder = activePlotOrder
        val savedInScript = inScriptBody
        declaredVars.clear()
        val scriptInputs = mutableListOf<ThinkScriptStmt.InputStmt>()
        val scriptInputSpecs = mutableListOf<ThinkScriptInputSpec>()
        val scriptPlots = mutableListOf<String>()
        val scriptStmts = mutableListOf<ThinkScriptStmt>()
        activePlotOrder = scriptPlots
        inScriptBody = true

        try {
            while (!isAtEnd() && peek().type != ThinkScriptTokenType.RBRACE) {
                if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                    advance()
                    continue
                }
                when (peek().type) {
                    ThinkScriptTokenType.INPUT -> parseInput(scriptInputSpecs, declaredVars)?.let {
                        scriptInputs += it
                        scriptStmts += it
                    }
                    ThinkScriptTokenType.DEF -> parseDefOrRec(isRec = false, declaredVars)?.let { scriptStmts += it }
                    ThinkScriptTokenType.REC -> parseDefOrRec(isRec = true, declaredVars)?.let { scriptStmts += it }
                    ThinkScriptTokenType.PLOT -> parsePlot(declaredVars, scriptPlots)?.let { scriptStmts += it }
                    ThinkScriptTokenType.IF -> scriptStmts += parseIfStatement()
                    ThinkScriptTokenType.SWITCH -> scriptStmts += parseSwitchStatement()
                    else -> if (isIdentifierLike(peek())) {
                        val tok = peek()
                        if (peek(1).type == ThinkScriptTokenType.ASSIGN) {
                            parseAssignStatement()?.let { scriptStmts += it }
                        } else if (peek(1).type == ThinkScriptTokenType.DOT) {
                            parsePlotProperty()?.let { scriptStmts += it }
                        } else if (tok.lower in ThinkScriptBuiltins.TOP_LEVEL_STATEMENT_FUNCTIONS && peek(1).type == ThinkScriptTokenType.LPAREN) {
                            parseOverlayCall(tok.lower).let { scriptStmts += it }
                        } else {
                            errorAt(tok, "Unexpected statement inside script '${nameTok.lexeme}'")
                            synchronizeToNextStatement()
                        }
                    } else {
                        errorAt(peek(), "Unexpected token inside script '${nameTok.lexeme}'")
                        advance()
                        synchronizeToNextStatement()
                    }
                }
            }
            if (peek().type != ThinkScriptTokenType.RBRACE) {
                errorAt(peek(), "Expected '}' to close script '${nameTok.lexeme}'")
            } else {
                advance()
            }
            if (peek().type == ThinkScriptTokenType.SEMICOLON) {
                advance()
            }
        } finally {
            // Restore outer scope
            declaredVars.clear()
            declaredVars.putAll(savedVars)
            activePlotOrder = savedPlotOrder
            inScriptBody = savedInScript
        }

        val decl = ThinkScriptStmt.ScriptDeclStmt(
            name = nameTok.lexeme,
            inputs = scriptInputs,
            statements = scriptStmts,
            plotNamesOrdered = scriptPlots,
            line = kw.line,
            column = kw.column
        )
        declaredScripts[nameTok.lower] = decl
        return decl
    }

    private fun parsePlotProperty(): ThinkScriptStmt.PlotPropertyStmt? {
        val plotTok = advance()
        advance() // '.'
        val methodTok = peek()
        if (!isIdentifierLike(methodTok)) {
            errorAt(methodTok, "Expected plot property method name after '.'")
            synchronizeToNextStatement()
            return null
        }
        advance()
        if (peek().type != ThinkScriptTokenType.LPAREN) {
            errorAt(peek(), "Expected '(' after '${methodTok.lexeme}'")
            synchronizeToNextStatement()
            return null
        }
        val args = parseCallArgs(1)
        consumeSemicolon()

        val plotLower = plotTok.lower
        if (declaredVars[plotLower]?.kind != VarKind.PLOT) {
            errorAt(plotTok, "'${plotTok.lexeme}' is not a declared plot")
        }

        val kind = when (methodTok.lower) {
            "setdefaultcolor" -> ThinkScriptPlotPropertyKind.SET_DEFAULT_COLOR
            "assignvaluecolor" -> ThinkScriptPlotPropertyKind.ASSIGN_VALUE_COLOR
            "setlineweight" -> ThinkScriptPlotPropertyKind.SET_LINE_WEIGHT
            "setpaintingstrategy" -> ThinkScriptPlotPropertyKind.SET_PAINTING_STRATEGY
            "setstyle" -> ThinkScriptPlotPropertyKind.SET_STYLE
            "sethiding" -> ThinkScriptPlotPropertyKind.SET_HIDING
            "hide" -> ThinkScriptPlotPropertyKind.HIDE
            "hidebubble" -> ThinkScriptPlotPropertyKind.HIDE_BUBBLE
            "hidetitle" -> ThinkScriptPlotPropertyKind.HIDE_TITLE
            "definecolor" -> ThinkScriptPlotPropertyKind.DEFINE_COLOR
            "enableapproximation" -> ThinkScriptPlotPropertyKind.ENABLE_APPROXIMATION
            else -> {
                errorAt(methodTok, "Unknown plot method '${methodTok.lexeme}'")
                return null
            }
        }

        when (kind) {
            ThinkScriptPlotPropertyKind.HIDE,
            ThinkScriptPlotPropertyKind.HIDE_BUBBLE,
            ThinkScriptPlotPropertyKind.HIDE_TITLE,
            ThinkScriptPlotPropertyKind.ENABLE_APPROXIMATION -> {
                if (args.isNotEmpty()) {
                    errorAt(methodTok, "${methodTok.lexeme}() takes no arguments")
                }
            }
            ThinkScriptPlotPropertyKind.DEFINE_COLOR -> {
                if (args.size != 2) {
                    errorAt(methodTok, "DefineColor() requires 2 arguments (name, color)")
                    return null
                }
            }
            else -> {
                if (args.size != 1) {
                    errorAt(methodTok, "${methodTok.lexeme}() requires exactly 1 argument")
                    return null
                }
            }
        }

        return ThinkScriptStmt.PlotPropertyStmt(
            plotName = plotTok.lexeme,
            property = kind,
            args = args,
            line = plotTok.line,
            column = plotTok.column
        )
    }

    private fun parseOverlayCall(kindLower: String): ThinkScriptStmt.OverlayCallStmt {
        val tok = advance()
        val args = parseCallArgs(1)
        consumeSemicolon()
        val validRange = when (kindLower) {
            "addcloud" -> 2..5
            "addlabel" -> 2..4
            "addchartbubble" -> 3..5
            "addverticalline" -> 1..5
            "assignpricecolor", "assignbackgroundcolor" -> 1..1
            "defineglobalcolor" -> 2..2
            "alert" -> 2..4
            "addorder" -> 2..7
            else -> 0..10
        }
        if (args.size !in validRange) {
            errorAt(tok, "${tok.lexeme} requires ${validRange.first} to ${validRange.last} arguments, found ${args.size}")
        }
        return ThinkScriptStmt.OverlayCallStmt(kindLower, args, tok.line, tok.column)
    }

    private fun checkDepth(depth: Int, tok: ThinkScriptToken) {
        if (depth > ThinkScriptLimits.MAX_AST_DEPTH) {
            throw DepthLimitException(tok.line, tok.column)
        }
    }

    private fun isFunctionalIf(): Boolean {
        if (peek(0).type != ThinkScriptTokenType.IF || peek(1).type != ThinkScriptTokenType.LPAREN) {
            return false
        }
        var idx = 2
        var parenDepth = 1
        var sawTopLevelComma = false
        while (true) {
            val t = peek(idx)
            if (t.type == ThinkScriptTokenType.EOF) break
            when (t.type) {
                ThinkScriptTokenType.LPAREN -> parenDepth++
                ThinkScriptTokenType.RPAREN -> {
                    parenDepth--
                    if (parenDepth == 0) {
                        val after = peek(idx + 1)
                        if (after.type == ThinkScriptTokenType.THEN) {
                            return false
                        }
                        return sawTopLevelComma
                    }
                }
                ThinkScriptTokenType.COMMA -> if (parenDepth == 1) sawTopLevelComma = true
                else -> Unit
            }
            idx++
        }
        return sawTopLevelComma
    }

    private fun parseExpr(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        if (tok.type == ThinkScriptTokenType.IF && !isFunctionalIf()) {
            return parseInlineIfExpr(depth)
        }
        if (tok.type == ThinkScriptTokenType.FOLD) {
            return parseFoldExpr(depth)
        }
        return parseOr(depth)
    }

    private fun parseIfExpr(depth: Int): ThinkScriptExpr {
        val tok = peek()
        if (isFunctionalIf()) {
            advance() // 'if'
            val args = parseCallArgs(depth)
            if (args.size != 3) {
                errorAt(tok, "Functional if(cond, trueExpr, falseExpr) requires 3 arguments, found ${args.size}")
                return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
            }
            return ThinkScriptExpr.IfExpr(
                condition = args[0].expr,
                thenBranch = args[1].expr,
                elseBranch = args[2].expr,
                line = tok.line,
                column = tok.column
            )
        }
        return parseInlineIfExpr(depth)
    }

    private fun parseInlineIfExpr(depth: Int): ThinkScriptExpr {
        val tok = advance() // 'if'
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

    private fun parseFoldExpr(depth: Int): ThinkScriptExpr {
        val foldTok = advance() // 'fold'
        val idxTok = peek()
        if (!isIdentifierLike(idxTok)) {
            errorAt(idxTok, "Expected loop index variable after 'fold'")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        if (peek().type != ThinkScriptTokenType.ASSIGN) {
            errorAt(peek(), "Expected '=' in fold loop")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        val startExpr = parseExpr(depth + 1)
        if (peek().type != ThinkScriptTokenType.TO) {
            errorAt(peek(), "Expected 'to' in fold loop")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        val endExpr = parseExpr(depth + 1)
        if (peek().type != ThinkScriptTokenType.WITH) {
            errorAt(peek(), "Expected 'with' in fold loop")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        val accTok = peek()
        if (!isIdentifierLike(accTok)) {
            errorAt(accTok, "Expected accumulator variable after 'with'")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        val initExpr = if (peek().type == ThinkScriptTokenType.ASSIGN) {
            advance()
            parseExpr(depth + 1)
        } else {
            null
        }
        val whileCond = if (peek().type == ThinkScriptTokenType.WHILE) {
            advance()
            parseExpr(depth + 1)
        } else {
            null
        }
        if (peek().type != ThinkScriptTokenType.DO) {
            errorAt(peek(), "Expected 'do' in fold loop")
            return ThinkScriptExpr.ErrorExpr(foldTok.line, foldTok.column)
        }
        advance()
        val bodyExpr = parseExpr(depth + 1)
        return ThinkScriptExpr.FoldExpr(
            siteId = nextSiteId++,
            indexVar = idxTok.lexeme,
            startExpr = startExpr,
            endExpr = endExpr,
            accVar = accTok.lexeme,
            initExpr = initExpr,
            whileCond = whileCond,
            bodyExpr = bodyExpr,
            line = foldTok.line,
            column = foldTok.column
        )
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
        return parseWithin(depth)
    }

    private fun parseWithin(depth: Int): ThinkScriptExpr {
        var expr = parseComparison(depth)
        if (peek().type == ThinkScriptTokenType.WITHIN) {
            val wTok = advance()
            val barsExpr = parseAdditive(depth + 1)
            if (peek().type == ThinkScriptTokenType.BAR || peek().type == ThinkScriptTokenType.BARS) {
                advance()
            }
            expr = ThinkScriptExpr.WithinExpr(
                siteId = nextSiteId++,
                condition = expr,
                barsExpr = barsExpr,
                line = wTok.line,
                column = wTok.column
            )
        }
        return expr
    }

    private fun parseComparison(depth: Int): ThinkScriptExpr {
        var left = parseAdditive(depth)
        var chain = 0
        while (true) {
            val tok = peek()
            if (tok.type == ThinkScriptTokenType.BETWEEN) {
                advance()
                chain++
                checkDepth(depth + chain, tok)
                val low = parseAdditive(depth + chain)
                if (peek().type != ThinkScriptTokenType.AND) {
                    errorAt(peek(), "Expected 'and' inside 'between ... and ...'")
                    return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
                }
                advance()
                val high = parseAdditive(depth + chain)
                left = ThinkScriptExpr.BetweenExpr(left, low, high, tok.line, tok.column)
                continue
            }
            if (tok.type == ThinkScriptTokenType.CROSSES) {
                advance()
                chain++
                checkDepth(depth + chain, tok)
                val dirTok = peek()
                val isAbove: Boolean? = when (dirTok.type) {
                    ThinkScriptTokenType.ABOVE -> {
                        advance()
                        true
                    }
                    ThinkScriptTokenType.BELOW -> {
                        advance()
                        false
                    }
                    else -> null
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
        while (true) {
            when (peek().type) {
                ThinkScriptTokenType.LBRACKET -> {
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
                        if (!options.allowLookAhead) {
                            errorAt(
                                offsetExpr.line,
                                offsetExpr.column,
                                "Negative or look-ahead bar offset is not allowed"
                            )
                        } else {
                            warnAt(
                                offsetExpr.line,
                                offsetExpr.column,
                                "Look-ahead offset used (chart display only)"
                            )
                        }
                    }
                    expr = ThinkScriptExpr.IndexExpr(
                        siteId = nextSiteId++,
                        target = expr,
                        offset = offsetExpr,
                        line = lbr.line,
                        column = lbr.column
                    )
                }
                ThinkScriptTokenType.DOT -> {
                    val dot = advance()
                    chain++
                    checkDepth(depth + chain, dot)
                    val memberTok = peek()
                    if (!isIdentifierLike(memberTok) && memberTok.type != ThinkScriptTokenType.BOOLEAN) {
                        errorAt(memberTok, "Expected member name after '.'")
                        return ThinkScriptExpr.ErrorExpr(dot.line, dot.column)
                    }
                    advance()
                    if (peek().type == ThinkScriptTokenType.LPAREN) {
                        val args = parseCallArgs(depth + chain)
                        expr = ThinkScriptExpr.MethodCallExpr(
                            target = expr,
                            method = memberTok.lexeme,
                            args = args,
                            line = memberTok.line,
                            column = memberTok.column
                        )
                    } else if (expr is ThinkScriptExpr.IdentifierExpr &&
                        expr.name.lowercase(Locale.ROOT) in ENUM_NAMESPACES
                    ) {
                        val ns = expr.name
                        val doubleVal = ThinkScriptEnums.resolveDoubleConstant(ns, memberTok.lexeme)
                        expr = if (doubleVal != null && doubleVal.isNaN()) {
                            ThinkScriptExpr.NaNLiteral(expr.line, expr.column)
                        } else if (doubleVal != null) {
                            ThinkScriptExpr.DoubleConstLiteral(doubleVal, expr.line, expr.column)
                        } else {
                            ThinkScriptExpr.EnumRefExpr(ns, memberTok.lexeme, expr.line, expr.column)
                        }
                    } else {
                        expr = ThinkScriptExpr.MemberAccessExpr(
                            target = expr,
                            member = memberTok.lexeme,
                            line = memberTok.line,
                            column = memberTok.column
                        )
                    }
                }
                else -> break
            }
        }
        return expr
    }

    private fun parsePrimary(depth: Int): ThinkScriptExpr {
        val tok = peek()
        checkDepth(depth, tok)
        return when {
            tok.type == ThinkScriptTokenType.NUMBER -> {
                advance()
                ThinkScriptExpr.NumberLiteral(tok.numberValue, tok.isIntegerLiteral, tok.line, tok.column)
            }
            tok.type == ThinkScriptTokenType.STRING -> {
                advance()
                ThinkScriptExpr.StringLiteral(tok.lexeme, tok.line, tok.column)
            }
            tok.type == ThinkScriptTokenType.BOOLEAN -> {
                advance()
                ThinkScriptExpr.BooleanLiteral(tok.boolValue, tok.line, tok.column)
            }
            tok.type == ThinkScriptTokenType.IF -> parseIfExpr(depth)
            tok.type == ThinkScriptTokenType.FOLD -> parseFoldExpr(depth)
            tok.type == ThinkScriptTokenType.LPAREN -> {
                advance()
                val inner = parseExpr(depth + 1)
                if (peek().type != ThinkScriptTokenType.RPAREN) {
                    errorAt(peek(), "Expected ')'")
                } else {
                    advance()
                }
                inner
            }
            tok.type == ThinkScriptTokenType.REFERENCE && isIdentifierLike(peek(1)) -> {
                advance()
                val studyTok = peek()
                if (!isIdentifierLike(studyTok)) {
                    errorAt(studyTok, "Expected study name after 'reference'")
                    return ThinkScriptExpr.ErrorExpr(tok.line, tok.column)
                }
                advance()
                val args = if (peek().type == ThinkScriptTokenType.LPAREN) {
                    parseCallArgs(depth + 1)
                } else {
                    emptyList()
                }
                ThinkScriptExpr.ReferenceCallExpr(
                    siteId = nextSiteId++,
                    studyName = studyTok.lexeme,
                    args = args,
                    line = tok.line,
                    column = tok.column
                )
            }
            isIdentifierLike(tok) -> {
                advance()
                if (peek().type == ThinkScriptTokenType.LPAREN) {
                    val args = parseCallArgs(depth)
                    ThinkScriptExpr.CallExpr(
                        siteId = nextSiteId++,
                        name = tok.lexeme,
                        args = args,
                        line = tok.line,
                        column = tok.column
                    )
                } else {
                    ThinkScriptExpr.IdentifierExpr(tok.lexeme, tok.line, tok.column)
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
            if ((isIdentifierLike(argStart) || argStart.type == ThinkScriptTokenType.STRING) &&
                peek(1).type == ThinkScriptTokenType.ASSIGN
            ) {
                argName = advance().lexeme.trim().replace(Regex("[\\s\\u00A0]+"), "_")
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

    private fun validateStmtSemantics(
        stmt: ThinkScriptStmt,
        localScope: MutableSet<String>,
        insideScript: ThinkScriptStmt.ScriptDeclStmt?,
        localEnumVars: Map<String, List<String>> = emptyMap()
    ) {
        when (stmt) {
            is ThinkScriptStmt.InputStmt -> {
                validateExprSemantics(stmt.defaultExpr, localScope, insideScript, countRefs = false, localEnumVars = localEnumVars)
            }
            is ThinkScriptStmt.DefStmt -> {
                stmt.expr?.let { validateExprSemantics(it, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars) }
            }
            is ThinkScriptStmt.RecStmt -> {
                stmt.expr?.let { validateExprSemantics(it, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars) }
            }
            is ThinkScriptStmt.AssignStmt -> {
                validateExprSemantics(stmt.expr, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
            }
            is ThinkScriptStmt.PlotStmt -> {
                stmt.expr?.let { validateExprSemantics(it, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars) }
            }
            is ThinkScriptStmt.PlotPropertyStmt -> {
                for (arg in stmt.args) {
                    validateExprSemantics(arg.expr, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
                }
            }
            is ThinkScriptStmt.IfStmt -> {
                for (b in stmt.branches) {
                    validateExprSemantics(b.condition, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
                    for (s in b.statements) validateStmtSemantics(s, localScope, insideScript, localEnumVars)
                }
                for (s in stmt.elseStatements) validateStmtSemantics(s, localScope, insideScript, localEnumVars)
            }
            is ThinkScriptStmt.SwitchStmt -> {
                validateExprSemantics(stmt.subject, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
                for (c in stmt.cases) {
                    val isBareEnumCase = c.matchExpr is ThinkScriptExpr.IdentifierExpr &&
                        c.matchExpr.name.lowercase(Locale.ROOT) !in declaredVars &&
                        c.matchExpr.name.lowercase(Locale.ROOT) !in localScope
                    if (!isBareEnumCase) {
                        validateExprSemantics(c.matchExpr, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
                    }
                    for (s in c.statements) validateStmtSemantics(s, localScope, insideScript, localEnumVars)
                }
                for (s in stmt.defaultStatements) validateStmtSemantics(s, localScope, insideScript, localEnumVars)
            }
            is ThinkScriptStmt.ScriptDeclStmt -> {
                val scriptVars = HashSet<String>()
                val scriptEnums = HashMap<String, List<String>>()
                for (inStmt in stmt.inputs) {
                    val inLower = inStmt.name.lowercase(Locale.ROOT)
                    scriptVars += inLower
                    if (inStmt.spec.enumValues.isNotEmpty()) {
                        scriptEnums[inLower] = inStmt.spec.enumValues
                    }
                }
                for (s in stmt.statements) {
                    when (s) {
                        is ThinkScriptStmt.DefStmt -> scriptVars += s.name.lowercase(Locale.ROOT)
                        is ThinkScriptStmt.RecStmt -> scriptVars += s.name.lowercase(Locale.ROOT)
                        is ThinkScriptStmt.PlotStmt -> scriptVars += s.name.lowercase(Locale.ROOT)
                        else -> Unit
                    }
                }
                for (s in stmt.statements) {
                    validateStmtSemantics(s, scriptVars, insideScript = stmt, localEnumVars = scriptEnums)
                }
            }
            is ThinkScriptStmt.OverlayCallStmt -> {
                for (arg in stmt.args) {
                    validateExprSemantics(arg.expr, localScope, insideScript, countRefs = true, localEnumVars = localEnumVars)
                }
            }
        }
    }

    private fun validateExprSemantics(
        expr: ThinkScriptExpr,
        localScope: MutableSet<String>,
        insideScript: ThinkScriptStmt.ScriptDeclStmt?,
        countRefs: Boolean,
        localEnumVars: Map<String, List<String>> = emptyMap()
    ) {
        when (expr) {
            is ThinkScriptExpr.NumberLiteral,
            is ThinkScriptExpr.StringLiteral,
            is ThinkScriptExpr.BooleanLiteral,
            is ThinkScriptExpr.NaNLiteral,
            is ThinkScriptExpr.DoubleConstLiteral,
            is ThinkScriptExpr.ErrorExpr -> Unit

            is ThinkScriptExpr.IdentifierExpr -> {
                val lower = expr.name.lowercase(Locale.ROOT)
                if (countRefs && insideScript == null) {
                    referencedVars += lower
                }
                val inOuter = insideScript == null && declaredVars.containsKey(lower)
                val inLocal = lower in localScope
                val isBuiltin = lower in ThinkScriptBuiltins.BUILTIN_SERIES
                if (!inOuter && !inLocal && !isBuiltin) {
                    errorAt(expr.line, expr.column, "Undefined identifier '${expr.name}'")
                }
            }

            is ThinkScriptExpr.EnumRefExpr -> {
                if (!ThinkScriptEnums.isKnownEnumReference(expr.namespace, expr.member)) {
                    errorAt(expr.line, expr.column, "Unknown constant '${expr.namespace}.${expr.member}'")
                }
            }

            is ThinkScriptExpr.MemberAccessExpr -> {
                if (expr.target is ThinkScriptExpr.IdentifierExpr) {
                    val targetLower = expr.target.name.lowercase(Locale.ROOT)
                    val enumValues = if (insideScript != null) {
                        localEnumVars[targetLower]
                    } else {
                        declaredVars[targetLower]?.enumValues
                    }
                    if (!enumValues.isNullOrEmpty()) {
                        if (countRefs && insideScript == null) referencedVars += targetLower
                        val matched = enumValues.any { it.equals(expr.member, ignoreCase = true) }
                        if (!matched) {
                            errorAt(expr.line, expr.column, "Unknown enum option '${expr.member}' on input '${expr.target.name}'")
                        }
                        return
                    }
                }
                validateExprSemantics(expr.target, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.MethodCallExpr -> {
                validateExprSemantics(expr.target, localScope, insideScript, countRefs, localEnumVars)
                for (arg in expr.args) {
                    validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                }
            }

            is ThinkScriptExpr.UnaryExpr -> validateExprSemantics(expr.operand, localScope, insideScript, countRefs, localEnumVars)

            is ThinkScriptExpr.BinaryExpr -> {
                validateExprSemantics(expr.left, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.right, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.BetweenExpr -> {
                validateExprSemantics(expr.value, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.low, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.high, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.CrossesExpr -> {
                validateExprSemantics(expr.left, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.right, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.WithinExpr -> {
                validateExprSemantics(expr.condition, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.barsExpr, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.IfExpr -> {
                validateExprSemantics(expr.condition, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.thenBranch, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.elseBranch, localScope, insideScript, countRefs, localEnumVars)
            }

            is ThinkScriptExpr.FoldExpr -> {
                validateExprSemantics(expr.startExpr, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.endExpr, localScope, insideScript, countRefs, localEnumVars)
                expr.initExpr?.let { validateExprSemantics(it, localScope, insideScript, countRefs, localEnumVars) }
                val idxLower = expr.indexVar.lowercase(Locale.ROOT)
                val accLower = expr.accVar.lowercase(Locale.ROOT)
                val addedIdx = localScope.add(idxLower)
                val addedAcc = localScope.add(accLower)
                try {
                    expr.whileCond?.let { validateExprSemantics(it, localScope, insideScript, countRefs, localEnumVars) }
                    validateExprSemantics(expr.bodyExpr, localScope, insideScript, countRefs, localEnumVars)
                } finally {
                    if (addedIdx) localScope.remove(idxLower)
                    if (addedAcc) localScope.remove(accLower)
                }
            }

            is ThinkScriptExpr.CallExpr -> {
                val lower = expr.name.lowercase(Locale.ROOT)
                if (declaredScripts.containsKey(lower)) {
                    for (arg in expr.args) {
                        validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                    }
                } else if (ThinkScriptBuiltins.hasBuiltinFunction(lower)) {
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
                        validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                    }
                } else if (ThinkScriptReferenceStudies.isSupportedStudy(lower)) {
                    for (arg in expr.args) {
                        validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                    }
                } else {
                    errorAt(expr.line, expr.column, "Unknown function '${expr.name}'")
                    for (arg in expr.args) {
                        validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                    }
                }
            }

            is ThinkScriptExpr.ReferenceCallExpr -> {
                if (!ThinkScriptReferenceStudies.isSupportedStudy(expr.studyName)) {
                    errorAt(expr.line, expr.column, "Unknown reference study '${expr.studyName}'")
                }
                for (arg in expr.args) {
                    validateExprSemantics(arg.expr, localScope, insideScript, countRefs, localEnumVars)
                }
            }

            is ThinkScriptExpr.IndexExpr -> {
                validateExprSemantics(expr.target, localScope, insideScript, countRefs, localEnumVars)
                validateExprSemantics(expr.offset, localScope, insideScript, countRefs, localEnumVars)
            }
        }
    }

    private fun detectScriptCycles() {
        if (declaredScripts.isEmpty()) return
        val state = HashMap<String, Int>() // 0/null = unvisited, 1 = visiting, 2 = visited

        fun dfs(scriptLower: String) {
            state[scriptLower] = 1
            val decl = declaredScripts[scriptLower] ?: return
            val calls = mutableListOf<ThinkScriptExpr.CallExpr>()
            collectScriptCallsInStmts(decl.statements, calls)
            for (call in calls) {
                val targetLower = call.name.lowercase(Locale.ROOT)
                if (!declaredScripts.containsKey(targetLower)) continue
                when (state[targetLower] ?: 0) {
                    1 -> errorAt(call.line, call.column, "Recursive script call '${call.name}' is not allowed")
                    0 -> dfs(targetLower)
                }
            }
            state[scriptLower] = 2
        }

        for (scriptLower in declaredScripts.keys) {
            if ((state[scriptLower] ?: 0) == 0) {
                dfs(scriptLower)
            }
        }
    }

    private fun collectScriptCallsInStmts(stmts: List<ThinkScriptStmt>, out: MutableList<ThinkScriptExpr.CallExpr>) {
        for (stmt in stmts) {
            when (stmt) {
                is ThinkScriptStmt.InputStmt -> collectScriptCallsInExpr(stmt.defaultExpr, out)
                is ThinkScriptStmt.DefStmt -> stmt.expr?.let { collectScriptCallsInExpr(it, out) }
                is ThinkScriptStmt.RecStmt -> stmt.expr?.let { collectScriptCallsInExpr(it, out) }
                is ThinkScriptStmt.AssignStmt -> collectScriptCallsInExpr(stmt.expr, out)
                is ThinkScriptStmt.PlotStmt -> stmt.expr?.let { collectScriptCallsInExpr(it, out) }
                is ThinkScriptStmt.PlotPropertyStmt -> stmt.args.forEach { collectScriptCallsInExpr(it.expr, out) }
                is ThinkScriptStmt.IfStmt -> {
                    stmt.branches.forEach { b ->
                        collectScriptCallsInExpr(b.condition, out)
                        collectScriptCallsInStmts(b.statements, out)
                    }
                    collectScriptCallsInStmts(stmt.elseStatements, out)
                }
                is ThinkScriptStmt.SwitchStmt -> {
                    collectScriptCallsInExpr(stmt.subject, out)
                    stmt.cases.forEach { c ->
                        collectScriptCallsInExpr(c.matchExpr, out)
                        collectScriptCallsInStmts(c.statements, out)
                    }
                    collectScriptCallsInStmts(stmt.defaultStatements, out)
                }
                is ThinkScriptStmt.ScriptDeclStmt -> Unit
                is ThinkScriptStmt.OverlayCallStmt -> stmt.args.forEach { collectScriptCallsInExpr(it.expr, out) }
            }
        }
    }

    private fun collectScriptCallsInExpr(expr: ThinkScriptExpr, out: MutableList<ThinkScriptExpr.CallExpr>) {
        when (expr) {
            is ThinkScriptExpr.CallExpr -> {
                out += expr
                expr.args.forEach { collectScriptCallsInExpr(it.expr, out) }
            }
            is ThinkScriptExpr.ReferenceCallExpr -> expr.args.forEach { collectScriptCallsInExpr(it.expr, out) }
            is ThinkScriptExpr.MethodCallExpr -> {
                collectScriptCallsInExpr(expr.target, out)
                expr.args.forEach { collectScriptCallsInExpr(it.expr, out) }
            }
            is ThinkScriptExpr.MemberAccessExpr -> collectScriptCallsInExpr(expr.target, out)
            is ThinkScriptExpr.UnaryExpr -> collectScriptCallsInExpr(expr.operand, out)
            is ThinkScriptExpr.BinaryExpr -> {
                collectScriptCallsInExpr(expr.left, out)
                collectScriptCallsInExpr(expr.right, out)
            }
            is ThinkScriptExpr.BetweenExpr -> {
                collectScriptCallsInExpr(expr.value, out)
                collectScriptCallsInExpr(expr.low, out)
                collectScriptCallsInExpr(expr.high, out)
            }
            is ThinkScriptExpr.CrossesExpr -> {
                collectScriptCallsInExpr(expr.left, out)
                collectScriptCallsInExpr(expr.right, out)
            }
            is ThinkScriptExpr.WithinExpr -> {
                collectScriptCallsInExpr(expr.condition, out)
                collectScriptCallsInExpr(expr.barsExpr, out)
            }
            is ThinkScriptExpr.IfExpr -> {
                collectScriptCallsInExpr(expr.condition, out)
                collectScriptCallsInExpr(expr.thenBranch, out)
                collectScriptCallsInExpr(expr.elseBranch, out)
            }
            is ThinkScriptExpr.FoldExpr -> {
                collectScriptCallsInExpr(expr.startExpr, out)
                collectScriptCallsInExpr(expr.endExpr, out)
                expr.initExpr?.let { collectScriptCallsInExpr(it, out) }
                expr.whileCond?.let { collectScriptCallsInExpr(it, out) }
                collectScriptCallsInExpr(expr.bodyExpr, out)
            }
            is ThinkScriptExpr.IndexExpr -> {
                collectScriptCallsInExpr(expr.target, out)
                collectScriptCallsInExpr(expr.offset, out)
            }
            else -> Unit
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
            is ThinkScriptExpr.EnumRefExpr -> ThinkScriptInputSpec(
                name = name,
                type = ThinkScriptInputType.STRING,
                defaultValue = "${expr.namespace}.${expr.member}"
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
            is ThinkScriptExpr.DoubleConstLiteral -> expr.value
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
