package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartLegendFormatterTest {

    @Test
    fun `emitsEveryEnabledIndicatorInDeterministicOrderWithExactFormatting`() {
        val snapshot = ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = false,
                timestampLabel = "2026-12-03 10:30",
                open = 180.125,
                high = 182.5,
                low = 179.75,
                close = 181.4,
                volume = 2_450_000L,
                showEma9 = true,
                ema9 = 180.1,
                showEma21 = true,
                ema21 = 179.234,
                showSma50 = true,
                sma50 = 175.0,
                showSma200 = true,
                sma200 = 162.875,
                showRma = true,
                rmaFast = 180.44,
                rmaSlow = 178.999,
                showVwap = true,
                isIntradayTimeframe = true,
                vwap = 180.95,
                showRsi = true,
                rsi14 = 61.34,
                showAvwap = true,
                avwapLevels = listOf(
                    "Pullback Low" to 176.4,
                    "Swing High" to 184.2,
                    "Latest Catalyst Day" to 177.85
                ),
                showLevels = true,
                wrongIfPrice = 174.5,
                positionAvgCost = 172.25
            )
        )

        assertFalse(snapshot.isHovering)
        assertEquals("2026-12-03 10:30", snapshot.timestampLabel)
        assertEquals(180.125, snapshot.open)
        assertEquals(182.5, snapshot.high)
        assertEquals(179.75, snapshot.low)
        assertEquals(181.4, snapshot.close)
        assertEquals(2_450_000L, snapshot.volume)

        val expected = listOf(
            ChartLegendItem("ema9", "EMA9", "180.10", "#38BDF8"),
            ChartLegendItem("ema21", "EMA21", "179.23", "#F59E0B"),
            ChartLegendItem("sma50", "SMA50", "175.00", "#A78BFA"),
            ChartLegendItem("sma200", "SMA200", "162.88", "#EC4899"),
            ChartLegendItem("rma9", "RMA9", "180.44", "#2DD4BF"),
            ChartLegendItem("rma21", "RMA21", "179.00", "#FB7185"),
            ChartLegendItem("vwap", "VWAP", "180.95", "#FBBF24"),
            ChartLegendItem("rsi", "RSI(14)", "61.3", "#58A6FF"),
            ChartLegendItem("avwap_0", "AVWAP Low", "176.40", "#A78BFA"),
            ChartLegendItem("avwap_1", "AVWAP High", "184.20", "#22D3EE"),
            ChartLegendItem("avwap_2", "AVWAP Cat", "177.85", "#F472B6"),
            ChartLegendItem("wrong_if", "Wrong If", "174.50", "#FF5252"),
            ChartLegendItem("avg_cost", "Avg Cost", "172.25", "#58A6FF")
        )
        assertEquals(expected, snapshot.items)
    }

    @Test
    fun `suppressesVwapOnDailyTimeframeAndOmitsDisabledOrNonFiniteIndicators`() {
        val snapshot = ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = false,
                timestampLabel = "2026-12-03",
                open = Double.NaN,
                high = Double.POSITIVE_INFINITY,
                low = Double.NEGATIVE_INFINITY,
                close = 100.0,
                volume = null,
                showEma9 = true,
                ema9 = Double.NaN,
                showEma21 = false,
                ema21 = 99.0,
                showSma50 = true,
                sma50 = 0.0,
                showSma200 = true,
                sma200 = -5.0,
                showRma = true,
                rmaFast = null,
                rmaSlow = Double.POSITIVE_INFINITY,
                showVwap = true,
                isIntradayTimeframe = false,
                vwap = 100.5,
                showRsi = true,
                rsi14 = 105.0,
                showAvwap = true,
                avwapLevels = listOf(
                    "AVWAP Earnings" to 95.5,
                    "Run Peak" to 112.25,
                    "" to 98.0,
                    "Custom" to Double.NaN
                ),
                showLevels = true,
                wrongIfPrice = 92.0,
                positionAvgCost = null,
                rsiLabel = "RSI(2)",
                wrongIfLabel = "Swing Low"
            )
        )

        assertNull(snapshot.open)
        assertNull(snapshot.high)
        assertNull(snapshot.low)
        assertEquals(100.0, snapshot.close)
        assertNull(snapshot.volume)

        val expected = listOf(
            ChartLegendItem("avwap_0", "AVWAP Earnings", "95.50", "#A78BFA"),
            ChartLegendItem("avwap_1", "AVWAP Peak", "112.25", "#22D3EE"),
            ChartLegendItem("avwap_2", "AVWAP", "98.00", "#F472B6"),
            ChartLegendItem("wrong_if", "Swing Low", "92.00", "#F59E0B")
        )
        assertEquals(expected, snapshot.items)
        assertFalse(snapshot.items.any { it.key == "vwap" })
        assertFalse(snapshot.items.any { it.key == "rsi" })
        assertFalse(snapshot.items.any { it.key == "ema9" })
    }

    @Test
    fun `switchesBetweenLatestBarAndHoveredCrosshairValuesCleanly`() {
        val latest = ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = false,
                timestampLabel = "2026-12-03 16:00",
                open = 210.0,
                high = 212.0,
                low = 209.0,
                close = 211.5,
                volume = 5_000_000L,
                showEma9 = true,
                ema9 = 210.25,
                showEma21 = false,
                ema21 = null,
                showSma50 = false,
                sma50 = null,
                showSma200 = false,
                sma200 = null,
                showRma = false,
                rmaFast = null,
                rmaSlow = null,
                showVwap = true,
                isIntradayTimeframe = true,
                vwap = 210.8,
                showRsi = true,
                rsi14 = 54.0,
                showAvwap = false,
                avwapLevels = emptyList(),
                showLevels = false,
                wrongIfPrice = null,
                positionAvgCost = null,
                rsiLabel = "  "
            )
        )

        val hovered = ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = true,
                timestampLabel = "2026-12-03 11:15",
                open = 207.5,
                high = 208.75,
                low = 207.0,
                close = 208.25,
                volume = 320_000L,
                showEma9 = true,
                ema9 = 208.1,
                showEma21 = false,
                ema21 = null,
                showSma50 = false,
                sma50 = null,
                showSma200 = false,
                sma200 = null,
                showRma = false,
                rmaFast = null,
                rmaSlow = null,
                showVwap = true,
                isIntradayTimeframe = true,
                vwap = 208.45,
                showRsi = true,
                rsi14 = 0.0,
                showAvwap = false,
                avwapLevels = emptyList(),
                showLevels = false,
                wrongIfPrice = null,
                positionAvgCost = null,
                rsiLabel = "RSI(2)"
            )
        )

        assertFalse(latest.isHovering)
        assertEquals("2026-12-03 16:00", latest.timestampLabel)
        assertEquals(211.5, latest.close)
        assertEquals("RSI(14)", latest.items.first { it.key == "rsi" }.label)
        assertEquals("210.25", latest.items.first { it.key == "ema9" }.formattedValue)

        assertTrue(hovered.isHovering)
        assertEquals("2026-12-03 11:15", hovered.timestampLabel)
        assertEquals(208.25, hovered.close)
        assertEquals(320_000L, hovered.volume)
        assertEquals(
            listOf(
                ChartLegendItem("ema9", "EMA9", "208.10", "#38BDF8"),
                ChartLegendItem("vwap", "VWAP", "208.45", "#FBBF24"),
                ChartLegendItem("rsi", "RSI(2)", "0.0", "#58A6FF")
            ),
            hovered.items
        )
    }

    @Test
    fun `formatsTtmSqueezeMomentumAndStateLabelsWithoutLegacySqueezeDotsZero`() {
        val scenarios = listOf(
            Triple(StudyPoint(100L, 11.314, "#00E5FF"), StudyPoint(100L, 0.0, "#FF3B30", "ON (5)"), "+11.31" to ("ON (5)" to "#FF3B30")),
            Triple(StudyPoint(200L, 6.42, "#2563EB"), StudyPoint(200L, 0.0, "#22C55E", "FIRED ▲"), "+6.42" to ("FIRED ▲" to "#22C55E")),
            Triple(StudyPoint(300L, -4.18, "#EF4444"), StudyPoint(300L, 0.0, "#22C55E", "FIRED ▼"), "-4.18" to ("FIRED ▼" to "#F97316")),
            Triple(StudyPoint(400L, -1.25, "#FACC15"), StudyPoint(400L, 0.0, "#22C55E", "OFF"), "-1.25" to ("OFF" to "#6EE7B7"))
        )

        for ((momPt, sqzPt, expected) in scenarios) {
            val (expectedMom, expectedSqz) = expected
            val (expectedState, expectedSqzColor) = expectedSqz
            val studyItems = ChartLegendFormatter.formatTtmSqueezeLegendItems(
                instanceId = "sqz_1",
                momentumPoint = momPt,
                squeezePoint = sqzPt
            )
            val snapshot = ChartLegendFormatter.buildLegend(
                ChartLegendInput(
                    isHovering = true,
                    timestampLabel = "2026-12-03 10:30",
                    open = 100.0,
                    high = 101.0,
                    low = 99.0,
                    close = 100.5,
                    volume = 1_000L,
                    showEma9 = false,
                    ema9 = null,
                    showEma21 = false,
                    ema21 = null,
                    showSma50 = false,
                    sma50 = null,
                    showSma200 = false,
                    sma200 = null,
                    showRma = false,
                    rmaFast = null,
                    rmaSlow = null,
                    showVwap = false,
                    isIntradayTimeframe = true,
                    vwap = null,
                    showRsi = false,
                    rsi14 = null,
                    showAvwap = false,
                    avwapLevels = emptyList(),
                    showLevels = false,
                    wrongIfPrice = null,
                    positionAvgCost = null,
                    studyItems = studyItems
                )
            )
            val momItem = snapshot.items.first { it.key == "study_sqz_1_momentum" }
            val sqzItem = snapshot.items.first { it.key == "study_sqz_1_squeeze" }
            assertEquals("Mom", momItem.label)
            assertEquals(expectedMom, momItem.formattedValue)
            assertEquals(momPt.colorHex, momItem.colorHex)

            assertEquals("Sqz:", sqzItem.label)
            assertEquals(expectedState, sqzItem.formattedValue)
            assertEquals(expectedSqzColor, sqzItem.colorHex)
            assertFalse(snapshot.items.any { it.label.contains("Squeeze Dots", ignoreCase = true) })
            assertFalse(snapshot.items.any { it.formattedValue == "0.00" })
        }
    }

    @Test
    fun `reflects dynamic AssignValueColor per-bar color in legend items`() {
        val redHex = ThinkScriptSanitizer.argbToHex(ThinkScriptSanitizer.hexToArgb("#EF4444"))
        val greenHex = ThinkScriptSanitizer.argbToHex(ThinkScriptSanitizer.hexToArgb("#22C55E"))

        val squeezeOnSnapshot = ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = false,
                timestampLabel = "2026-12-03 15:59",
                open = 100.0,
                high = 101.0,
                low = 99.0,
                close = 100.5,
                volume = 1_000L,
                showEma9 = false,
                ema9 = null,
                showEma21 = false,
                ema21 = null,
                showSma50 = false,
                sma50 = null,
                showSma200 = false,
                sma200 = null,
                showRma = false,
                rmaFast = null,
                rmaSlow = null,
                showVwap = false,
                isIntradayTimeframe = true,
                vwap = null,
                showRsi = false,
                rsi14 = null,
                showAvwap = false,
                avwapLevels = emptyList(),
                showLevels = false,
                wrongIfPrice = null,
                positionAvgCost = null,
                studyItems = listOf(
                    ChartLegendItem("custom_sqz_minPlot", "minPlot", "12.00", redHex),
                    ChartLegendItem("custom_sqz_five_minPlot", "five_minPlot", "11.00", greenHex)
                )
            )
        )
        assertEquals("#EF4444", squeezeOnSnapshot.items.first { it.key == "custom_sqz_minPlot" }.colorHex)
        assertEquals("#22C55E", squeezeOnSnapshot.items.first { it.key == "custom_sqz_five_minPlot" }.colorHex)
    }
}
