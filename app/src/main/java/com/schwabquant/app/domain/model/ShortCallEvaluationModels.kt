package com.schwabquant.app.domain.model

import java.time.LocalDate

enum class ShortCallOperatingMode {
    STANDARD_INCOME,
    RECOVERY_MODE
}

enum class ShortCallDtePreset(
    val label: String,
    val minDte: Int,
    val maxDte: Int
) {
    WEEKLY("7-14d", 7, 14),
    MONTHLY("21-45d", 21, 45),
    EXTENDED("45-60d", 45, 60),
    ALL("7-65d", 7, 65)
}

enum class ShortCallDeltaPreset(
    val label: String,
    val minDelta: Double?,
    val maxDelta: Double?
) {
    AUTO("Auto", null, null),
    RECOVERY("0.10-0.20Δ", 0.10, 0.20),
    STANDARD("0.20-0.35Δ", 0.20, 0.35),
    WIDE("0.10-0.40Δ", 0.10, 0.40)
}

data class ShortCallFilterConfig(
    val dtePreset: ShortCallDtePreset = ShortCallDtePreset.MONTHLY,
    val deltaPreset: ShortCallDeltaPreset = ShortCallDeltaPreset.AUTO,
    val strictBasisSafeOnly: Boolean = false,
    val maxSpreadPct: Double = 15.0,
    val minOpenInterest: Int = 50,
    val minLeapsGapDays: Int = 90,
    val exitAssumption: PmccExitAssumption = PmccExitAssumption.STC_UNWIND
)

data class OptimalShortCallCandidate(
    val occSymbol: String,
    val underlying: String,
    val strike: Double,
    val expirationDate: LocalDate,
    val dte: Int,
    val bid: Double,
    val ask: Double,
    val mid: Double,
    val spreadPct: Double,
    val openInterest: Int,
    val volume: Int,
    val delta: Double,
    val thetaPerDay: Double,
    val iv: Double,
    val extrinsicValue: Double,
    val netDebitBasisAfterCredit: Double,
    val strikeWidth: Double,
    val widthBufferBasis: Double,
    val widthBufferMark: Double,
    val upsideMaxProfitPerShare: Double,
    val netPairDelta: Double,
    val annualizedRocPct: Double,
    val cyclesToRecoverBasis: Int?,
    val isNetCreditRoll: Boolean,
    val netRollCredit: Double?,
    val operatingMode: ShortCallOperatingMode,
    val basisMode: PmccBasisMode,
    val compositeScore: Int,
    val passesAllPmccGates: Boolean,
    val pmccFindings: List<PmccFinding>,
    val exDivAssignmentRisk: Boolean,
    val rationaleTags: List<String>,
    val projectedLeapsExitValueAtShortStrike: Double? = null,
    val projectedLeapsExtrinsicAtShortStrike: Double? = null,
    val unwindBufferAtShortStrike: Double? = null,
    val unwindBufferAtOvershoot: Double? = null,
    val parityWidthBufferBasis: Double = widthBufferBasis
)

data class ShortCallEvaluationResult(
    val leapsLeg: PmccOptionLeg,
    val currentShortLeg: PmccOptionLeg?,
    val closedRollCreditsPerShare: Double,
    val basisMode: PmccBasisMode,
    val effectiveLeapsDebit: Double,
    val operatingMode: ShortCallOperatingMode,
    val minSafeStrikeAtZeroCredit: Double,
    val candidates: List<OptimalShortCallCandidate>,
    val filteredOutCount: Int,
    val recoveryGuidance: String?,
    val exitAssumption: PmccExitAssumption = PmccExitAssumption.STC_UNWIND,
    val minSafeUnwindStrikeAtZeroCredit: Double = minSafeStrikeAtZeroCredit,
    val minSafeParityStrikeAtZeroCredit: Double = minSafeStrikeAtZeroCredit,
    val unwindIvUsed: Double? = null,
    val openShortClosePnlPerShare: Double? = null,
    val postCloseEffectiveDebit: Double = effectiveLeapsDebit
)
