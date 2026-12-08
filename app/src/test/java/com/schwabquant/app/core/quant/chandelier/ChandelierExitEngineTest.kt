package com.schwabquant.app.core.quant.chandelier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChandelierExitEngineTest {

    @Test
    fun `case 1 - Wilder ATR SMA seed, RMA recursion, structural hold before warmup, and warmUpAtr pre-seeding`() {
        val warmupBars = listOf(
            ChandelierBar(epochSeconds = 100L, open = 100.0, high = 102.0, low = 99.0, close = 101.0), // TR = 3.0, EMA = 101.0
            ChandelierBar(epochSeconds = 200L, open = 101.0, high = 104.0, low = 100.0, close = 103.0), // TR = 4.0, EMA = 102.0
            ChandelierBar(epochSeconds = 250L, open = 103.0, high = 120.0, low = 90.0, close = 115.0, isSettled = false), // ignored
            ChandelierBar(epochSeconds = 300L, open = 103.0, high = 105.0, low = 98.0, close = 100.0) // TR = 7.0, EMA = 101.0
        )

        val partialSeed = ChandelierExitEngine.warmUpAtr(warmupBars, atrPeriod = 4, emaPeriod = 3)
        assertFalse(partialSeed.atrReady)
        assertTrue(partialSeed.atr.isNaN())
        assertEquals(3, partialSeed.trWarmupCount)
        assertEquals(14.0, partialSeed.trWarmupSum, 1e-9)
        assertEquals(100.0, partialSeed.prevClose!!, 1e-9)
        assertEquals(101.0, partialSeed.emaRef!!, 1e-9)

        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 4,
            kTiers = listOf(ChandelierKTier(0.0, 3.0)),
            extensionEmaPeriod = 3,
            applyRule612TickRounding = true
        )
        val initialState = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = 100.0,
            initialStop = 94.0,
            entryEpochSeconds = 300L,
            atrSeed = partialSeed
        )
        assertFalse(initialState.atrReady)
        assertNull(initialState.atr)
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, initialState.phase)
        assertEquals(94.0, initialState.activeStop, 1e-9)

        // Bar 4 completes SMA seed: TR4 = 6.0, sum = 20.0, ATR4 = 20.0 / 4 = 5.0
        val bar4 = ChandelierBar(epochSeconds = 400L, open = 100.0, high = 106.0, low = 100.0, close = 104.0)
        val step4 = ChandelierExitEngine.step(initialState, bar4)
        assertFalse(step4.event.triggered)
        assertTrue(step4.nextState.atrReady)
        assertEquals(5.0, step4.nextState.atr!!, 1e-9)
        assertEquals(102.5, step4.nextState.emaRef!!, 1e-9)
        // Candidate = 104 - 3*5 = 89.0 < initialStop 94.0 -> stays INITIAL_STRUCTURAL
        assertEquals(94.0, step4.nextState.activeStop, 1e-9)
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, step4.nextState.phase)

        // Bar 5 applies Wilder RMA recursion: TR5 = 4.0, ATR5 = (3 * 5.0 + 4.0) / 4 = 4.75
        val bar5 = ChandelierBar(epochSeconds = 500L, open = 104.0, high = 107.0, low = 103.0, close = 106.0)
        val step5 = ChandelierExitEngine.step(step4.nextState, bar5)
        assertEquals(4.75, step5.nextState.atr!!, 1e-9)

        // Pre-seeding with 4 settled bars yields ready ATR = 5.0 immediately
        val fullSeed = ChandelierExitEngine.warmUpAtr(warmupBars + bar4, atrPeriod = 4, emaPeriod = 3)
        assertTrue(fullSeed.atrReady)
        assertEquals(5.0, fullSeed.atr, 1e-9)
        assertEquals(104.0, fullSeed.prevClose!!, 1e-9)
        assertEquals(102.5, fullSeed.emaRef!!, 1e-9)

        // Unseeded engine holds INITIAL_STRUCTURAL prior to warmup even during strong rally
        var unseeded = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 94.0, entryEpochSeconds = 50L)
        for (i in 1..3) {
            val res = ChandelierExitEngine.step(
                unseeded,
                ChandelierBar(epochSeconds = 100L + i * 60L, open = 100.0 + i, high = 120.0, low = 100.0, close = 118.0)
            )
            unseeded = res.nextState
            assertFalse(unseeded.atrReady)
            assertNull(unseeded.atr)
            assertEquals(94.0, unseeded.activeStop, 1e-9)
            assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, unseeded.phase)
        }
    }

    @Test
    fun `case 2 - monotonic ratchet under 3x volatility explosion never retreats`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            kTiers = listOf(ChandelierKTier(0.0, 3.0))
        )
        var state = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 94.0, entryEpochSeconds = 100L, atrSeed = seed)

        // Bar 1: TR = 2.0, ATR = 2.0, cand = 102 - 6 = 96.0
        state = ChandelierExitEngine.step(state, ChandelierBar(200L, 100.0, 102.0, 100.0, 102.0)).nextState
        assertEquals(96.0, state.activeStop, 1e-9)

        // Bar 2: TR = 5.0, ATR = (4 + 5)/3 = 3.0, cand = 107 - 9 = 98.0
        state = ChandelierExitEngine.step(state, ChandelierBar(300L, 102.0, 107.0, 102.0, 107.0)).nextState
        assertEquals(3.0, state.atr!!, 1e-9)
        assertEquals(98.0, state.activeStop, 1e-9)

        // Bar 3: 3x volatility explosion (TR = 15.0 -> ATR = (6 + 15)/3 = 7.0), low = 99 > sPrev = 98
        val step3 = ChandelierExitEngine.step(state, ChandelierBar(400L, 107.0, 114.0, 99.0, 106.0))
        assertFalse(step3.event.triggered)
        assertEquals(7.0, step3.nextState.atr!!, 1e-9)
        assertEquals(86.0, step3.nextState.rawCandidateStop!!, 1e-9)
        assertEquals(98.0, step3.nextState.activeStop, 1e-9)
    }

    @Test
    fun `case 3 - lookback roll-off immunity preserves anchor and stop past 2x atrPeriod consolidation`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 5, trWarmupSum = 10.0, emaRef = 100.0)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 5,
            kTiers = listOf(ChandelierKTier(0.0, 3.0))
        )
        var state = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 94.0, entryEpochSeconds = 100L, atrSeed = seed)

        // Bar 1 peaks at close 112: TR = 12, ATR = (8 + 12)/5 = 4.0, stop = 112 - 12 = 100.0
        state = ChandelierExitEngine.step(state, ChandelierBar(200L, 100.0, 112.0, 100.0, 112.0)).nextState
        assertEquals(112.0, state.anchorExtreme, 1e-9)
        assertEquals(100.0, state.activeStop, 1e-9)

        // 12 bars (> 2 * atrPeriod = 10) consolidating sideways in [105, 108]
        for (i in 1..12) {
            val res = ChandelierExitEngine.step(state, ChandelierBar(200L + i * 60L, 106.0, 108.0, 105.0, 106.0))
            assertFalse(res.event.triggered)
            state = res.nextState
        }

        assertEquals(13, state.barsProcessed)
        assertEquals(112.0, state.anchorExtreme, 1e-9)
        assertTrue(state.activeStop >= 100.0)
    }

    @Test
    fun `case 4 - hybrid structural handoff from INITIAL_STRUCTURAL to CHANDELIER_ACTIVE`() {
        val seed = WarmedAtrSeed(atr = 4.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 12.0, emaRef = 100.0)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            kTiers = listOf(ChandelierKTier(0.0, 3.0))
        )
        var state = ChandelierExitEngine.initialize(config, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = 100L, atrSeed = seed)

        // Bar 1: cand = 104 - 12 = 92.0 < 95.0 -> INITIAL_STRUCTURAL
        state = ChandelierExitEngine.step(state, ChandelierBar(200L, 100.0, 104.0, 100.0, 104.0)).nextState
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, state.phase)
        assertEquals(95.0, state.activeStop, 1e-9)
        assertEquals(92.0, state.rawCandidateStop!!, 1e-9)

        // Bar 2: cand = 107 - 12 = 95.0 == initialStop (not strictly >) -> still INITIAL_STRUCTURAL
        state = ChandelierExitEngine.step(state, ChandelierBar(300L, 104.0, 107.0, 103.0, 107.0)).nextState
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, state.phase)
        assertEquals(95.0, state.activeStop, 1e-9)

        // Bar 3: cand = 108 - 12 = 96.0 > 95.0 -> CHANDELIER_ACTIVE
        state = ChandelierExitEngine.step(state, ChandelierBar(400L, 107.0, 108.0, 104.0, 108.0)).nextState
        assertEquals(ChandelierPhase.CHANDELIER_ACTIVE, state.phase)
        assertEquals(96.0, state.activeStop, 1e-9)
    }

    @Test
    fun `case 5 - anchor mode wick immunity vs highest high ratcheting`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val closeCfg = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 3.0))
        )
        val highCfg = closeCfg.copy(anchorMode = ChandelierAnchorMode.HIGHEST_HIGH)

        val wickBar = ChandelierBar(200L, open = 100.0, high = 110.0, low = 100.0, close = 100.0) // +10% upper wick

        val closeState = ChandelierExitEngine.step(
            ChandelierExitEngine.initialize(closeCfg, 100.0, 94.0, 100L, seed),
            wickBar
        ).nextState
        assertEquals(100.0, closeState.anchorExtreme, 1e-9)
        assertEquals(94.0, closeState.activeStop, 1e-9)
        assertEquals(ChandelierPhase.INITIAL_STRUCTURAL, closeState.phase)

        val highState = ChandelierExitEngine.step(
            ChandelierExitEngine.initialize(highCfg, 100.0, 94.0, 100L, seed),
            wickBar
        ).nextState
        assertEquals(110.0, highState.anchorExtreme, 1e-9)
        assertEquals(96.0, highState.activeStop, 1e-9) // 110 - 3 * (14/3) = 96.0
        assertEquals(ChandelierPhase.CHANDELIER_ACTIVE, highState.phase)
    }

    @Test
    fun `case 6 - dynamic R compression retains more profit than static K, and extensionGuard TRANSIENT vs LATCHED`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val dynamicCfg = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            kTiers = ChandelierConfig.DEFAULT_SWING_K_TIERS // 0R->3.0, 2R->2.0, 3R->1.5
        )
        val staticCfg = dynamicCfg.copy(kTiers = listOf(ChandelierKTier(0.0, 3.0)))

        var dynState = ChandelierExitEngine.initialize(dynamicCfg, 100.0, 95.0, 100L, seed) // R = 5.0
        var statState = ChandelierExitEngine.initialize(staticCfg, 100.0, 95.0, 100L, seed)

        // Use steady +2 bars so TR = 2.0 and ATR remains 2.0 throughout:
        val steadyBars = listOf(
            ChandelierBar(200L, 100.0, 102.0, 100.0, 102.0),
            ChandelierBar(300L, 102.0, 104.0, 102.0, 104.0),
            ChandelierBar(400L, 104.0, 106.0, 104.0, 106.0),
            ChandelierBar(500L, 106.0, 108.0, 106.0, 108.0),
            ChandelierBar(600L, 108.0, 110.0, 108.0, 110.0), // 2.0R -> K=2.0 -> stop = 110 - 4 = 106.0 (static 104.0)
            ChandelierBar(700L, 110.0, 112.0, 110.0, 112.0),
            ChandelierBar(800L, 112.0, 114.0, 112.0, 114.0),
            ChandelierBar(900L, 114.0, 115.0, 113.0, 115.0)  // 3.0R -> K=1.5 -> stop = 115 - 3 = 112.0 (static 109.0)
        )
        for (bar in steadyBars) {
            dynState = ChandelierExitEngine.step(dynState, bar).nextState
            statState = ChandelierExitEngine.step(statState, bar).nextState
        }
        assertEquals(3.0, dynState.peakR, 1e-9)
        assertEquals(1.5, dynState.activeK, 1e-9)
        assertEquals(112.0, dynState.activeStop, 1e-9)
        assertEquals(109.0, statState.activeStop, 1e-9)
        assertTrue(dynState.activeStop > statState.activeStop)

        // Extension guard TRANSIENT vs LATCHED
        val extSeed = WarmedAtrSeed(atr = 1.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 3.0, emaRef = 100.0)
        val transientCfg = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            kTiers = listOf(ChandelierKTier(0.0, 3.0)),
            extensionGuardEnabled = true,
            extensionGuardMode = ExtensionGuardMode.TRANSIENT,
            extensionEmaPeriod = 20,
            extensionAtrMultiple = 3.0,
            extensionKFloor = 1.0
        )
        val latchedCfg = transientCfg.copy(extensionGuardMode = ExtensionGuardMode.LATCHED)

        var trState = ChandelierExitEngine.initialize(transientCfg, 100.0, 94.0, 100L, extSeed)
        var laState = ChandelierExitEngine.initialize(latchedCfg, 100.0, 94.0, 100L, extSeed)

        val extBars = listOf(
            ChandelierBar(200L, 100.0, 110.0, 100.0, 110.0), // ATR=4.0, not extended
            ChandelierBar(300L, 110.0, 113.0, 110.0, 113.0), // ATR=11/3, not extended
            ChandelierBar(400L, 113.0, 116.0, 113.0, 116.0)  // ATR=31/9, |116-103.42|=12.58 > 10.33 -> extended!
        )
        for (bar in extBars) {
            trState = ChandelierExitEngine.step(trState, bar).nextState
            laState = ChandelierExitEngine.step(laState, bar).nextState
        }
        assertEquals(1.0, trState.activeK, 1e-9)
        assertNull(trState.latchedKCap)
        assertEquals(112.56, trState.activeStop, 1e-9)

        assertEquals(1.0, laState.activeK, 1e-9)
        assertEquals(1.0, laState.latchedKCap!!, 1e-9)
        assertEquals(112.56, laState.activeStop, 1e-9)

        // Bar 4 widens ATR inside 3*ATR band (mean-reversion cool-down without hitting 112.56)
        val coolBar = ChandelierBar(500L, 114.0, 120.0, 113.0, 114.0)
        trState = ChandelierExitEngine.step(trState, coolBar).nextState
        laState = ChandelierExitEngine.step(laState, coolBar).nextState
        assertEquals(3.0, trState.activeK, 1e-9)
        assertNull(trState.latchedKCap)
        assertEquals(1.0, laState.activeK, 1e-9)
        assertEquals(1.0, laState.latchedKCap!!, 1e-9)

        // Bar 5 makes new high 118 inside 3*ATR band: LATCHED ratchets to 113.59 while TRANSIENT stays at 112.56
        val resumeBar = ChandelierBar(600L, 114.0, 118.0, 114.0, 118.0)
        trState = ChandelierExitEngine.step(trState, resumeBar).nextState
        laState = ChandelierExitEngine.step(laState, resumeBar).nextState
        assertEquals(3.0, trState.activeK, 1e-9)
        assertEquals(112.56, trState.activeStop, 1e-9)
        assertEquals(1.0, laState.activeK, 1e-9)
        assertEquals(113.59, laState.activeStop, 1e-9)
    }

    @Test
    fun `case 7 - short-side mirror symmetry across ratchet, consolidation, handoff, wick immunity, and R compression`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)

        // Mirror of monotonic ratchet + lookback immunity + handoff
        val shortCfg = ChandelierConfig(
            side = PositionSide.SHORT,
            atrPeriod = 3,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 3.0))
        )
        var sState = ChandelierExitEngine.initialize(shortCfg, entryPrice = 100.0, initialStop = 105.0, entryEpochSeconds = 100L, atrSeed = seed)
        // Bar 1: C = 98, TR = 2, ATR = 2, cand = 98 + 6 = 104 < 105 -> CHANDELIER_ACTIVE
        sState = ChandelierExitEngine.step(sState, ChandelierBar(200L, 100.0, 100.0, 98.0, 98.0)).nextState
        assertEquals(ChandelierPhase.CHANDELIER_ACTIVE, sState.phase)
        assertEquals(104.0, sState.activeStop, 1e-9)

        // Bar 2: C = 93, TR = 5, ATR = 3, cand = 93 + 9 = 102.0
        sState = ChandelierExitEngine.step(sState, ChandelierBar(300L, 98.0, 98.0, 93.0, 93.0)).nextState
        assertEquals(102.0, sState.activeStop, 1e-9)

        // Bar 3: 3x volatility explosion (TR = 15 -> ATR = 7, high = 101 < sPrev = 102) -> stop stays 102.0 (never loosens)
        sState = ChandelierExitEngine.step(sState, ChandelierBar(400L, 93.0, 101.0, 86.0, 94.0)).nextState
        assertEquals(102.0, sState.activeStop, 1e-9)

        // 8 bars (> 2 * 3) sideways consolidation preserves anchorExtreme = 93.0 and activeStop <= 102.0
        for (i in 1..8) {
            sState = ChandelierExitEngine.step(sState, ChandelierBar(400L + i * 60L, 94.0, 95.0, 92.5, 94.0)).nextState
        }
        assertEquals(93.0, sState.anchorExtreme, 1e-9)
        assertTrue(sState.activeStop <= 102.0)

        // Mirror of wick immunity: -10% lower wick ignored by HIGHEST_CLOSE, captured by HIGHEST_HIGH (tracks bar.low)
        val lowerWick = ChandelierBar(200L, open = 100.0, high = 100.0, low = 90.0, close = 100.0)
        val closeShort = ChandelierExitEngine.step(
            ChandelierExitEngine.initialize(shortCfg, 100.0, 106.0, 100L, seed),
            lowerWick
        ).nextState
        val lowShort = ChandelierExitEngine.step(
            ChandelierExitEngine.initialize(shortCfg.copy(anchorMode = ChandelierAnchorMode.HIGHEST_HIGH), 100.0, 106.0, 100L, seed),
            lowerWick
        ).nextState
        assertEquals(100.0, closeShort.anchorExtreme, 1e-9)
        assertEquals(106.0, closeShort.activeStop, 1e-9)
        assertEquals(90.0, lowShort.anchorExtreme, 1e-9)
        assertEquals(104.0, lowShort.activeStop, 1e-9) // 90 + 3 * (14/3) = 104.0

        // Mirror of R-compression: dynamic K compresses stop lower than static K=3.0
        val dynShortCfg = shortCfg.copy(kTiers = ChandelierConfig.DEFAULT_SWING_K_TIERS)
        var dynShort = ChandelierExitEngine.initialize(dynShortCfg, 100.0, 105.0, 100L, seed) // R = 5.0
        var statShort = ChandelierExitEngine.initialize(shortCfg, 100.0, 105.0, 100L, seed)
        val dropBars = listOf(
            ChandelierBar(200L, 100.0, 100.0, 98.0, 98.0),
            ChandelierBar(300L, 98.0, 98.0, 96.0, 96.0),
            ChandelierBar(400L, 96.0, 96.0, 94.0, 94.0),
            ChandelierBar(500L, 94.0, 94.0, 92.0, 92.0),
            ChandelierBar(600L, 92.0, 92.0, 90.0, 90.0), // 2R -> K=2.0
            ChandelierBar(700L, 90.0, 90.0, 88.0, 88.0),
            ChandelierBar(800L, 88.0, 88.0, 86.0, 86.0),
            ChandelierBar(900L, 86.0, 87.0, 85.0, 85.0)  // 3R -> K=1.5 -> stop = 85 + 3 = 88.0 vs 91.0
        )
        for (bar in dropBars) {
            dynShort = ChandelierExitEngine.step(dynShort, bar).nextState
            statShort = ChandelierExitEngine.step(statShort, bar).nextState
        }
        assertEquals(88.0, dynShort.activeStop, 1e-9)
        assertEquals(91.0, statShort.activeStop, 1e-9)
        assertTrue(dynShort.activeStop < statShort.activeStop)
    }

    @Test
    fun `case 8 - provisional bar isolation preserves committed state in BAR_CLOSE and INTRABAR_TICK modes`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val barCloseCfg = ChandelierConfig(side = PositionSide.LONG, atrPeriod = 3, triggerMode = ChandelierTriggerMode.BAR_CLOSE)
        val intrabarCfg = barCloseCfg.copy(triggerMode = ChandelierTriggerMode.INTRABAR_TICK)

        val committedCloseState = ChandelierExitEngine.initialize(barCloseCfg, 100.0, 95.0, 100L, seed)
        val committedIntrabarState = ChandelierExitEngine.initialize(intrabarCfg, 100.0, 95.0, 100L, seed)

        val breachingUnsettled = ChandelierBar(epochSeconds = 200L, open = 99.0, high = 100.0, low = 94.0, close = 94.5, isSettled = false)

        val closeRes = ChandelierExitEngine.step(committedCloseState, breachingUnsettled)
        assertEquals(committedCloseState, closeRes.nextState)
        assertFalse(closeRes.event.triggered)
        assertFalse(closeRes.event.isProvisionalSignal)
        assertEquals(ChandelierTriggerReason.NONE, closeRes.event.triggerReason)
        assertNull(closeRes.event.fillPrice)
        assertNull(closeRes.event.slippage)

        val intrabarRes = ChandelierExitEngine.step(committedIntrabarState, breachingUnsettled)
        assertEquals(committedIntrabarState, intrabarRes.nextState)
        assertTrue(intrabarRes.event.triggered)
        assertTrue(intrabarRes.event.isProvisionalSignal)
        assertEquals(ChandelierTriggerReason.INTRABAR_BREACH, intrabarRes.event.triggerReason)
        assertEquals(95.0, intrabarRes.event.fillPrice!!, 1e-9)
        assertEquals(0.0, intrabarRes.event.slippage!!, 1e-9)
        assertEquals(95.0, intrabarRes.event.activeStopEvaluated, 1e-9)

        // Subsequent non-breaching unsettled tick clears provisional signal
        val nonBreachingUnsettled = ChandelierBar(epochSeconds = 200L, open = 99.0, high = 101.0, low = 96.0, close = 100.0, isSettled = false)
        val clearedRes = ChandelierExitEngine.step(intrabarRes.nextState, nonBreachingUnsettled)
        assertEquals(committedIntrabarState, clearedRes.nextState)
        assertFalse(clearedRes.event.triggered)
        assertFalse(clearedRes.event.isProvisionalSignal)
        assertEquals(ChandelierTriggerReason.NONE, clearedRes.event.triggerReason)
    }

    @Test
    fun `case 9 - overnight gap-through fill at open with positive slippage and entry-bar t0 isolation`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val longCfg = ChandelierConfig(side = PositionSide.LONG, atrPeriod = 3, triggerMode = ChandelierTriggerMode.INTRABAR_TICK)
        val initial = ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = 1000L, atrSeed = seed)

        // Entry-bar t0 isolation: unsettled entry bar does NOT trigger or mutate state
        val unsettledEntry = ChandelierBar(epochSeconds = 1000L, open = 94.0, high = 101.0, low = 93.0, close = 94.5, isSettled = false)
        val unsettledEntryRes = ChandelierExitEngine.step(initial, unsettledEntry)
        assertEquals(initial, unsettledEntryRes.nextState)
        assertFalse(unsettledEntryRes.event.triggered)
        assertFalse(unsettledEntryRes.event.isProvisionalSignal)

        // Settled entry bar t0 (even with open & low below initialStop) skips Step A/B and runs Step C
        val settledEntry = ChandelierBar(epochSeconds = 1000L, open = 94.0, high = 101.0, low = 93.0, close = 99.0, isSettled = true, isEntryBar = true)
        val entryRes = ChandelierExitEngine.step(initial, settledEntry)
        assertFalse(entryRes.event.triggered)
        assertEquals(ChandelierTriggerReason.NONE, entryRes.event.triggerReason)
        assertEquals(99.0, entryRes.nextState.prevSettledClose!!, 1e-9)
        assertEquals(1, entryRes.nextState.barsProcessed)
        assertEquals(95.0, entryRes.nextState.activeStop, 1e-9)

        // Explicit isEntryBar = true at later timestamp also isolated
        val explicitEntryFlagBar = ChandelierBar(epochSeconds = 1060L, open = 94.0, high = 100.0, low = 92.0, close = 98.0, isSettled = true, isEntryBar = true)
        val explicitRes = ChandelierExitEngine.step(initial, explicitEntryFlagBar)
        assertFalse(explicitRes.event.triggered)
        assertEquals(ChandelierTriggerReason.NONE, explicitRes.event.triggerReason)

        // Post-entry overnight gap down below sPrev = 95.0 fills at bar.open = 91.25 with slippage = 3.75
        val gapBar = ChandelierBar(epochSeconds = 1120L, open = 91.25, high = 93.0, low = 90.5, close = 92.0, isSettled = true)
        val gapRes = ChandelierExitEngine.step(entryRes.nextState, gapBar)
        assertTrue(gapRes.event.triggered)
        assertFalse(gapRes.event.isProvisionalSignal)
        assertEquals(ChandelierTriggerReason.GAP_OPEN, gapRes.event.triggerReason)
        assertEquals(91.25, gapRes.event.fillPrice!!, 1e-9)
        assertEquals(3.75, gapRes.event.slippage!!, 1e-9)
        assertEquals(95.0, gapRes.event.activeStopEvaluated, 1e-9)
        assertEquals(ChandelierPhase.TRIGGERED, gapRes.nextState.phase)
        assertEquals(95.0, gapRes.nextState.activeStop, 1e-9)

        // Subsequent bars after TRIGGERED remain no-ops
        val postTrigger = ChandelierExitEngine.step(gapRes.nextState, ChandelierBar(1180L, 92.0, 95.0, 91.0, 94.0))
        assertEquals(gapRes.nextState, postTrigger.nextState)
        assertFalse(postTrigger.event.triggered)
        assertEquals(ChandelierTriggerReason.NONE, postTrigger.event.triggerReason)

        // Short-side overnight gap up above sPrev = 105.0 fills at bar.open = 108.40 with slippage = 3.40
        val shortCfg = longCfg.copy(side = PositionSide.SHORT)
        val shortState = ChandelierExitEngine.initialize(shortCfg, entryPrice = 100.0, initialStop = 105.0, entryEpochSeconds = 1000L, atrSeed = seed)
        val shortGapRes = ChandelierExitEngine.step(shortState, ChandelierBar(1120L, 108.40, 109.0, 107.0, 108.0))
        assertTrue(shortGapRes.event.triggered)
        assertEquals(ChandelierTriggerReason.GAP_OPEN, shortGapRes.event.triggerReason)
        assertEquals(108.40, shortGapRes.event.fillPrice!!, 1e-9)
        assertEquals(3.40, shortGapRes.event.slippage!!, 1e-9)
    }

    @Test
    fun `case 10 - zero look-ahead ordering evaluates Step B against S_prev before Step C ratchets S_t`() {
        val seed = WarmedAtrSeed(atr = 2.0, atrReady = true, prevClose = 100.0, trWarmupCount = 3, trWarmupSum = 6.0, emaRef = 100.0)
        val cfg = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 3,
            anchorMode = ChandelierAnchorMode.HIGHEST_HIGH,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            kTiers = listOf(ChandelierKTier(0.0, 2.0))
        )
        var state = ChandelierExitEngine.initialize(cfg, entryPrice = 100.0, initialStop = 94.0, entryEpochSeconds = 100L, atrSeed = seed)

        // Bar 1 sets S_prev = 102 - 2*2 = 98.0
        state = ChandelierExitEngine.step(state, ChandelierBar(200L, 100.0, 102.0, 100.0, 102.0)).nextState
        assertEquals(98.0, state.activeStop, 1e-9)

        // Bar 2 makes high 110 (ratcheting new stop to 110 - 2*5 = 100.0) and closes at 99.5 (below 100.0, above S_prev = 98.0)
        val bar2 = ChandelierBar(300L, 102.0, 110.0, 99.0, 99.5)
        val res2 = ChandelierExitEngine.step(state, bar2)
        assertFalse(res2.event.triggered)
        assertEquals(98.0, res2.event.activeStopEvaluated, 1e-9)
        assertEquals(100.0, res2.nextState.activeStop, 1e-9)

        // Bar 3 opens above 100.0 and closes at 99.0 <= 100.0 -> triggers BAR_CLOSE_BREACH against S_prev = 100.0
        val bar3 = ChandelierBar(400L, 100.5, 101.0, 98.5, 99.0)
        val res3 = ChandelierExitEngine.step(res2.nextState, bar3)
        assertTrue(res3.event.triggered)
        assertEquals(ChandelierTriggerReason.BAR_CLOSE_BREACH, res3.event.triggerReason)
        assertEquals(100.0, res3.event.activeStopEvaluated, 1e-9)
        assertEquals(99.0, res3.event.fillPrice!!, 1e-9)
        assertEquals(1.0, res3.event.slippage!!, 1e-9)

        // Verify INTRABAR_TICK zero look-ahead as well
        var intraState = ChandelierExitEngine.initialize(cfg.copy(triggerMode = ChandelierTriggerMode.INTRABAR_TICK), 100.0, 94.0, 100L, seed)
        intraState = ChandelierExitEngine.step(intraState, ChandelierBar(200L, 100.0, 102.0, 100.0, 102.0)).nextState
        val intraBar2 = ChandelierExitEngine.step(intraState, ChandelierBar(300L, 102.0, 110.0, 99.0, 108.0))
        assertFalse(intraBar2.event.triggered)
        assertEquals(100.0, intraBar2.nextState.activeStop, 1e-9)

        val intraBar3 = ChandelierExitEngine.step(intraBar2.nextState, ChandelierBar(400L, 101.0, 102.0, 99.5, 101.5))
        assertTrue(intraBar3.event.triggered)
        assertEquals(ChandelierTriggerReason.INTRABAR_BREACH, intraBar3.event.triggerReason)
        assertEquals(100.0, intraBar3.event.fillPrice!!, 1e-9)
        assertEquals(0.0, intraBar3.event.slippage!!, 1e-9)
    }

    @Test
    fun `case 11 - input validation, zero-range bars, and SEC Rule 612 rounding`() {
        val longCfg = ChandelierConfig(side = PositionSide.LONG, atrPeriod = 2, kTiers = listOf(ChandelierKTier(0.0, 3.0)))
        val shortCfg = longCfg.copy(side = PositionSide.SHORT)

        // Wrong-side and non-positive/non-finite initialStop & entryPrice
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = 100.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = 101.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(shortCfg, entryPrice = 100.0, initialStop = 100.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(shortCfg, entryPrice = 100.0, initialStop = 99.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = 0.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(longCfg, entryPrice = Double.NaN, initialStop = 95.0, entryEpochSeconds = 1L)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = Double.NEGATIVE_INFINITY, entryEpochSeconds = 1L)
        }

        // Invalid bar OHLC (NaN, <= 0, inverted high/low)
        val validState = ChandelierExitEngine.initialize(longCfg, entryPrice = 100.0, initialStop = 95.0, entryEpochSeconds = 1L)
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.step(validState, ChandelierBar(2L, Double.NaN, 101.0, 99.0, 100.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.step(validState, ChandelierBar(2L, 100.0, 101.0, 0.0, 100.0))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.step(validState, ChandelierBar(2L, 100.0, 99.0, 98.0, 100.0)) // high < close
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierExitEngine.step(validState, ChandelierBar(2L, 100.0, 102.0, 101.0, 100.0)) // low > close
        }

        // Invalid ChandelierConfig
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierConfig(side = PositionSide.LONG, atrPeriod = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierConfig(side = PositionSide.LONG, kTiers = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierConfig(side = PositionSide.LONG, kTiers = listOf(ChandelierKTier(1.0, 3.0)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierConfig(side = PositionSide.LONG, kTiers = listOf(ChandelierKTier(0.0, 2.0), ChandelierKTier(2.0, 3.0)))
        }

        // Zero-range flat bars (O == H == L == C) must produce finite 0.0 ATR and valid finite outputs
        val flatBar1 = ChandelierBar(epochSeconds = 10L, open = 100.0, high = 100.0, low = 100.0, close = 100.0)
        val flatBar2 = ChandelierBar(epochSeconds = 20L, open = 100.0, high = 100.0, low = 100.0, close = 100.0)
        val flatSeed = ChandelierExitEngine.warmUpAtr(listOf(flatBar1, flatBar2), atrPeriod = 2)
        assertTrue(flatSeed.atrReady)
        assertEquals(0.0, flatSeed.atr, 1e-9)

        val flatStep1 = ChandelierExitEngine.step(validState, flatBar1)
        val flatStep2 = ChandelierExitEngine.step(flatStep1.nextState, flatBar2)
        assertTrue(flatStep2.nextState.atrReady)
        assertEquals(0.0, flatStep2.nextState.atr!!, 1e-9)
        assertEquals(100.0, flatStep2.nextState.activeStop, 1e-9)
        assertNotNull(flatStep2.event.stopDistancePct)
        assertTrue(flatStep2.event.stopDistancePct!!.isFinite())

        // SEC Rule 612 rounding at >= $1.00 ($0.01) and < $1.00 ($0.0001)
        assertEquals(12.35, ChandelierTickRounder.roundConservative(12.341, PositionSide.LONG), 1e-9)
        assertEquals(12.34, ChandelierTickRounder.roundConservative(12.349, PositionSide.SHORT), 1e-9)
        assertEquals(10.10, ChandelierTickRounder.roundConservative(10.10, PositionSide.LONG), 1e-9)
        assertEquals(10.10, ChandelierTickRounder.roundConservative(10.10, PositionSide.SHORT), 1e-9)
        assertEquals(1.01, ChandelierTickRounder.roundConservative(1.001, PositionSide.LONG), 1e-9)
        assertEquals(1.00, ChandelierTickRounder.roundConservative(1.009, PositionSide.SHORT), 1e-9)

        assertEquals(0.5433, ChandelierTickRounder.roundConservative(0.54321, PositionSide.LONG), 1e-9)
        assertEquals(0.5432, ChandelierTickRounder.roundConservative(0.54329, PositionSide.SHORT), 1e-9)
        assertEquals(1.0, ChandelierTickRounder.roundConservative(0.99991, PositionSide.LONG), 1e-9)

        assertEquals(10.13, ChandelierTickRounder.roundLimitForCollar(10.123, isBuyToCover = true), 1e-9)
        assertEquals(10.12, ChandelierTickRounder.roundLimitForCollar(10.129, isBuyToCover = false), 1e-9)
        assertEquals(0.4568, ChandelierTickRounder.roundLimitForCollar(0.45671, isBuyToCover = true), 1e-9)
        assertEquals(0.4567, ChandelierTickRounder.roundLimitForCollar(0.45679, isBuyToCover = false), 1e-9)

        assertThrows(IllegalArgumentException::class.java) {
            ChandelierTickRounder.roundConservative(0.0, PositionSide.LONG)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ChandelierTickRounder.roundLimitForCollar(Double.POSITIVE_INFINITY, isBuyToCover = false)
        }
    }
}
