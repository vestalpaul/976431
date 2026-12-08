package com.schwabquant.app.core.quant.chandelier

import kotlin.math.abs

/**
 * Deterministic result of evaluating whether a ratcheted Chandelier active stop
 * should be synchronized to the Sentinel rule's persisted `triggerPrice`.
 */
data class ChandelierSyncDecision(
    val shouldSync: Boolean,
    val syncedStop: Double?,
    val reason: String
)

/**
 * Pure-JVM hysteresis policy gating Sentinel `triggerPrice` updates to `0.10 * ATR`
 * while preserving immediate sync on initial baseline or `INITIAL_STRUCTURAL -> CHANDELIER_ACTIVE`
 * handoff and enforcing strict directional monotonicity.
 */
object ChandelierSyncPolicy {

    const val DEFAULT_MODIFY_THRESHOLD_ATR_MULTIPLE = 0.10
    private const val EPSILON_SCALE = 1e-9

    fun evaluateStopSync(
        previousSyncedStop: Double?,
        candidateActiveStop: Double,
        atr: Double?,
        atrReady: Boolean,
        phaseTransitionedToActive: Boolean,
        side: PositionSide,
        modifyThresholdAtrMultiple: Double = DEFAULT_MODIFY_THRESHOLD_ATR_MULTIPLE
    ): ChandelierSyncDecision {
        val validPrev = previousSyncedStop?.takeIf { it.isFinite() && it > 0.0 }

        if (!candidateActiveStop.isFinite() || candidateActiveStop <= 0.0) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = validPrev,
                reason = "Rejected non-finite or non-positive candidateActiveStop ($candidateActiveStop)."
            )
        }

        if (!modifyThresholdAtrMultiple.isFinite() || modifyThresholdAtrMultiple < 0.0) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = validPrev,
                reason = "Rejected invalid modifyThresholdAtrMultiple ($modifyThresholdAtrMultiple)."
            )
        }

        if (previousSyncedStop == null) {
            return ChandelierSyncDecision(
                shouldSync = true,
                syncedStop = candidateActiveStop,
                reason = "Initial trigger sync established at $candidateActiveStop."
            )
        }

        if (!previousSyncedStop.isFinite() || previousSyncedStop <= 0.0) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = null,
                reason = "Rejected invalid previousSyncedStop ($previousSyncedStop)."
            )
        }

        val violatesMonotonicity = when (side) {
            PositionSide.LONG -> candidateActiveStop < previousSyncedStop
            PositionSide.SHORT -> candidateActiveStop > previousSyncedStop
        }
        if (violatesMonotonicity) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = previousSyncedStop,
                reason = "Blocked non-monotonic stop ($candidateActiveStop vs $previousSyncedStop for $side)."
            )
        }

        if (phaseTransitionedToActive) {
            return ChandelierSyncDecision(
                shouldSync = true,
                syncedStop = candidateActiveStop,
                reason = "Immediate sync on transition to CHANDELIER_ACTIVE ($candidateActiveStop)."
            )
        }

        if (candidateActiveStop == previousSyncedStop) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = previousSyncedStop,
                reason = "Stop unchanged at $previousSyncedStop."
            )
        }

        if (!atrReady || atr == null || !atr.isFinite() || atr <= 0.0) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = previousSyncedStop,
                reason = "ATR not ready or invalid ($atr) — holding previous synced stop $previousSyncedStop."
            )
        }

        val delta = abs(candidateActiveStop - previousSyncedStop)
        val threshold = modifyThresholdAtrMultiple * atr
        if (!delta.isFinite() || !threshold.isFinite()) {
            return ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = previousSyncedStop,
                reason = "Non-finite delta/threshold during hysteresis check."
            )
        }

        val eps = EPSILON_SCALE * maxOf(1.0, threshold)
        return if ((delta + eps) >= threshold) {
            ChandelierSyncDecision(
                shouldSync = true,
                syncedStop = candidateActiveStop,
                reason = "Delta $delta >= threshold $threshold (${modifyThresholdAtrMultiple}x ATR $atr)."
            )
        } else {
            ChandelierSyncDecision(
                shouldSync = false,
                syncedStop = previousSyncedStop,
                reason = "Suppressed below hysteresis: delta $delta < threshold $threshold."
            )
        }
    }
}
