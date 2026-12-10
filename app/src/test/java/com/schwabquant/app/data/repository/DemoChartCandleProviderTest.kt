package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.ChartTimeframe
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

class DemoChartCandleProviderTest {

    private val nyZone = ZoneId.of("America/New_York")

    @Test
    fun `buildAlignedDemoCandles anchors RTH day starts to 09_30 ET across intraday timeframes`() {
        val provider = DemoChartCandleProvider()
        val anchorEnd = ZonedDateTime.of(2026, 11, 19, 16, 0, 0, 0, nyZone).toEpochSecond()

        val expectedCases = listOf(
            Triple(ChartTimeframe.M5, 78 to 300L, 30),
            Triple(ChartTimeframe.M15, 26 to 900L, 30),
            Triple(ChartTimeframe.M30, 13 to 1_800L, 30),
            Triple(ChartTimeframe.H1, 7 to 3_600L, 0)
        )

        for ((tf, expected, expectedOpenMinute) in expectedCases) {
            val (barsPerDay, stepSec) = expected
            val candles = provider.buildAlignedDemoCandles(
                symbol = "SPY",
                timeframe = tf,
                anchorEndEpochSeconds = anchorEnd,
                minBars = barsPerDay * 2
            )
            assertTrue(candles.size >= barsPerDay * 2, "Expected at least 2 days of bars for $tf")

            val firstDayOpen = Instant.ofEpochSecond(candles.first().epochSeconds).atZone(nyZone)
            assertEquals(9, firstDayOpen.hour, "Expected 09:xx ET open hour for $tf")
            assertEquals(expectedOpenMinute, firstDayOpen.minute, "Expected open minute for $tf")

            val secondDayOpen = Instant.ofEpochSecond(candles[barsPerDay].epochSeconds).atZone(nyZone)
            assertEquals(9, secondDayOpen.hour, "Expected second day 09:xx ET open hour for $tf")
            assertEquals(expectedOpenMinute, secondDayOpen.minute, "Expected second day open minute for $tf")

            assertEquals(stepSec, candles[1].epochSeconds - candles[0].epochSeconds, "Expected step $stepSec for $tf")
        }
    }
}
