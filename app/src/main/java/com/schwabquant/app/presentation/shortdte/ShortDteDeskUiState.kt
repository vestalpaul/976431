package com.schwabquant.app.presentation.shortdte

import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.RunnerLockOrder
import com.schwabquant.app.core.quant.shortdte.ScaleAction
import com.schwabquant.app.core.quant.shortdte.ShortDteCycleEvaluation
import com.schwabquant.app.core.quant.shortdte.ShortDteIvRankResolver
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.StopDecision
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainImportReport
import com.schwabquant.app.core.quant.shortdte.backtest.ImportedChainSymbolCoverage
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestChainMode
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestComparisonResult
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestProgress
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGuideCategory
import com.schwabquant.app.core.security.ShortDteLiveExecutionLease
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.service.PendingShortDteEscalation
import com.schwabquant.app.service.ShortDteArmingStatus

enum class ShortDteDeskTab(val label: String) {
    LIVE_DESK("Live Desk"),
    RUNNERS_AND_RISK("Runners & Risk"),
    CONFIG_LAB("Config & JSON Lab"),
    BACKTEST("Backtest"),
    GUIDE("Guide")
}

data class ShortDteGuideUiState(
    val searchQuery: String = "",
    val selectedCategory: ShortDteGuideCategory = ShortDteGuideCategory.ALL,
    val focusedEntryId: String? = null
)

data class ShortDteBacktestUiState(
    val window: ShortDteBacktestWindow = ShortDteBacktestWindow.SESSIONS_60,
    val chainMode: ShortDteBacktestChainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
    val compareVsConfig9: Boolean = true,
    val forceRefreshBars: Boolean = false,
    val isRunning: Boolean = false,
    val isImportingChains: Boolean = false,
    val progress: ShortDteBacktestProgress? = null,
    val importedCoverage: List<ImportedChainSymbolCoverage> = emptyList(),
    val lastImportReport: HistoricalChainImportReport? = null,
    val result: ShortDteBacktestComparisonResult? = null,
    val evaluatedUsingUnsavedGuidedForm: Boolean = false,
    val errorMessage: String? = null
)

data class ShortDteEvaluatedSnapshot(
    val symbol: String,
    val executionSymbol: String,
    val evaluatedMode: ExecutionMode,
    val evaluation: ShortDteCycleEvaluation,
    val primaryCandlesOrigin: MarketDataOrigin,
    val optionChainOrigin: MarketDataOrigin,
    val pairedCandlesOrigin: MarketDataOrigin? = null,
    val vixCandlesOrigin: MarketDataOrigin? = null,
    val tickCandlesOrigin: MarketDataOrigin? = null,
    val spotPrice: Double,
    val latestRvol5m: Double? = null,
    val latestTickClose: Double? = null,
    val ivRankSource: String = ShortDteIvRankResolver.SOURCE_UNAVAILABLE,
    val evaluatedAtEpochMs: Long
) {
    val isAllLiveOrigin: Boolean
        get() = primaryCandlesOrigin == MarketDataOrigin.LIVE &&
            optionChainOrigin == MarketDataOrigin.LIVE &&
            (pairedCandlesOrigin == null || pairedCandlesOrigin == MarketDataOrigin.LIVE) &&
            (vixCandlesOrigin == null || vixCandlesOrigin == MarketDataOrigin.LIVE) &&
            (tickCandlesOrigin == null || tickCandlesOrigin == MarketDataOrigin.LIVE)
}

data class ShortDteTrackedPositionUi(
    val position: OpenShortDtePosition,
    val latestMarkMid: Double? = null,
    val latestBid: Double? = null,
    val stopDecision: StopDecision? = null,
    val scaleAction: ScaleAction? = null,
    val runnerLockOrder: RunnerLockOrder? = null,
    val flattenDraft: OrderDraft? = null,
    val scaleOutDraft: OrderDraft? = null,
    val runnerLockDraft: OrderDraft? = null
)

data class ShortDteSessionRiskUi(
    val sessionDateEt: String = "",
    val startOfDayEquity: Double = 50_000.0,
    val dailyRealizedPnlUsd: Double = 0.0,
    val consecutiveFullStops: Int = 0,
    val maxConsecutiveStops: Int = 2,
    val callFullStopsToday: Int = 0,
    val maxCallStopsPerDay: Int = 2,
    val dailyDrawdownLimitUsd: Double = -750.0,
    val isPutHalted: Boolean = false,
    val isCallHalted: Boolean = false,
    val haltReason: String? = null
)

data class ShortDteDeskUiState(
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val selectedTab: ShortDteDeskTab = ShortDteDeskTab.LIVE_DESK,
    val profiles: List<ShortDteStrategyProfile> = ShortDtePresetCatalog.defaultSeededProfiles(),
    val activeProfile: ShortDteStrategyProfile = ShortDtePresetCatalog.defaultSeededProfiles().first(),
    val selectedSymbol: String = "SPY",
    val isEvaluating: Boolean = false,
    val snapshot: ShortDteEvaluatedSnapshot? = null,
    val stagingBlockedReason: String? = null,
    val openPositions: List<ShortDteTrackedPositionUi> = emptyList(),
    val sessionRisk: ShortDteSessionRiskUi = ShortDteSessionRiskUi(),
    val guidedForm: ShortDteGuidedFormState = ShortDteGuidedFormState.fromConfig(
        ShortDtePresetCatalog.CONFIG9_TIER13
    ),
    val rawJsonText: String = "",
    val customProfileNameInput: String = "",
    val validationErrors: List<String> = emptyList(),
    val statusMessage: String? = null,
    val errorMessage: String? = null,
    val armingStatus: ShortDteArmingStatus = ShortDteArmingStatus.DISARMED,
    val activeLiveLease: ShortDteLiveExecutionLease? = null,
    val lastLeaseRevokeReason: String? = null,
    val pendingEscalations: List<PendingShortDteEscalation> = emptyList(),
    val pendingEntryCount: Int = 0,
    val showLiveArmRiskDialog: Boolean = false,
    val lastDaemonCycleSummary: String? = null,
    val resolvedSizingEquity: Double? = ShortDtePresetCatalog.CONFIG9_TIER13.accountEquity,
    val availableOptionBuyingPowerUsd: Double? = null,
    val ivRankSource: String = ShortDteIvRankResolver.SOURCE_UNAVAILABLE,
    val daysUntilLatestCatalyst: Long? = null,
    val isCatalystCalendarStale: Boolean = false,
    val backtest: ShortDteBacktestUiState = ShortDteBacktestUiState(),
    val guide: ShortDteGuideUiState = ShortDteGuideUiState()
)
