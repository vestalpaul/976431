package com.schwabquant.app.presentation.market.signals

import com.schwabquant.app.core.quant.analyzer.DailyRawIndicatorRow
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RawDataCsvFormatterTest {

    @Test
    fun `formats header finite values negative macd and sanitizes formula injection`() {
        val rows = listOf(
            DailyRawIndicatorRow(
                isoDate = "2026-11-18",
                open = 100.0,
                high = 102.5,
                low = 99.5,
                close = 101.25,
                volume = 1_500_000L,
                ema8 = 100.5,
                sma10 = 100.2,
                sma20 = null,
                sma50 = Double.NaN,
                sma200 = Double.POSITIVE_INFINITY,
                rsi14 = 48.125,
                macdLine = -1.2345,
                macdSignal = -0.9876,
                macdHistogram = -0.2469,
                volSma20 = 1_250_000.0
            ),
            DailyRawIndicatorRow(
                isoDate = "=cmd|' /C calc'!A0",
                open = 101.0,
                high = 101.5,
                low = 100.0,
                close = 101.0,
                volume = 900_000L,
                ema8 = null,
                sma10 = null,
                sma20 = null,
                sma50 = null,
                sma200 = null,
                rsi14 = null,
                macdLine = null,
                macdSignal = null,
                macdHistogram = null,
                volSma20 = null
            )
        )

        val csv = RawDataCsvFormatter.format(rows)
        val lines = csv.trimEnd('\n').split('\n')
        assertEquals(3, lines.size)
        assertEquals(
            "Date,Open,High,Low,Close,Volume,EMA8,SMA10,SMA20,SMA50,SMA200,RSI14,MACD,MACD_Signal,MACD_Hist,Vol_SMA20",
            lines[0]
        )

        val row1Cols = lines[1].split(',')
        assertEquals(16, row1Cols.size)
        assertEquals("2026-11-18", row1Cols[0])
        assertEquals("101.2500", row1Cols[4])
        assertEquals("1500000", row1Cols[5])
        assertEquals("", row1Cols[8]) // null SMA20 -> empty
        assertEquals("", row1Cols[9]) // NaN SMA50 -> empty
        assertEquals("", row1Cols[10]) // Infinity SMA200 -> empty
        assertEquals("48.13", row1Cols[11])
        assertEquals("-1.2345", row1Cols[12]) // negative numeric MACD not mangled
        assertEquals("-0.2469", row1Cols[14])
        assertFalse(lines[1].contains("NaN"))
        assertFalse(lines[1].contains("Infinity"))

        // Formula-injection text cell must be single-quote prefixed and RFC-4180 quoted due to comma/quote if present
        assertTrue(lines[2].startsWith("'=cmd|"))
    }

    @Test
    fun `suggestedFileName strips unsafe path characters`() {
        val fileName = RawDataCsvFormatter.suggestedFileName("BRK.B", "2026-11-19")
        assertEquals("BRK.B_signals_2026-11-19.csv", fileName)
    }
}
