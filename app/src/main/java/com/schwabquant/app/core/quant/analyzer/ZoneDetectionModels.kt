package com.schwabquant.app.core.quant.analyzer

/**
 * Self-contained daily/session OHLCV bar input for Phase 1 support/resistance zone detection.
 */
data class ZoneBarInput(
    val isoDate: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
)

/**
 * Classification of recent 2-month (42-session) polarity flips on a price band.
 */
enum class BandPolarityFlipType {
    NONE,
    FORMER_SUPPORT,
    FORMER_RESISTANCE,
    RECLAIM_IN_PROGRESS
}

/**
 * Polarity flip metadata attached to a [PriceBandZone] when price breaks and/or reclaims the band
 * within the last 42 trading sessions.
 */
data class BandPolarityFlip(
    val type: BandPolarityFlipType,
    val eventDate: String,
    val eventClose: Double,
    val reclaimThreshold: Double?,
    val summary: String
) {
    companion object {
        val NONE = BandPolarityFlip(
            type = BandPolarityFlipType.NONE,
            eventDate = "",
            eventClose = 0.0,
            reclaimThreshold = null,
            summary = ""
        )
    }
}

/**
 * Converging lower-high / higher-low range squeeze state (active wedge or <= 20-session post-breakout).
 */
data class NarrowingRangeSqueeze(
    val isActive: Boolean,
    val startDate: String,
    val upperStart: Double,
    val upperNow: Double,
    val lowerStart: Double,
    val lowerNow: Double,
    val contractionRatio: Double,
    val breakoutDirection: String?,
    val sessionsSinceBreakout: Int,
    val squeezeMidPrice: Double
)

/**
 * Clustered horizontal support/resistance band with touch attribution, polarity flip, and squeeze flag.
 *
 * @property distancePctFromClose Signed percentage distance of [midpoint] relative to the active
 *   reference spot (`liveSpotPrice` when supplied and valid, otherwise settled `currentClose`):
 *   `+` indicates the band midpoint is above the reference spot, `-` indicates below, and
 *   non-finite or near-zero (`abs < 1e-9`) values are normalized to `0.0`.
 * @property isAbovePrice Settled-close classification (`highPrice >= currentClose`) anchored strictly
 *   to the prior settled daily close so Resistance/Support bucketing and 42-session polarity flips
 *   never prematurely flip before 4:00 PM ET.
 */
data class PriceBandZone(
    val id: String,
    val lowPrice: Double,
    val highPrice: Double,
    val midpoint: Double,
    val highTouchCount: Int,
    val lowTouchCount: Int,
    val totalTouches: Int,
    val firstTouchDate: String,
    val lastTouchDate: String,
    val distancePctFromClose: Double,
    val isAbovePrice: Boolean,
    val polarityFlip: BandPolarityFlip,
    val isSqueezeBand: Boolean
)

/**
 * Output bundle containing up to 3 nearest resistance/support bands plus any active squeeze band.
 */
data class ZoneDetectionResult(
    val resistanceBands: List<PriceBandZone>,
    val supportBands: List<PriceBandZone>,
    val squeeze: NarrowingRangeSqueeze?,
    val squeezeBand: PriceBandZone?
)
