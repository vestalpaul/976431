package com.schwabquant.app.core.quant.studies

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToSStudyMathTest {

    @Test
    fun `smaArray recovers after NaN and Infinity overflow`() {
        val values = doubleArrayOf(10.0, 20.0, Double.NaN, 30.0, 40.0, Double.MAX_VALUE, Double.MAX_VALUE, 50.0, 60.0)
        val sma = ToSStudyMath.smaArray(values, period = 2)
        assertTrue(sma[0].isNaN())
        assertEquals(15.0, sma[1], 1e-9)
        assertTrue(sma[2].isNaN())
        assertTrue(sma[3].isNaN())
        assertEquals(35.0, sma[4], 1e-9)
        assertTrue(sma[5].isFinite())
        assertTrue(sma[6].isNaN())
        assertTrue(sma[7].isNaN())
        assertEquals(55.0, sma[8], 1e-9)
    }

    @Test
    fun `parabolicSarArray and atrTrailingStopArray handle non-finite inputs safely`() {
        val highs = doubleArrayOf(10.0, 11.0, Double.NaN, 13.0, 14.0)
        val lows = doubleArrayOf(9.0, 10.0, 11.0, 12.0, 13.0)
        val closes = doubleArrayOf(9.5, 10.5, 11.5, 12.5, 13.5)

        val sar = ToSStudyMath.parabolicSarArray(highs, lows, closes, step = 0.02, maxAf = 0.2)
        assertTrue(sar[1].isFinite())
        assertTrue(sar[2].isNaN())

        val stop = ToSStudyMath.atrTrailingStopArray(highs, lows, closes, atrPeriod = 2, multiplier = 2.0)
        assertEquals(5, stop.size)
        assertTrue(stop[2].isNaN())
    }

    @Test
    fun `mfiArray obvArray and adxDmiArrays handle non-finite bars without propagating NaN forever`() {
        val highs = doubleArrayOf(10.0, 11.0, Double.NaN, 12.0, 13.0, 14.0)
        val lows = doubleArrayOf(9.0, 10.0, 10.5, 11.0, 12.0, 13.0)
        val closes = doubleArrayOf(9.5, 10.5, 11.0, 11.5, 12.5, 13.5)
        val volumes = doubleArrayOf(100.0, 200.0, 300.0, 400.0, 500.0, 600.0)

        val mfi = ToSStudyMath.mfiArray(highs, lows, closes, volumes, period = 2)
        assertTrue(mfi[2].isNaN())
        assertTrue(mfi[3].isNaN())
        assertTrue(mfi[5].isFinite())

        val obv = ToSStudyMath.obvArray(doubleArrayOf(10.0, 11.0, Double.NaN, 12.0), doubleArrayOf(100.0, 50.0, 200.0, 75.0))
        assertEquals(0.0, obv[0], 1e-9)
        assertEquals(50.0, obv[1], 1e-9)
        assertEquals(50.0, obv[2], 1e-9)
        assertEquals(50.0, obv[3], 1e-9)

        val adx = ToSStudyMath.adxDmiArrays(highs, lows, closes, period = 2)
        assertTrue(adx.plusDi[2].isNaN())
        assertTrue(adx.plusDi[5].isFinite())
    }

    @Test
    fun `rsiFromAverages clamps finite results to 0_100 and returns NaN for non-finite inputs`() {
        assertEquals(50.0, ToSStudyMath.rsiFromAverages(0.0, 0.0), 1e-9)
        assertEquals(100.0, ToSStudyMath.rsiFromAverages(12.5, 0.0), 1e-9)
        assertEquals(0.0, ToSStudyMath.rsiFromAverages(0.0, 12.5), 1e-9)
        assertEquals(100.0, ToSStudyMath.rsiFromAverages(1e300, 1e-300), 1e-9)
        assertEquals(0.0, ToSStudyMath.rsiFromAverages(1e-300, 1e300), 1e-9)
        assertEquals(50.0, ToSStudyMath.rsiFromAverages(-1.0, -2.0), 1e-9)
        assertEquals(100.0, ToSStudyMath.rsiFromAverages(2.0, -1.0), 1e-9)
        assertEquals(0.0, ToSStudyMath.rsiFromAverages(-1.0, 2.0), 1e-9)
        assertTrue(ToSStudyMath.rsiFromAverages(Double.NaN, 1.0).isNaN())
        assertTrue(ToSStudyMath.rsiFromAverages(1.0, Double.POSITIVE_INFINITY).isNaN())
    }
}
