package com.schwabquant.app.core.quant.analyzer

import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.Position
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class StockAnalyzerEngineTest {

    private val engine = StockAnalyzerEngine(
        zoneDetector = SupportResistanceZoneDetector(),
        ladderStateMachine = LadderStateMachine()
    )

    @Test
    fun `combines zones and bottom ladder with mode-safe position invalidation`() {
        val bars = buildBottomLadderRecoveryBars()
        val oddsTable = LadderOddsTable(
            schemaVersion = 1,
            methodology = "Test matrix",
            groups = listOf(
                SectorOddsGroup(
                    groupId = "ALL_STOCKS",
                    displayName = "All Stocks",
                    rows = listOf(
                        LadderOddsRow(
                            spyRegime = LadderOddsTable.SPY_ABOVE_200DMA,
                            sectorLadderRegime = "No Sector Ladder",
                            sampleCount0of4 = 100,
                            holdRate0of4Pct = 44.0,
                            medianReturn21d0of4Pct = 1.2,
                            sampleCount2of4 = 80,
                            holdRate2of4Pct = 68.5,
                            medianReturn21d2of4Pct = 4.6
                        )
                    )
                )
            )
        )
        val shadowEquityPos = Position(
            symbol = "AAPL",
            underlyingSymbol = "AAPL",
            category = AssetCategory.EQUITY,
            quantity = BigDecimal("100"),
            averageCost = BigDecimal("110.00"),
            markPrice = BigDecimal("96.00"),
            marketValue = BigDecimal("9600.00"),
            unrealizedPnl = BigDecimal("-1400.00"),
            unrealizedPnlPercent = -12.73,
            isShadowPosition = true
        )
        val fundamentals = FundamentalSummary(
            marketCap = 3_000_000.0,
            peRatio = 29.4,
            divYieldPct = 0.52,
            week52High = 140.0,
            week52Low = 85.0,
            sector = "Technology"
        )

        val shadowReport = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.DEMO,
            bars = bars,
            fundamentals = fundamentals,
            positions = listOf(shadowEquityPos),
            executionMode = ExecutionMode.SHADOW,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )

        assertEquals(ActiveLadderType.BOTTOM, shadowReport.ladder.activeLadder)
        val bottom = shadowReport.ladder.bottomLadder
        assertNotNull(bottom)
        assertNotNull(shadowReport.positionInvalidation)
        val posInv = shadowReport.positionInvalidation!!
        assertEquals(100.0, posInv.shares, 1e-6)
        assertEquals(110.0, posInv.avgCost, 1e-6)
        assertEquals(89.5, posInv.pullbackLowPrice, 1e-6)
        assertEquals(-2050.0, posInv.lossAtPullbackLowDollars, 1e-4)
        assertTrue(shadowReport.ladder.rawRows.size == bars.size)

        // In LIVE mode, a shadow position MUST NOT leak into Your Position invalidation
        val liveReportWithShadowPos = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.LIVE,
            bars = bars,
            fundamentals = fundamentals,
            positions = listOf(shadowEquityPos),
            executionMode = ExecutionMode.LIVE,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )
        assertNull(liveReportWithShadowPos.positionInvalidation)

        val liveEquityPos = shadowEquityPos.copy(isShadowPosition = false)
        val recomputedLive = engine.recomputePositionInvalidation(
            report = liveReportWithShadowPos,
            positions = listOf(liveEquityPos),
            executionMode = ExecutionMode.LIVE
        )
        assertNotNull(recomputedLive)
        assertEquals(100.0, recomputedLive!!.shares, 1e-6)
    }

    @Test
    fun `trailing provisional RTH bar below support band does not trigger FORMER_SUPPORT polarity flip before close`() {
        val start = LocalDate.of(2026, 6, 1)
        val anchors = listOf(
            0 to 106.0,
            5 to 101.2,
            12 to 112.0,
            20 to 101.2,
            27 to 112.0,
            35 to 101.2,
            42 to 112.0,
            58 to 103.5,
            69 to 103.0
        )
        val highOverrides = mapOf(12 to 112.4, 27 to 112.2, 42 to 112.5)
        val lowOverrides = mapOf(5 to 99.8, 20 to 100.2, 35 to 100.0)
        val settledBars = (0 until 70).map { idx ->
            val base = interpolatePrice(idx, anchors)
            val high = maxOf(base, highOverrides[idx] ?: (base + 0.4))
            val low = minOf(base, lowOverrides[idx] ?: (base - 0.4))
            LadderBarInput(
                isoDate = start.plusDays(idx.toLong()).toString(),
                open = base,
                high = high,
                low = low,
                close = base,
                volume = 1_500_000L,
                isProvisionalIntraday = false
            )
        }
        val provisionalBreakBelow = LadderBarInput(
            isoDate = start.plusDays(70).toString(),
            open = 102.5,
            high = 102.5,
            low = 94.8,
            close = 95.0,
            volume = 1_800_000L,
            isProvisionalIntraday = true
        )
        val oddsTable = LadderOddsTable(schemaVersion = 1, methodology = "Test", groups = emptyList())

        val provisionalReport = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.LIVE,
            bars = settledBars + provisionalBreakBelow,
            fundamentals = null,
            positions = emptyList(),
            executionMode = ExecutionMode.LIVE,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )
        assertTrue(provisionalReport.isProvisionalIntraday)
        assertEquals(95.0, provisionalReport.currentClose, 1e-6)
        assertTrue(
            provisionalReport.zones.resistanceBands.none { it.polarityFlip.type == BandPolarityFlipType.FORMER_SUPPORT }
        )
        val supportBand = provisionalReport.zones.supportBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(supportBand)
        assertFalse(supportBand!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.NONE, supportBand.polarityFlip.type)
        assertEquals(100.0, supportBand.midpoint, 1e-6)
        assertTrue(supportBand.distancePctFromClose > 0.0)
        assertEquals(5.2631578947, supportBand.distancePctFromClose, 1e-4)

        // Settling that same bar below support DOES trigger FORMER_SUPPORT polarity flip.
        val settledReport = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.LIVE,
            bars = settledBars + provisionalBreakBelow.copy(isProvisionalIntraday = false),
            fundamentals = null,
            positions = emptyList(),
            executionMode = ExecutionMode.LIVE,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )
        assertFalse(settledReport.isProvisionalIntraday)
        val flippedResistance = settledReport.zones.resistanceBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(flippedResistance)
        assertTrue(flippedResistance!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.FORMER_SUPPORT, flippedResistance.polarityFlip.type)
    }

    @Test
    fun `trailing provisional RTH rally above resistance band keeps resistance bucket with negative signed distance`() {
        val start = LocalDate.of(2026, 6, 1)
        val anchors = listOf(
            0 to 101.0,
            5 to 98.3,
            12 to 105.0,
            20 to 98.3,
            27 to 105.0,
            35 to 98.3,
            42 to 105.0,
            58 to 102.5,
            69 to 103.0
        )
        val highOverrides = mapOf(12 to 105.3, 27 to 105.7, 42 to 105.5)
        val lowOverrides = mapOf(5 to 97.8, 20 to 98.2, 35 to 98.0)
        val closeOverrides = mapOf(69 to 103.0)
        val settledBars = (0 until 70).map { idx ->
            val base = interpolatePrice(idx, anchors)
            val close = closeOverrides[idx] ?: base
            val high = maxOf(close, highOverrides[idx] ?: (base + 0.3))
            val low = minOf(close, lowOverrides[idx] ?: (base - 0.3))
            LadderBarInput(
                isoDate = start.plusDays(idx.toLong()).toString(),
                open = base,
                high = high,
                low = low,
                close = close,
                volume = 1_500_000L,
                isProvisionalIntraday = false
            )
        }
        val provisionalRallyAbove = LadderBarInput(
            isoDate = start.plusDays(70).toString(),
            open = 103.5,
            high = 110.2,
            low = 103.4,
            close = 110.0,
            volume = 1_800_000L,
            isProvisionalIntraday = true
        )
        val oddsTable = LadderOddsTable(schemaVersion = 1, methodology = "Test", groups = emptyList())

        val provisionalReport = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.LIVE,
            bars = settledBars + provisionalRallyAbove,
            fundamentals = null,
            positions = emptyList(),
            executionMode = ExecutionMode.LIVE,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )
        assertTrue(provisionalReport.isProvisionalIntraday)
        assertEquals(110.0, provisionalReport.currentClose, 1e-6)
        val resistanceBand = provisionalReport.zones.resistanceBands.firstOrNull {
            it.lowPrice <= 105.5 && it.highPrice >= 105.5
        }
        assertNotNull(resistanceBand)
        assertTrue(resistanceBand!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.NONE, resistanceBand.polarityFlip.type)
        assertEquals(105.5, resistanceBand.midpoint, 1e-6)
        assertTrue(resistanceBand.distancePctFromClose < 0.0)
        assertEquals(-4.0909090909, resistanceBand.distancePctFromClose, 1e-4)

        val settledReport = engine.analyze(
            symbol = "AAPL",
            origin = MarketDataOrigin.LIVE,
            bars = settledBars + provisionalRallyAbove.copy(isProvisionalIntraday = false),
            fundamentals = null,
            positions = emptyList(),
            executionMode = ExecutionMode.LIVE,
            ladderOdds = oddsTable,
            computedAtEpochMs = 1_795_120_000_000L
        )
        assertFalse(settledReport.isProvisionalIntraday)
        val flippedSupport = settledReport.zones.supportBands.firstOrNull {
            it.lowPrice <= 105.5 && it.highPrice >= 105.5
        }
        assertNotNull(flippedSupport)
        assertFalse(flippedSupport!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.FORMER_RESISTANCE, flippedSupport.polarityFlip.type)
        assertEquals(-4.0909090909, flippedSupport.distancePctFromClose, 1e-4)
    }

    private fun interpolatePrice(idx: Int, anchors: List<Pair<Int, Double>>): Double {
        if (idx <= anchors.first().first) return anchors.first().second
        if (idx >= anchors.last().first) return anchors.last().second
        for (k in 0 until anchors.lastIndex) {
            val (x0, y0) = anchors[k]
            val (x1, y1) = anchors[k + 1]
            if (idx in x0..x1) {
                if (x1 == x0) return y0
                val t = (idx - x0).toDouble() / (x1 - x0).toDouble()
                return y0 + t * (y1 - y0)
            }
        }
        return anchors.last().second
    }

    private fun buildBottomLadderRecoveryBars(): List<LadderBarInput> {
        val start = LocalDate.of(2026, 7, 1)
        val closes = buildList {
            repeat(25) { add(120.0 + (it % 3) * 0.4) }
            addAll(listOf(116.0, 112.0, 108.0, 104.0, 100.0, 96.0, 93.0, 91.0, 89.5))
            addAll(listOf(91.5, 94.0))
        }
        return closes.mapIndexed { idx, c ->
            val d = start.plusDays(idx.toLong()).toString()
            LadderBarInput(
                isoDate = d,
                open = c - 0.5,
                high = c + 1.0,
                low = c - 1.0,
                close = c,
                volume = 2_000_000L + idx * 10_000L
            )
        }
    }
}
