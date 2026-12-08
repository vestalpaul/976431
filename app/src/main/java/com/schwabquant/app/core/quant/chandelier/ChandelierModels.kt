package com.schwabquant.app.core.quant.chandelier

import kotlinx.serialization.Serializable

/** Directional exposure of the position protected by the Chandelier Exit. */
@Serializable
enum class PositionSide {
    LONG,
    SHORT
}

/** Source price series used to track the favorable trade-anchored excursion extreme. */
@Serializable
enum class ChandelierAnchorMode {
    HIGHEST_CLOSE,
    HIGHEST_HIGH
}

/** Evaluation cadence for breach detection against the prior bar's committed stop. */
@Serializable
enum class ChandelierTriggerMode {
    BAR_CLOSE,
    INTRABAR_TICK
}

/** Lifecycle phase of the hybrid structural-to-chandelier trailing stop. */
@Serializable
enum class ChandelierPhase {
    INITIAL_STRUCTURAL,
    CHANDELIER_ACTIVE,
    TRIGGERED
}

/** Specific exit trigger classification emitted on breach or non-trigger evaluation. */
@Serializable
enum class ChandelierTriggerReason {
    NONE,
    GAP_OPEN,
    BAR_CLOSE_BREACH,
    INTRABAR_BREACH
}

/** Persistence policy for extension-guard multiplier compression. */
@Serializable
enum class ExtensionGuardMode {
    TRANSIENT,
    LATCHED
}

/**
 * Dynamic ATR multiplier tier activated once favorable excursion reaches [minPeakR].
 */
@Serializable
data class ChandelierKTier(
    val minPeakR: Double,
    val kMultiplier: Double
) {
    init {
        require(minPeakR.isFinite() && minPeakR >= 0.0) {
            "minPeakR must be finite and >= 0.0, got $minPeakR"
        }
        require(kMultiplier.isFinite() && kMultiplier > 0.0) {
            "kMultiplier must be finite and > 0.0, got $kMultiplier"
        }
    }
}

/**
 * Immutable configuration for [ChandelierExitEngine].
 */
@Serializable
data class ChandelierConfig(
    val side: PositionSide,
    val atrPeriod: Int = DEFAULT_SWING_ATR_PERIOD,
    val anchorMode: ChandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
    val triggerMode: ChandelierTriggerMode = ChandelierTriggerMode.BAR_CLOSE,
    val activationR: Double = 0.0,
    val kTiers: List<ChandelierKTier> = DEFAULT_SWING_K_TIERS,
    val extensionGuardEnabled: Boolean = false,
    val extensionGuardMode: ExtensionGuardMode = ExtensionGuardMode.TRANSIENT,
    val extensionEmaPeriod: Int = 20,
    val extensionAtrMultiple: Double = 3.0,
    val extensionKFloor: Double = 1.0,
    val applyRule612TickRounding: Boolean = true
) {
    init {
        require(atrPeriod >= 1) { "atrPeriod must be >= 1, got $atrPeriod" }
        require(activationR.isFinite() && activationR >= 0.0) {
            "activationR must be finite and >= 0.0, got $activationR"
        }
        require(kTiers.isNotEmpty()) { "kTiers must not be empty" }
        require(kTiers.first().minPeakR == 0.0) {
            "First kTier must start at minPeakR == 0.0, got ${kTiers.first().minPeakR}"
        }
        for (i in kTiers.indices) {
            val tier = kTiers[i]
            require(tier.minPeakR.isFinite()) { "kTiers[$i].minPeakR must be finite" }
            require(tier.kMultiplier.isFinite() && tier.kMultiplier > 0.0) {
                "kTiers[$i].kMultiplier must be finite and > 0.0"
            }
            if (i > 0) {
                val prev = kTiers[i - 1]
                require(tier.minPeakR > prev.minPeakR) {
                    "kTiers must have strictly ascending minPeakR at index $i: ${prev.minPeakR} -> ${tier.minPeakR}"
                }
                require(tier.kMultiplier <= prev.kMultiplier) {
                    "kTiers must have non-increasing kMultiplier at index $i: ${prev.kMultiplier} -> ${tier.kMultiplier}"
                }
            }
        }
        require(extensionEmaPeriod >= 1) {
            "extensionEmaPeriod must be >= 1, got $extensionEmaPeriod"
        }
        require(extensionAtrMultiple.isFinite() && extensionAtrMultiple > 0.0) {
            "extensionAtrMultiple must be finite and > 0.0, got $extensionAtrMultiple"
        }
        require(extensionKFloor.isFinite() && extensionKFloor > 0.0) {
            "extensionKFloor must be finite and > 0.0, got $extensionKFloor"
        }
    }

    companion object {
        const val DEFAULT_SWING_ATR_PERIOD = 22
        const val DEFAULT_INTRADAY_ATR_PERIOD = 14

        val DEFAULT_SWING_K_TIERS: List<ChandelierKTier> = listOf(
            ChandelierKTier(0.0, 3.0),
            ChandelierKTier(2.0, 2.0),
            ChandelierKTier(3.0, 1.5)
        )

        val DEFAULT_INTRADAY_K_TIERS: List<ChandelierKTier> = listOf(
            ChandelierKTier(0.0, 2.0),
            ChandelierKTier(2.0, 1.5),
            ChandelierKTier(3.0, 1.0)
        )
    }
}

/**
 * OHLC bar input evaluated by [ChandelierExitEngine].
 */
data class ChandelierBar(
    val epochSeconds: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val isSettled: Boolean = true,
    val isEntryBar: Boolean = false
)

/**
 * Pre-entry Wilder ATR & EMA warmup snapshot produced by [ChandelierExitEngine.warmUpAtr].
 *
 * When fewer than `atrPeriod` settled bars were observed, [atrReady] is `false` and [atr] is
 * [Double.NaN] (never substituted with `0.0`).
 */
data class WarmedAtrSeed(
    val atr: Double,
    val atrReady: Boolean,
    val prevClose: Double?,
    val trWarmupCount: Int,
    val trWarmupSum: Double,
    val emaRef: Double?
)

/**
 * Immutable state carried across [ChandelierExitEngine.step] invocations.
 */
data class ChandelierState(
    val config: ChandelierConfig,
    val entryPrice: Double,
    val initialStop: Double,
    val riskUnitR: Double,
    val entryEpochSeconds: Long,
    val atr: Double?,
    val atrReady: Boolean,
    val trWarmupCount: Int,
    val trWarmupSum: Double,
    val prevSettledClose: Double?,
    val emaRef: Double?,
    val anchorExtreme: Double,
    val peakR: Double,
    val activeK: Double,
    val latchedKCap: Double? = null,
    val rawCandidateStop: Double?,
    val activeStop: Double,
    val phase: ChandelierPhase,
    val barsProcessed: Int
)

/**
 * Evaluation output for a single bar processed by [ChandelierExitEngine.step].
 *
 * [stopDistancePct] is the directional distance from the bar reference price (`bar.open` on
 * [ChandelierTriggerReason.GAP_OPEN], `bar.close` otherwise) to the stop (`activeStopEvaluated`
 * when triggered or provisional; committed `nextState.activeStop` on settled non-triggered bars),
 * expressed as a finite percentage of the reference price (positive when safe, negative when
 * breached).
 */
data class ChandelierEvent(
    val triggered: Boolean,
    val isProvisionalSignal: Boolean,
    val triggerReason: ChandelierTriggerReason,
    val fillPrice: Double?,
    val slippage: Double?,
    val activeStopEvaluated: Double,
    val stopDistancePct: Double?
)

/**
 * Deterministic transition tuple returned by [ChandelierExitEngine.step].
 */
data class ChandelierStepResult(
    val nextState: ChandelierState,
    val event: ChandelierEvent
)
