package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortDteLayer2SignalEngineTest {

    private val engine = ShortDteLayer2SignalEngine()

    private fun bar(
        date: LocalDate,
        hour: Int,
        minute: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long
    ): ChartCandle = ChartCandle(
        epochSeconds = ShortDteTradingCalendar.toEpochSeconds(date, LocalTime.of(hour, minute, 0)),
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    @Test
    fun `computes zero pre-bleed anchored VWAP and strictly causal rolling A B C AVWAPs`() {
        val d1 = LocalDate.of(2026, 6, 1) // Mon: high 110, low 100
        val d2 = LocalDate.of(2026, 6, 2) // Tue: climax low 90, high 95
        val d3 = LocalDate.of(2026, 6, 3) // Wed: lower high 102, low 96
        val d4 = LocalDate.of(2026, 6, 4) // Thu: trading day evaluated strictly from d1..d3

        val candles = listOf(
            bar(d1, 9, 30, 105.0, 110.0, 100.0, 105.0, 100L), // tp = 105.0
            bar(d2, 9, 30, 93.0, 95.0, 90.0, 94.0, 200L),    // tp = 93.0
            bar(d3, 9, 30, 98.0, 102.0, 96.0, 99.0, 100L),   // tp = 99.0
            bar(d4, 9, 30, 97.0, 99.0, 95.0, 97.0, 100L)     // tp = 97.0
        )

        // Fixed anchor on d3: d1 & d2 must be NaN; d3 = 99.0; d4 = (99*100 + 97*100)/200 = 98.0
        val fixedAvwap = engine.computeAnchoredVwap(candles, d3)
        assertTrue(fixedAvwap[0].isNaN())
        assertTrue(fixedAvwap[1].isNaN())
        assertEquals(99.0, fixedAvwap[2], 1e-9)
        assertEquals(98.0, fixedAvwap[3], 1e-9)

        // Rolling lookback=30 on d4:
        // Prior sessions = [d1, d2, d3] -> A=d1 (max high 110), B=d2 (min low 90), C=d3 (max high after B = 102)
        // Independent ground truth on d4:
        // AVWAP_A (from d1): (105*100 + 93*200 + 99*100 + 97*100) / 500 = 48700 / 500 = 97.4
        // AVWAP_B (from d2): (93*200 + 99*100 + 97*100) / 400 = 38200 / 400 = 95.5
        // AVWAP_C (from d3): (99*100 + 97*100) / 200 = 98.0
        val rolling = engine.computeRollingMultiAnchorAvwaps(candles, lookbackSessions = 30)
        assertEquals(97.4, rolling[3].avwapMacroHighA, 1e-9)
        assertEquals(95.5, rolling[3].avwapClimaxLowB, 1e-9)
        assertEquals(98.0, rolling[3].avwapLowerHighC, 1e-9)
        assertEquals(90.0, rolling[3].climaxLowBPrice, 1e-9)
    }

    @Test
    fun `computes daily resetting intraday VWAP bands, causal liquidity levels, shifted RVOL, and VIX TWAP fallback`() {
        val d1 = LocalDate.of(2026, 6, 2)
        val d2 = LocalDate.of(2026, 6, 3)

        val bars = listOf(
            // Prior session RTH (d1): PDH=505, PDL=495, PDC=500
            bar(d1, 9, 30, 500.0, 505.0, 495.0, 500.0, 1000L),
            // Overnight pre-market on d2 (08:30 ET): ONH=508, ONL=502
            bar(d2, 8, 30, 503.0, 508.0, 502.0, 506.0, 500L),
            // Today RTH opening gap UP (open 506 vs PDC 500 = +1.2% >= 0.25%)
            bar(d2, 9, 30, 506.0, 509.0, 504.0, 507.0, 1000L), // closes 09:35
            bar(d2, 9, 35, 507.0, 510.0, 505.0, 508.0, 1000L), // closes 09:40
            bar(d2, 9, 40, 508.0, 511.0, 506.0, 509.0, 1000L), // closes 09:45
            bar(d2, 9, 45, 509.0, 520.0, 508.0, 519.0, 1000L)  // closes 09:50 (future relative to 09:45!)
        )

        // Intraday VWAP bands: pre-market bar is NaN; d2 09:30 resets cleanly
        val bands = engine.computeIntradayVwapBands(bars)
        assertTrue(bands[1].intradayVwap.isNaN())
        val expectedTp0 = (509.0 + 504.0 + 507.0) / 3.0
        assertEquals(expectedTp0, bands[2].intradayVwap, 1e-9)
        assertEquals(0.0, bands[2].vwapSigma, 1e-9)

        // Overextension guard
        assertFalse(engine.checkOverextensionGuard(TradeDirection.PUT, 490.0, 510.0, 495.0).passed)
        assertFalse(engine.checkOverextensionGuard(TradeDirection.CALL, 515.0, 510.0, 495.0).passed)
        assertTrue(engine.checkOverextensionGuard(TradeDirection.PUT, 496.0, 510.0, 495.0).passed)

        // Causal liquidity at 09:40 ET: OR15 must STILL be null (before 09:45)
        val liq0940 = engine.computeSessionLiquidity(
            bars,
            asOfEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(d2, LocalTime.of(9, 40, 0))
        )
        assertEquals(505.0, liq0940.pdh)
        assertEquals(495.0, liq0940.pdl)
        assertEquals(500.0, liq0940.pdc)
        assertEquals(508.0, liq0940.onh)
        assertEquals(502.0, liq0940.onl)
        assertNull(liq0940.orh15)
        assertNull(liq0940.ibh60)

        // Causal liquidity at 09:45 ET: OR15 unlocked (max high of 09:30..09:40 = 511, NOT 520 from 09:45 bar!)
        val liq0945 = engine.computeSessionLiquidity(
            bars,
            asOfEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(d2, LocalTime.of(9, 45, 0))
        )
        assertEquals(511.0, liq0945.orh15)
        assertEquals(504.0, liq0945.orl15)
        assertEquals(507.5, liq0945.orMid)
        assertNull(liq0945.ibh60)
        assertEquals(1, liq0945.unfilledGapZones.size)
        assertEquals(GapDirection.UP, liq0945.unfilledGapZones[0].direction)
        assertFalse(liq0945.unfilledGapZones[0].filled)

        // Strictly causal shifted RVOL on 6 sessions of 09:30 slot (vols = 100,100,100,100,100,250)
        val rvolBars = (0 until 6).map { dayOffset ->
            val vol = if (dayOffset < 5) 100L else 250L
            bar(LocalDate.of(2026, 6, 1).plusDays(dayOffset.toLong()), 9, 30, 500.0, 501.0, 499.0, 500.0, vol)
        }
        val rvols = engine.computeRvol5m(rvolBars, lookbackSessions = 20, minPeriods = 5)
        for (i in 0 until 5) assertTrue(rvols[i].isNaN())
        assertEquals(2.5, rvols[5], 1e-9)

        // VIX zero-volume TWAP fallback
        val vixZeroVol = listOf(
            bar(d2, 9, 30, 18.0, 19.0, 17.0, 18.0, 0L), // tp = 18.0
            bar(d2, 9, 35, 20.0, 21.0, 19.0, 20.0, 0L)  // tp = 20.0 -> TWAP = 19.0
        )
        val vixSeries = engine.computeVixIntradayVwap(vixZeroVol)
        assertEquals(VixVwapMode.TWAP_FALLBACK, vixSeries.mode)
        assertEquals(18.0, vixSeries.values[0], 1e-9)
        assertEquals(19.0, vixSeries.values[1], 1e-9)
    }

    @Test
    fun `state machine evaluates PUT_A rvol, 2-phase PUT_B, sweep-reclaim CALL_A, and deferred CALL_B latch`() {
        val d = LocalDate.of(2026, 6, 3)
        val t1000 = ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(10, 0, 0))
        val liq = SessionLiquidityLevels(
            asOfEpochSeconds = t1000,
            sessionDate = "2026-06-03",
            pdh = 610.0,
            pdl = 595.0,
            pdc = 602.0,
            onh = 608.0,
            onl = 596.0,
            orh15 = 605.0,
            orl15 = 598.0,
            orMid = 601.5,
            ibh60 = null,
            ibl60 = null,
            unfilledGapZones = emptyList()
        )

        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13.layer2
        val sm = ShortDteSetupStateMachine(config = cfg, signalEngine = engine)

        // 1. PUT_SETUP_A rejected when rvol < put_setup_a_min_rvol (1.0), emitted when rvol >= 1.0
        val putABase = ClosedBarContext(
            symbol = "SPY",
            barTimestampEpochSeconds = t1000,
            isClosedBar = true,
            open5m = 600.10,
            high5m = 600.20, // tags Intraday_VWAP = 600.0 within 0.15%
            low5m = 598.80,
            close5m = 599.00,
            volume5m = 1000.0,
            prevOpen5m = 599.10,
            prevHigh5m = 600.30,
            prevLow5m = 599.00,
            prevClose5m = 600.00,
            rvol5m = 0.85,
            intradayVwap = 600.00,
            vwapPlus1 = 602.0,
            vwapMinus1 = 598.0,
            vwapPlus2 = 604.0,
            vwapMinus2 = 596.0,
            liquidity = liq,
            pairedSpot = 510.0,
            pairedVwap = 512.0,
            vixClose = 19.5,
            vixVwap = 18.8,
            vixRising2Bars = true
        )
        assertTrue(sm.evaluateBar(putABase).isEmpty())

        val putASignals = sm.evaluateBar(putABase.copy(barTimestampEpochSeconds = t1000 + 300L, rvol5m = 1.15))
        assertEquals(1, putASignals.size)
        assertEquals(SetupType.PUT_SETUP_A, putASignals[0].setupType)
        assertEquals("Intraday_VWAP", putASignals[0].referenceLevelName)

        // 2. PUT_SETUP_B: Phase 1 break bar (rvol >= 1.25) arms pending without emitting; next bar retest emits!
        sm.resetSession()
        val breakBar = putABase.copy(
            open5m = 598.20,
            high5m = 598.30,
            low5m = 597.00,
            close5m = 597.40, // breaks below ORL_15 (598.0)
            prevClose5m = 598.10,
            prevHigh5m = 598.50,
            rvol5m = 1.40,
            intradayVwap = 601.00, // far from high so PUT_SETUP_A doesn't fire
            vwapMinus2 = 594.00
        )
        assertTrue(sm.evaluateBar(breakBar).none { it.setupType == SetupType.PUT_SETUP_B })

        val retestBar = breakBar.copy(
            barTimestampEpochSeconds = t1000 + 300L,
            open5m = 597.60,
            high5m = 597.95, // within 0.15% below ORL_15 (598.0)
            low5m = 596.80,
            close5m = 597.00,
            prevOpen5m = 598.20,
            prevClose5m = 597.40
        )
        val putBSigs = sm.evaluateBar(retestBar).filter { it.setupType == SetupType.PUT_SETUP_B }
        assertEquals(1, putBSigs.size)
        assertEquals("ORL_15", putBSigs[0].referenceLevelName)

        // 3. CALL_SETUP_B with defer_vwap_pullback_latch_until_accepted = true
        sm.resetSession()
        val callPullbackBar = ClosedBarContext(
            symbol = "SPY",
            barTimestampEpochSeconds = t1000 + 600L,
            isClosedBar = true,
            open5m = 600.20,
            high5m = 601.50,
            low5m = 600.05, // touches Intraday_VWAP (600.0) within 0.10%
            close5m = 601.20,
            volume5m = 1500.0,
            prevOpen5m = 599.80,
            prevHigh5m = 600.50,
            prevLow5m = 599.90,
            prevClose5m = 600.20,
            rvol5m = 1.10,
            intradayVwap = 600.00,
            vwapPlus1 = 602.0,
            vwapMinus1 = 598.0,
            vwapPlus2 = 604.0,
            vwapMinus2 = 596.0,
            liquidity = liq,
            pairedSpot = 515.0,
            pairedVwap = 513.0,
            vixClose = 17.5,
            vixVwap = 18.2,
            tickClose = 550.0,
            tick3BarAvg = 480.0
        )
        // First emission NOT accepted -> second bar MUST still fire because latch is deferred!
        val firstCallB = sm.evaluateBar(callPullbackBar).filter { it.setupType == SetupType.CALL_SETUP_B }
        assertEquals(1, firstCallB.size)
        val secondCallB = sm.evaluateBar(callPullbackBar.copy(barTimestampEpochSeconds = t1000 + 900L))
            .filter { it.setupType == SetupType.CALL_SETUP_B }
        assertEquals(1, secondCallB.size)

        // Now mark signal accepted -> subsequent pullback bar MUST be latched (blocked)!
        sm.markSignalAccepted(secondCallB[0], "2026-06-03")
        val thirdCallB = sm.evaluateBar(callPullbackBar.copy(barTimestampEpochSeconds = t1000 + 1200L))
            .filter { it.setupType == SetupType.CALL_SETUP_B }
        assertTrue(thirdCallB.isEmpty())

        // 4. CALL_SETUP_A liquidity sweep below PDL (595.0) + reclaim above PDL and VWAP
        sm.resetSession()
        val sweepBar = callPullbackBar.copy(
            open5m = 595.20,
            high5m = 595.40,
            low5m = 594.40,
            close5m = 594.80, // closes below PDL 595.0
            intradayVwap = 595.50
        )
        assertTrue(sm.evaluateBar(sweepBar).isEmpty())

        val reclaimBar = callPullbackBar.copy(
            barTimestampEpochSeconds = t1000 + 1500L,
            open5m = 594.90,
            high5m = 596.40,
            low5m = 594.85,
            close5m = 596.10, // reclaims both PDL (595.0) and VWAP (595.5)
            prevLow5m = 594.40,
            rvol5m = 1.35,
            intradayVwap = 595.50,
            vwapPlus2 = 602.0
        )
        val callASigs = sm.evaluateBar(reclaimBar).filter { it.setupType == SetupType.CALL_SETUP_A }
        assertEquals(1, callASigs.size)
        assertEquals("PDL", callASigs[0].referenceLevelName)

        // 5. wire_profile_and_reclaim_context resolves upperHvnEdge & reclaim pivots cleanly
        val wired = engine.resolveProfileAndReclaimContext(
            spot = 600.0,
            priorVolumeProfileHvns = listOf(595.0, 602.5, 606.0),
            liquidity = liq,
            pairedPdl = 508.0,
            config = cfg
        )
        assertEquals(602.5, wired.upperHvnEdge)
        assertEquals(595.0, wired.primaryReclaimPivot)
        assertEquals(508.0, wired.pairedReclaimPivot)
        assertNotNull(wired.upperHvnEdge)
    }

    @Test
    fun `D-3 state machine resets cleanly on ET date rollover and skips duplicate bar timestamps`() {
        val d1 = LocalDate.of(2026, 6, 3)
        val d2 = LocalDate.of(2026, 6, 4)
        val t1000d1 = ShortDteTradingCalendar.toEpochSeconds(d1, LocalTime.of(10, 0, 0))
        val t1000d2 = ShortDteTradingCalendar.toEpochSeconds(d2, LocalTime.of(10, 0, 0))
        val liqD1 = SessionLiquidityLevels(
            asOfEpochSeconds = t1000d1,
            sessionDate = "2026-06-03",
            pdh = 610.0,
            pdl = 595.0,
            pdc = 602.0,
            onh = 608.0,
            onl = 596.0,
            orh15 = 605.0,
            orl15 = 598.0,
            orMid = 601.5,
            ibh60 = null,
            ibl60 = null,
            unfilledGapZones = emptyList()
        )
        val sm = ShortDteSetupStateMachine(
            config = ShortDtePresetCatalog.CONFIG9_TIER13.layer2,
            signalEngine = engine
        )

        // Phase 1 breakdown bar on d1 arms pending PUT_SETUP_B
        val breakBar = ClosedBarContext(
            symbol = "SPY",
            barTimestampEpochSeconds = t1000d1,
            isClosedBar = true,
            open5m = 598.20,
            high5m = 598.30,
            low5m = 597.00,
            close5m = 597.40,
            volume5m = 1500.0,
            prevOpen5m = 598.40,
            prevHigh5m = 598.50,
            prevLow5m = 597.80,
            prevClose5m = 598.10,
            rvol5m = 1.40,
            intradayVwap = 601.00,
            vwapPlus1 = 603.0,
            vwapMinus1 = 599.0,
            vwapPlus2 = 605.0,
            vwapMinus2 = 594.0,
            liquidity = liqD1,
            pairedSpot = 510.0,
            pairedVwap = 512.0,
            vixClose = 19.5,
            vixVwap = 18.8,
            vixRising2Bars = true
        )
        assertTrue(sm.evaluateBar(breakBar).isEmpty())
        assertEquals(d1, sm.activeSessionDateEt)
        assertEquals(t1000d1, sm.lastEvaluatedBarTimestampEpochSeconds)

        // Duplicate / older timestamp on same day is skipped
        assertTrue(sm.evaluateBar(breakBar.copy(rvol5m = 2.0)).isEmpty())
        assertTrue(sm.evaluateBar(breakBar.copy(barTimestampEpochSeconds = t1000d1 - 300L)).isEmpty())

        // Roll over to d2 -> pending breakdown from d1 MUST be cleared so retest bar on d2 does NOT fire PUT_SETUP_B
        val retestBarD2 = breakBar.copy(
            barTimestampEpochSeconds = t1000d2,
            open5m = 597.60,
            high5m = 597.95,
            low5m = 596.80,
            close5m = 597.00,
            prevOpen5m = 598.20,
            prevClose5m = 597.40,
            liquidity = liqD1.copy(asOfEpochSeconds = t1000d2, sessionDate = "2026-06-04")
        )
        assertTrue(sm.evaluateBar(retestBarD2).none { it.setupType == SetupType.PUT_SETUP_B })
        assertEquals(d2, sm.activeSessionDateEt)
        assertEquals(t1000d2, sm.lastEvaluatedBarTimestampEpochSeconds)
    }
}
