package com.schwabquant.app.core.quant.thinkscript

import java.util.Locale

enum class ThinkScriptTokenType {
    IDENTIFIER,
    NUMBER,
    STRING,
    BOOLEAN,

    // Keywords
    DECLARE,
    INPUT,
    DEF,
    REC,
    PLOT,
    IF,
    THEN,
    ELSE,
    AND,
    OR,
    NOT,
    CROSSES,
    ABOVE,
    BELOW,
    BETWEEN,
    WITHIN,
    BAR,
    BARS,
    SWITCH,
    CASE,
    DEFAULT,
    FOLD,
    TO,
    WITH,
    WHILE,
    DO,
    SCRIPT,
    REFERENCE,

    // Operators
    PLUS,
    MINUS,
    STAR,
    SLASH,
    PERCENT,
    EQ,
    NEQ,
    LT,
    LTE,
    GT,
    GTE,
    ASSIGN,
    BANG,
    AMP_AMP,
    PIPE_PIPE,

    // Delimiters
    LPAREN,
    RPAREN,
    LBRACKET,
    RBRACKET,
    LBRACE,
    RBRACE,
    COMMA,
    DOT,
    COLON,
    SEMICOLON,

    EOF
}

data class ThinkScriptToken(
    val type: ThinkScriptTokenType,
    val lexeme: String,
    val line: Int,
    val column: Int,
    val numberValue: Double = Double.NaN,
    val isIntegerLiteral: Boolean = false,
    val boolValue: Boolean = false
) {
    val lower: String = lexeme.lowercase(Locale.ROOT)
}

data class ThinkScriptLexResult(
    val tokens: List<ThinkScriptToken>,
    val diagnostics: List<ThinkScriptDiagnostic>
)

object ThinkScriptLexer {
    private val KEYWORDS: Map<String, ThinkScriptTokenType> = mapOf(
        "declare" to ThinkScriptTokenType.DECLARE,
        "input" to ThinkScriptTokenType.INPUT,
        "def" to ThinkScriptTokenType.DEF,
        "rec" to ThinkScriptTokenType.REC,
        "plot" to ThinkScriptTokenType.PLOT,
        "if" to ThinkScriptTokenType.IF,
        "then" to ThinkScriptTokenType.THEN,
        "else" to ThinkScriptTokenType.ELSE,
        "and" to ThinkScriptTokenType.AND,
        "or" to ThinkScriptTokenType.OR,
        "not" to ThinkScriptTokenType.NOT,
        "crosses" to ThinkScriptTokenType.CROSSES,
        "above" to ThinkScriptTokenType.ABOVE,
        "below" to ThinkScriptTokenType.BELOW,
        "between" to ThinkScriptTokenType.BETWEEN,
        "within" to ThinkScriptTokenType.WITHIN,
        "bar" to ThinkScriptTokenType.BAR,
        "bars" to ThinkScriptTokenType.BARS,
        "switch" to ThinkScriptTokenType.SWITCH,
        "case" to ThinkScriptTokenType.CASE,
        "default" to ThinkScriptTokenType.DEFAULT,
        "fold" to ThinkScriptTokenType.FOLD,
        "to" to ThinkScriptTokenType.TO,
        "with" to ThinkScriptTokenType.WITH,
        "while" to ThinkScriptTokenType.WHILE,
        "do" to ThinkScriptTokenType.DO,
        "script" to ThinkScriptTokenType.SCRIPT,
        "reference" to ThinkScriptTokenType.REFERENCE
    )

    fun tokenize(sourceCode: String): ThinkScriptLexResult {
        val diagnostics = mutableListOf<ThinkScriptDiagnostic>()
        if (sourceCode.length > ThinkScriptLimits.MAX_SOURCE_CHARS) {
            diagnostics += ThinkScriptDiagnostic(
                line = 1,
                column = 1,
                severity = ThinkScriptDiagnosticSeverity.ERROR,
                message = "Source length (${sourceCode.length}) exceeds maximum limit of ${ThinkScriptLimits.MAX_SOURCE_CHARS} characters"
            )
            return ThinkScriptLexResult(
                tokens = listOf(ThinkScriptToken(ThinkScriptTokenType.EOF, "", 1, 1)),
                diagnostics = diagnostics
            )
        }

        val tokens = mutableListOf<ThinkScriptToken>()
        val n = sourceCode.length
        var i = 0
        var line = 1
        var col = 1

        fun emitToken(token: ThinkScriptToken): Boolean {
            if (tokens.size >= ThinkScriptLimits.MAX_TOKENS) {
                diagnostics += ThinkScriptDiagnostic(
                    line = token.line,
                    column = token.column,
                    severity = ThinkScriptDiagnosticSeverity.ERROR,
                    message = "Token count exceeds maximum limit of ${ThinkScriptLimits.MAX_TOKENS}"
                )
                return false
            }
            tokens += token
            return true
        }

        fun advance(): Char {
            val ch = sourceCode[i++]
            if (ch == '\n') {
                line++
                col = 1
            } else if (ch == '\r') {
                if (i < n && sourceCode[i] == '\n') {
                    i++
                }
                line++
                col = 1
            } else {
                col++
            }
            return ch
        }

        while (i < n) {
            val ch = sourceCode[i]

            // Whitespace (including UTF-8 BOM and NBSP)
            if (ch == ' ' || ch == '\t' || ch == '\r' || ch == '\n' || ch == '\uFEFF' || ch == '\u00A0') {
                advance()
                continue
            }

            // Line comment (# ..., ## ..., #hint ...)
            if (ch == '#') {
                while (i < n && sourceCode[i] != '\n' && sourceCode[i] != '\r') {
                    advance()
                }
                continue
            }

            val tokLine = line
            val tokCol = col

            // String literal
            if (ch == '"') {
                advance()
                val sb = StringBuilder()
                var terminated = false
                while (i < n) {
                    val c = sourceCode[i]
                    if (c == '"') {
                        advance()
                        terminated = true
                        break
                    }
                    if (c == '\n' || c == '\r') {
                        break
                    }
                    if (c == '\\') {
                        advance()
                        if (i >= n || sourceCode[i] == '\n' || sourceCode[i] == '\r') {
                            break
                        }
                        val esc = advance()
                        when (esc) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            else -> sb.append(esc)
                        }
                    } else {
                        sb.append(advance())
                    }
                }
                if (!terminated) {
                    diagnostics += ThinkScriptDiagnostic(
                        line = tokLine,
                        column = tokCol,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Unterminated string literal"
                    )
                } else {
                    if (!emitToken(ThinkScriptToken(ThinkScriptTokenType.STRING, sb.toString(), tokLine, tokCol))) {
                        break
                    }
                }
                continue
            }

            // Number literal (digits, or '.' followed by digit)
            if (ch.isDigit() || (ch == '.' && i + 1 < n && sourceCode[i + 1].isDigit())) {
                val start = i
                var hasDecimalOrExp = false
                while (i < n && sourceCode[i].isDigit()) {
                    advance()
                }
                if (i < n && sourceCode[i] == '.') {
                    hasDecimalOrExp = true
                    advance()
                    while (i < n && sourceCode[i].isDigit()) {
                        advance()
                    }
                }
                if (i < n && (sourceCode[i] == 'e' || sourceCode[i] == 'E')) {
                    val expStart = i
                    var look = i + 1
                    if (look < n && (sourceCode[look] == '+' || sourceCode[look] == '-')) {
                        look++
                    }
                    if (look < n && sourceCode[look].isDigit()) {
                        hasDecimalOrExp = true
                        advance() // e/E
                        if (i < n && (sourceCode[i] == '+' || sourceCode[i] == '-')) {
                            advance()
                        }
                        while (i < n && sourceCode[i].isDigit()) {
                            advance()
                        }
                    } else {
                        i = expStart
                    }
                }
                val rawNum = sourceCode.substring(start, i)
                val parsed = rawNum.toDoubleOrNull()
                if (parsed == null || !parsed.isFinite()) {
                    diagnostics += ThinkScriptDiagnostic(
                        line = tokLine,
                        column = tokCol,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Invalid or out-of-range numeric literal '$rawNum'"
                    )
                } else {
                    val isInt = !hasDecimalOrExp && rawNum.toLongOrNull() != null
                    if (!emitToken(
                            ThinkScriptToken(
                                type = ThinkScriptTokenType.NUMBER,
                                lexeme = rawNum,
                                line = tokLine,
                                column = tokCol,
                                numberValue = parsed,
                                isIntegerLiteral = isInt
                            )
                        )
                    ) {
                        break
                    }
                }
                continue
            }

            // Identifiers, keywords, booleans
            if (ch.isLetter() || ch == '_') {
                val start = i
                advance()
                while (i < n && (sourceCode[i].isLetterOrDigit() || sourceCode[i] == '_')) {
                    advance()
                }
                val raw = sourceCode.substring(start, i)
                val lower = raw.lowercase(Locale.ROOT)
                val tok = when (lower) {
                    "yes", "true" -> ThinkScriptToken(
                        type = ThinkScriptTokenType.BOOLEAN,
                        lexeme = raw,
                        line = tokLine,
                        column = tokCol,
                        boolValue = true
                    )
                    "no", "false" -> ThinkScriptToken(
                        type = ThinkScriptTokenType.BOOLEAN,
                        lexeme = raw,
                        line = tokLine,
                        column = tokCol,
                        boolValue = false
                    )
                    else -> {
                        val kwType = KEYWORDS[lower] ?: ThinkScriptTokenType.IDENTIFIER
                        ThinkScriptToken(
                            type = kwType,
                            lexeme = raw,
                            line = tokLine,
                            column = tokCol
                        )
                    }
                }
                if (!emitToken(tok)) {
                    break
                }
                continue
            }

            // Two-character and single-character operators & delimiters
            advance()
            var customLexeme: String? = null
            val tokType: ThinkScriptTokenType? = when (ch) {
                '+' -> ThinkScriptTokenType.PLUS
                '-' -> ThinkScriptTokenType.MINUS
                '*' -> ThinkScriptTokenType.STAR
                '/' -> ThinkScriptTokenType.SLASH
                '%' -> ThinkScriptTokenType.PERCENT
                '(' -> ThinkScriptTokenType.LPAREN
                ')' -> ThinkScriptTokenType.RPAREN
                '[' -> ThinkScriptTokenType.LBRACKET
                ']' -> ThinkScriptTokenType.RBRACKET
                '{' -> ThinkScriptTokenType.LBRACE
                '}' -> ThinkScriptTokenType.RBRACE
                ',' -> ThinkScriptTokenType.COMMA
                '.' -> ThinkScriptTokenType.DOT
                ':' -> ThinkScriptTokenType.COLON
                ';' -> ThinkScriptTokenType.SEMICOLON
                '=' -> if (i < n && sourceCode[i] == '=') {
                    advance()
                    ThinkScriptTokenType.EQ
                } else {
                    ThinkScriptTokenType.ASSIGN
                }
                '!' -> if (i < n && sourceCode[i] == '=') {
                    advance()
                    ThinkScriptTokenType.NEQ
                } else {
                    ThinkScriptTokenType.BANG
                }
                '<' -> if (i < n && sourceCode[i] == '=') {
                    advance()
                    ThinkScriptTokenType.LTE
                } else if (i < n && sourceCode[i] == '>') {
                    advance()
                    customLexeme = "<>"
                    ThinkScriptTokenType.NEQ
                } else {
                    ThinkScriptTokenType.LT
                }
                '>' -> if (i < n && sourceCode[i] == '=') {
                    advance()
                    ThinkScriptTokenType.GTE
                } else {
                    ThinkScriptTokenType.GT
                }
                '&' -> if (i < n && sourceCode[i] == '&') {
                    advance()
                    ThinkScriptTokenType.AMP_AMP
                } else {
                    diagnostics += ThinkScriptDiagnostic(
                        line = tokLine,
                        column = tokCol,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Unexpected character '&' (use '&&' or 'and')"
                    )
                    null
                }
                '|' -> if (i < n && sourceCode[i] == '|') {
                    advance()
                    ThinkScriptTokenType.PIPE_PIPE
                } else {
                    diagnostics += ThinkScriptDiagnostic(
                        line = tokLine,
                        column = tokCol,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Unexpected character '|' (use '||' or 'or')"
                    )
                    null
                }
                else -> {
                    diagnostics += ThinkScriptDiagnostic(
                        line = tokLine,
                        column = tokCol,
                        severity = ThinkScriptDiagnosticSeverity.ERROR,
                        message = "Unexpected character '$ch'"
                    )
                    null
                }
            }

            if (tokType != null) {
                val lexeme = customLexeme ?: when (tokType) {
                    ThinkScriptTokenType.EQ -> "=="
                    ThinkScriptTokenType.NEQ -> "!="
                    ThinkScriptTokenType.LTE -> "<="
                    ThinkScriptTokenType.GTE -> ">="
                    ThinkScriptTokenType.AMP_AMP -> "&&"
                    ThinkScriptTokenType.PIPE_PIPE -> "||"
                    else -> ch.toString()
                }
                if (!emitToken(ThinkScriptToken(tokType, lexeme, tokLine, tokCol))) {
                    break
                }
            }
        }

        tokens += ThinkScriptToken(ThinkScriptTokenType.EOF, "", line, col)
        return ThinkScriptLexResult(tokens = tokens, diagnostics = diagnostics)
    }
}
