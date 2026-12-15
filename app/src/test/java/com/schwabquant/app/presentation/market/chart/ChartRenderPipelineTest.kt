package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.analyzer.ChartAvwapCurveOverlay
import com.schwabquant.app.core.quant.analyzer.ChartAvwapPoint
import com.schwabquant.app.core.quant.analyzer.ChartKeyLevelLine
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartStrategyOverlayLine
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.presentation.theme.AppThemeType
import io.mockk.spyk
import io.mockk.verify
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.ZoneId
import java.time.ZonedDateTime

class ChartRenderPipelineTest {

    private val pipeline = ChartRenderPipeline()
    private val nyZone = ZoneId.of("America/New_York")
    private val utcTimezone = ChartTimezoneCatalog.resolveOption("UTC")
    private val nyTimezone = ChartTimezoneCatalog.resolveOption("America/New_York")

    @Test
    fun `quick-toggle SMA EMA and Wilder RMA match exact mathematical recurrences via generic study pipeline`() {
        // 55 linear bars: close[i] = 10.0 + 2.0 * i
        val candles = (0 until 55).map { idx ->
            val p = 10.0 + 2.0 * idx
            ChartCandle(
                epochSeconds = 1_700_000_000L + idx * 86_400L,
                open = p,
                high = p + 0.5,
                low = p - 0.5,
                close = p,
                volume = 1_000L
            )
        }

        val snap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.D1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = true,
                    ema21 = false,
                    sma50 = true,
                    sma200 = false,
                    rma = true,
                    vwap = true, // suppressed on D1
                    rsiMode = RsiPaneMode.OFF
                ),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )

        val decodedStudies = ChartBridgeJson.decodeFromString(
            ChartStudiesBridgePayload.serializer(),
            snap.studiesPayloadJson!!
        )

        // EMA9 seed at index 8: avg(10, 12, ..., 26) = 18.0; step 9 (close=28): 28*0.2 + 18*0.8 = 20.0
        val ema9Series = decodedStudies.upperSeries.single { it.id == "quick_ema9_line" }
        assertEquals(55 - 9 + 1, ema9Series.points.size)
        assertEquals(18.0, ema9Series.points[0].value, 1e-4)
        assertEquals(20.0, ema9Series.points[1].value, 1e-4)
        assertEquals(22.0, ema9Series.points[2].value, 1e-4)

        // SMA50 at index 49: avg(10..108 step 2) = (10 + 108) / 2 = 59.0; index 50 = 61.0
        val sma50Series = decodedStudies.upperSeries.single { it.id == "quick_sma50_line" }
        assertEquals(55 - 50 + 1, sma50Series.points.size)
        assertEquals(59.0, sma50Series.points[0].value, 1e-4)
        assertEquals(61.0, sma50Series.points[1].value, 1e-4)

        // RMA9 seed at index 8 = 18.0; step 9 (close=28): (18*8 + 28)/9 = 19.1111...
        val rma9Series = decodedStudies.upperSeries.single { it.id == "quick_rma9_line" }
        assertEquals(55 - 9 + 1, rma9Series.points.size)
        assertEquals(18.0, rma9Series.points[0].value, 1e-4)
        assertEquals((18.0 * 8.0 + 28.0) / 9.0, rma9Series.points[1].value, 1e-4)
        assertTrue(decodedStudies.upperSeries.any { it.id == "quick_rma21_line" })

        // VWAP must be omitted on D1
        assertFalse(decodedStudies.upperSeries.any { it.id.startsWith("quick_vwap") })
        assertFalse(snap.chartLegend.items.any { it.key == "vwap" })
    }

    @Test
    fun `quick-toggle session VWAP resets on America New_York date boundary and omits bands`() {
        val day1Bar1 = ChartCandle(
            epochSeconds = ZonedDateTime.of(2026, 11, 18, 10, 0, 0, 0, nyZone).toEpochSecond(),
            open = 100.0, high = 102.0, low = 98.0, close = 100.0, volume = 1_000L // typical = 100
        )
        val day1Bar2 = ChartCandle(
            epochSeconds = ZonedDateTime.of(2026, 11, 18, 10, 30, 0, 0, nyZone).toEpochSecond(),
            open = 108.0, high = 112.0, low = 108.0, close = 110.0, volume = 1_000L // typical = 110
        )
        val day2Bar1 = ChartCandle(
            epochSeconds = ZonedDateTime.of(2026, 11, 19, 9, 30, 0, 0, nyZone).toEpochSecond(),
            open = 200.0, high = 200.0, low = 200.0, close = 200.0, volume = 500L // reset -> 200
        )

        val snap = pipeline.render(
            ChartRenderRequest(
                candles = listOf(day1Bar1, day1Bar2, day2Bar1),
                timeframe = ChartTimeframe.M30,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = false,
                    ema21 = false,
                    vwap = true,
                    rsiMode = RsiPaneMode.OFF
                ),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )

        val decoded = ChartBridgeJson.decodeFromString(
            ChartStudiesBridgePayload.serializer(),
            snap.studiesPayloadJson!!
        )
        assertEquals(1, decoded.upperSeries.size)
        val vwapSeries = decoded.upperSeries.single()
        assertEquals("quick_vwap_vwap", vwapSeries.id)
        assertTrue(decoded.upperClouds.isEmpty(), "Quick VWAP must not emit deviation band clouds")
        assertEquals(3, vwapSeries.points.size)
        assertEquals(100.0, vwapSeries.points[0].value, 1e-4)
        assertEquals(105.0, vwapSeries.points[1].value, 1e-4)
        assertEquals(200.0, vwapSeries.points[2].value, 1e-4)
    }

    @Test
    fun `quick-toggle RSI14 and RSI2 stay strictly bounded 0 to 100 across extremes`() {
        val upTrend = (1..20).map { i ->
            ChartCandle(1_700_000_000L + i * 60L, i.toDouble(), i.toDouble(), i.toDouble(), i.toDouble(), 100L)
        }
        val downTrend = (20 downTo 1).mapIndexed { idx, p ->
            ChartCandle(1_700_000_000L + idx * 60L, p.toDouble(), p.toDouble(), p.toDouble(), p.toDouble(), 100L)
        }
        val mixed = listOf(100.0, 103.0, 101.0, 104.0, 102.0, 106.0, 105.0, 108.0, 104.0, 107.0, 109.0, 106.0, 110.0, 111.0, 108.0, 112.0, 113.0)
            .mapIndexed { idx, p -> ChartCandle(1_700_000_000L + idx * 60L, p, p + 1, p - 1, p, 500L) }

        val upSnap = pipeline.render(
            ChartRenderRequest(
                candles = upTrend,
                timeframe = ChartTimeframe.M1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.RSI_14),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )
        val upPane = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), upSnap.studiesPayloadJson!!).lowerPanes.single()
        assertEquals("percent", upPane.yAxisFormat)
        assertEquals("RSI(14)", upPane.title)
        assertTrue(upPane.series.single().points.all { it.value in 0.0..100.0 })
        assertEquals(100.0, upPane.series.single().points.last().value, 1e-4)

        val downSnap = pipeline.render(
            ChartRenderRequest(
                candles = downTrend,
                timeframe = ChartTimeframe.M1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.RSI_2),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )
        val downPane = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), downSnap.studiesPayloadJson!!).lowerPanes.single()
        assertEquals("RSI(2)", downPane.title)
        assertTrue(downPane.series.single().points.all { it.value in 0.0..100.0 })
        assertEquals(0.0, downPane.series.single().points.last().value, 1e-4)

        val mixedSnap = pipeline.render(
            ChartRenderRequest(
                candles = mixed,
                timeframe = ChartTimeframe.M1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.RSI_14),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )
        val mixedPane = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), mixedSnap.studiesPayloadJson!!).lowerPanes.single()
        assertTrue(mixedPane.series.single().points.all { it.value in 0.0..100.0 })
    }

    @Test
    fun `deduplicates quick-toggle studies when activeStudies already contains same upper or RSI study`() {
        val candles = buildCandles(40, startEpoch = 1_700_000_000L, stepSeconds = 300L)
        val customEma = ToSStudyCatalog.createDefaultInstance(StudyType.EMA, "user_ema_12").copy(
            intParams = mapOf("period" to 12),
            customTitle = "EMA(12)"
        )
        val customRsi = ToSStudyCatalog.createDefaultInstance(StudyType.RSI, "user_rsi_14").copy(
            intParams = mapOf("period" to 14, "overbought" to 70, "oversold" to 30)
        )

        val snap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = true,
                    ema21 = true,
                    vwap = false,
                    rsiMode = RsiPaneMode.RSI_14
                ),
                activeStudies = listOf(customEma, customRsi),
                computeChandelier = false
            )
        )

        val decodedStudies = ChartBridgeJson.decodeFromString(
            ChartStudiesBridgePayload.serializer(),
            snap.studiesPayloadJson!!
        )
        // Must only emit user_ema_12 (zero quick_ema9 / quick_ema21 duplicates)
        assertEquals(listOf("user_ema_12_line"), decodedStudies.upperSeries.map { it.id })
        // Must only emit user_rsi_14 (zero quick_rsi duplicate pane)
        assertEquals(listOf("user_rsi_14"), decodedStudies.lowerPanes.map { it.paneId })
        // Legend must likewise contain only the single EMA(12) and single RSI(14) study items
        assertFalse(snap.chartLegend.items.any { it.key == "ema9" || it.key == "ema21" || it.key == "rsi" })
        assertTrue(snap.chartLegend.items.any { it.key == "study_user_ema_12_line" })
        assertTrue(snap.chartLegend.items.any { it.key == "study_user_rsi_14_rsi" })
    }

    @Test
    fun `enforces MAX_LOWER_PANES in strict priority order non-quick ToS then custom then quick RSI`() {
        val candles = buildCandles(50, startEpoch = 1_700_000_000L, stepSeconds = 86_400L)
        val tosMacd = ToSStudyCatalog.createDefaultInstance(StudyType.MACD, "tos_macd")
        val custom1 = simpleCustomLower("c1", "CustomOne", candles.size)
        val custom2 = simpleCustomLower("c2", "CustomTwo", candles.size)
        val custom3 = simpleCustomLower("c3", "CustomThree", candles.size)

        // 1 ToS lower + 3 custom lower + quick RSI -> ToS(1) + CustomOne + CustomTwo; CustomThree skipped; quick RSI omitted
        val snap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.D1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.RSI_14),
                activeStudies = listOf(tosMacd),
                customStudies = listOf(custom1, custom2, custom3),
                computeChandelier = false
            )
        )

        val decoded = ChartBridgeJson.decodeFromString(
            ChartStudiesBridgePayload.serializer(),
            snap.studiesPayloadJson!!
        )
        assertEquals(listOf("tos_macd", "custom_c1", "custom_c2"), decoded.lowerPanes.map { it.paneId })
        assertEquals(listOf("CustomThree"), snap.skippedLowerCustomStudyNames)
        assertFalse(snap.computedStudies.any { it.instanceId.startsWith("quick_rsi_") })
    }

    @Test
    fun `single-pass synchronized minEpochSeconds trim aligns ChartDataPayload and studiesPayload and skips chart rebuild when disabled`() {
        // 2,650 M1 candles exceeds maxBridgeBarsFor(M1) = 2,500 -> trims to last 2,500 bars
        val candles = buildCandles(2_650, startEpoch = 1_700_000_000L, stepSeconds = 60L)
        val expectedMinEpoch = candles[150].epochSeconds

        val fullSnap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.M1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF),
                activeStudies = emptyList(),
                rebuildChartData = true,
                computeChandelier = false
            )
        )

        assertEquals(expectedMinEpoch, fullSnap.minEpochSeconds)
        val decodedChart = ChartBridgeJson.decodeFromString(ChartDataPayload.serializer(), fullSnap.chartDataJson!!)
        val decodedStudies = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), fullSnap.studiesPayloadJson!!)
        assertEquals(2_500, decodedChart.candles.size)
        assertEquals(expectedMinEpoch, decodedChart.candles.first().time)
        assertEquals(expectedMinEpoch, decodedStudies.upperSeries.single { it.id == "quick_ema9_line" }.points.first().time)
        // Untrimmed computedStudies still cover full history for legend lookups
        assertEquals(2_650 - 9 + 1, fullSnap.computedStudies.single().series.single().points.size)

        // When rebuildChartData == false, chartDataJson is null and existingMinEpochSeconds is honored
        val studyOnlySnap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.M1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF),
                activeStudies = emptyList(),
                rebuildChartData = false,
                existingMinEpochSeconds = expectedMinEpoch,
                computeChandelier = false
            )
        )
        assertNull(studyOnlySnap.chartDataJson)
        assertEquals(expectedMinEpoch, studyOnlySnap.minEpochSeconds)
        val decodedStudiesOnly = ChartBridgeJson.decodeFromString(ChartStudiesBridgePayload.serializer(), studyOnlySnap.studiesPayloadJson!!)
        assertEquals(expectedMinEpoch, decodedStudiesOnly.upperSeries.single().points.first().time)
    }

    @Test
    fun `empty candles fail closed cleanly with null bridge payloads`() {
        val snap = pipeline.render(
            ChartRenderRequest(
                candles = emptyList(),
                timeframe = ChartTimeframe.D1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(),
                activeStudies = ToSStudyCatalog.defaultSwingStudies()
            )
        )
        assertNull(snap.chartDataJson)
        assertNull(snap.studiesPayloadJson)
        assertNull(snap.minEpochSeconds)
        assertTrue(snap.computedStudies.isEmpty())
        assertNull(snap.chandelierTelemetry)
    }

    @Test
    fun `Chandelier ATR telemetry enforces Shadow-Mode Firewall and merges price lines`() {
        val candles = buildCandles(40, startEpoch = 1_700_000_000L, stepSeconds = 86_400L)
        val shadowPos = Position(
            symbol = "SPY",
            underlyingSymbol = "SPY",
            category = AssetCategory.EQUITY,
            quantity = BigDecimal("25"),
            averageCost = BigDecimal("95.00"),
            markPrice = BigDecimal("140.00"),
            marketValue = BigDecimal("3500.00"),
            unrealizedPnl = BigDecimal("1125.00"),
            unrealizedPnlPercent = 47.3,
            isShadowPosition = true
        )

        // In SHADOW mode, shadow position anchors Chandelier and emits CHANDELIER STOP price line
        val shadowSnap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.D1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(
                    ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF,
                    showChandelierStop = true
                ),
                activeStudies = emptyList(),
                baseOverlayPriceLines = listOf(JsPriceLine(95.0, "#58A6FF", 1, true, "AVG")),
                previewStrategyLines = listOf(
                    ChartStrategyOverlayLine(price = 110.0, label = "BE", isBreakeven = true),
                    ChartStrategyOverlayLine(price = 125.0, label = "SHORT 125", isBreakeven = false)
                ),
                analyzerOverlays = AnalyzerChartOverlaysPayload(
                    symbol = "SPY",
                    isIntradayTimeframe = false,
                    zones = emptyList(),
                    avwapCurves = emptyList(),
                    keyLevels = listOf(
                        ChartKeyLevelLine("pos_cost", 95.5, "AVG COST", AnalyzerChartOverlayBuilder.STYLE_POSITION_COST)
                    ),
                    squeezeLines = null
                ),
                executionMode = ExecutionMode.SHADOW,
                accountHash = "SHADOW_PAPER",
                positions = listOf(shadowPos),
                chandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE
            )
        )

        val shadowTelemetry = shadowSnap.chandelierTelemetry
        assertNotNull(shadowTelemetry)
        assertTrue(shadowTelemetry!!.isPositionAnchored)
        assertEquals(PositionSide.LONG, shadowTelemetry.side)
        assertEquals(95.0, shadowTelemetry.entryReferencePrice, 1e-6)
        assertTrue(shadowTelemetry.atrReady)
        assertEquals(22, shadowTelemetry.atrPeriod)

        // AVG base line suppressed due to STYLE_POSITION_COST; CHANDELIER STOP + 2 previewStrategyLines present
        assertFalse(shadowSnap.combinedPriceLines.any { it.title == "AVG" })
        assertTrue(shadowSnap.combinedPriceLines.any { it.title == "CHANDELIER STOP" && it.color == "#F59E0B" })
        assertTrue(shadowSnap.combinedPriceLines.any { it.title == "BE" && it.color == "#FFB300" && it.lineWidth == 2 })
        assertTrue(shadowSnap.combinedPriceLines.any { it.title == "SHORT 125" && it.color == "#A78BFA" && it.lineWidth == 1 })

        // In LIVE mode, SHADOW_PAPER / isShadowPosition=true MUST NOT anchor Chandelier
        val liveFirewallSnap = pipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.D1,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = utcTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = false, ema21 = false, vwap = false, rsiMode = RsiPaneMode.OFF),
                activeStudies = emptyList(),
                executionMode = ExecutionMode.LIVE,
                accountHash = "SHADOW_PAPER",
                positions = listOf(shadowPos)
            )
        )
        val liveTelemetry = liveFirewallSnap.chandelierTelemetry
        assertNotNull(liveTelemetry)
        assertFalse(liveTelemetry!!.isPositionAnchored)
        assertNotEquals(95.0, liveTelemetry.entryReferencePrice, 1e-6)
    }

    @Test
    fun `renderLegendForCrosshair fast-path resolves hovered values by binary search without invoking ToSStudyEngine`() {
        val spyEngine = spyk(ToSStudyEngine())
        val fastPipeline = ChartRenderPipeline(spyEngine)
        val candles = buildCandles(30, startEpoch = 1_700_000_000L, stepSeconds = 300L)

        val initialRender = fastPipeline.render(
            ChartRenderRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                themeType = AppThemeType.OLED_NIGHT,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = true, rsiMode = RsiPaneMode.RSI_14),
                activeStudies = emptyList(),
                computeChandelier = false
            )
        )
        verify(exactly = 1) { spyEngine.computeAll(any(), any(), any(), any()) }

        val targetBar = candles[20]
        val expectedEma9 = initialRender.computedStudies
            .first { it.instanceId == "quick_ema9" }
            .series.single()
            .points.first { it.time == targetBar.epochSeconds }
            .value
        val expectedRsi = initialRender.computedStudies
            .first { it.instanceId == "quick_rsi_RSI_14" }
            .series.single()
            .points.first { it.time == targetBar.epochSeconds }
            .value

        val hoveredLegend = fastPipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = candles,
                timeframe = ChartTimeframe.M5,
                chartTimezone = nyTimezone,
                overlayToggles = ChartOverlayToggles(ema9 = true, ema21 = false, vwap = true, rsiMode = RsiPaneMode.RSI_14),
                computedStudies = initialRender.computedStudies,
                crosshair = CrosshairTelemetry(
                    epochSeconds = targetBar.epochSeconds,
                    open = targetBar.open,
                    high = targetBar.high,
                    low = targetBar.low,
                    close = targetBar.close,
                    volume = targetBar.volume,
                    active = true
                )
            )
        )

        // Zero additional ToSStudyEngine invocations on crosshair hover fast-path
        verify(exactly = 1) { spyEngine.computeAll(any(), any(), any(), any()) }
        assertTrue(hoveredLegend.isHovering)
        assertEquals(targetBar.close, hoveredLegend.close)
        assertEquals(
            String.format(java.util.Locale.US, "%.2f", expectedEma9),
            hoveredLegend.items.first { it.key == "ema9" }.formattedValue
        )
        assertEquals(
            String.format(java.util.Locale.US, "%.1f", expectedRsi),
            hoveredLegend.items.first { it.key == "rsi" }.formattedValue
        )
    }

    @Test
    fun `themePayloadFor returns valid RRGGBB hex strings for all AppThemeType values`() {
        val hexRegex = Regex("^#[0-9A-F]{6}$")
        for (themeType in AppThemeType.entries) {
            val payload = ChartRenderPipeline.themePayloadFor(themeType)
            assertTrue(hexRegex.matches(payload.backgroundColor), "Invalid backgroundColor for $themeType")
            assertTrue(hexRegex.matches(payload.gridColor), "Invalid gridColor for $themeType")
            assertTrue(hexRegex.matches(payload.textColor), "Invalid textColor for $themeType")
            assertTrue(hexRegex.matches(payload.borderColor), "Invalid borderColor for $themeType")
            assertTrue(hexRegex.matches(payload.upColor), "Invalid upColor for $themeType")
            assertTrue(hexRegex.matches(payload.downColor), "Invalid downColor for $themeType")
            assertTrue(hexRegex.matches(payload.accentColor), "Invalid accentColor for $themeType")
        }
        val oled = ChartRenderPipeline.themePayloadFor(AppThemeType.OLED_NIGHT)
        assertEquals("#000000", oled.backgroundColor)
        assertEquals("#58A6FF", oled.accentColor)
        val colorblind = ChartRenderPipeline.themePayloadFor(AppThemeType.COLORBLIND_SAFE)
        assertEquals("#56B4E9", colorblind.upColor)
        assertEquals("#D55E00", colorblind.downColor)
    }

    private fun buildCandles(count: Int, startEpoch: Long, stepSeconds: Long): List<ChartCandle> =
        List(count) { idx ->
            val p = 100.0 + idx * 0.5
            ChartCandle(
                epochSeconds = startEpoch + idx * stepSeconds,
                open = p,
                high = p + 0.8,
                low = p - 0.8,
                close = p + 0.25,
                volume = 10_000L + idx * 10L
            )
        }

    private fun simpleCustomLower(id: String, name: String, barCount: Int): ComputedCustomThinkScriptOutput =
        ComputedCustomThinkScriptOutput(
            studyId = id,
            studyName = name,
            result = ThinkScriptEvalResult(
                placement = ThinkScriptPlacement.LOWER,
                hideOnDaily = false,
                inputs = emptyList(),
                plots = listOf(
                    ThinkScriptPlotOutput(
                        name = "Osc",
                        values = List(barCount) { 10.0 + it * 0.1 },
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
}
