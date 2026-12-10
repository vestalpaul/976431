package com.schwabquant.app.core.quant.thinkscript

import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ThinkScriptDependencyAnalyzerDoSTest {

    @Test
    fun `identical-arg 16-level 4-way script DAG collapses via memoization and finds leaf series`() {
        val sb = StringBuilder()
        for (level in 15 downTo 1) {
            if (level == 15) {
                sb.appendLine("script s15 { plot r = close(period = AggregationPeriod.DAY); }")
            } else {
                val next = level + 1
                sb.appendLine("script s$level { plot r = s$next() + s$next() + s$next() + s$next(); }")
            }
        }
        sb.appendLine("script s0 { plot r = s1() + s1() + s1() + s1(); }")
        sb.appendLine("plot p = s0();")
        val source = sb.toString()
        assertTrue(source.length < 1024, "Expected compact < 1 KB DAG script, got ${source.length} chars")

        val result = ThinkScriptDependencyAnalyzer.analyzeDetailed(
            sourceCode = source,
            primaryPeriodMs = 300_000L,
            primarySymbol = "SPY"
        )

        assertTrue(result.warnings.isEmpty(), "Expected no truncation warnings, got ${result.warnings}")
        assertEquals(
            listOf(
                SecondarySeriesKey(
                    symbol = null,
                    periodMs = ThinkScriptEnums.DAY_MS,
                    priceType = ThinkScriptPriceType.LAST
                )
            ),
            result.keys
        )
    }

    @Test
    fun `distinct-arg exponential script DAG is hard-capped at MAX_DEPENDENCY_SCAN_NODES with single warning`() {
        val sb = StringBuilder()
        sb.appendLine("script s14 { input x = 0; plot r = close(period = AggregationPeriod.DAY) + x; }")
        for (level in 13 downTo 0) {
            val next = level + 1
            sb.appendLine(
                "script s$level { input x = 0; plot r = s$next(x * 2) + s$next(x * 2 + 1) + s$next(x * 2 + 2) + s$next(x * 2 + 3); }"
            )
        }
        sb.appendLine("plot p = s0(0);")

        val result = ThinkScriptDependencyAnalyzer.analyzeDetailed(
            sourceCode = sb.toString(),
            primaryPeriodMs = 300_000L,
            primarySymbol = "SPY"
        )

        assertEquals(1, result.warnings.size, "Expected exactly 1 truncation warning, got ${result.warnings}")
        val warning = result.warnings.single()
        assertEquals(ThinkScriptDiagnosticSeverity.WARNING, warning.severity)
        assertTrue(
            warning.message.contains(ThinkScriptLimits.MAX_DEPENDENCY_SCAN_NODES.toString()),
            "Expected warning to cite ${ThinkScriptLimits.MAX_DEPENDENCY_SCAN_NODES}, got: ${warning.message}"
        )
    }

    @Test
    fun `analyzeDetailed throws CancellationException immediately when pre-cancelled`() {
        assertThrows<CancellationException> {
            ThinkScriptDependencyAnalyzer.analyzeDetailed(
                sourceCode = "plot c = close(period = AggregationPeriod.DAY);",
                primaryPeriodMs = 300_000L,
                primarySymbol = "SPY",
                isCancelled = { true }
            )
        }
    }

    @Test
    fun `analyzeDetailed throws CancellationException when cancelled mid-scan`() {
        val sb = StringBuilder()
        sb.appendLine("def v0 = 1;")
        for (i in 1..120) {
            sb.appendLine("def v$i = v${i - 1} + 1;")
        }
        sb.appendLine("plot out = v120;")

        var checks = 0
        assertThrows<CancellationException> {
            ThinkScriptDependencyAnalyzer.analyzeDetailed(
                sourceCode = sb.toString(),
                primaryPeriodMs = 300_000L,
                primarySymbol = "SPY",
                isCancelled = {
                    checks++
                    // Checks 1 & 2 are before and immediately after parse; check 3+ is inside visitNode
                    checks >= 3
                }
            )
        }
        assertTrue(checks >= 3)
    }
}
