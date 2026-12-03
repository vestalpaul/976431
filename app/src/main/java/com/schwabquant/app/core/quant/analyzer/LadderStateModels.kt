package com.schwabquant.app.core.quant.analyzer

/**
 * Daily (or final provisional intraday) OHLCV input bar for the deterministic ladder engine.
 */
data class LadderBarInput(
    val isoDate: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long,
    val isProvisionalIntraday: Boolean = false
)

enum class SellingAbatementState {
    MAKING_NEW_LOWS,
    ONE_CLOSE_NO_NEW_LOW,
    ABATED_2_PLUS_CLOSES
}

enum class ExtendedTier {
    EXTENDED,
    MEANINGFULLY_STRETCHED,
    SIGNIFICANTLY_EXTENDED
}

enum class ActiveLadderType {
    NONE,
    BOTTOM,
    TOP
}

enum class ReminderAlertSeverity {
    ACTIONABLE_BULLISH,
    ACTIONABLE_CAUTION,
    ACTIONABLE_BEARISH
}

data class LadderStepCheck(
    val stepNumber: Int,
    val label: String,
    val met: Boolean,
    val thresholdPrice: Double?,
    val intradayConflict: Boolean,
    val detail: String
)

data class SelloffGuardState(
    val isActive: Boolean,
    val rsi14: Double,
    val sessionsRsiAtOrBelow30: Int,
    val sellingState: SellingAbatementState,
    val intradayRangePct: Double,
    val fallingFast: Boolean,
    val fallingFastLabel: String?,
    val fiveDayMovePct: Double,
    val usualWeeklyMovePct: Double,
    val oversoldRecoveryActive: Boolean,
    val momentumTurnActive: Boolean,
    val momentumTurnBelow20Dma: Boolean
)

data class ExtendedRunState(
    val isActive: Boolean,
    val tier: ExtendedTier,
    val rsi14: Double,
    val consecutiveRsi70Sessions: Int,
    val pctAbove50Dma: Double,
    val pctOff20DayHigh: Double
)

data class BottomLadderState(
    val isActive: Boolean,
    val startBarIndex: Int,
    val pullbackLow: Double,
    val pullbackLowDate: String,
    val priorPeak: Double,
    val stepsCompleted: Int,
    val steps: List<LadderStepCheck>,
    val wrongIfPrice: Double,
    val completedHoldCloses: Int
)

data class TopLadderState(
    val isActive: Boolean,
    val startBarIndex: Int,
    val runPeak: Double,
    val runPeakDate: String,
    val isBlowOff: Boolean,
    val stepsCompleted: Int,
    val steps: List<LadderStepCheck>
)

data class PatternBreakSignal(
    val code: String,
    val direction: String,
    val date: String,
    val message: String
)

data class AnchoredVwapPoint(
    val anchorType: String,
    val anchorDate: String,
    val vwapPrice: Double,
    val distancePct: Double
)

data class ReminderAlert(
    val title: String,
    val summary: String,
    val severity: ReminderAlertSeverity
)

data class MonthlyMoveProfile(
    val normalMonthPct: Double,
    val worstMonthPct: Double,
    val sixMonthReturnPct: Double?,
    val sixMonthStartDate: String?
)

data class PositionInvalidationMetrics(
    val shares: Double,
    val avgCost: Double,
    val currentPnlPct: Double,
    val pullbackLowPrice: Double,
    val lossAtPullbackLowDollars: Double,
    val lossAtPullbackLowPct: Double
)

data class DailyRawIndicatorRow(
    val isoDate: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long,
    val ema8: Double?,
    val sma10: Double?,
    val sma20: Double?,
    val sma50: Double?,
    val sma200: Double?,
    val rsi14: Double?,
    val macdLine: Double?,
    val macdSignal: Double?,
    val macdHistogram: Double?,
    val volSma20: Double?
)

data class LadderAnalysisOutput(
    val activeLadder: ActiveLadderType,
    val bottomLadder: BottomLadderState?,
    val topLadder: TopLadderState?,
    val selloffGuard: SelloffGuardState?,
    val extendedRun: ExtendedRunState?,
    val patternBreaks: List<PatternBreakSignal>,
    val anchoredVwaps: List<AnchoredVwapPoint>,
    val reminderAlert: ReminderAlert?,
    val monthlyProfile: MonthlyMoveProfile,
    val rawRows: List<DailyRawIndicatorRow>,
    val latestIndicators: DailyRawIndicatorRow?,
    val structuralInvalidationLow: Double? = null,
    val structuralInvalidationDate: String? = null
)
