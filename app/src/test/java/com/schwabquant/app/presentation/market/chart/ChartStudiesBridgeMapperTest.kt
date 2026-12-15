package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyCloudOutput
import com.schwabquant.app.core.quant.studies.StudyCloudPoint
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.VolumeProfileBin
import com.schwabquant.app.core.quant.studies.VolumeProfileOutput
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCloudOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCurveStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPaintingStrategy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptVerticalLineOutput
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChartStudiesBridgeMapperTest {

    private val pipeline = ChartRenderPipeline()

    @Test
    fun `maps BOOLEAN_POINTS VALUES_ABOVE VALUES_BELOW and BOOLEAN_WEDGE strategies to JsChartMarker`() {
        val barTimes = listOf(1_700_000_000L, 1_700_086_400L, 1_700_172_800L)
        val custom = ComputedCustomThinkScriptOutput(
            studyId = "markers_test",
            studyName = "Markers",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.UPPER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "boolPts",
                        values = listOf(0.0, 1.0, Double.NaN),
                        colorHex = "#22C55E",
                        lineWidth = 2,
                        style = ThinkScriptPlotStyle.POINTS,
                        paintingStrategy = ThinkScriptPaintingStrategy.BOOLEAN_POINTS
                    ),
                    ThinkScriptPlotOutput(
                        name = "valsAbove",
                        values = listOf(101.25, Double.NaN, 103.0),
                        colorHex = "#38BDF8",
                        lineWidth = 1,
                        style = ThinkScriptPlotStyle.POINTS,
                        paintingStrategy = ThinkScriptPaintingStrategy.VALUES_ABOVE
                    ),
                    ThinkScriptPlotOutput(
                        name = "valsBelow",
                        values = listOf(Double.NaN, 99.5, Double.NaN),
                        colorHex = "#F97316",
                        lineWidth = 1,
                        style = ThinkScriptPlotStyle.POINTS,
                        paintingStrategy = ThinkScriptPaintingStrategy.VALUES_BELOW
                    ),
                    ThinkScriptPlotOutput(
                        name = "wedgeUp",
                        values = listOf(1.0, 0.0, 0.0),
                        colorHex = "#22C55E",
                        lineWidth = 1,
                        style = ThinkScriptPlotStyle.POINTS,
                        paintingStrategy = ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP
                    ),
                    ThinkScriptPlotOutput(
                        name = "wedgeDown",
                        values = listOf(0.0, 0.0, 1.0),
                        colorHex = "#EF4444",
                        lineWidth = 1,
                        style = ThinkScriptPlotStyle.POINTS,
                        paintingStrategy = ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_DOWN
                    )
                ),
                clouds = emptyList(),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 10,
                truncatedByBudget = false
            )
        )

        val payload = pipeline.buildStudiesBridge(
            computedStudies = emptyList(),
            customStudies = listOf(custom),
            barTimestamps = barTimes
        ).payload

        assertTrue(payload.upperSeries.isEmpty(), "Marker-only strategies must not emit upperSeries points")
        assertEquals(6, payload.upperMarkers.size)

        val circleMarker = payload.upperMarkers.first { it.shape == "circle" && it.text == null }
        assertEquals(barTimes[1], circleMarker.time)
        assertEquals("inBar", circleMarker.position)

        val aboveLabel = payload.upperMarkers.first { it.position == "aboveBar" && it.text != null }
        assertEquals("101.25", aboveLabel.text)

        val belowLabel = payload.upperMarkers.first { it.position == "belowBar" && it.text != null }
        assertEquals("99.50", belowLabel.text)

        val wedgeUp = payload.upperMarkers.first { it.shape == "arrowUp" }
        assertEquals("belowBar", wedgeUp.position)
        assertEquals(barTimes[0], wedgeUp.time)

        val wedgeDown = payload.upperMarkers.first { it.shape == "arrowDown" }
        assertEquals("aboveBar", wedgeDown.position)
        assertEquals(barTimes[2], wedgeDown.time)
    }

    @Test
    fun `hexToRgba slices 8-char RRGGBBAA correctly and retains vertical-line-only lower panes`() {
        val barTimes = listOf(1_700_000_000L, 1_700_086_400L)
        val customLower = ComputedCustomThinkScriptOutput(
            studyId = "vert_only",
            studyName = "VerticalOnly",
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.LOWER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = emptyList(),
                clouds = listOf(
                    ThinkScriptCloudOutput(
                        name = "custom_cloud",
                        series1 = listOf(1.0, 2.0),
                        series2 = listOf(0.5, 1.5),
                        positiveColorHex = "#26A69A",
                        negativeColorHex = "#EF5350"
                    )
                ),
                labels = emptyList(),
                diagnostics = emptyList(),
                opsExecuted = 5,
                truncatedByBudget = false,
                verticalLines = listOf(
                    ThinkScriptVerticalLineOutput(
                        barIndex = 1,
                        text = "Trigger",
                        colorHex = "#38BDF8",
                        strokeStyle = ThinkScriptCurveStyle.FIRM
                    )
                )
            )
        )

        val builtInCloudStudy = ComputedStudyOutput(
            instanceId = "bb_test",
            type = StudyType.BOLLINGER_BANDS,
            title = "BB",
            pane = StudyPane.UPPER,
            series = emptyList(),
            clouds = listOf(
                StudyCloudOutput(
                    id = "bb_cloud",
                    upperPlotKey = "upper",
                    lowerPlotKey = "lower",
                    bullishFillHex = "#26A69A33",
                    bearishFillHex = "#EF535033",
                    points = listOf(
                        StudyCloudPoint(barTimes[0], 102.0, 98.0),
                        StudyCloudPoint(barTimes[1], 103.0, 99.0)
                    )
                )
            )
        )

        val payload = pipeline.buildStudiesBridge(
            computedStudies = listOf(builtInCloudStudy),
            customStudies = listOf(customLower),
            barTimestamps = barTimes
        ).payload

        assertEquals(1, payload.lowerPanes.size)
        val pane = payload.lowerPanes.single()
        assertEquals(1, pane.verticalLines.size)
        assertEquals("rgba(38, 166, 154, 0.16)", payload.upperClouds.single().bullishFillColor)
        assertEquals("rgba(239, 83, 80, 0.16)", payload.upperClouds.single().bearishFillColor)
        assertEquals("rgba(38, 166, 154, 0.16)", pane.clouds.single().bullishFillColor)
        assertEquals("rgba(239, 83, 80, 0.16)", pane.clouds.single().bearishFillColor)

        val vertOnlyLower = ComputedCustomThinkScriptOutput(
            studyId = "vert_only_no_cloud",
            studyName = "VerticalOnlyNoCloud",
            result = customLower.result.copy(clouds = emptyList())
        )
        val vertOnlyPayload = pipeline.buildStudiesBridge(
            computedStudies = emptyList(),
            customStudies = listOf(vertOnlyLower),
            barTimestamps = barTimes
        ).payload
        assertEquals(1, vertOnlyPayload.lowerPanes.size)
        assertEquals(1, vertOnlyPayload.lowerPanes.single().verticalLines.size)
    }

    @Test
    fun `non-finite volumeProfile and liveBarUpdate are safely guarded`() {
        val vpStudy = ComputedStudyOutput(
            instanceId = "vp_nan",
            type = StudyType.VOLUME_PROFILE,
            title = "VP",
            pane = StudyPane.UPPER,
            series = emptyList(),
            volumeProfile = VolumeProfileOutput(
                bins = listOf(VolumeProfileBin(100.0, 101.0, 500.0)),
                vpocPrice = Double.NaN,
                vahPrice = 101.0,
                valPrice = 100.0
            )
        )
        val payload = pipeline.buildStudiesBridge(
            computedStudies = listOf(vpStudy)
        ).payload
        assertNull(payload.volumeProfile)

        val theme = ChartThemePayload(
            backgroundColor = "#0D1117",
            gridColor = "#161B22",
            textColor = "#8B949E",
            borderColor = "#30363D",
            upColor = "#22C55E",
            downColor = "#EF4444",
            accentColor = "#58A6FF"
        )
        val liveUpdate = ChartRenderPipeline.buildLiveBarUpdate(
            candle = ChartCandle(1_700_000_000L, 100.0, 101.0, 99.0, Double.NaN, 100L),
            theme = theme
        )
        assertNull(liveUpdate)
    }
}
