package com.schwabquant.app.core.quant.studies

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.sqrt

class ToSStudyEngineTest {

    private val engine = ToSStudyEngine()
    private val nyZone = ZoneId.of("America/New_York")

    private fun bar(
        epochSeconds: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 1000L
    ) = StudyBarInput(
        epochSeconds = epochSeconds,
        isoDate = "2026-11-18",
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    private fun nyEpoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, nyZone).toEpochSecond()

    private fun valuesOf(output: ComputedStudyOutput, plotKey: String): List<Double> =
        output.series.first { it.plotKey == plotKey }.points.map { it.value }

    @Test
    fun `moving averages SMA EMA WMA RMA HMA VWMA DEMA TEMA match hand calculations`() {
        val ramp5 = listOf(10.0, 12.0, 14.0, 16.0, 18.0).mapIndexed { i, p ->
            bar((i + 1) * 60L, p, p, p, p, 100L)
        }
        val ramp7 = listOf(10.0, 12.0, 14.0, 16.0, 18.0, 20.0, 22.0).mapIndexed { i, p ->
            bar((i + 1) * 60L, p, p, p, p, 100L)
        }

        val sma = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.SMA).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(listOf(12.0, 14.0, 16.0), valuesOf(sma, "line"))

        val ema = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.EMA).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(listOf(12.0, 14.0, 16.0), valuesOf(ema, "line"))

        val wma = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.WMA).copy(intParams = mapOf("period" to 3)), false)
        val wmaVals = valuesOf(wma, "line")
        assertEquals(3, wmaVals.size)
        assertEquals(76.0 / 6.0, wmaVals[0], 1e-9)
        assertEquals(88.0 / 6.0, wmaVals[1], 1e-9)
        assertEquals(100.0 / 6.0, wmaVals[2], 1e-9)

        val rma = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.RMA).copy(intParams = mapOf("period" to 3)), false)
        val rmaVals = valuesOf(rma, "line")
        assertEquals(3, rmaVals.size)
        assertEquals(12.0, rmaVals[0], 1e-9)
        assertEquals(40.0 / 3.0, rmaVals[1], 1e-9)
        assertEquals(134.0 / 9.0, rmaVals[2], 1e-9)

        val hma = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.HMA).copy(intParams = mapOf("period" to 4)), false)
        val hmaVals = valuesOf(hma, "line")
        assertEquals(1, hmaVals.size)
        assertEquals(18.0, hmaVals[0], 1e-9)

        val dema = engine.computeStudy(ramp5, ToSStudyCatalog.createDefaultInstance(StudyType.DEMA).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(listOf(18.0), valuesOf(dema, "line"))

        val tema = engine.computeStudy(ramp7, ToSStudyCatalog.createDefaultInstance(StudyType.TEMA).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(listOf(22.0), valuesOf(tema, "line"))

        val vwmaBars = listOf(
            bar(60L, 10.0, 10.0, 10.0, 10.0, 100L),
            bar(120L, 20.0, 20.0, 20.0, 20.0, 200L),
            bar(180L, 30.0, 30.0, 30.0, 30.0, 300L)
        )
        val vwma = engine.computeStudy(vwmaBars, ToSStudyCatalog.createDefaultInstance(StudyType.VWMA).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(14_000.0 / 600.0, valuesOf(vwma, "line").single(), 1e-9)
    }

    @Test
    fun `bollinger bands keltner channels and ATR match ground truth`() {
        val bbBars = listOf(10.0, 12.0, 14.0, 16.0).mapIndexed { i, p ->
            bar((i + 1) * 60L, p, p, p, p, 100L)
        }
        val bb = engine.computeStudy(
            bbBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.BOLLINGER_BANDS)
                .copy(intParams = mapOf("period" to 4), doubleParams = mapOf("stdDev" to 2.0)),
            false
        )
        val expectedSd = sqrt(5.0)
        assertEquals(13.0, valuesOf(bb, "middle").single(), 1e-9)
        assertEquals(13.0 + 2.0 * expectedSd, valuesOf(bb, "upper").single(), 1e-9)
        assertEquals(13.0 - 2.0 * expectedSd, valuesOf(bb, "lower").single(), 1e-9)
        assertEquals(1, bb.clouds.single().points.size)

        val kcBars = listOf(
            bar(60L, 11.0, 12.0, 10.0, 11.0, 100L),
            bar(120L, 12.0, 15.0, 11.0, 14.0, 100L),
            bar(180L, 14.0, 16.0, 12.0, 13.0, 100L)
        )
        val atr = engine.computeStudy(kcBars, ToSStudyCatalog.createDefaultInstance(StudyType.ATR).copy(intParams = mapOf("period" to 2)), false)
        assertEquals(listOf(3.0, 3.5), valuesOf(atr, "atr"))

        val kc = engine.computeStudy(
            kcBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.KELTNER_CHANNELS)
                .copy(intParams = mapOf("emaPeriod" to 2, "atrPeriod" to 2), doubleParams = mapOf("multiplier" to 1.5)),
            false
        )
        assertEquals(38.5 / 3.0, valuesOf(kc, "middle").last(), 1e-9)
        assertEquals(38.5 / 3.0 + 1.5 * 3.5, valuesOf(kc, "upper").last(), 1e-9)
        assertEquals(38.5 / 3.0 - 1.5 * 3.5, valuesOf(kc, "lower").last(), 1e-9)
    }

    @Test
    fun `supertrend and ttm squeeze produce valid trend flips and squeeze signals`() {
        val trendBars = listOf(
            bar(60L, 100.0, 102.0, 98.0, 101.0),
            bar(120L, 101.0, 105.0, 100.0, 104.0),
            bar(180L, 104.0, 106.0, 102.0, 105.0),
            bar(240L, 105.0, 105.0, 92.0, 93.0)
        )
        val st = engine.computeStudy(
            trendBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.SUPERTREND)
                .copy(intParams = mapOf("atrPeriod" to 2), doubleParams = mapOf("multiplier" to 1.0)),
            false
        )
        val stPoints = st.series.first { it.plotKey == "supertrend" }.points
        assertEquals(3, stPoints.size)
        assertEquals("#26A69A", stPoints[0].colorHex)
        assertEquals("#EF5350", stPoints.last().colorHex)

        // Tight close clustering inside wide high/low bars -> BB inside KC (squeeze ON), then breakout
        val squeezeBars = (0 until 6).map { i ->
            bar((i + 1) * 60L, 100.0, 104.0, 96.0, 100.0 + (i % 2) * 0.1)
        } + listOf(
            bar(420L, 100.0, 106.0, 99.0, 105.5),
            bar(480L, 105.5, 112.0, 105.0, 111.0)
        )
        val squeeze = engine.computeStudy(
            squeezeBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.TTM_SQUEEZE).copy(
                intParams = mapOf("bbPeriod" to 4, "kcPeriod" to 4, "momPeriod" to 4),
                doubleParams = mapOf("bbStdDev" to 2.0, "kcMult" to 1.5)
            ),
            false
        )
        val squeezeDots = squeeze.series.first { it.plotKey == "squeeze" }.points
        val momPoints = squeeze.series.first { it.plotKey == "momentum" }.points
        assertTrue(squeezeDots.isNotEmpty())
        assertEquals("#FF3B30", squeezeDots.first().colorHex)
        assertTrue(momPoints.last().value > 0.0)
        assertEquals("#00E5FF", momPoints.last().colorHex)
    }

    @Test
    fun `TTM Squeeze uses exact SMA TrueRange Keltner, LinReg momentum 4-colors, state labels, and legacy param compat`() {
        // Construct length=3 dataset where SMA(TrueRange) and BB StDev produce deterministic Squeeze ON -> FIRED transition
        // Bars 0..3: close flat around 100.0 (tiny BB stdev) while H-L range is 10.0 (large SMA(TR) = 10.0 -> Squeeze ON)
        // Bar 4..5: explosive breakout close 112.0, 125.0 (large BB stdev > KC range -> Squeeze OFF / FIRED ▲)
        val bars = listOf(
            bar(60L, 100.0, 105.0, 95.0, 100.0),
            bar(120L, 100.0, 105.0, 95.0, 100.2),
            bar(180L, 100.2, 105.0, 95.0, 100.0),
            bar(240L, 100.0, 105.0, 95.0, 100.1),
            bar(300L, 129.0, 130.0, 129.0, 130.0),
            bar(360L, 130.0, 135.0, 129.0, 134.0),
            bar(420L, 134.0, 134.5, 130.0, 132.0),
            bar(480L, 127.0, 127.5, 100.0, 102.0),
            bar(540L, 102.0, 102.5, 82.0, 84.0),
            bar(600L, 84.0, 95.0, 83.0, 94.0)
        )

        val defaultOut = engine.computeStudy(
            bars,
            ToSStudyCatalog.createDefaultInstance(StudyType.TTM_SQUEEZE),
            isIntradayTimeframe = false
        )
        assertEquals("TTM Squeeze (20, 2.0, 1.5)", defaultOut.title)

        val customInstance = ToSStudyCatalog.createDefaultInstance(StudyType.TTM_SQUEEZE).copy(
            intParams = mapOf("length" to 3),
            doubleParams = mapOf("bbMult" to 2.0, "kcMult" to 1.5)
        )
        val out = engine.computeStudy(bars, customInstance, isIntradayTimeframe = false)
        assertEquals("TTM Squeeze (3, 2.0, 1.5)", out.title)

        val momPoints = out.series.first { it.plotKey == "momentum" }.points
        val sqzPoints = out.series.first { it.plotKey == "squeeze" }.points

        // Squeeze dots start at index 2 (bar 180L): ON (1), ON (2), FIRED ▲, OFF...
        assertEquals("#FF3B30", sqzPoints[0].colorHex)
        assertEquals("ON (1)", sqzPoints[0].stateLabel)
        assertEquals("#FF3B30", sqzPoints[1].colorHex)
        assertEquals("ON (2)", sqzPoints[1].stateLabel)
        assertEquals("#22C55E", sqzPoints[2].colorHex)
        assertEquals("FIRED ▲", sqzPoints[2].stateLabel)
        assertEquals("#22C55E", sqzPoints[3].colorHex)
        assertEquals("OFF", sqzPoints[3].stateLabel)

        // Hand-verify momentum at bar index 4 (300L):
        // LinReg endpoint over 3 points (x=0,1,2) = (-1/6)*y0 + (1/3)*y1 + (5/6)*y2
        val d2 = 100.0 - (100.0 + (100.0 + 100.2 + 100.0) / 3.0) / 2.0
        val d3 = 100.1 - (100.0 + (100.2 + 100.0 + 100.1) / 3.0) / 2.0
        val d4 = 130.0 - ((130.0 + 95.0) / 2.0 + (100.0 + 100.1 + 130.0) / 3.0) / 2.0
        val expectedMomAt4 = (-1.0 / 6.0) * d2 + (1.0 / 3.0) * d3 + (5.0 / 6.0) * d4
        val actualMomAt4 = momPoints.first { it.time == 300L }.value
        assertEquals(expectedMomAt4, actualMomAt4, 1e-9)

        // Verify all 4 classic momentum bar colors appear across rising bull, fading bull, falling bear, recovering bear
        val colorsObserved = momPoints.mapNotNull { it.colorHex }.toSet()
        assertTrue("#00E5FF" in colorsObserved, "Missing Rising Bull cyan in $colorsObserved")
        assertTrue("#2563EB" in colorsObserved, "Missing Fading Bull blue in $colorsObserved")
        assertTrue("#EF4444" in colorsObserved, "Missing Falling Bear red in $colorsObserved")
        assertTrue("#FACC15" in colorsObserved, "Missing Recovering Bear yellow in $colorsObserved")

        // Verify legacy parameter map compatibility (bbPeriod/kcPeriod/momPeriod/bbStdDev/kcMult)
        val legacyInstance = StudyInstance(
            instanceId = "legacy_sqz",
            type = StudyType.TTM_SQUEEZE,
            pane = StudyPane.LOWER,
            intParams = mapOf("bbPeriod" to 10, "kcPeriod" to 10, "momPeriod" to 10),
            doubleParams = mapOf("bbStdDev" to 2.5, "kcMult" to 1.2)
        )
        val legacyOut = engine.computeStudy(bars, legacyInstance, isIntradayTimeframe = false)
        assertEquals("TTM Squeeze (10, 2.5, 1.2)", legacyOut.title)
    }

    @Test
    fun `RSI MACD StochasticFull StochasticSlow CCI WilliamsR ADX and MFI match hand calculations`() {
        val rsiBars = listOf(10.0, 12.0, 11.0, 13.0).mapIndexed { i, p -> bar((i + 1) * 60L, p, p, p, p) }
        val rsi = engine.computeStudy(rsiBars, ToSStudyCatalog.createDefaultInstance(StudyType.RSI).copy(intParams = mapOf("period" to 2)), false)
        val rsiVals = valuesOf(rsi, "rsi")
        assertEquals(2, rsiVals.size)
        assertEquals(200.0 / 3.0, rsiVals[0], 1e-9)
        assertEquals(600.0 / 7.0, rsiVals[1], 1e-9)

        val macdBars = listOf(10.0, 12.0, 14.0, 16.0).mapIndexed { i, p -> bar((i + 1) * 60L, p, p, p, p) }
        val macd = engine.computeStudy(
            macdBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.MACD)
                .copy(intParams = mapOf("fastPeriod" to 2, "slowPeriod" to 3, "signalPeriod" to 2)),
            false
        )
        assertEquals(listOf(1.0, 1.0), valuesOf(macd, "macd"))
        assertEquals(listOf(1.0), valuesOf(macd, "signal"))
        assertEquals(listOf(0.0), valuesOf(macd, "histogram"))

        val stochBars = listOf(
            bar(60L, 11.0, 12.0, 10.0, 11.0),
            bar(120L, 12.0, 14.0, 10.0, 13.0),
            bar(180L, 13.0, 15.0, 11.0, 15.0),
            bar(240L, 14.0, 16.0, 12.0, 14.0)
        )
        val stochFull = engine.computeStudy(
            stochBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.STOCHASTIC_FULL)
                .copy(intParams = mapOf("kPeriod" to 3, "smoothK" to 2, "dPeriod" to 2)),
            false
        )
        assertEquals(250.0 / 3.0, valuesOf(stochFull, "k").single(), 1e-9)

        val stochSlow = engine.computeStudy(
            stochBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.STOCHASTIC_SLOW)
                .copy(intParams = mapOf("kPeriod" to 3, "smoothK" to 2, "dPeriod" to 2)),
            false
        )
        assertEquals(250.0 / 3.0, valuesOf(stochSlow, "slowK").single(), 1e-9)

        val cciBars = listOf(10.0, 12.0, 14.0).mapIndexed { i, p -> bar((i + 1) * 60L, p, p, p, p) }
        val cci = engine.computeStudy(cciBars, ToSStudyCatalog.createDefaultInstance(StudyType.CCI).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(100.0, valuesOf(cci, "cci").single(), 1e-9)

        val wrBars = listOf(
            bar(60L, 11.0, 12.0, 10.0, 11.0),
            bar(120L, 12.0, 15.0, 11.0, 14.0),
            bar(180L, 14.0, 16.0, 12.0, 14.0)
        )
        val wr = engine.computeStudy(wrBars, ToSStudyCatalog.createDefaultInstance(StudyType.WILLIAMS_PERCENT_R).copy(intParams = mapOf("period" to 3)), false)
        assertEquals(-100.0 / 3.0, valuesOf(wr, "wr").single(), 1e-9)

        val adxBars = (0 until 5).map { i ->
            val base = 10.0 + i * 2.0
            bar((i + 1) * 60L, base, base + 1.0, base - 1.0, base + 0.5)
        }
        val adx = engine.computeStudy(adxBars, ToSStudyCatalog.createDefaultInstance(StudyType.ADX_DMI).copy(intParams = mapOf("period" to 2)), false)
        assertEquals(80.0, valuesOf(adx, "plusDi").last(), 1e-9)
        assertEquals(0.0, valuesOf(adx, "minusDi").last(), 1e-9)
        assertEquals(100.0, valuesOf(adx, "adx").last(), 1e-9)

        val mfiBars = listOf(
            bar(60L, 10.0, 10.0, 10.0, 10.0, 100L),
            bar(120L, 12.0, 12.0, 12.0, 12.0, 200L),
            bar(180L, 11.0, 11.0, 11.0, 11.0, 100L)
        )
        val mfi = engine.computeStudy(mfiBars, ToSStudyCatalog.createDefaultInstance(StudyType.MFI).copy(intParams = mapOf("period" to 2)), false)
        assertEquals(240_000.0 / 3_500.0, valuesOf(mfi, "mfi").single(), 1e-9)
    }

    @Test
    fun `VWAP Bands and ORB gate non-intraday timeframes and compute session levels on intraday`() {
        val intradayBars = listOf(
            bar(nyEpoch(2026, 11, 18, 9, 30), 100.0, 102.0, 98.0, 100.0, 1_000L),
            bar(nyEpoch(2026, 11, 18, 9, 45), 109.0, 112.0, 108.0, 110.0, 1_000L),
            bar(nyEpoch(2026, 11, 18, 10, 0), 110.0, 125.0, 109.0, 120.0, 1_000L),
            bar(nyEpoch(2026, 11, 19, 9, 30), 200.0, 202.0, 198.0, 200.0, 500L),
            bar(nyEpoch(2026, 11, 19, 9, 45), 201.0, 206.0, 199.0, 204.0, 500L),
            bar(nyEpoch(2026, 11, 19, 10, 0), 204.0, 220.0, 203.0, 215.0, 500L)
        )

        val vwapInst = ToSStudyCatalog.createDefaultInstance(StudyType.VWAP_BANDS)
        val vwapDaily = engine.computeStudy(intradayBars, vwapInst, isIntradayTimeframe = false, zoneId = nyZone)
        assertTrue(vwapDaily.intradayOnlySkipped)
        assertTrue(vwapDaily.series.isEmpty())

        val vwapIntra = engine.computeStudy(intradayBars, vwapInst, isIntradayTimeframe = true, zoneId = nyZone)
        assertFalse(vwapIntra.intradayOnlySkipped)
        val vwapVals = valuesOf(vwapIntra, "vwap")
        val upper1Vals = valuesOf(vwapIntra, "upper1")
        val lower2Vals = valuesOf(vwapIntra, "lower2")
        assertEquals(100.0, vwapVals[0], 1e-9)
        assertEquals(105.0, vwapVals[1], 1e-9)
        assertEquals(110.0, upper1Vals[1], 1e-9)
        assertEquals(95.0, lower2Vals[1], 1e-9)
        assertEquals(200.0, vwapVals[3], 1e-9) // Reset on Nov 19

        val orbInst = ToSStudyCatalog.createDefaultInstance(StudyType.OPENING_RANGE_BREAKOUT)
            .copy(intParams = mapOf("orbMinutes" to 30))
        val orbDaily = engine.computeStudy(intradayBars, orbInst, isIntradayTimeframe = false, zoneId = nyZone)
        assertTrue(orbDaily.intradayOnlySkipped)
        assertTrue(orbDaily.priceLines.isEmpty())

        val orbIntra = engine.computeStudy(intradayBars, orbInst, isIntradayTimeframe = true, zoneId = nyZone)
        assertFalse(orbIntra.intradayOnlySkipped)
        assertEquals(2, orbIntra.priceLines.size)
        assertEquals(206.0, orbIntra.priceLines[0].price, 1e-9)
        assertEquals(198.0, orbIntra.priceLines[1].price, 1e-9)
    }

    @Test
    fun `Volume Profile OBV CMF and RVOL match hand calculations`() {
        val vpBars = listOf(
            bar(60L, 100.0, 102.0, 100.0, 101.0, 100L),
            bar(120L, 101.0, 103.0, 101.0, 102.0, 200L),
            bar(180L, 105.0, 106.0, 105.0, 106.0, 50L)
        )
        val vp = engine.computeStudy(
            vpBars,
            ToSStudyCatalog.createDefaultInstance(StudyType.VOLUME_PROFILE)
                .copy(intParams = mapOf("numBins" to 6, "valueAreaPct" to 70)),
            false
        )
        val profile = vp.volumeProfile
        assertNotNull(profile)
        requireNotNull(profile)
        assertEquals(6, profile.bins.size)
        assertEquals(101.5, profile.vpocPrice, 1e-9)
        assertEquals(101.0, profile.valPrice, 1e-9)
        assertEquals(103.0, profile.vahPrice, 1e-9)

        val volBars = listOf(
            bar(60L, 10.0, 12.0, 10.0, 10.0, 100L),
            bar(120L, 10.0, 12.0, 10.0, 12.0, 200L), // MFM = +1, MFV = +200
            bar(180L, 12.0, 12.0, 10.0, 10.0, 100L)  // MFM = -1, MFV = -100
        )
        val obv = engine.computeStudy(volBars, ToSStudyCatalog.createDefaultInstance(StudyType.OBV), false)
        assertEquals(listOf(0.0, 200.0, 100.0), valuesOf(obv, "obv"))

        val cmf = engine.computeStudy(volBars, ToSStudyCatalog.createDefaultInstance(StudyType.CMF).copy(intParams = mapOf("period" to 2)), false)
        val cmfVals = valuesOf(cmf, "cmf")
        assertEquals(100.0 / 300.0, cmfVals[0], 1e-9) // bars 0..1: (-100 + 200) / 300
        assertEquals(100.0 / 300.0, cmfVals[1], 1e-9) // bars 1..2: (+200 - 100) / 300

        val rvol = engine.computeStudy(volBars, ToSStudyCatalog.createDefaultInstance(StudyType.RVOL).copy(intParams = mapOf("period" to 2)), false)
        val rvolVals = valuesOf(rvol, "rvol")
        assertEquals(200.0 / 150.0, rvolVals[0], 1e-9)
        assertEquals(100.0 / 150.0, rvolVals[1], 1e-9)
    }

    @Test
    fun `all 38 study types emit zero NaN or Infinity across short zero-volume flat and empty inputs`() {
        val shortFlatZeroVol = listOf(
            bar(nyEpoch(2026, 11, 18, 9, 30), 100.0, 100.0, 100.0, 100.0, 0L),
            bar(nyEpoch(2026, 11, 18, 9, 35), 100.0, 100.0, 100.0, 100.0, 0L),
            bar(nyEpoch(2026, 11, 18, 9, 40), 100.0, 100.0, 100.0, 100.0, 0L)
        )

        for (type in StudyType.entries) {
            val instance = ToSStudyCatalog.createDefaultInstance(type)
            for (bars in listOf(shortFlatZeroVol, emptyList())) {
                val out = engine.computeStudy(bars, instance, isIntradayTimeframe = true, zoneId = nyZone)
                for (s in out.series) {
                    assertTrue(s.points.all { it.value.isFinite() }, "Non-finite point in $type.${s.plotKey}")
                }
                for (c in out.clouds) {
                    assertTrue(c.points.all { it.upper.isFinite() && it.lower.isFinite() }, "Non-finite cloud in $type.${c.id}")
                }
                for (g in out.guideLines) {
                    assertTrue(g.price.isFinite(), "Non-finite guideline in $type.${g.id}")
                }
                for (p in out.priceLines) {
                    assertTrue(p.price.isFinite(), "Non-finite priceline in $type.${p.id}")
                }
                out.volumeProfile?.let { vp ->
                    assertTrue(vp.vpocPrice.isFinite() && vp.vahPrice.isFinite() && vp.valPrice.isFinite())
                    assertTrue(vp.bins.all { it.lowPrice.isFinite() && it.highPrice.isFinite() && it.volume.isFinite() })
                }
            }
        }
    }
}
