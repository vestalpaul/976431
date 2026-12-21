package com.schwabquant.app.core.quant

import com.schwabquant.app.data.remote.dto.CandleDto
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartTimeframeMapperSignedCandlesTest {

    @Test
    fun `default allowSignedPrices false drops negative and zero OHLC candles while preserving positive candles`() {
        val raw = listOf(
            CandleDto(open = -320.0, high = -150.0, low = -480.0, close = -210.0, volume = 0.0, datetime = 1_795_096_200_000L),
            CandleDto(open = 0.0, high = 120.0, low = -50.0, close = 80.0, volume = 0.0, datetime = 1_795_096_500_000L),
            CandleDto(open = 50.0, high = 60.0, low = 0.0, close = 0.0, volume = 0.0, datetime = 1_795_096_800_000L),
            CandleDto(open = 580.25, high = 582.0, low = 579.5, close = 581.75, volume = 125_000.0, datetime = 1_795_097_100_000L)
        )

        val normalized = ChartTimeframeMapper.normalizeCandles(raw)

        assertEquals(1, normalized.size)
        val only = normalized.single()
        assertEquals(1_795_097_100L, only.epochSeconds)
        assertEquals(580.25, only.open, 1e-6)
        assertEquals(582.0, only.high, 1e-6)
        assertEquals(579.5, only.low, 1e-6)
        assertEquals(581.75, only.close, 1e-6)
        assertEquals(125_000L, only.volume)
    }

    @Test
    fun `allowSignedPrices true preserves negative zero-crossing and positive OHLC candles sorted and deduplicated`() {
        val raw = listOf(
            CandleDto(open = 410.0, high = 615.0, low = 390.0, close = 525.0, volume = 0.0, datetime = 1_795_097_100_000L),
            CandleDto(open = -420.0, high = -280.0, low = -510.0, close = -310.0, volume = 0.0, datetime = 1_795_096_200_000L),
            CandleDto(open = 0.0, high = 0.0, low = 0.0, close = 0.0, volume = 0.0, datetime = 1_795_096_500_000L),
            CandleDto(open = -125.5, high = 180.0, low = -210.0, close = 140.25, volume = 0.0, datetime = 1_795_096_800_000L),
            CandleDto(open = 415.0, high = 620.0, low = 400.0, close = 540.0, volume = 0.0, datetime = 1_795_097_100_000L)
        )

        val normalized = ChartTimeframeMapper.normalizeCandles(raw, allowSignedPrices = true)

        assertEquals(4, normalized.size)
        assertEquals(listOf(1_795_096_200L, 1_795_096_500L, 1_795_096_800L, 1_795_097_100L), normalized.map { it.epochSeconds })

        // Negative bar
        assertEquals(-420.0, normalized[0].open, 1e-6)
        assertEquals(-280.0, normalized[0].high, 1e-6)
        assertEquals(-510.0, normalized[0].low, 1e-6)
        assertEquals(-310.0, normalized[0].close, 1e-6)

        // Exact zero bar
        assertEquals(0.0, normalized[1].open, 1e-6)
        assertEquals(0.0, normalized[1].high, 1e-6)
        assertEquals(0.0, normalized[1].low, 1e-6)
        assertEquals(0.0, normalized[1].close, 1e-6)

        // Zero-crossing bar
        assertEquals(-125.5, normalized[2].open, 1e-6)
        assertEquals(180.0, normalized[2].high, 1e-6)
        assertEquals(-210.0, normalized[2].low, 1e-6)
        assertEquals(140.25, normalized[2].close, 1e-6)

        // Deduplicated latest positive bar
        assertEquals(415.0, normalized[3].open, 1e-6)
        assertEquals(620.0, normalized[3].high, 1e-6)
        assertEquals(400.0, normalized[3].low, 1e-6)
        assertEquals(540.0, normalized[3].close, 1e-6)
    }

    @Test
    fun `allowSignedPrices true drops NaN or Infinity open-close and clamps inverted or non-finite high-low`() {
        val raw = listOf(
            CandleDto(open = Double.NaN, high = 100.0, low = -100.0, close = 50.0, datetime = 1_795_096_200_000L),
            CandleDto(open = -50.0, high = 100.0, low = -100.0, close = Double.POSITIVE_INFINITY, datetime = 1_795_096_500_000L),
            CandleDto(open = -50.0, high = 100.0, low = -100.0, close = Double.NEGATIVE_INFINITY, datetime = 1_795_096_800_000L),
            CandleDto(open = -100.0, high = -350.0, low = -40.0, close = -220.0, volume = -5.0, datetime = 1_795_097_100_000L),
            CandleDto(open = -50.0, high = Double.NaN, low = Double.NEGATIVE_INFINITY, close = 75.0, volume = null, datetime = 1_795_097_400_000L)
        )

        val normalized = ChartTimeframeMapper.normalizeCandles(raw, allowSignedPrices = true)

        assertEquals(2, normalized.size)

        // Inverted negative high/low clamped to [-350.0, -40.0], negative volume coerced to 0
        val inverted = normalized[0]
        assertEquals(-100.0, inverted.open, 1e-6)
        assertEquals(-40.0, inverted.high, 1e-6)
        assertEquals(-350.0, inverted.low, 1e-6)
        assertEquals(-220.0, inverted.close, 1e-6)
        assertEquals(0L, inverted.volume)

        // Non-finite high/low falls back to open/close envelope [-50.0, 75.0]
        val nonFiniteWicks = normalized[1]
        assertEquals(-50.0, nonFiniteWicks.open, 1e-6)
        assertEquals(75.0, nonFiniteWicks.high, 1e-6)
        assertEquals(-50.0, nonFiniteWicks.low, 1e-6)
        assertEquals(75.0, nonFiniteWicks.close, 1e-6)
        assertEquals(0L, nonFiniteWicks.volume)
    }

    @Test
    fun `SchwabSymbolNormalizer identifies signed internals and VIX indices while preserving dollar prefix`() {
        val signedInputs = listOf("\$TICK", " \$tick ", "\$TICK/Q", "\$ADD", "\$VOLD", "NYSE_TICK", "nyse_tick", "TICK")
        signedInputs.forEach { sym ->
            assertTrue(SchwabSymbolNormalizer.isSignedInternalSymbol(sym), "Expected signed internal: $sym")
            assertFalse(SchwabSymbolNormalizer.isVixIndexSymbol(sym), "Did not expect VIX index: $sym")
        }

        val vixInputs = listOf("\$VIX", " \$vix ", "\$VIX.X", "VIX", "\$VIX3M", "\$VXN")
        vixInputs.forEach { sym ->
            assertTrue(SchwabSymbolNormalizer.isVixIndexSymbol(sym), "Expected VIX index: $sym")
            assertFalse(SchwabSymbolNormalizer.isSignedInternalSymbol(sym), "Did not expect signed internal: $sym")
        }

        val equities = listOf("SPY", "QQQ", "BRK.B", "VIXY", "")
        equities.forEach { sym ->
            assertFalse(SchwabSymbolNormalizer.isSignedInternalSymbol(sym), "Did not expect signed internal: $sym")
            assertFalse(SchwabSymbolNormalizer.isVixIndexSymbol(sym), "Did not expect VIX index: $sym")
        }

        // Preserve $ prefix and special index suffixes on wire & display conversions
        assertEquals("\$TICK", SchwabSymbolNormalizer.toSchwabMarketDataSymbol(" \$tick "))
        assertEquals("\$TICK", SchwabSymbolNormalizer.toDisplaySymbol(" \$tick "))
        assertEquals("\$TICK/Q", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("\$TICK/Q"))
        assertEquals("\$TICK/Q", SchwabSymbolNormalizer.toDisplaySymbol("\$TICK/Q"))
        assertEquals("\$ADD", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("\$ADD"))
        assertEquals("\$VOLD", SchwabSymbolNormalizer.toDisplaySymbol("\$VOLD"))
        assertEquals("\$VIX", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("\$VIX"))
        assertEquals("\$VIX.X", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("\$VIX.X"))
        assertEquals("\$VIX.X", SchwabSymbolNormalizer.toDisplaySymbol("\$VIX.X"))
        // Share-class equities remain unaffected
        assertEquals("BRK/B", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("BRK.B"))
        assertEquals("BRK.B", SchwabSymbolNormalizer.toDisplaySymbol("BRK/B"))
    }
}
