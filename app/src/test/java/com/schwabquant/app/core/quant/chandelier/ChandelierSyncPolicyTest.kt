package com.schwabquant.app.core.quant.chandelier

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChandelierSyncPolicyTest {

    @Test
    fun `hysteresis suppresses delta below 0_10x ATR and syncs at exact 0_10x ATR boundary including IEEE 754 representation`() {
        val atr = 2.0 // threshold = 0.20

        // 0.099 * ATR = 0.198 -> MUST NOT sync
        val below = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 100.198,
            atr = atr,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(below.shouldSync)
        assertEquals(100.0, below.syncedStop!!, 1e-9)

        // Exact 0.10 * ATR = 0.20 with binary64 subtraction drift (100.30 - 100.10 = 0.19999999999998863) -> MUST sync
        val exactIeee = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.10,
            candidateActiveStop = 100.30,
            atr = atr,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertTrue(exactIeee.shouldSync)
        assertEquals(100.30, exactIeee.syncedStop!!, 1e-9)

        // SHORT exact 0.10 * ATR downward ratchet -> MUST sync
        val shortSync = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.30,
            candidateActiveStop = 100.10,
            atr = atr,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.SHORT
        )
        assertTrue(shortSync.shouldSync)
        assertEquals(100.10, shortSync.syncedStop!!, 1e-9)
    }

    @Test
    fun `immediate sync on null baseline or transition to CHANDELIER_ACTIVE and strict monotonicity enforcement`() {
        // Initial baseline sync works even before ATR is ready
        val initial = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = null,
            candidateActiveStop = 95.0,
            atr = null,
            atrReady = false,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertTrue(initial.shouldSync)
        assertEquals(95.0, initial.syncedStop!!, 1e-9)

        // Transition to CHANDELIER_ACTIVE syncs immediately even below 0.10 * ATR
        val transition = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 95.0,
            candidateActiveStop = 95.05,
            atr = 5.0,
            atrReady = true,
            phaseTransitionedToActive = true,
            side = PositionSide.LONG
        )
        assertTrue(transition.shouldSync)
        assertEquals(95.05, transition.syncedStop!!, 1e-9)

        // LONG non-monotonic retreat blocked
        val longRetreat = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 99.0,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(longRetreat.shouldSync)
        assertEquals(100.0, longRetreat.syncedStop!!, 1e-9)

        // SHORT non-monotonic retreat blocked
        val shortRetreat = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 101.0,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.SHORT
        )
        assertFalse(shortRetreat.shouldSync)
        assertEquals(100.0, shortRetreat.syncedStop!!, 1e-9)
    }

    @Test
    fun `rejects non-finite stops, non-positive stops, and unready or zero ATR`() {
        val nanCandidate = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = Double.NaN,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(nanCandidate.shouldSync)
        assertEquals(100.0, nanCandidate.syncedStop!!, 1e-9)

        val infCandidate = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = null,
            candidateActiveStop = Double.POSITIVE_INFINITY,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(infCandidate.shouldSync)
        assertNull(infCandidate.syncedStop)

        val unreadyAtr = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 105.0,
            atr = null,
            atrReady = false,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(unreadyAtr.shouldSync)
        assertEquals(100.0, unreadyAtr.syncedStop!!, 1e-9)

        val zeroAtr = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 105.0,
            atr = 0.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(zeroAtr.shouldSync)
        assertEquals(100.0, zeroAtr.syncedStop!!, 1e-9)

        val zeroCandidate = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = 0.0,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(zeroCandidate.shouldSync)
        assertEquals(100.0, zeroCandidate.syncedStop!!, 1e-9)

        val negativeCandidate = ChandelierSyncPolicy.evaluateStopSync(
            previousSyncedStop = 100.0,
            candidateActiveStop = -5.0,
            atr = 2.0,
            atrReady = true,
            phaseTransitionedToActive = false,
            side = PositionSide.LONG
        )
        assertFalse(negativeCandidate.shouldSync)
        assertEquals(100.0, negativeCandidate.syncedStop!!, 1e-9)
    }
}
