package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.analyzer.ChartAvwapCurveOverlay
import com.schwabquant.app.core.quant.analyzer.ChartAvwapPoint
import com.schwabquant.app.core.quant.analyzer.ChartKeyLevelLine
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ChartLegendFormatterTest {

    private val pipeline = ChartRenderPipeline()
    private val nyZone = ZoneId.of("America/New_York")
    private val nyTimezone = ChartTimezoneCatalog.resolveOption("America/New_York")
    private val utcTimezone = ChartTimezoneCatalog.resolveOption("UTC")

    @Test
    fun `emitsEveryEnabledIndicatorInDeterministicOrderWithExactFormatting`() {
        val barTime = ZonedDateTime.of(2026, 12, 3, 10, 30, 0, 0, nyZone).toEpochSecond()
        val candles = listOf(ChartCandle(barTime, 180.125, 182.5, 179.75, 181.4, 2_450_000L))
        val computedStudies = listOf(
            quickUpper("quick_ema9", StudyType.EMA, "EMA9", "#38BDF8", barTime, 180.1),
            quickUpper("quick_ema21", StudyType.EMA, "EMA21", "#F59E0B", barTime, 179.234),
            quickUpper("quick_sma50", StudyType.SMA, "SMA50", "#A78BFA", barTime, 175.0),
            quickUpper("quick_sma200", StudyType.SMA, "SMA200", "#EC4899", barTime, 162.875),
            quickUpper("quick_rma9", StudyType.RMA, "RMA9", "#2DD4BF", barTime, 180.44),
            quickUpper("quick_rma21", StudyType.RMA, "RMA21", "#FB7185", barTime, 178.999),
            quickUpper("quick_vwap", StudyType.VWAP_BANDS, "VWAP", "#FBBF24", barTime, 180.95, plotKey = "vwap"),
            quickRsi("quick_rsi_RSI_14", "RSI(14)", barTime, 61.34)
        )
        val analyzerOverlays = AnalyzerChartOverlaysPayload(
            symbol = "SPY",
            isIntradayTimeframe = true,
            zones = emptyList(),
            avwapCurves = emptyList(),
            keyLevels = listOf(
                ChartKeyLevelLine("av1", 176.4, "Pullback Low", AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF),
                ChartKeyLevelLine("av2", 184.2, "Swing High", AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF),
                ChartKeyLevelLine("av3", 177.85, "Latest Catalyst Day", AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF),
                ChartKeyLevelLine("wrong", 174.5, "WRONG IF", AnalyzerChartOverlayBuilder.STYLE_WRONG_IF),
                ChartKeyLevelLine("cost", 172.25, "AVG COST", AnalyzerChartOverlayBuilder.STYLE_POSITION_COST)
            ),
            squeezeLines = null
        )

        val snapshot = pipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = true,
                    ema21 = true,
                    sma50 = true,
                    sma200 = true,
                    rma = true,
                    vwap = true,
                    rsiMode = RsiPaneMode.RSI_14,
                    showAnalyzerAvwap = true,
                    showAnalyzerLevels = true
                ),
                computedStudies = computedStudies,
                analyzerOverlays = analyzerOverlays,
                crosshair = CrosshairTelemetry(active = false)
            )
        )

        assertFalse(snapshot.isHovering)
        assertEquals("Dec 3 10:30", snapshot.timestampLabel)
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
        val barTime = ZonedDateTime.of(2026, 12, 3, 0, 0, 0, 0, ZoneId.of("UTC")).toEpochSecond()
        val candles = listOf(
            ChartCandle(barTime, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, 100.0, 0L)
        )
        val computedStudies = listOf(
            quickUpper("quick_ema9", StudyType.EMA, "EMA9", "#38BDF8", barTime, Double.NaN),
            quickUpper("quick_ema21", StudyType.EMA, "EMA21", "#F59E0B", barTime, 99.0),
            quickUpper("quick_sma50", StudyType.SMA, "SMA50", "#A78BFA", barTime, 0.0),
            quickUpper("quick_sma200", StudyType.SMA, "SMA200", "#EC4899", barTime, -5.0),
            quickUpper("quick_vwap", StudyType.VWAP_BANDS, "VWAP", "#FBBF24", barTime, 100.5, plotKey = "vwap", intradayOnlySkipped = true),
            quickRsi("quick_rsi_RSI_2", "RSI(2)", barTime, 105.0)
        )
        val analyzerOverlays = AnalyzerChartOverlaysPayload(
            symbol = "SPY",
            isIntradayTimeframe = false,
            zones = emptyList(),
            avwapCurves = listOf(
                ChartAvwapCurveOverlay("Earnings", "2026-11-01", 95.5, "AVWAP Earnings", listOf(ChartAvwapPoint("2026-12-03", barTime, 95.5))),
                ChartAvwapCurveOverlay("Run Peak", "2026-11-01", 112.25, "Run Peak", listOf(ChartAvwapPoint("2026-12-03", barTime, 112.25))),
                ChartAvwapCurveOverlay("", "2026-11-01", 98.0, "", listOf(ChartAvwapPoint("2026-12-03", barTime, 98.0))),
                ChartAvwapCurveOverlay("Custom", "2026-11-01", Double.NaN, "Custom", emptyList())
            ),
            keyLevels = listOf(
                ChartKeyLevelLine("swing_low", 92.0, "SWING LOW", AnalyzerChartOverlayBuilder.STYLE_STRUCTURAL_LOW)
            ),
            squeezeLines = null
        )

        val snapshot = pipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.D1,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = true,
                    ema21 = false,
                    sma50 = true,
                    sma200 = true,
                    rma = true,
                    vwap = true,
                    rsiMode = RsiPaneMode.RSI_2,
                    showAnalyzerAvwap = true,
                    showAnalyzerLevels = true
                ),
                computedStudies = computedStudies,
                analyzerOverlays = analyzerOverlays,
                crosshair = CrosshairTelemetry(active = false)
            )
        )

        assertNull(snapshot.open)
        assertNull(snapshot.high)
        assertNull(snapshot.low)
        assertEquals(100.0, snapshot.close)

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
        val t1 = ZonedDateTime.of(2026, 12, 3, 11, 15, 0, 0, nyZone).toEpochSecond()
        val t2 = ZonedDateTime.of(2026, 12, 3, 16, 0, 0, 0, nyZone).toEpochSecond()
        val candles = listOf(
            ChartCandle(t1, 207.5, 208.75, 207.0, 208.25, 320_000L),
            ChartCandle(t2, 210.0, 212.0, 209.0, 211.5, 5_000_000L)
        )
        val studies = listOf(
            ComputedStudyOutput(
                instanceId = "quick_ema9",
                type = StudyType.EMA,
                title = "EMA9",
                pane = StudyPane.UPPER,
                series = listOf(
                    StudySeriesOutput("line", "EMA9", "#38BDF8", 2, StudyLineStyle.SOLID, listOf(StudyPoint(t1, 208.1), StudyPoint(t2, 210.25)))
                )
            ),
            ComputedStudyOutput(
                instanceId = "quick_vwap",
                type = StudyType.VWAP_BANDS,
                title = "VWAP",
                pane = StudyPane.UPPER,
                series = listOf(
                    StudySeriesOutput("vwap", "VWAP", "#FBBF24", 2, StudyLineStyle.SOLID, listOf(StudyPoint(t1, 208.45), StudyPoint(t2, 210.8)))
                )
            ),
            ComputedStudyOutput(
                instanceId = "quick_rsi_RSI_2",
                type = StudyType.RSI,
                title = "RSI(2)",
                pane = StudyPane.LOWER,
                series = listOf(
                    StudySeriesOutput("rsi", "RSI(2)", "#58A6FF", 2, StudyLineStyle.SOLID, listOf(StudyPoint(t1, 0.0), StudyPoint(t2, 54.0)))
                )
            )
        )

        val latest = pipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = true, rsiMode = RsiPaneMode.RSI_2),
                computedStudies = studies,
                crosshair = CrosshairTelemetry(active = false)
            )
        )
        val hovered = pipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = true, rsiMode = RsiPaneMode.RSI_2),
                computedStudies = studies,
                crosshair = CrosshairTelemetry(
                    epochSeconds = t1,
                    open = 207.5,
                    high = 208.75,
                    low = 207.0,
                    close = 208.25,
                    volume = 320_000L,
                    active = true
                )
            )
        )

        assertFalse(latest.isHovering)
        assertEquals("Dec 3 16:00", latest.timestampLabel)
        assertEquals(211.5, latest.close)
        assertEquals("RSI(2)", latest.items.first { it.key == "rsi" }.label)
        assertEquals("210.25", latest.items.first { it.key == "ema9" }.formattedValue)

        assertTrue(hovered.isHovering)
        assertEquals("Dec 3 11:15", hovered.timestampLabel)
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
        val barTime = 1_700_000_000L
        val candles = listOf(ChartCandle(barTime, 100.0, 101.0, 99.0, 100.5, 1_000L))
        val scenarios = listOf(
            Triple(StudyPoint(barTime, 11.314, "#00E5FF"), StudyPoint(barTime, 0.0, "#FF3B30", "ON (5)"), "+11.31" to ("ON (5)" to "#FF3B30")),
            Triple(StudyPoint(barTime, 6.42, "#2563EB"), StudyPoint(barTime, 0.0, "#22C55E", "FIRED ▲"), "+6.42" to ("FIRED ▲" to "#22C55E")),
            Triple(StudyPoint(barTime, -4.18, "#EF4444"), StudyPoint(barTime, 0.0, "#22C55E", "FIRED ▼"), "-4.18" to ("FIRED ▼" to "#F97316")),
            Triple(StudyPoint(barTime, -1.25, "#FACC15"), StudyPoint(barTime, 0.0, "#22C55E", "OFF"), "-1.25" to ("OFF" to "#6EE7B7"))
        )

        for ((momPt, sqzPt, expected) in scenarios) {
            val (expectedMom, expectedSqz) = expected
            val (expectedState, expectedSqzColor) = expectedSqz
            val sqzStudy = ComputedStudyOutput(
                instanceId = "sqz_1",
                type = StudyType.TTM_SQUEEZE,
                title = "TTM Squeeze",
                pane = StudyPane.LOWER,
                series = listOf(
                    StudySeriesOutput("momentum", "Momentum", "#00E5FF", 2, StudyLineStyle.HISTOGRAM, listOf(momPt)),
                    StudySeriesOutput("squeeze", "Squeeze Dots", "#FF3B30", 3, StudyLineStyle.DOTS, listOf(sqzPt))
                )
            )
            val snapshot = pipeline.renderLegendForCrosshair(
                CrosshairLegendRequest(
                    candles = candles,
                    timeframe = ChartTimeframe.M5,
                    chartTimezone = nyTimezone,
                    overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF),
                    computedStudies = listOf(sqzStudy),
                    crosshair = CrosshairTelemetry(epochSeconds = barTime, active = true)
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
        val barTime = 1_700_000_000L
        val candles = listOf(ChartCandle(barTime, 100.0, 101.0, 99.0, 100.5, 1_000L))
        val redArgb = ThinkScriptSanitizer.hexToArgb("#EF4444")
        val greenArgb = ThinkScriptSanitizer.hexToArgb("#22C55E")

        val custom = ComputedCustomThinkScriptOutput(
            studyId = "sqz",
            studyName = "Squeeze MTF",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.LOWER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "minPlot",
                        values = listOf(12.0),
                        colorHex = "#38BDF8",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.POINTS,
                        barColorsArgb = intArrayOf(redArgb)
                    ),
                    ThinkScriptPlotOutput(
                        name = "five_minPlot",
                        values = listOf(11.0),
                        colorHex = "#38BDF8",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.POINTS,
                        barColorsArgb = intArrayOf(greenArgb)
                    )
                ),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 5,
                truncatedByBudget = false
            )
        )

        val snapshot = pipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.M1,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF),
                computedStudies = emptyList(),
                computedCustomStudies = listOf(custom),
                crosshair = CrosshairTelemetry(active = false)
            )
        )
        assertEquals("#EF4444", snapshot.items.first { it.key == "custom_sqz_minPlot" }.colorHex)
        assertEquals("#22C55E", snapshot.items.first { it.key == "custom_sqz_five_minPlot" }.colorHex)
    }

    private fun quickUpper(
        instanceId: String,
        type: StudyType,
        label: String,
        colorHex: String,
        time: Long,
        value: Double,
        plotKey: String = "line",
        intradayOnlySkipped: Boolean = false
    ) = ComputedStudyOutput(
        instanceId = instanceId,
        type = type,
        title = label,
        pane = StudyPane.UPPER,
        intradayOnlySkipped = intradayOnlySkipped,
        series = listOf(
            StudySeriesOutput(
                plotKey = plotKey,
                label = label,
                colorHex = colorHex,
                lineWidth = 2,
                style = StudyLineStyle.SOLID,
                points = listOf(StudyPoint(time, value))
            )
        )
    )

    private fun quickRsi(
        instanceId: String,
        label: String,
        time: Long,
        value: Double
    ) = ComputedStudyOutput(
        instanceId = instanceId,
        type = StudyType.RSI,
        title = label,
        pane = StudyPane.LOWER,
        series = listOf(
            StudySeriesOutput(
                plotKey = "rsi",
                label = label,
                colorHex = "#58A6FF",
                lineWidth = 2,
                style = StudyLineStyle.SOLID,
                points = listOf(StudyPoint(time, value))
            )
        )
    )
}
