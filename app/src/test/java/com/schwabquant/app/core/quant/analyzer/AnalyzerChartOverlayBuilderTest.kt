package com.schwabquant.app.core.quant.analyzer

import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.StockAnalyzerReport
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant

class AnalyzerChartOverlayBuilderTest {

    @Test
    fun avwapCurveAccumulatesHandCalculatedTypicalPriceOverSettledRowsSkippingZeroVolumeAndProvisionalBar() {
        // Anchor date: 2026-01-05
        // 2026-01-02 (pre-anchor) -> skipped
        // 2026-01-05: H=104, L=98, C=101 => TP=101.0, V=1000 => PV=101_000, V=1000 => 101.0
        // 2026-01-06: V=0 => skipped
        // 2026-01-07: H=108, L=102, C=105 => TP=105.0, V=2000 => PV=311_000, V=3000 => 311000/3000
        // 2026-01-08: H=114, L=107, C=109 => TP=110.0, V=3000 => PV=641_000, V=6000 => 641000/6000
        // 2026-01-09: trailing provisional intraday bar => ignored because report.isProvisionalIntraday = true
        val rawRows = listOf(
            rawRow("2026-01-02", 95.0, 98.0, 94.0, 96.0, 500L),
            rawRow("2026-01-05", 100.0, 104.0, 98.0, 101.0, 1000L),
            rawRow("2026-01-06", 102.0, 105.0, 101.0, 104.0, 0L),
            rawRow("2026-01-07", 103.0, 108.0, 102.0, 105.0, 2000L),
            rawRow("2026-01-08", 106.0, 114.0, 107.0, 109.0, 3000L),
            rawRow("2026-01-09", 120.0, 130.0, 119.0, 125.0, 9000L)
        )
        val expectedFinalVwap = 641_000.0 / 6000.0
        val anchorPoint = AnchoredVwapPoint(
            anchorType = "Pullback Low",
            anchorDate = "2026-01-05",
            vwapPrice = expectedFinalVwap,
            distancePct = 1.5
        )
        val report = baseReport(
            isProvisionalIntraday = true,
            asOfDate = "2026-01-09",
            rawRows = rawRows,
            anchoredVwaps = listOf(anchorPoint)
        )

        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = "NVDA",
            report = report,
            isIntradayTimeframe = false,
            showZones = true,
            showAvwaps = true,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )

        assertEquals("NVDA", payload.symbol)
        assertFalse(payload.isIntradayTimeframe)
        assertEquals(1, payload.avwapCurves.size)

        val curve = payload.avwapCurves.single()
        assertEquals("Pullback Low", curve.anchorType)
        assertEquals("2026-01-05", curve.anchorDate)
        assertEquals("AVWAP Low", curve.label)
        assertEquals(3, curve.points.size)

        assertEquals("2026-01-05", curve.points[0].isoDate)
        assertEquals(Instant.parse("2026-01-05T21:00:00Z").epochSecond, curve.points[0].epochSeconds)
        assertEquals(101.0, curve.points[0].value, 1e-9)

        assertEquals("2026-01-07", curve.points[1].isoDate)
        assertEquals(Instant.parse("2026-01-07T21:00:00Z").epochSecond, curve.points[1].epochSeconds)
        assertEquals(311_000.0 / 3000.0, curve.points[1].value, 1e-9)

        assertEquals("2026-01-08", curve.points[2].isoDate)
        assertEquals(Instant.parse("2026-01-08T21:00:00Z").epochSecond, curve.points[2].epochSeconds)
        assertEquals(expectedFinalVwap, curve.points[2].value, 1e-9)
        assertEquals(anchorPoint.vwapPrice, curve.latestValue, 1e-9)
    }

    @Test
    fun intradayTimeframeSuppressesAvwapCurvesAndEmitsAvwapRefKeyLevels() {
        val rawRows = listOf(
            rawRow("2026-01-05", 100.0, 104.0, 98.0, 101.0, 1000L),
            rawRow("2026-01-06", 102.0, 106.0, 101.0, 105.0, 1500L)
        )
        val report = baseReport(
            rawRows = rawRows,
            anchoredVwaps = listOf(
                AnchoredVwapPoint("Pullback Low", "2026-01-05", 102.5, 2.0),
                AnchoredVwapPoint("Run Peak", "2026-01-04", 110.25, -4.5),
                AnchoredVwapPoint("Latest Catalyst Day", "2026-01-06", 104.0, 1.0),
                AnchoredVwapPoint("Pullback Low", "2026-01-01", Double.NaN, 0.0)
            )
        )

        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = "AAPL",
            report = report,
            isIntradayTimeframe = true,
            showZones = false,
            showAvwaps = true,
            showInvalidationLevels = false,
            allowPositionCostLine = false
        )

        assertTrue(payload.isIntradayTimeframe)
        assertTrue(payload.avwapCurves.isEmpty())
        assertEquals(3, payload.keyLevels.size)

        assertEquals(
            ChartKeyLevelLine(
                id = "avwap_Pullback Low_2026-01-05",
                price = 102.5,
                label = "AVWAP Low",
                style = AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF
            ),
            payload.keyLevels[0]
        )
        assertEquals("AVWAP Peak", payload.keyLevels[1].label)
        assertEquals(110.25, payload.keyLevels[1].price, 1e-9)
        assertEquals("AVWAP Cat", payload.keyLevels[2].label)
        assertEquals(104.0, payload.keyLevels[2].price, 1e-9)
    }

    @Test
    fun positionCostLineIsStrippedWhenDisallowedOrWhenOriginIsDemo() {
        val posMetrics = PositionInvalidationMetrics(
            shares = 10.0,
            avgCost = 108.5,
            currentPnlPct = -2.0,
            pullbackLowPrice = 95.0,
            lossAtPullbackLowDollars = -135.0,
            lossAtPullbackLowPct = -12.44
        )

        val liveReport = baseReport(
            origin = MarketDataOrigin.LIVE,
            positionInvalidation = posMetrics
        )
        val liveAllowed = AnalyzerChartOverlayBuilder.build(
            symbol = "MSFT",
            report = liveReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )
        val costLine = liveAllowed.keyLevels.firstOrNull { it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST }
        assertNotNull(costLine)
        assertEquals("position_cost", costLine!!.id)
        assertEquals("AVG COST", costLine.label)
        assertEquals(108.5, costLine.price, 1e-9)

        val liveDisallowed = AnalyzerChartOverlayBuilder.build(
            symbol = "MSFT",
            report = liveReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = false
        )
        assertTrue(liveDisallowed.keyLevels.none { it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST })

        val demoReport = baseReport(
            origin = MarketDataOrigin.DEMO,
            positionInvalidation = posMetrics
        )
        val demoEvenIfAllowed = AnalyzerChartOverlayBuilder.build(
            symbol = "MSFT",
            report = demoReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )
        assertTrue(demoEvenIfAllowed.keyLevels.none { it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST })
    }

    @Test
    fun wrongIfEmittedOnlyWhenBottomLadderIsActiveAndPositiveFinite() {
        val activeBottom = bottomLadder(isActive = true, wrongIfPrice = 95.25)
        val inactiveBottom = bottomLadder(isActive = false, wrongIfPrice = 95.25)
        val nanBottom = bottomLadder(isActive = true, wrongIfPrice = Double.NaN)
        val zeroBottom = bottomLadder(isActive = true, wrongIfPrice = 0.0)

        val activePayload = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = baseReport(bottomLadder = activeBottom),
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = false
        )
        assertEquals(
            listOf(
                ChartKeyLevelLine(
                    id = "wrong_if",
                    price = 95.25,
                    label = "WRONG IF",
                    style = AnalyzerChartOverlayBuilder.STYLE_WRONG_IF
                )
            ),
            activePayload.keyLevels
        )

        listOf(inactiveBottom, nanBottom, zeroBottom, null).forEach { candidate ->
            val payload = AnalyzerChartOverlayBuilder.build(
                symbol = "SPY",
                report = baseReport(bottomLadder = candidate),
                isIntradayTimeframe = false,
                showZones = false,
                showAvwaps = false,
                showInvalidationLevels = true,
                allowPositionCostLine = false
            )
            assertTrue(payload.keyLevels.isEmpty())
        }
    }

    @Test
    fun zonesFilterInvalidValuesDedupSqueezeBandAndFormatLabels() {
        val sqzBand = zoneBand(
            id = "sqz_1",
            low = 108.0,
            high = 110.0,
            isAbove = true,
            isSqueeze = true
        )
        val rStandard = zoneBand(
            id = "r_std",
            low = 115.0,
            high = 117.0,
            isAbove = true
        )
        val rFlip = zoneBand(
            id = "r_flip",
            low = 120.0,
            high = 122.0,
            isAbove = true,
            flipType = BandPolarityFlipType.FORMER_SUPPORT
        )
        val rInvalidNan = zoneBand(id = "r_nan", low = Double.NaN, high = 125.0, isAbove = true)
        val rInvalidInverted = zoneBand(id = "r_inv", low = 130.0, high = 128.0, isAbove = true)
        val sStandard = zoneBand(id = "s_std", low = 98.0, high = 100.0, isAbove = false)
        val sReclaim = zoneBand(
            id = "s_reclaim",
            low = 92.0,
            high = 94.0,
            isAbove = false,
            flipType = BandPolarityFlipType.RECLAIM_IN_PROGRESS
        )
        val sFlip = zoneBand(
            id = "s_flip",
            low = 88.0,
            high = 90.0,
            isAbove = false,
            flipType = BandPolarityFlipType.FORMER_RESISTANCE
        )
        val sZero = zoneBand(id = "s_zero", low = 0.0, high = 85.0, isAbove = false)

        val zones = ZoneDetectionResult(
            resistanceBands = listOf(rInvalidNan, rStandard, sqzBand, rFlip, rInvalidInverted),
            supportBands = listOf(sZero, sStandard, sReclaim, sFlip),
            squeeze = NarrowingRangeSqueeze(
                isActive = true,
                startDate = "2026-07-01",
                upperStart = 114.0,
                upperNow = 110.0,
                lowerStart = 102.0,
                lowerNow = 108.0,
                contractionRatio = 0.25,
                breakoutDirection = null,
                sessionsSinceBreakout = 0,
                squeezeMidPrice = 109.0
            ),
            squeezeBand = sqzBand
        )

        val rawRows = listOf(
            rawRow("2026-07-01", 104.0, 114.0, 102.0, 108.0, 1000L),
            rawRow("2026-07-15", 108.0, 110.0, 107.0, 109.0, 1200L),
            rawRow("2026-07-16", 109.0, 111.0, 108.0, 110.5, 800L) // provisional
        )

        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = "QQQ",
            report = baseReport(
                isProvisionalIntraday = true,
                asOfDate = "2026-07-16",
                zones = zones,
                rawRows = rawRows
            ),
            isIntradayTimeframe = false,
            showZones = true,
            showAvwaps = false,
            showInvalidationLevels = false,
            allowPositionCostLine = false
        )

        assertEquals(6, payload.zones.size)
        assertEquals(1, payload.zones.count { it.id == "sqz_1" })

        val byId = payload.zones.associateBy { it.id }
        assertEquals("R1", byId["r_std"]?.label)
        assertFalse(byId["r_std"]!!.isFormerPolarityFlip)
        assertTrue(byId["r_std"]!!.isResistance)

        assertEquals("▲ SQZ", byId["sqz_1"]?.label)
        assertTrue(byId["sqz_1"]!!.isSqueezeBand)

        assertEquals("FLIP R", byId["r_flip"]?.label)
        assertTrue(byId["r_flip"]!!.isFormerPolarityFlip)

        assertEquals("S1", byId["s_std"]?.label)
        assertFalse(byId["s_std"]!!.isResistance)

        assertEquals("RECLAIM", byId["s_reclaim"]?.label)
        assertTrue(byId["s_reclaim"]!!.isFormerPolarityFlip)

        assertEquals("FLIP S", byId["s_flip"]?.label)
        assertTrue(byId["s_flip"]!!.isFormerPolarityFlip)

        // Squeeze lines should end on settled 2026-07-15 (EDT UTC-4 -> 20:00Z), not provisional 07-16
        val sqzLines = payload.squeezeLines
        assertNotNull(sqzLines)
        assertEquals("2026-07-01", sqzLines!!.startDate)
        assertEquals(Instant.parse("2026-07-01T20:00:00Z").epochSecond, sqzLines.startEpochSeconds)
        assertEquals("2026-07-15", sqzLines.endDate)
        assertEquals(Instant.parse("2026-07-15T20:00:00Z").epochSecond, sqzLines.endEpochSeconds)
        assertEquals(114.0, sqzLines.upperStart, 1e-9)
        assertEquals(110.0, sqzLines.upperNow, 1e-9)
        assertEquals(102.0, sqzLines.lowerStart, 1e-9)
        assertEquals(108.0, sqzLines.lowerNow, 1e-9)
    }

    @Test
    fun separateSqueezeBandNotInResistanceOrSupportIsAppendedAndInvalidSqueezeSuppressed() {
        val extraSqzBand = zoneBand(id = "sqz_only", low = 99.0, high = 101.0, isAbove = false, isSqueeze = true)
        val invalidSqueeze = NarrowingRangeSqueeze(
            isActive = true,
            startDate = "2026-01-10",
            upperStart = Double.POSITIVE_INFINITY,
            upperNow = 105.0,
            lowerStart = 95.0,
            lowerNow = 98.0,
            contractionRatio = 0.5,
            breakoutDirection = null,
            sessionsSinceBreakout = 0,
            squeezeMidPrice = 101.5
        )
        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = "IWM",
            report = baseReport(
                zones = ZoneDetectionResult(
                    resistanceBands = emptyList(),
                    supportBands = emptyList(),
                    squeeze = invalidSqueeze,
                    squeezeBand = extraSqzBand
                )
            ),
            isIntradayTimeframe = false,
            showZones = true,
            showAvwaps = false,
            showInvalidationLevels = false,
            allowPositionCostLine = false
        )

        assertEquals(1, payload.zones.size)
        assertEquals("sqz_only", payload.zones.single().id)
        assertFalse(payload.zones.single().isResistance)
        assertTrue(payload.zones.single().isSqueezeBand)
        assertEquals("▲ SQZ", payload.zones.single().label)
        assertNull(payload.squeezeLines)
    }

    @Test
    fun toggleFlagsSuppressEachOverlayCategoryIndependently() {
        val report = baseReport(
            origin = MarketDataOrigin.LIVE,
            zones = ZoneDetectionResult(
                resistanceBands = listOf(zoneBand("r1", 115.0, 117.0, isAbove = true)),
                supportBands = listOf(zoneBand("s1", 98.0, 100.0, isAbove = false)),
                squeeze = NarrowingRangeSqueeze(
                    isActive = true,
                    startDate = "2026-01-05",
                    upperStart = 114.0,
                    upperNow = 110.0,
                    lowerStart = 100.0,
                    lowerNow = 104.0,
                    contractionRatio = 0.4,
                    breakoutDirection = null,
                    sessionsSinceBreakout = 0,
                    squeezeMidPrice = 107.0
                ),
                squeezeBand = null
            ),
            rawRows = listOf(
                rawRow("2026-01-05", 100.0, 104.0, 98.0, 101.0, 1000L),
                rawRow("2026-01-06", 102.0, 108.0, 101.0, 105.0, 2000L)
            ),
            anchoredVwaps = listOf(AnchoredVwapPoint("Pullback Low", "2026-01-05", 103.5, 1.4)),
            bottomLadder = bottomLadder(isActive = true, wrongIfPrice = 95.0),
            positionInvalidation = PositionInvalidationMetrics(10.0, 106.0, -1.0, 95.0, -110.0, -10.38)
        )

        val noZones = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = report,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = true,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )
        assertTrue(noZones.zones.isEmpty())
        assertNull(noZones.squeezeLines)
        assertEquals(1, noZones.avwapCurves.size)
        assertEquals(2, noZones.keyLevels.size)

        val noAvwapsDaily = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = report,
            isIntradayTimeframe = false,
            showZones = true,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )
        assertEquals(2, noAvwapsDaily.zones.size)
        assertNotNull(noAvwapsDaily.squeezeLines)
        assertTrue(noAvwapsDaily.avwapCurves.isEmpty())
        assertEquals(2, noAvwapsDaily.keyLevels.size)

        val noAvwapsIntraday = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = report,
            isIntradayTimeframe = true,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = true
        )
        assertTrue(noAvwapsIntraday.avwapCurves.isEmpty())
        assertTrue(noAvwapsIntraday.keyLevels.none { it.style == AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF })
        assertEquals(2, noAvwapsIntraday.keyLevels.size)

        val noInvalidation = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = report,
            isIntradayTimeframe = true,
            showZones = false,
            showAvwaps = true,
            showInvalidationLevels = false,
            allowPositionCostLine = true
        )
        assertEquals(1, noInvalidation.keyLevels.size)
        assertEquals(AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF, noInvalidation.keyLevels.single().style)

        // Verify kotlinx.serialization round-trip
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val encoded = json.encodeToString(AnalyzerChartOverlaysPayload.serializer(), noZones)
        val decoded = json.decodeFromString(AnalyzerChartOverlaysPayload.serializer(), encoded)
        assertEquals(noZones, decoded)
    }

    @Test
    fun emitsStructuralLowWhenBottomLadderInactiveAndMapsSwingAvwapLabels() {
        val rawRows = listOf(
            rawRow("2026-11-05", 686.0, 690.0, 685.25, 689.0, 50_000_000L),
            rawRow("2026-11-12", 720.0, 725.0, 718.0, 722.0, 45_000_000L),
            rawRow("2026-11-18", 715.0, 718.0, 712.0, 716.0, 40_000_000L)
        )
        val graduatedReport = StockAnalyzerReport(
            symbol = "SPY",
            origin = MarketDataOrigin.LIVE,
            currentClose = 716.0,
            isProvisionalIntraday = false,
            asOfDate = "2026-11-18",
            computedAtEpochMs = 1_767_900_000_000L,
            zones = ZoneDetectionResult(emptyList(), emptyList(), null, null),
            ladder = LadderAnalysisOutput(
                activeLadder = ActiveLadderType.NONE,
                bottomLadder = null,
                topLadder = null,
                selloffGuard = null,
                extendedRun = null,
                patternBreaks = emptyList(),
                anchoredVwaps = listOf(
                    AnchoredVwapPoint("Swing Low", "2026-11-05", 705.5, 1.49),
                    AnchoredVwapPoint("Swing High", "2026-11-12", 719.0, -0.42)
                ),
                reminderAlert = null,
                monthlyProfile = MonthlyMoveProfile(2.5, -5.0, null, null),
                rawRows = rawRows,
                latestIndicators = rawRows.last(),
                structuralInvalidationLow = 685.25,
                structuralInvalidationDate = "2026-11-05"
            ),
            fundamentals = null,
            positionInvalidation = null,
            ladderOdds = LadderOddsTable(groups = emptyList())
        )

        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = graduatedReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = true,
            showInvalidationLevels = true,
            allowPositionCostLine = false
        )

        assertEquals(listOf("AVWAP Low", "AVWAP High"), payload.avwapCurves.map { it.label })
        assertEquals(
            listOf(
                ChartKeyLevelLine(
                    id = "structural_low",
                    price = 685.25,
                    label = "SWING LOW",
                    style = AnalyzerChartOverlayBuilder.STYLE_STRUCTURAL_LOW
                )
            ),
            payload.keyLevels
        )

        val suppressed = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = graduatedReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = true,
            showInvalidationLevels = false,
            allowPositionCostLine = false
        )
        assertTrue(suppressed.keyLevels.isEmpty())

        // Active bottom ladder prefers WRONG_IF over STRUCTURAL_LOW
        val activeLadderReport = graduatedReport.copy(
            ladder = graduatedReport.ladder.copy(
                activeLadder = ActiveLadderType.BOTTOM,
                bottomLadder = bottomLadder(isActive = true, wrongIfPrice = 684.0)
            )
        )
        val activePayload = AnalyzerChartOverlayBuilder.build(
            symbol = "SPY",
            report = activeLadderReport,
            isIntradayTimeframe = false,
            showZones = false,
            showAvwaps = false,
            showInvalidationLevels = true,
            allowPositionCostLine = false
        )
        assertEquals(
            listOf(
                ChartKeyLevelLine(
                    id = "wrong_if",
                    price = 684.0,
                    label = "WRONG IF",
                    style = AnalyzerChartOverlayBuilder.STYLE_WRONG_IF
                )
            ),
            activePayload.keyLevels
        )
    }

    private fun rawRow(
        isoDate: String,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long
    ) = DailyRawIndicatorRow(
        isoDate = isoDate,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume,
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

    private fun zoneBand(
        id: String,
        low: Double,
        high: Double,
        isAbove: Boolean,
        flipType: BandPolarityFlipType = BandPolarityFlipType.NONE,
        isSqueeze: Boolean = false
    ) = PriceBandZone(
        id = id,
        lowPrice = low,
        highPrice = high,
        midpoint = (low + high) / 2.0,
        highTouchCount = 2,
        lowTouchCount = 1,
        totalTouches = 3,
        firstTouchDate = "2025-10-01",
        lastTouchDate = "2026-01-05",
        distancePctFromClose = if (isAbove) 5.0 else -5.0,
        isAbovePrice = isAbove,
        polarityFlip = BandPolarityFlip(
            type = flipType,
            eventDate = if (flipType == BandPolarityFlipType.NONE) "" else "2026-01-02",
            eventClose = if (flipType == BandPolarityFlipType.NONE) 0.0 else (low + high) / 2.0,
            reclaimThreshold = null,
            summary = ""
        ),
        isSqueezeBand = isSqueeze
    )

    private fun bottomLadder(isActive: Boolean, wrongIfPrice: Double) = BottomLadderState(
        isActive = isActive,
        startBarIndex = 50,
        pullbackLow = wrongIfPrice,
        pullbackLowDate = "2026-01-05",
        priorPeak = 125.0,
        stepsCompleted = 1,
        steps = emptyList(),
        wrongIfPrice = wrongIfPrice,
        completedHoldCloses = 0
    )

    private fun baseReport(
        origin: MarketDataOrigin = MarketDataOrigin.LIVE,
        isProvisionalIntraday: Boolean = false,
        asOfDate: String = "2026-01-08",
        zones: ZoneDetectionResult = ZoneDetectionResult(emptyList(), emptyList(), null, null),
        rawRows: List<DailyRawIndicatorRow> = emptyList(),
        anchoredVwaps: List<AnchoredVwapPoint> = emptyList(),
        bottomLadder: BottomLadderState? = null,
        positionInvalidation: PositionInvalidationMetrics? = null
    ): StockAnalyzerReport {
        val activeLadder = if (bottomLadder?.isActive == true) {
            ActiveLadderType.BOTTOM
        } else {
            ActiveLadderType.NONE
        }
        return StockAnalyzerReport(
            symbol = "TEST",
            origin = origin,
            currentClose = 105.0,
            isProvisionalIntraday = isProvisionalIntraday,
            asOfDate = asOfDate,
            computedAtEpochMs = 1_767_900_000_000L,
            zones = zones,
            ladder = LadderAnalysisOutput(
                activeLadder = activeLadder,
                bottomLadder = bottomLadder,
                topLadder = null,
                selloffGuard = null,
                extendedRun = null,
                patternBreaks = emptyList(),
                anchoredVwaps = anchoredVwaps,
                reminderAlert = null,
                monthlyProfile = MonthlyMoveProfile(3.0, -8.0, null, null),
                rawRows = rawRows,
                latestIndicators = rawRows.lastOrNull()
            ),
            fundamentals = null,
            positionInvalidation = positionInvalidation,
            ladderOdds = LadderOddsTable(groups = emptyList())
        )
    }
}
