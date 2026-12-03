package com.schwabquant.app.core.quant.analyzer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class SupportResistanceZoneDetectorTest {

    private val detector = SupportResistanceZoneDetector()

    private fun isoDay(offset: Int): String =
        LocalDate.of(2025, 1, 2).plusDays(offset.toLong()).toString()

    private fun buildPiecewiseBars(
        totalBars: Int,
        anchors: List<Pair<Int, Double>>,
        barRangeHalf: Double = 0.4,
        highOverrides: Map<Int, Double> = emptyMap(),
        lowOverrides: Map<Int, Double> = emptyMap(),
        closeOverrides: Map<Int, Double> = emptyMap()
    ): List<ZoneBarInput> {
        val sortedAnchors = anchors.sortedBy { it.first }
        return (0 until totalBars).map { idx ->
            val basePrice = interpolateAnchor(idx, sortedAnchors)
            val close = closeOverrides[idx] ?: basePrice
            val high = maxOf(close, highOverrides[idx] ?: (basePrice + barRangeHalf))
            val low = minOf(close, lowOverrides[idx] ?: (basePrice - barRangeHalf))
            ZoneBarInput(
                isoDate = isoDay(idx),
                open = basePrice,
                high = high,
                low = low,
                close = close,
                volume = 1_000_000L
            )
        }
    }

    private fun interpolateAnchor(idx: Int, anchors: List<Pair<Int, Double>>): Double {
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

    @Test
    fun clustersMultiTouchSupportAndResistanceBands() {
        val bars = buildPiecewiseBars(
            totalBars = 70,
            anchors = listOf(
                0 to 110.0,
                5 to 100.3,
                15 to 119.2,
                25 to 100.5,
                35 to 119.5,
                45 to 100.6,
                55 to 119.7,
                69 to 110.0
            ),
            highOverrides = mapOf(
                15 to 119.5,
                35 to 120.0,
                55 to 120.3
            ),
            lowOverrides = mapOf(
                5 to 99.7,
                25 to 100.1,
                45 to 100.4
            )
        )

        val result = detector.detect(bars, swingWindow = 4)

        assertTrue(result.supportBands.isNotEmpty(), "Expected clustered support band")
        assertTrue(result.resistanceBands.isNotEmpty(), "Expected clustered resistance band")

        val support = result.supportBands.first()
        assertFalse(support.isAbovePrice)
        assertEquals(99.7, support.lowPrice, 1e-6)
        assertEquals(100.4, support.highPrice, 1e-6)
        assertEquals(3, support.lowTouchCount)
        assertEquals(3, support.totalTouches)
        assertEquals(BandPolarityFlipType.NONE, support.polarityFlip.type)
        assertTrue(support.distancePctFromClose.isFinite() && support.distancePctFromClose < 0.0)
        assertEquals(((100.05 - 110.0) / 110.0) * 100.0, support.distancePctFromClose, 1e-4)

        val resistance = result.resistanceBands.first()
        assertTrue(resistance.isAbovePrice)
        assertEquals(119.5, resistance.lowPrice, 1e-6)
        assertEquals(120.3, resistance.highPrice, 1e-6)
        assertEquals(3, resistance.highTouchCount)
        assertEquals(3, resistance.totalTouches)
        assertEquals(BandPolarityFlipType.NONE, resistance.polarityFlip.type)
        assertTrue(resistance.distancePctFromClose.isFinite() && resistance.distancePctFromClose > 0.0)
        assertEquals(((119.9 - 110.0) / 110.0) * 100.0, resistance.distancePctFromClose, 1e-4)
    }

    @Test
    fun tagsFormerSupportAndReclaimInProgressWithinTwoMonths() {
        val baseBars = buildPiecewiseBars(
            totalBars = 71,
            anchors = listOf(
                0 to 106.0,
                5 to 101.2,
                12 to 112.0,
                20 to 101.2,
                27 to 112.0,
                35 to 101.2,
                42 to 112.0,
                58 to 103.0,
                63 to 101.0,
                64 to 96.0,
                70 to 96.5
            ),
            highOverrides = mapOf(
                12 to 112.4,
                27 to 112.2,
                42 to 112.5
            ),
            lowOverrides = mapOf(
                5 to 99.8,
                20 to 100.2,
                35 to 100.0
            ),
            closeOverrides = mapOf(
                64 to 96.0,
                70 to 96.5
            )
        )

        val formerSupportResult = detector.detect(baseBars, swingWindow = 4)
        val flippedBand = formerSupportResult.resistanceBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(flippedBand, "Broken support should appear in resistanceBands above 96.5")
        assertTrue(flippedBand!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.FORMER_SUPPORT, flippedBand.polarityFlip.type)
        assertEquals(baseBars[64].isoDate, flippedBand.polarityFlip.eventDate)
        assertEquals(96.0, flippedBand.polarityFlip.eventClose, 1e-6)
        assertEquals(100.2, flippedBand.polarityFlip.reclaimThreshold!!, 1e-6)
        assertEquals(
            "Former support \u2014 closed below it on ${baseBars[64].isoDate} @ $96.00",
            flippedBand.polarityFlip.summary
        )

        val reclaimBars = baseBars + listOf(
            ZoneBarInput(isoDay(71), 97.0, 99.5, 96.8, 99.0, 1_000_000L),
            ZoneBarInput(isoDay(72), 99.0, 100.1, 98.8, 100.0, 1_000_000L)
        )
        val reclaimResult = detector.detect(reclaimBars, swingWindow = 4)
        val reclaimBand = reclaimResult.resistanceBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(reclaimBand, "Band containing close 100.0 should remain in resistanceBands")
        assertTrue(reclaimBand!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.RECLAIM_IN_PROGRESS, reclaimBand.polarityFlip.type)
        assertEquals(100.2, reclaimBand.polarityFlip.reclaimThreshold!!, 1e-6)
        assertEquals(
            "Back inside the band after closing below it \u2014 a close above $100.20 reclaims it as support",
            reclaimBand.polarityFlip.summary
        )
    }

    @Test
    fun detectsNarrowingRangeSqueezeAtHalfWidthAndPersists20SessionsPostBreakout() {
        val wedgeBars = buildPiecewiseBars(
            totalBars = 36,
            anchors = listOf(
                0 to 100.0,
                3 to 119.0,
                7 to 83.0,
                11 to 115.0,
                15 to 87.0,
                19 to 111.0,
                23 to 91.0,
                27 to 107.0,
                31 to 95.0,
                33 to 104.0,
                35 to 100.0
            ),
            barRangeHalf = 0.2,
            highOverrides = mapOf(
                3 to 120.0,
                11 to 116.0,
                19 to 112.0,
                27 to 108.0,
                33 to 105.0
            ),
            lowOverrides = mapOf(
                7 to 82.0,
                15 to 86.0,
                23 to 90.0,
                31 to 94.0
            ),
            closeOverrides = mapOf(
                35 to 100.0
            )
        )

        val activeResult = detector.detect(wedgeBars, swingWindow = 4)
        assertNotNull(activeResult.squeeze, "Expected active narrowing-range squeeze")
        assertTrue(activeResult.squeeze!!.isActive)
        assertNull(activeResult.squeeze!!.breakoutDirection)
        assertEquals(0, activeResult.squeeze!!.sessionsSinceBreakout)
        assertTrue(activeResult.squeeze!!.contractionRatio <= 0.50)
        assertNotNull(activeResult.squeezeBand)
        assertTrue(activeResult.squeezeBand!!.isSqueezeBand)

        // Breakout bar at index 36, followed by 20 post-breakout bars (indices 37..56).
        val postBreakout20 = buildList {
            addAll(wedgeBars)
            add(ZoneBarInput(isoDay(36), 100.5, 106.5, 100.0, 106.0, 1_500_000L))
            for (k in 1..20) {
                val c = 106.0 + k * 0.1
                add(ZoneBarInput(isoDay(36 + k), c - 0.1, c + 0.3, c - 0.3, c, 1_200_000L))
            }
        }

        val persistedResult = detector.detect(postBreakout20, swingWindow = 4)
        assertNotNull(persistedResult.squeeze, "Squeeze should persist at 20 sessions post-breakout")
        assertTrue(persistedResult.squeeze!!.isActive)
        assertEquals("UP", persistedResult.squeeze!!.breakoutDirection)
        assertEquals(20, persistedResult.squeeze!!.sessionsSinceBreakout)
        assertNotNull(persistedResult.squeezeBand)
        assertTrue(persistedResult.squeezeBand!!.isSqueezeBand)

        // 21st session post-breakout -> expired.
        val postBreakout21 = postBreakout20 + ZoneBarInput(
            isoDate = isoDay(57),
            open = 108.0,
            high = 108.4,
            low = 107.7,
            close = 108.2,
            volume = 1_200_000L
        )
        val expiredResult = detector.detect(postBreakout21, swingWindow = 4)
        assertNull(expiredResult.squeeze, "Squeeze should expire after 20 sessions post-breakout")
        assertNull(expiredResult.squeezeBand)
    }

    @Test
    fun handlesShortHistoryAndFlatPricesWithoutNaN() {
        val emptyResult = detector.detect(emptyList())
        assertTrue(emptyResult.resistanceBands.isEmpty())
        assertTrue(emptyResult.supportBands.isEmpty())
        assertNull(emptyResult.squeeze)
        assertNull(emptyResult.squeezeBand)

        val invalidAndShort = listOf(
            ZoneBarInput(isoDay(0), Double.NaN, 101.0, 99.0, 100.0, 100L),
            ZoneBarInput(isoDay(1), 100.0, Double.POSITIVE_INFINITY, 99.0, 100.0, 100L),
            ZoneBarInput(isoDay(2), 100.0, 101.0, -1.0, 100.0, 100L),
            ZoneBarInput(isoDay(3), 100.0, 101.0, 99.0, 0.0, 100L),
            ZoneBarInput(isoDay(4), 100.0, 102.0, 99.0, 101.0, 100L),
            ZoneBarInput(isoDay(5), 101.0, 103.0, 100.0, 102.0, 100L),
            ZoneBarInput(isoDay(6), 102.0, 104.0, 101.0, 103.0, 100L),
            ZoneBarInput(isoDay(7), 103.0, 105.0, 102.0, 104.0, 100L)
        )
        val shortResult = detector.detect(invalidAndShort)
        assertTrue(shortResult.resistanceBands.isEmpty())
        assertTrue(shortResult.supportBands.isEmpty())
        assertNull(shortResult.squeeze)

        val flatBars = (0 until 60).map { idx ->
            ZoneBarInput(isoDay(idx), 100.0, 100.0, 100.0, 100.0, 1_000L)
        }
        val flatResult = detector.detect(flatBars)
        assertTrue(flatResult.resistanceBands.isEmpty())
        assertTrue(flatResult.supportBands.isEmpty())
        assertNull(flatResult.squeeze)
        assertNull(flatResult.squeezeBand)

        val shortValidBars = (0 until 10).map { idx ->
            val p = 100.0 + (idx % 3) * 2.0
            ZoneBarInput(isoDay(idx), p, p + 1.0, p - 1.0, p, 1_000L)
        }
        val shortValidResult = detector.detect(shortValidBars, swingWindow = 4)
        assertNull(shortValidResult.squeeze)
        (shortValidResult.resistanceBands + shortValidResult.supportBands).forEach { band ->
            assertTrue(band.lowPrice.isFinite())
            assertTrue(band.highPrice.isFinite())
            assertTrue(band.midpoint.isFinite())
            assertTrue(band.distancePctFromClose.isFinite())
        }
    }

    @Test
    fun tagsFormerResistanceAndIgnoresFlipOlderThan42Sessions() {
        val formerResistanceBars = buildPiecewiseBars(
            totalBars = 70,
            anchors = listOf(
                0 to 94.0,
                5 to 90.0,
                12 to 99.0,
                20 to 90.0,
                27 to 99.0,
                35 to 90.0,
                42 to 99.0,
                55 to 96.0,
                61 to 98.5,
                62 to 104.0,
                69 to 105.0
            ),
            highOverrides = mapOf(
                12 to 100.0,
                27 to 100.2,
                42 to 99.8
            ),
            lowOverrides = mapOf(
                5 to 89.5,
                20 to 89.8,
                35 to 90.1
            ),
            closeOverrides = mapOf(
                62 to 104.0,
                69 to 105.0
            )
        )

        val result = detector.detect(formerResistanceBars, swingWindow = 4)
        val flipped = result.supportBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(flipped)
        assertFalse(flipped!!.isAbovePrice)
        assertEquals(BandPolarityFlipType.FORMER_RESISTANCE, flipped.polarityFlip.type)
        assertEquals(formerResistanceBars[62].isoDate, flipped.polarityFlip.eventDate)
        assertEquals(104.0, flipped.polarityFlip.eventClose, 1e-6)
        assertEquals(99.8, flipped.polarityFlip.reclaimThreshold!!, 1e-6)
        assertEquals(
            "Former resistance \u2014 closed above it on ${formerResistanceBars[62].isoDate} @ $104.00",
            flipped.polarityFlip.summary
        )

        // Add 45 extra bars staying above 104.0 so the breakout at index 62 falls outside last 42 sessions.
        val staleBars = formerResistanceBars + (70 until 115).map { idx ->
            ZoneBarInput(isoDay(idx), 105.0, 106.0, 104.2, 105.5, 1_000_000L)
        }
        val staleResult = detector.detect(staleBars, swingWindow = 4)
        val staleBand = staleResult.supportBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(staleBand)
        assertEquals(BandPolarityFlipType.NONE, staleBand!!.polarityFlip.type)
    }

    @Test
    fun rthDropBelowSettledSupportKeepsSupportBucketWithPositiveSignedDistance() {
        val bars = buildPiecewiseBars(
            totalBars = 70,
            anchors = listOf(
                0 to 106.0,
                5 to 101.2,
                12 to 112.0,
                20 to 101.2,
                27 to 112.0,
                35 to 101.2,
                42 to 112.0,
                58 to 103.5,
                69 to 103.0
            ),
            highOverrides = mapOf(12 to 112.4, 27 to 112.2, 42 to 112.5),
            lowOverrides = mapOf(5 to 99.8, 20 to 100.2, 35 to 100.0),
            closeOverrides = mapOf(69 to 103.0)
        )

        val result = detector.detect(bars, swingWindow = 4, liveSpotPrice = 95.0)
        val supportBand = result.supportBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(supportBand, "Settled support band [99.8, 100.2] must stay in supportBands")
        assertFalse(supportBand!!.isAbovePrice)
        assertEquals(100.0, supportBand.midpoint, 1e-6)
        assertTrue(supportBand.distancePctFromClose > 0.0)
        assertEquals(5.2631578947, supportBand.distancePctFromClose, 1e-4)

        val nearZeroResult = detector.detect(bars, swingWindow = 4, liveSpotPrice = 100.0 + 1e-12)
        val nearZeroBand = nearZeroResult.supportBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(nearZeroBand)
        assertEquals(0.0, nearZeroBand!!.distancePctFromClose, 0.0)
        assertTrue(1.0 / nearZeroBand.distancePctFromClose > 0.0, "Near-zero distance must normalize to +0.0")
    }

    @Test
    fun rthRallyAboveSettledResistanceKeepsResistanceBucketWithNegativeSignedDistance() {
        val bars = buildPiecewiseBars(
            totalBars = 70,
            anchors = listOf(
                0 to 101.0,
                5 to 98.3,
                12 to 105.0,
                20 to 98.3,
                27 to 105.0,
                35 to 98.3,
                42 to 105.0,
                58 to 102.5,
                69 to 103.0
            ),
            barRangeHalf = 0.3,
            highOverrides = mapOf(12 to 105.3, 27 to 105.7, 42 to 105.5),
            lowOverrides = mapOf(5 to 97.8, 20 to 98.2, 35 to 98.0),
            closeOverrides = mapOf(69 to 103.0)
        )

        val result = detector.detect(bars, swingWindow = 4, liveSpotPrice = 110.0)
        val resistanceBand = result.resistanceBands.firstOrNull {
            it.lowPrice <= 105.5 && it.highPrice >= 105.5
        }
        assertNotNull(resistanceBand, "Settled resistance band [105.3, 105.7] must stay in resistanceBands")
        assertTrue(resistanceBand!!.isAbovePrice)
        assertEquals(105.3, resistanceBand.lowPrice, 1e-6)
        assertEquals(105.7, resistanceBand.highPrice, 1e-6)
        assertEquals(105.5, resistanceBand.midpoint, 1e-6)
        assertTrue(resistanceBand.distancePctFromClose < 0.0)
        assertEquals(-4.0909090909, resistanceBand.distancePctFromClose, 1e-4)
    }

    @Test
    fun settledCloseInsideBandAboveMidpointProducesNegativeSignedDistance() {
        val bars = buildPiecewiseBars(
            totalBars = 70,
            anchors = listOf(
                0 to 93.0,
                5 to 83.0,
                15 to 99.0,
                25 to 83.0,
                35 to 117.0,
                45 to 101.0,
                55 to 117.0,
                69 to 101.0
            ),
            barRangeHalf = 3.0,
            highOverrides = mapOf(15 to 102.0, 35 to 120.0, 55 to 120.0),
            lowOverrides = mapOf(5 to 80.0, 25 to 80.0, 45 to 98.0),
            closeOverrides = mapOf(69 to 101.0)
        )

        val result = detector.detect(bars, swingWindow = 4, liveSpotPrice = null)
        val band = result.resistanceBands.firstOrNull {
            it.lowPrice <= 100.0 && it.highPrice >= 100.0
        }
        assertNotNull(band, "Band [98.0, 102.0] containing settled close 101.0 must be in resistanceBands")
        assertTrue(band!!.isAbovePrice)
        assertEquals(98.0, band.lowPrice, 1e-6)
        assertEquals(102.0, band.highPrice, 1e-6)
        assertEquals(100.0, band.midpoint, 1e-6)
        assertTrue(band.distancePctFromClose < 0.0)
        assertEquals(-0.9900990099, band.distancePctFromClose, 1e-4)
    }

    @Test
    fun detectsDistinctBandsOnLowVolatilitySpyStyleEtf() {
        val spyBars = buildPiecewiseBars(
            totalBars = 90,
            anchors = listOf(
                0 to 734.0,
                6 to 726.0,
                16 to 741.0,
                26 to 726.2,
                36 to 741.2,
                46 to 726.1,
                56 to 752.0,
                66 to 741.0,
                76 to 752.2,
                89 to 735.5
            ),
            barRangeHalf = 1.6,
            highOverrides = mapOf(
                16 to 741.3,
                36 to 741.5,
                56 to 752.4,
                76 to 752.6
            ),
            lowOverrides = mapOf(
                6 to 725.8,
                26 to 726.0,
                46 to 725.9
            ),
            closeOverrides = mapOf(
                89 to 735.5
            )
        )

        val result = detector.detect(spyBars, swingWindow = 4)
        assertTrue(result.supportBands.isNotEmpty(), "Expected SPY support band near 726")
        assertTrue(result.resistanceBands.size >= 2, "Expected distinct SPY resistance bands near 741 and 752")
        assertTrue(
            result.supportBands.any { it.lowPrice <= 726.2 && it.highPrice >= 725.8 },
            "Expected support band around 726, got ${result.supportBands}"
        )
        assertTrue(
            result.resistanceBands.any { it.lowPrice <= 741.5 && it.highPrice >= 741.0 },
            "Expected resistance band around 741, got ${result.resistanceBands}"
        )
        assertTrue(
            result.resistanceBands.any { it.lowPrice <= 752.6 && it.highPrice >= 752.0 },
            "Expected resistance band around 752, got ${result.resistanceBands}"
        )
    }
}
