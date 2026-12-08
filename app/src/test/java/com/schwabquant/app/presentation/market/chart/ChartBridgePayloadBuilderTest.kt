package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartIndicatorBundle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCloudOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLabelOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartBridgePayloadBuilderTest {

    @Test
    fun `explicitNulls false omits null fields from serialized bridge JSON`() {
        val study = ComputedStudyOutput(
            instanceId = "tos_ema",
            type = StudyType.EMA,
            title = "EMA(9)",
            pane = StudyPane.UPPER,
            series = listOf(
                StudySeriesOutput(
                    plotKey = "line",
                    label = "EMA(9)",
                    colorHex = "#38BDF8",
                    lineWidth = 2,
                    style = StudyLineStyle.SOLID,
                    points = listOf(
                        StudyPoint(time = 1_700_000_000L, value = 100.5, colorHex = null)
                    )
                )
            )
        )

        val res = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
            computedStudies = listOf(study),
            customStudies = emptyList(),
            barTimestamps = listOf(1_700_000_000L),
            indicators = ChartIndicatorBundle(),
            rsiMode = RsiPaneMode.OFF,
            accentColor = "#58A6FF",
            timeframe = ChartTimeframe.D1,
            minEpochSeconds = null
        )

        assertFalse(res.json.contains("\"volumeProfile\":null"))
        assertFalse(res.json.contains("\"color\":null"))
    }

    @Test
    fun `maps custom upper plots clouds labels and enforces combined 3-lower-pane cap`() {
        val barTimes = listOf(1_700_000_000L, 1_700_086_400L, 1_700_172_800L)
        val builtInLower = listOf(
            ComputedStudyOutput(
                instanceId = "tos_rsi_1",
                type = StudyType.RSI,
                title = "RSI(14)",
                pane = StudyPane.LOWER,
                series = listOf(
                    StudySeriesOutput(
                        plotKey = "rsi",
                        label = "RSI",
                        colorHex = "#58A6FF",
                        lineWidth = 2,
                        style = StudyLineStyle.SOLID,
                        points = barTimes.map { StudyPoint(it, 55.0) }
                    )
                )
            ),
            ComputedStudyOutput(
                instanceId = "tos_macd_2",
                type = StudyType.MACD,
                title = "MACD",
                pane = StudyPane.LOWER,
                series = listOf(
                    StudySeriesOutput(
                        plotKey = "macd",
                        label = "MACD",
                        colorHex = "#22C55E",
                        lineWidth = 2,
                        style = StudyLineStyle.SOLID,
                        points = barTimes.map { StudyPoint(it, 1.2) }
                    )
                )
            )
        )

        val customUpper = ComputedCustomThinkScriptOutput(
            studyId = "c_upper",
            studyName = "Upper Ribbon",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.UPPER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "Fast",
                        values = listOf(Double.NaN, 101.25, Double.POSITIVE_INFINITY),
                        colorHex = "#22C55E",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.LINE
                    )
                ),
                clouds = listOf(
                    ThinkScriptCloudOutput(
                        name = "cloud_0",
                        series1 = listOf(100.0, 101.0, 102.0),
                        series2 = listOf(99.0, 100.0, 101.0),
                        positiveColorHex = "#22C55E",
                        negativeColorHex = "#EF4444"
                    )
                ),
                labels = listOf(
                    ThinkScriptLabelOutput(
                        text = "Bullish\nRibbon\u0007",
                        colorHex = "not-a-color"
                    )
                ),
                diagnostics = emptyList(),
                opsExecuted = 10,
                truncatedByBudget = false
            )
        )

        val customLowerFits = ComputedCustomThinkScriptOutput(
            studyId = "c_lower_1",
            studyName = "Custom Mom",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.LOWER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "Hist",
                        values = listOf(0.5, 0.8, 1.1),
                        colorHex = "#38BDF8",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.HISTOGRAM
                    )
                ),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 10,
                truncatedByBudget = false
            )
        )

        val customLowerOverflow = ComputedCustomThinkScriptOutput(
            studyId = "c_lower_2",
            studyName = "Overflow Osc",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.LOWER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "Osc",
                        values = listOf(10.0, 20.0, 30.0),
                        colorHex = "#F59E0B",
                        lineWidth = 2,
                        style = StudyLineStyle.SOLID.let { ThinkScriptPlotStyle.LINE }
                    )
                ),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 10,
                truncatedByBudget = false
            )
        )

        val res = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
            computedStudies = builtInLower,
            customStudies = listOf(customUpper, customLowerFits, customLowerOverflow),
            barTimestamps = barTimes,
            indicators = ChartIndicatorBundle(),
            rsiMode = RsiPaneMode.RSI_14,
            accentColor = "#58A6FF",
            timeframe = ChartTimeframe.D1,
            minEpochSeconds = null
        )

        assertEquals(listOf("Overflow Osc"), res.skippedLowerCustomStudyNames)
        assertFalse(res.json.contains("NaN"))
        assertFalse(res.json.contains("Infinity"))

        val decoded = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), res.json)
        assertEquals(1, decoded.upperSeries.size)
        assertEquals(1, decoded.upperSeries.first().points.size)
        assertEquals(101.25, decoded.upperSeries.first().points.first().value)
        assertEquals(1, decoded.upperClouds.size)
        assertEquals(3, decoded.lowerPanes.size)
        assertEquals("custom_c_lower_1", decoded.lowerPanes[2].paneId)
        assertEquals("HISTOGRAM", decoded.lowerPanes[2].series.first().style)
        assertEquals(1, decoded.customLabels.size)
        assertEquals("Bullish Ribbon", decoded.customLabels.first().text)
        assertEquals("#38BDF8", decoded.customLabels.first().color)
    }

    @Test
    fun `sanitizeJsonForJsLiteral escapes U+2028 and U+2029 and trims intraday oversized payloads`() {
        val raw = "a\u2028b\u2029c"
        val escaped = sanitizeJsonForJsLiteral(raw)
        assertEquals("a\\u2028b\\u2029c", escaped)

        val largeCount = 2_500
        val timestamps = List(largeCount) { 1_700_000_000L + it * 60L }
        val customStudies = buildOversizedCustomStudies(largeCount)

        val res = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
            computedStudies = emptyList(),
            customStudies = customStudies,
            barTimestamps = timestamps,
            indicators = ChartIndicatorBundle(),
            rsiMode = RsiPaneMode.OFF,
            accentColor = "#58A6FF",
            timeframe = ChartTimeframe.M1,
            minEpochSeconds = null
        )
        assertTrue(res.json.length <= ChartBridgePayloadBuilder.MAX_BRIDGE_PAYLOAD_CHARS)
        val decoded = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), res.json)
        val firstSeriesPoints = decoded.upperSeries.first().points
        assertTrue(firstSeriesPoints.size < largeCount, "Expected intraday studies trim to reduce point count")
        assertEquals(timestamps.last(), firstSeriesPoints.last().time)
    }

    @Test
    fun `MEDIUM-2 enforces MAX_BRIDGE_PAYLOAD_CHARS on oversized D1 studies payloads`() {
        val largeCount = 2_500
        val timestamps = List(largeCount) { 1_700_000_000L + it * 86_400L }
        val customStudies = buildOversizedCustomStudies(largeCount)

        val res = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
            computedStudies = emptyList(),
            customStudies = customStudies,
            barTimestamps = timestamps,
            indicators = ChartIndicatorBundle(),
            rsiMode = RsiPaneMode.OFF,
            accentColor = "#58A6FF",
            timeframe = ChartTimeframe.D1,
            minEpochSeconds = null
        )
        assertTrue(res.json.length <= ChartBridgePayloadBuilder.MAX_BRIDGE_PAYLOAD_CHARS)
        val decoded = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), res.json)
        val firstSeriesPoints = decoded.upperSeries.first().points
        assertTrue(firstSeriesPoints.size < largeCount, "Expected D1 studies trim to reduce point count")
        assertEquals(timestamps.last(), firstSeriesPoints.last().time)
    }

    @Test
    fun `MEDIUM-2 enforces MAX_BRIDGE_PAYLOAD_CHARS on oversized D1 chart data payloads`() {
        val candleCount = 25_000
        val candles = List(candleCount) { idx ->
            ChartCandle(
                epochSeconds = 1_500_000_000L + idx * 86_400L,
                open = 100.1234,
                high = 101.5678,
                low = 99.4321,
                close = 100.9876,
                volume = 1_234_567L + idx
            )
        }
        val res = ChartBridgePayloadBuilder.buildSerializedChartData(
            candles = candles,
            indicators = ChartIndicatorBundle(),
            toggles = ChartOverlayToggles(
                ema9 = false,
                ema21 = false,
                vwap = false,
                rsiMode = RsiPaneMode.OFF
            ),
            computedStudies = emptyList(),
            timeframe = ChartTimeframe.D1,
            theme = testTheme(),
            fitContent = true,
            initialVisibleBars = null
        )
        assertTrue(res.json.length <= ChartBridgePayloadBuilder.MAX_BRIDGE_PAYLOAD_CHARS)
        assertTrue(res.minEpochSeconds!! > candles.first().epochSeconds)
        val decoded = ChartBridgeJson.decodeFromString(ChartDataPayload.serializer(), res.json)
        assertTrue(decoded.candles.size < candleCount, "Expected D1 chart payload trim to reduce candle count")
        assertEquals(candles.last().epochSeconds, decoded.candles.last().time)
    }

    @Test
    fun `MEDIUM-2 leaves normal D1 payloads under budget untouched with zero trim`() {
        val barCount = 250
        val candles = List(barCount) { idx ->
            ChartCandle(
                epochSeconds = 1_700_000_000L + idx * 86_400L,
                open = 100.0 + idx,
                high = 101.0 + idx,
                low = 99.0 + idx,
                close = 100.5 + idx,
                volume = 10_000L
            )
        }
        val chartRes = ChartBridgePayloadBuilder.buildSerializedChartData(
            candles = candles,
            indicators = ChartIndicatorBundle(),
            toggles = ChartOverlayToggles(
                ema9 = false,
                ema21 = false,
                vwap = false,
                rsiMode = RsiPaneMode.OFF
            ),
            computedStudies = emptyList(),
            timeframe = ChartTimeframe.D1,
            theme = testTheme(),
            fitContent = true,
            initialVisibleBars = null
        )
        assertEquals(candles.first().epochSeconds, chartRes.minEpochSeconds)
        val decodedChart = ChartBridgeJson.decodeFromString(ChartDataPayload.serializer(), chartRes.json)
        assertEquals(barCount, decodedChart.candles.size)

        val timestamps = candles.map { it.epochSeconds }
        val customStudy = ComputedCustomThinkScriptOutput(
            studyId = "normal_d1",
            studyName = "Normal",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.UPPER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "Line",
                        values = List(barCount) { 100.0 + it },
                        colorHex = "#38BDF8",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.LINE
                    )
                ),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 10,
                truncatedByBudget = false
            )
        )
        val studiesRes = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
            computedStudies = emptyList(),
            customStudies = listOf(customStudy),
            barTimestamps = timestamps,
            indicators = ChartIndicatorBundle(),
            rsiMode = RsiPaneMode.OFF,
            accentColor = "#58A6FF",
            timeframe = ChartTimeframe.D1,
            minEpochSeconds = null
        )
        val decodedStudies = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), studiesRes.json)
        assertEquals(barCount, decodedStudies.upperSeries.first().points.size)
    }

    private fun buildOversizedCustomStudies(barCount: Int): List<ComputedCustomThinkScriptOutput> =
        (1..6).map { studyIdx ->
            val bigPlots = (1..8).map { idx ->
                ThinkScriptPlotOutput(
                    name = "LongPlotName_${studyIdx}_${idx}_" + "x".repeat(40),
                    values = List(barCount) { 100.0 + it * 0.01 },
                    colorHex = "#38BDF8",
                    lineWidth = 2,
                    style = ThinkScriptPlotStyle.LINE
                )
            }
            ComputedCustomThinkScriptOutput(
                studyId = "huge_$studyIdx",
                studyName = "Huge $studyIdx",
                result = ThinkScriptEvalResult(
                    placement = ThinkScriptPlacement.UPPER,
                    hideOnDaily = false,
                    inputs = emptyList(),
                    plots = bigPlots,
                    clouds = emptyList(),
                    labels = emptyList(),
                    diagnostics = emptyList(),
                    opsExecuted = 100,
                    truncatedByBudget = false
                )
            )
        }

    private fun testTheme() = ChartThemePayload(
        backgroundColor = "#0D1117",
        gridColor = "#161B22",
        textColor = "#8B949E",
        borderColor = "#30363D",
        upColor = "#22C55E",
        downColor = "#EF4444",
        accentColor = "#58A6FF"
    )
}
