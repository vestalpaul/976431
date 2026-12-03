package com.schwabquant.app.core.quant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IntradayCandleSanitizerTest {

    private val baseEpochSeconds = 1_760_000_000L

    private fun bar(
        index: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 100_000L
    ): SanitizableBar = SanitizableBar(
        timestampMs = (baseEpochSeconds + index * 300L) * 1000L,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    private fun assertValidOhlcOrdering(bars: List<SanitizableBar>) {
        bars.forEach { b ->
            assertTrue(b.low <= minOf(b.open, b.close), "low=${b.low} exceeded bodyLow=${minOf(b.open, b.close)}")
            assertTrue(b.high >= maxOf(b.open, b.close), "high=${b.high} fell below bodyHigh=${maxOf(b.open, b.close)}")
        }
    }

    @Test
    fun clampsSingleBarSpyStyleOffExchangeLowWickWithoutAlteringBody() {
        val bars = listOf(
            bar(0, 735.80, 736.30, 735.50, 736.05),
            bar(1, 736.05, 736.45, 735.80, 736.20),
            bar(2, 736.20, 736.50, 735.90, 736.10),
            bar(3, 736.10, 736.35, 735.75, 735.95),
            bar(4, 735.95, 736.40, 735.70, 736.15),
            bar(5, 736.15, 736.55, 685.00, 736.00), // Off-exchange low wick glitch
            bar(6, 736.00, 736.35, 735.80, 736.25),
            bar(7, 736.25, 736.60, 736.00, 736.40),
            bar(8, 736.40, 736.70, 736.10, 736.30),
            bar(9, 736.30, 736.55, 736.05, 736.20)
        )

        val result = IntradayCandleSanitizer.sanitizeIntradayBars(bars)
        assertEquals(1, result.sanitizedCount)

        val fixed = result.candles[5]
        assertEquals(736.15, fixed.open)
        assertEquals(736.00, fixed.close)
        assertEquals(736.55, fixed.high)
        assertTrue(fixed.low in 734.5..736.0, "Expected low clamped near 735-736, got ${fixed.low}")
        assertValidOhlcOrdering(result.candles)

        // Idempotent on re-run
        val secondPass = IntradayCandleSanitizer.sanitizeIntradayBars(result.candles)
        assertEquals(0, secondPass.sanitizedCount)
        assertEquals(result.candles, secondPass.candles)

        // Convenience ChartCandle overload preserves exact epochSeconds
        val chartCandles = bars.mapIndexed { idx, b ->
            ChartCandle(
                epochSeconds = baseEpochSeconds + idx * 300L,
                open = b.open,
                high = b.high,
                low = b.low,
                close = b.close,
                volume = b.volume
            )
        }
        val chartResult = IntradayCandleSanitizer.sanitizeChartCandles(chartCandles)
        assertEquals(1, chartResult.sanitizedCount)
        assertEquals(chartCandles[5].epochSeconds, chartResult.candles[5].epochSeconds)
        assertEquals(fixed.low, chartResult.candles[5].low)
    }

    @Test
    fun clampsIsolatedSingleBarHighSpikeThatRevertsNextBar() {
        val bars = listOf(
            bar(0, 500.10, 500.60, 499.80, 500.30),
            bar(1, 500.30, 500.80, 500.05, 500.50),
            bar(2, 500.50, 500.90, 500.20, 500.40),
            bar(3, 500.40, 500.75, 500.15, 500.60),
            bar(4, 534.00, 536.50, 533.00, 535.20), // Isolated full-bar spike reverting next bar
            bar(5, 500.60, 501.00, 500.30, 500.70),
            bar(6, 500.70, 501.10, 500.40, 500.80),
            bar(7, 500.80, 501.20, 500.50, 500.90),
            bar(8, 500.90, 501.15, 500.55, 500.75)
        )

        val result = IntradayCandleSanitizer.sanitizeIntradayBars(bars)
        assertEquals(1, result.sanitizedCount)

        val fixed = result.candles[4]
        assertEquals(500.60, fixed.open, 1e-6)
        assertEquals(500.65, fixed.close, 1e-6)
        assertTrue(fixed.high in 500.65..502.0, "Expected high clamped near 501, got ${fixed.high}")
        assertTrue(fixed.low in 499.0..500.60, "Expected low clamped near 500, got ${fixed.low}")
        assertValidOhlcOrdering(result.candles)

        // Idempotent on re-run
        val secondPass = IntradayCandleSanitizer.sanitizeIntradayBars(result.candles)
        assertEquals(0, secondPass.sanitizedCount)
        assertEquals(result.candles, secondPass.candles)

        // Also verify isolated high wick-only glitch (Case A upside)
        val wickSpikeBars = listOf(
            bar(0, 500.10, 500.60, 499.80, 500.30),
            bar(1, 500.30, 500.80, 500.05, 500.50),
            bar(2, 500.50, 500.90, 500.20, 500.40),
            bar(3, 500.40, 500.75, 500.15, 500.60),
            bar(4, 500.55, 540.00, 500.20, 500.65), // High wick spike only
            bar(5, 500.60, 501.00, 500.30, 500.70),
            bar(6, 500.70, 501.10, 500.40, 500.80)
        )
        val wickResult = IntradayCandleSanitizer.sanitizeIntradayBars(wickSpikeBars)
        assertEquals(1, wickResult.sanitizedCount)
        assertEquals(500.55, wickResult.candles[4].open)
        assertEquals(500.65, wickResult.candles[4].close)
        assertTrue(wickResult.candles[4].high < 502.0)
        assertValidOhlcOrdering(wickResult.candles)
    }

    @Test
    fun preservesGenuineGapDownAndSustainedSelloff() {
        val bars = listOf(
            bar(0, 100.10, 100.40, 99.90, 100.20),
            bar(1, 100.20, 100.50, 100.00, 100.30),
            bar(2, 100.30, 100.55, 100.10, 100.15),
            bar(3, 100.15, 100.35, 99.95, 100.05),
            bar(4, 100.05, 100.25, 99.85, 100.00),
            bar(5, 93.20, 93.50, 92.80, 93.00), // Real -7% gap down
            bar(6, 93.00, 93.25, 92.60, 92.90),
            bar(7, 92.90, 93.15, 92.50, 92.75),
            bar(8, 92.75, 93.00, 92.40, 92.85),
            bar(9, 92.85, 93.10, 92.55, 92.70),
            bar(10, 92.70, 92.95, 92.35, 92.60)
        )

        val result = IntradayCandleSanitizer.sanitizeIntradayBars(bars)
        assertEquals(0, result.sanitizedCount)
        assertEquals(bars, result.candles)

        // Fresh gap down on the latest boundary bar must also be preserved
        val latestGapBars = listOf(
            bar(0, 100.10, 100.40, 99.90, 100.20),
            bar(1, 100.20, 100.50, 100.00, 100.30),
            bar(2, 100.30, 100.55, 100.10, 100.15),
            bar(3, 100.15, 100.35, 99.95, 100.05),
            bar(4, 100.05, 100.25, 99.85, 100.00),
            bar(5, 92.50, 92.80, 92.00, 92.20)
        )
        val latestGapResult = IntradayCandleSanitizer.sanitizeIntradayBars(latestGapBars)
        assertEquals(0, latestGapResult.sanitizedCount)
        assertEquals(latestGapBars, latestGapResult.candles)
    }

    @Test
    fun handlesShortListsFlatPricesAndNonFiniteValuesSafely() {
        // Empty and short (< 5) lists
        assertEquals(SanitizedCandleResult(emptyList<SanitizableBar>(), 0), IntradayCandleSanitizer.sanitizeIntradayBars(emptyList()))
        val shortBars = listOf(
            bar(0, 100.0, 100.5, 99.5, 100.1),
            bar(1, 100.1, 100.4, 50.0, 100.2),
            bar(2, 100.2, 100.6, 99.8, 100.3),
            bar(3, 100.3, 100.7, 99.9, 100.4)
        )
        val shortResult = IntradayCandleSanitizer.sanitizeIntradayBars(shortBars)
        assertEquals(0, shortResult.sanitizedCount)
        assertEquals(shortBars, shortResult.candles)

        // Flat prices
        val flatBars = (0 until 8).map { idx -> bar(idx, 100.0, 100.0, 100.0, 100.0) }
        val flatResult = IntradayCandleSanitizer.sanitizeIntradayBars(flatBars)
        assertEquals(0, flatResult.sanitizedCount)
        assertEquals(flatBars, flatResult.candles)

        // Non-finite and non-positive OHLC bars
        val dirtyBars = listOf(
            bar(0, 100.0, 100.5, 99.5, 100.1),
            bar(1, 100.1, 100.6, 99.6, 100.2),
            bar(2, Double.NaN, 100.7, 99.7, 100.3),
            bar(3, 100.3, Double.POSITIVE_INFINITY, 99.8, 100.4),
            bar(4, 100.4, 100.8, 0.0, 100.5),
            bar(5, 100.5, 100.9, 99.9, 100.6),
            bar(6, 100.6, 101.0, 100.0, 100.7)
        )
        val dirtyResult = IntradayCandleSanitizer.sanitizeIntradayBars(dirtyBars)
        assertEquals(0, dirtyResult.sanitizedCount)
        assertTrue(dirtyResult.candles[2].open.isNaN())
        assertTrue(dirtyResult.candles[3].high.isInfinite())
        assertEquals(0.0, dirtyResult.candles[4].low)
        assertFalse(dirtyResult.candles[5].close.isNaN())
        assertFalse(dirtyResult.candles[6].close.isNaN())
    }
}
