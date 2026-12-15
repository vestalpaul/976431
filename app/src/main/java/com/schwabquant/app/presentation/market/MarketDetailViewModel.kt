package com.schwabquant.app.presentation.market

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.OptimizerDeepAnalysisFormatter
import com.schwabquant.app.core.quant.AssembledSpreadResult
import com.schwabquant.app.core.quant.ChainColumnPreset
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.ChartTimezoneOption
import com.schwabquant.app.core.quant.OptionsChainBoard
import com.schwabquant.app.core.quant.OptionsChainBoardBuilder
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.SelectedChainLeg
import com.schwabquant.app.core.quant.SpreadDraftAssembler
import com.schwabquant.app.core.quant.StrikeWindowFilter
import com.schwabquant.app.core.quant.VolRankCalculator
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.analyzer.StockAnalyzerEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudySet
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnostic
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalOptions
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabQuoteNormalizer
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.data.repository.ThinkScriptExecutionCoordinator
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartStrategyOverlayLine
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketNewsFeedResult
import com.schwabquant.app.domain.model.MarketRegime
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OptimalShortCallSheetState
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OptimizedStrategyCandidate
import com.schwabquant.app.domain.model.OptimizerCapitalPreset
import com.schwabquant.app.domain.model.OptimizerRiskProfile
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.SingleTickerOptimizationReport
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.StockAnalyzerReport
import com.schwabquant.app.domain.model.StrategyOptimizationResult
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.MarketNewsRepository
import com.schwabquant.app.domain.repository.OAuthStatus
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AnalyzeSingleTickerStrategiesUseCase
import com.schwabquant.app.domain.usecase.LoadStockAnalyzerSignalsUseCase
import com.schwabquant.app.domain.usecase.PortfolioAnalyticsEngine
import com.schwabquant.app.presentation.components.PmccFinderContext
import com.schwabquant.app.presentation.components.PmccShortCallFinder
import com.schwabquant.app.presentation.components.PmccStageOutcome
import com.schwabquant.app.presentation.market.chart.ChartLegendSnapshot
import com.schwabquant.app.presentation.market.chart.ChartOverlayToggles
import com.schwabquant.app.presentation.market.chart.ChartRenderPipeline
import com.schwabquant.app.presentation.market.chart.ChartRenderRequest
import com.schwabquant.app.presentation.market.chart.ChartRenderSnapshot
import com.schwabquant.app.presentation.market.chart.ChartThemePayload
import com.schwabquant.app.presentation.market.chart.CrosshairLegendRequest
import com.schwabquant.app.presentation.market.chart.CrosshairTelemetry
import com.schwabquant.app.presentation.market.chart.JsLiveBarUpdate
import com.schwabquant.app.presentation.market.chart.JsPriceLine
import com.schwabquant.app.presentation.market.chart.RsiPaneMode
import com.schwabquant.app.presentation.market.chart.StudyWorkspaceAction
import com.schwabquant.app.presentation.market.chart.StudyWorkspaceManager
import com.schwabquant.app.presentation.market.chart.StudyWorkspaceUiModel
import com.schwabquant.app.presentation.navigation.NavRoutes
import com.schwabquant.app.presentation.theme.AppThemeType
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject

enum class MarketDetailTab(val label: String) {
    CHART("Chart"),
    OPTIONS_CHAIN("Chain"),
    OPTIMIZER("Optimizer"),
    SIGNALS("Signals")
}

typealias MarketDataOrigin = com.schwabquant.app.domain.model.MarketDataOrigin

typealias ChandelierTelemetryUiModel = com.schwabquant.app.presentation.market.chart.ChandelierTelemetryUiModel

data class MarketDetailUiState(
    val symbol: String = "SPY",
    val activeTab: MarketDetailTab = MarketDetailTab.CHART,
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val isLiveMarketData: Boolean = false,
    val chainDataOrigin: MarketDataOrigin = MarketDataOrigin.NONE,
    val chartDataOrigin: MarketDataOrigin = MarketDataOrigin.NONE,
    val signalsDataOrigin: MarketDataOrigin = MarketDataOrigin.NONE,
    val isChartStreamingLive: Boolean = false,
    val isLoadingChart: Boolean = true,
    val isLoadingChain: Boolean = true,
    val isComputingOptimizer: Boolean = false,
    val isLoadingSignals: Boolean = false,
    val spotPrice: Double = 0.0,
    val dayChangeDollar: Double? = null,
    val dayChangePct: Double? = null,
    val volRank52w: Double? = null,
    val sma50: Double? = null,
    val activeRegime: MarketRegime = MarketRegime.CAUTION_ELEVATED_VOL,
    val timeframe: ChartTimeframe = ChartTimeframe.D1,
    val candles: List<ChartCandle> = emptyList(),
    val chartResetCounter: Int = 0,
    val chartThemePayload: ChartThemePayload = ChartRenderPipeline.themePayloadFor(AppThemeType.OLED_NIGHT),
    val overlayToggles: ChartOverlayToggles = ChartOverlayToggles(),
    val chartTimezone: ChartTimezoneOption = ChartTimezoneCatalog.resolveOption(
        ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID
    ),
    val analyzerChartOverlays: AnalyzerChartOverlaysPayload? = null,
    val analyzerOverlayOrigin: MarketDataOrigin = MarketDataOrigin.NONE,
    val analyzerOverlaysJson: String? = null,
    val chartDataJson: String? = null,
    val studiesPayloadJson: String? = null,
    val crosshair: CrosshairTelemetry = CrosshairTelemetry(),
    val chartLegend: ChartLegendSnapshot = ChartLegendSnapshot(
        timestampLabel = null,
        isHovering = false,
        open = null,
        high = null,
        low = null,
        close = null,
        volume = null,
        items = emptyList()
    ),
    val latestLiveBar: ChartCandle? = null,
    val liveBarUpdate: JsLiveBarUpdate? = null,
    val previewStrategyLabel: String? = null,
    val previewStrategyLines: List<ChartStrategyOverlayLine> = emptyList(),
    val baseOverlayPriceLines: List<JsPriceLine> = emptyList(),
    val combinedPriceLines: List<JsPriceLine> = emptyList(),
    val strikeWindow: StrikeWindowFilter = StrikeWindowFilter.PM_12,
    val columnPreset: ChainColumnPreset = ChainColumnPreset.EXECUTION,
    val expandedExpirations: Set<LocalDate> = emptySet(),
    val chainBoard: OptionsChainBoard? = null,
    val spreadBuilderEnabled: Boolean = false,
    val selectedSpreadLegs: List<SelectedChainLeg> = emptyList(),
    val assembledSpreadPreview: AssembledSpreadResult? = null,
    val riskProfile: OptimizerRiskProfile = OptimizerRiskProfile.BALANCED,
    val capitalPreset: OptimizerCapitalPreset = OptimizerCapitalPreset.ALL,
    val resolvedCapitalBudget: Double? = null,
    val optimizationReport: SingleTickerOptimizationReport? = null,
    val chainErrorMessage: String? = null,
    val suggestedStopQty: Int = 10,
    val heldLeapsForSymbol: List<PmccOptionLeg> = emptyList(),
    val hasUnhedgedLeapsForSymbol: Boolean = false,
    val shortCallFinderState: OptimalShortCallSheetState? = null,
    val signalsReport: StockAnalyzerReport? = null,
    val signalsErrorMessage: String? = null,
    val studySets: List<StudySet> = ToSStudyCatalog.builtInStudySets(),
    val activeStudySetId: String = ToSStudyCatalog.DEFAULT_SWING_SET_ID,
    val activeStudies: List<StudyInstance> = ToSStudyCatalog.defaultSwingStudies(),
    val computedStudies: List<ComputedStudyOutput> = emptyList(),
    val customThinkScriptStudies: List<CustomThinkScriptStudy> = emptyList(),
    val computedCustomStudies: List<ComputedCustomThinkScriptOutput> = emptyList(),
    val customStudyValidationsById: Map<String, ThinkScriptValidationResult> = emptyMap(),
    val customStudyDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>> = emptyMap(),
    val customLowerPaneCapWarning: String? = null,
    val activeLowerPaneCount: Int = 2,
    val newsFeed: MarketNewsFeedResult? = null,
    val isLoadingNews: Boolean = false,
    val newsErrorMessage: String? = null,
    val chandelierAnchorMode: ChandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
    val chandelierTelemetry: ChandelierTelemetryUiModel? = null,
    val snackbarMessage: String? = null
) {
    val isShowingDemoData: Boolean
        get() = chainDataOrigin.isDemo ||
            chartDataOrigin.isDemo ||
            signalsDataOrigin.isDemo ||
            analyzerOverlayOrigin.isDemo

    fun toStudyWorkspaceUiModel(): StudyWorkspaceUiModel = StudyWorkspaceUiModel(
        studySets = studySets,
        activeStudySetId = activeStudySetId,
        activeStudies = activeStudies,
        isIntradayTimeframe = timeframe.isIntraday,
        customScripts = customThinkScriptStudies,
        customValidationsById = customStudyValidationsById,
        customScriptDiagnosticsById = customStudyDiagnosticsById,
        customLowerPaneCapWarning = customLowerPaneCapWarning,
        activeLowerPaneCount = activeLowerPaneCount
    )
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MarketDetailViewModel(
    savedStateHandle: SavedStateHandle,
    private val marketDataRepository: MarketDataRepository,
    private val volRankCalculator: VolRankCalculator,
    private val chainBoardBuilder: OptionsChainBoardBuilder,
    private val spreadDraftAssembler: SpreadDraftAssembler,
    private val analyzeStrategiesUseCase: AnalyzeSingleTickerStrategiesUseCase,
    private val deepAnalysisFormatter: OptimizerDeepAnalysisFormatter,
    private val geminiHandoffManager: GeminiHandoffManager,
    private val streamerClient: SchwabStreamerClient,
    private val portfolioRepository: PortfolioRepository,
    private val orderRepository: OrderRepository,
    private val sentinelRepository: SentinelRepository,
    private val authRepository: AuthRepository,
    private val regimeStateHolder: RegimeStateHolder,
    private val stagedOrderHolder: StagedOrderHolder,
    private val preferences: AppPreferencesDataStore,
    private val portfolioAnalyticsEngine: PortfolioAnalyticsEngine = PortfolioAnalyticsEngine(),
    private val pmccShortCallFinder: PmccShortCallFinder? = null,
    private val pmccLedgerRepository: PmccLedgerRepository? = null,
    private val loadStockAnalyzerSignalsUseCase: LoadStockAnalyzerSignalsUseCase? = null,
    private val stockAnalyzerEngine: StockAnalyzerEngine? = null,
    private val toSStudyEngine: ToSStudyEngine = ToSStudyEngine(),
    private val marketNewsRepository: MarketNewsRepository? = null,
    private val customThinkScriptRepository: CustomThinkScriptRepository? = null,
    private val thinkScriptEvaluator: ThinkScriptEvaluator = ThinkScriptEvaluator(),
    private val thinkScriptExecutionCoordinator: ThinkScriptExecutionCoordinator? = null,
    internal var nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val studyWorkspaceManager: StudyWorkspaceManager = StudyWorkspaceManager(
        preferences = preferences,
        customThinkScriptRepository = customThinkScriptRepository,
        thinkScriptEvaluator = thinkScriptEvaluator,
        nowEpochMsProvider = nowEpochMsProvider,
        defaultDispatcher = defaultDispatcher
    ),
    private val chartRenderPipeline: ChartRenderPipeline = ChartRenderPipeline(toSStudyEngine)
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        marketDataRepository: MarketDataRepository,
        volRankCalculator: VolRankCalculator,
        chainBoardBuilder: OptionsChainBoardBuilder,
        spreadDraftAssembler: SpreadDraftAssembler,
        analyzeStrategiesUseCase: AnalyzeSingleTickerStrategiesUseCase,
        deepAnalysisFormatter: OptimizerDeepAnalysisFormatter,
        geminiHandoffManager: GeminiHandoffManager,
        streamerClient: SchwabStreamerClient,
        portfolioRepository: PortfolioRepository,
        orderRepository: OrderRepository,
        sentinelRepository: SentinelRepository,
        authRepository: AuthRepository,
        regimeStateHolder: RegimeStateHolder,
        stagedOrderHolder: StagedOrderHolder,
        preferences: AppPreferencesDataStore,
        portfolioAnalyticsEngine: PortfolioAnalyticsEngine,
        pmccShortCallFinder: PmccShortCallFinder,
        pmccLedgerRepository: PmccLedgerRepository,
        loadStockAnalyzerSignalsUseCase: LoadStockAnalyzerSignalsUseCase,
        stockAnalyzerEngine: StockAnalyzerEngine,
        toSStudyEngine: ToSStudyEngine,
        marketNewsRepository: MarketNewsRepository,
        customThinkScriptRepository: CustomThinkScriptRepository,
        thinkScriptEvaluator: ThinkScriptEvaluator,
        thinkScriptExecutionCoordinator: ThinkScriptExecutionCoordinator,
        studyWorkspaceManager: StudyWorkspaceManager,
        chartRenderPipeline: ChartRenderPipeline
    ) : this(
        savedStateHandle = savedStateHandle,
        marketDataRepository = marketDataRepository,
        volRankCalculator = volRankCalculator,
        chainBoardBuilder = chainBoardBuilder,
        spreadDraftAssembler = spreadDraftAssembler,
        analyzeStrategiesUseCase = analyzeStrategiesUseCase,
        deepAnalysisFormatter = deepAnalysisFormatter,
        geminiHandoffManager = geminiHandoffManager,
        streamerClient = streamerClient,
        portfolioRepository = portfolioRepository,
        orderRepository = orderRepository,
        sentinelRepository = sentinelRepository,
        authRepository = authRepository,
        regimeStateHolder = regimeStateHolder,
        stagedOrderHolder = stagedOrderHolder,
        preferences = preferences,
        portfolioAnalyticsEngine = portfolioAnalyticsEngine,
        pmccShortCallFinder = pmccShortCallFinder as PmccShortCallFinder?,
        pmccLedgerRepository = pmccLedgerRepository as PmccLedgerRepository?,
        loadStockAnalyzerSignalsUseCase = loadStockAnalyzerSignalsUseCase as LoadStockAnalyzerSignalsUseCase?,
        stockAnalyzerEngine = stockAnalyzerEngine as StockAnalyzerEngine?,
        toSStudyEngine = toSStudyEngine,
        marketNewsRepository = marketNewsRepository as MarketNewsRepository?,
        customThinkScriptRepository = customThinkScriptRepository as CustomThinkScriptRepository?,
        thinkScriptEvaluator = thinkScriptEvaluator,
        thinkScriptExecutionCoordinator = thinkScriptExecutionCoordinator as ThinkScriptExecutionCoordinator?,
        nowEpochMsProvider = System::currentTimeMillis,
        defaultDispatcher = Dispatchers.Default,
        studyWorkspaceManager = studyWorkspaceManager,
        chartRenderPipeline = chartRenderPipeline
    )

    private val initialSymbol = sanitizeTicker(
        savedStateHandle.get<String>(NavRoutes.MARKET_DETAIL_ARG_SYMBOL).orEmpty()
    )

    private val _state = MutableStateFlow(
        MarketDetailUiState(
            symbol = initialSymbol,
            isLoadingChart = true,
            isLoadingChain = true,
            chainDataOrigin = MarketDataOrigin.NONE,
            chartDataOrigin = MarketDataOrigin.NONE,
            spotPrice = 0.0,
            candles = emptyList(),
            chartResetCounter = 0
        )
    )
    val uiState: StateFlow<MarketDetailUiState> = _state

    private val activeSymbolFlow = MutableStateFlow(initialSymbol)
    private val tickerLoadGeneration = AtomicLong(0L)
    private var latestParsedChain: ParsedOptionChain? = null
    private var latestChainOrigin: MarketDataOrigin = MarketDataOrigin.NONE
    private val isLatestChainLive: Boolean
        get() = latestChainOrigin == MarketDataOrigin.LIVE
    private var activeChainLoadMode: ExecutionMode? = null
    private var activeCandleLoadMode: ExecutionMode? = null
    private var activeSignalsLoadMode: ExecutionMode? = null
    private var hasLiveSpot: Boolean = false
    private var lastObservedMode: ExecutionMode? = null
    private var latestDailyCloses: List<Double> = emptyList()
    private var latestAccountSummary: AccountSummary? = null
    private var latestClosedRollCredits: Map<String, Double> = emptyMap()
    private var latestUnderlyingPositions: List<Position> = emptyList()
    private var latestPmccReport: com.schwabquant.app.domain.model.PmccValidationReport? = null
    private var chartLoadJob: Job? = null
    private var chainLoadJob: Job? = null
    private var optimizerJob: Job? = null
    private var signalsLoadJob: Job? = null
    private var signalsRefreshJob: Job? = null
    private var quotePollJob: Job? = null
    private var studyComputeJob: Job? = null
    private var chandelierComputeJob: Job? = null
    private var newsLoadJob: Job? = null
    private var isScreenVisible = false
    private var currentThemeType: AppThemeType = AppThemeType.OLED_NIGHT
    private var activeBridgeMinEpochSeconds: Long? = null
    private var pendingChartDataRebuild: Boolean = false
    private var customScriptsDirty: Boolean = true
    private val shortCallSession: PmccShortCallFinder.OptimalShortCallSession? = pmccShortCallFinder?.createSession(
        scope = viewModelScope,
        nowProvider = { nowEpochMsProvider() }
    )

    init {
        observeStudyWorkspace()
        studyWorkspaceManager.start(viewModelScope)
        observeSelectedTheme()
        observeChartTimezone()
        observeShortCallFinderSession()
        observeRuntimeOverlays()
        observeStreamerQuotes()
        observeRegimeChanges()
        loadTicker(initialSymbol, forceRefresh = false)
    }

    fun selectTab(tab: MarketDetailTab) {
        _state.update { it.copy(activeTab = tab) }
        val snap = _state.value
        if (tab == MarketDetailTab.SIGNALS) {
            if (snap.signalsReport == null && signalsLoadJob?.isActive != true) {
                loadSignals(snap.symbol, forceRefresh = false)
            }
            startSignalsRefreshIfNeeded()
        } else {
            signalsRefreshJob?.cancel()
            signalsRefreshJob = null
        }
    }

    fun retrySignals() {
        loadSignals(_state.value.symbol, forceRefresh = true)
    }

    fun showSignalsMessage(message: String) {
        postMessage(message)
    }

    fun switchTicker(rawSymbol: String) {
        val clean = sanitizeTicker(rawSymbol)
        if (clean == _state.value.symbol) return
        tickerLoadGeneration.incrementAndGet()
        chartLoadJob?.cancel()
        chainLoadJob?.cancel()
        optimizerJob?.cancel()
        signalsLoadJob?.cancel()
        signalsRefreshJob?.cancel()
        signalsRefreshJob = null
        studyComputeJob?.cancel()
        chandelierComputeJob?.cancel()
        newsLoadJob?.cancel()
        activeBridgeMinEpochSeconds = null
        pendingChartDataRebuild = false
        customScriptsDirty = true
        activeChainLoadMode = null
        activeCandleLoadMode = null
        activeSignalsLoadMode = null
        latestParsedChain = null
        latestChainOrigin = MarketDataOrigin.NONE
        hasLiveSpot = false
        latestDailyCloses = emptyList()
        latestClosedRollCredits = emptyMap()
        latestUnderlyingPositions = emptyList()
        latestPmccReport = null
        shortCallSession?.dismiss()
        _state.update { cur ->
            val reset = cur.copy(
                symbol = clean,
                isLiveMarketData = false,
                chainDataOrigin = MarketDataOrigin.NONE,
                chartDataOrigin = MarketDataOrigin.NONE,
                signalsDataOrigin = MarketDataOrigin.NONE,
                isLoadingChart = true,
                isLoadingChain = true,
                isComputingOptimizer = true,
                isLoadingSignals = false,
                spotPrice = 0.0,
                dayChangeDollar = null,
                dayChangePct = null,
                volRank52w = null,
                sma50 = null,
                candles = emptyList(),
                computedStudies = emptyList(),
                computedCustomStudies = emptyList(),
                customStudyDiagnosticsById = emptyMap(),
                customLowerPaneCapWarning = null,
                chartDataJson = null,
                studiesPayloadJson = null,
                latestLiveBar = null,
                liveBarUpdate = null,
                chartResetCounter = cur.chartResetCounter + 1,
                chainBoard = null,
                optimizationReport = null,
                chainErrorMessage = null,
                previewStrategyLabel = null,
                previewStrategyLines = emptyList(),
                combinedPriceLines = emptyList(),
                selectedSpreadLegs = emptyList(),
                assembledSpreadPreview = null,
                expandedExpirations = emptySet(),
                crosshair = CrosshairTelemetry(),
                heldLeapsForSymbol = emptyList(),
                hasUnhedgedLeapsForSymbol = false,
                shortCallFinderState = null,
                signalsReport = null,
                signalsErrorMessage = null,
                newsFeed = null,
                isLoadingNews = false,
                newsErrorMessage = null,
                chandelierTelemetry = null,
                analyzerChartOverlays = null,
                analyzerOverlayOrigin = MarketDataOrigin.NONE,
                analyzerOverlaysJson = null
            )
            reset.copy(chartLegend = renderCrosshairLegend(reset))
        }
        activeSymbolFlow.value = clean
        updateOverlaySubscriptionState()
        loadTicker(clean, forceRefresh = false)
    }

    fun selectTimeframe(timeframe: ChartTimeframe) {
        if (_state.value.timeframe == timeframe) return
        studyComputeJob?.cancel()
        chandelierComputeJob?.cancel()
        activeBridgeMinEpochSeconds = null
        pendingChartDataRebuild = false
        customScriptsDirty = true
        _state.update { cur ->
            val updated = cur.copy(timeframe = timeframe, crosshair = CrosshairTelemetry())
            val (overlays, origin) = rebuildAnalyzerOverlaysForState(updated)
            val withOverlays = updated.copy(
                analyzerChartOverlays = overlays,
                analyzerOverlayOrigin = origin,
                analyzerOverlaysJson = ChartRenderPipeline.serializeAnalyzerOverlays(overlays)
            )
            val withLines = withOverlays.copy(combinedPriceLines = buildCombinedPriceLines(withOverlays))
            withLines.copy(chartLegend = renderCrosshairLegend(withLines))
        }
        loadCandles(_state.value.symbol, timeframe, forceRefresh = false)
    }

    fun setChartTimezone(storedId: String) {
        viewModelScope.launch {
            preferences.setChartTimezoneId(storedId)
        }
    }

    fun onStudyWorkspaceAction(action: StudyWorkspaceAction) {
        studyWorkspaceManager.handleAction(action)
    }

    fun selectStudySet(setId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.SelectStudySet(setId))

    fun addStudy(type: StudyType) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.AddStudy(type))

    fun toggleStudyEnabled(instanceId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.ToggleStudyEnabled(instanceId))

    fun updateStudyInstance(updated: StudyInstance) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.UpdateStudy(updated))

    fun removeStudy(instanceId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.RemoveStudy(instanceId))

    fun saveCurrentStudySet() =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.SaveCurrentStudySet)

    fun saveStudySetAs(name: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.SaveStudySetAs(name))

    fun deleteStudySet(setId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.DeleteStudySet(setId))

    fun resetStudySetsToDefaults() =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.ResetStudySets)

    fun validateThinkScript(sourceCode: String): ThinkScriptValidationResult =
        studyWorkspaceManager.validateThinkScript(sourceCode)

    fun saveCustomThinkScriptStudy(study: CustomThinkScriptStudy) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.SaveCustomScript(study))

    fun toggleCustomThinkScriptStudy(studyId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.ToggleCustomScriptEnabled(studyId))

    fun updateCustomThinkScriptInputs(studyId: String, overrides: Map<String, String>) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.UpdateCustomScriptInputs(studyId, overrides))

    fun deleteCustomThinkScriptStudy(studyId: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.DeleteCustomScript(studyId))

    fun importCustomThinkScript(name: String, sourceCode: String): ThinkScriptValidationResult {
        val validation = studyWorkspaceManager.validateThinkScript(sourceCode)
        if (!validation.hasErrors) {
            studyWorkspaceManager.handleAction(
                StudyWorkspaceAction.ImportCustomScript(
                    name = name,
                    sourceCode = sourceCode,
                    onValidationResult = {}
                )
            )
        }
        return validation
    }

    fun showCustomScriptMessage(message: String) =
        studyWorkspaceManager.handleAction(StudyWorkspaceAction.ShowMessage(message))

    fun loadNewsForCurrentSymbol(forceRefresh: Boolean = false) {
        val repo = marketNewsRepository ?: run {
            _state.update {
                it.copy(
                    isLoadingNews = false,
                    newsErrorMessage = "Market news service unavailable."
                )
            }
            return
        }
        val targetSymbol = _state.value.symbol
        val loadGen = tickerLoadGeneration.get()
        newsLoadJob?.cancel()
        newsLoadJob = viewModelScope.launch {
            _state.update { it.copy(isLoadingNews = true, newsErrorMessage = null) }
            try {
                val result = repo.getNewsForSymbol(targetSymbol, forceRefresh = forceRefresh)
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, targetSymbol)) {
                    return@launch
                }
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, targetSymbol)) {
                        latest
                    } else {
                        latest.copy(
                            newsFeed = result,
                            isLoadingNews = false,
                            newsErrorMessage = null
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, targetSymbol)) {
                    return@launch
                }
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, targetSymbol)) {
                        latest
                    } else {
                        latest.copy(
                            isLoadingNews = false,
                            newsErrorMessage = t.message ?: "Unable to load news for $targetSymbol."
                        )
                    }
                }
            }
        }
    }

    fun refreshAll() {
        loadTicker(_state.value.symbol, forceRefresh = true)
    }

    fun toggleEma9() = updateToggles { copy(ema9 = !ema9) }
    fun toggleEma21() = updateToggles { copy(ema21 = !ema21) }
    fun toggleSma50() = updateToggles { copy(sma50 = !sma50) }
    fun toggleSma200() = updateToggles { copy(sma200 = !sma200) }
    fun toggleRma() = updateToggles { copy(rma = !rma) }
    fun toggleVwap() = updateToggles { copy(vwap = !vwap) }

    fun toggleAnalyzerZones() {
        updateToggles { copy(showAnalyzerZones = !showAnalyzerZones) }
        if (_state.value.overlayToggles.anyAnalyzerOverlayEnabled) {
            loadSignalsIfNeeded()
        }
    }

    fun toggleAnalyzerAvwap() {
        updateToggles { copy(showAnalyzerAvwap = !showAnalyzerAvwap) }
        if (_state.value.overlayToggles.anyAnalyzerOverlayEnabled) {
            loadSignalsIfNeeded()
        }
    }

    fun toggleAnalyzerLevels() {
        updateToggles { copy(showAnalyzerLevels = !showAnalyzerLevels) }
        if (_state.value.overlayToggles.anyAnalyzerOverlayEnabled) {
            loadSignalsIfNeeded()
        }
    }

    fun toggleChandelierStop() = updateToggles { copy(showChandelierStop = !showChandelierStop) }

    fun setChandelierAnchorMode(mode: ChandelierAnchorMode) {
        if (_state.value.chandelierAnchorMode == mode) return
        _state.update { it.copy(chandelierAnchorMode = mode) }
        recomputeChandelierTelemetry()
    }

    fun cycleRsiMode() {
        updateToggles {
            val next = when (rsiMode) {
                RsiPaneMode.RSI_14 -> RsiPaneMode.RSI_2
                RsiPaneMode.RSI_2 -> RsiPaneMode.OFF
                RsiPaneMode.OFF -> RsiPaneMode.RSI_14
            }
            copy(rsiMode = next)
        }
    }

    fun updateCrosshair(telemetry: CrosshairTelemetry) {
        _state.update { cur ->
            val updated = cur.copy(crosshair = telemetry)
            updated.copy(chartLegend = renderCrosshairLegend(updated))
        }
    }

    fun clearStrategyOverlay() {
        _state.update { cur ->
            val updated = cur.copy(
                previewStrategyLabel = null,
                previewStrategyLines = emptyList()
            )
            updated.copy(combinedPriceLines = buildCombinedPriceLines(updated))
        }
    }

    fun selectStrikeWindow(window: StrikeWindowFilter) {
        val currentSymbol = _state.value.symbol
        val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, currentSymbol) } ?: return
        val board = chainBoardBuilder.buildBoard(chain, window)
        _state.update { cur ->
            if (!matchesSymbol(cur.symbol, currentSymbol)) cur
            else cur.copy(strikeWindow = window, chainBoard = board)
        }
    }

    fun selectColumnPreset(preset: ChainColumnPreset) {
        _state.update { it.copy(columnPreset = preset) }
    }

    fun toggleExpirationExpanded(expDate: LocalDate) {
        _state.update { cur ->
            val updated = cur.expandedExpirations.toMutableSet()
            if (!updated.add(expDate)) updated.remove(expDate)
            cur.copy(expandedExpirations = updated)
        }
    }

    fun setSpreadBuilderEnabled(enabled: Boolean) {
        _state.update { cur ->
            cur.copy(
                spreadBuilderEnabled = enabled,
                selectedSpreadLegs = if (enabled) cur.selectedSpreadLegs else emptyList(),
                assembledSpreadPreview = if (enabled) cur.assembledSpreadPreview else null
            )
        }
    }

    fun clearSpreadSelection() {
        _state.update {
            it.copy(
                selectedSpreadLegs = emptyList(),
                assembledSpreadPreview = null
            )
        }
    }

    fun onChainQuoteTapped(contract: ParsedOptionContract, side: OrderSide) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, cur.symbol) }
            val canonicalContract = chain?.contracts?.firstOrNull {
                it.symbol.equals(contract.symbol, ignoreCase = true)
            }
            if (canonicalContract == null) {
                postMessage("Option chain out of sync for ${cur.symbol}. Reload and try again.")
                return@launch
            }
            val isChainLive = cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData
            if (activeMode == ExecutionMode.LIVE && !isChainLive) {
                postMessage(LIVE_DEMO_STAGING_BLOCKED_MSG)
                return@launch
            }

            if (!cur.spreadBuilderEnabled) {
                val blocked = computeStagingBlockedReason(
                    mode = activeMode,
                    accountHash = latestAccountSummary?.accountHash,
                    isLiveData = isChainLive
                )
                if (blocked != null) {
                    postMessage(blocked)
                    return@launch
                }
                val res = spreadDraftAssembler.assemble(
                    underlyingSymbol = cur.symbol,
                    underlyingSpot = cur.spotPrice,
                    selectedLegs = listOf(SelectedChainLeg(canonicalContract, side))
                )
                res.onSuccess { assembled ->
                    stagedOrderHolder.stageDraft(assembled.draft)
                }.onFailure { err ->
                    postMessage(err.message ?: "Unable to stage option order.")
                }
                return@launch
            }

            val updated = cur.selectedSpreadLegs.toMutableList()
            val existingIdx = updated.indexOfFirst {
                it.contract.symbol.equals(canonicalContract.symbol, ignoreCase = true)
            }
            if (existingIdx >= 0) {
                if (updated[existingIdx].side == side) {
                    updated.removeAt(existingIdx)
                } else {
                    updated[existingIdx] = SelectedChainLeg(canonicalContract, side)
                }
            } else {
                if (updated.size >= SpreadDraftAssembler.MAX_LEGS) {
                    postMessage("Spread Builder supports up to ${SpreadDraftAssembler.MAX_LEGS} legs.")
                    return@launch
                }
                updated.add(SelectedChainLeg(canonicalContract, side))
            }

            val preview = if (updated.isNotEmpty()) {
                spreadDraftAssembler.assemble(cur.symbol, cur.spotPrice, updated).getOrNull()
            } else {
                null
            }
            _state.update { latest ->
                if (!matchesSymbol(latest.symbol, cur.symbol)) latest
                else latest.copy(
                    selectedSpreadLegs = updated,
                    assembledSpreadPreview = preview
                )
            }
        }
    }

    fun stageAssembledSpread() {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            val isChainLive = cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData
            val blocked = computeStagingBlockedReason(
                mode = activeMode,
                accountHash = latestAccountSummary?.accountHash,
                isLiveData = isChainLive
            )
            if (blocked != null) {
                postMessage(blocked)
                return@launch
            }
            val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, cur.symbol) }
            if (chain == null) {
                postMessage("Option chain out of sync for ${cur.symbol}. Reload and try again.")
                return@launch
            }
            if (cur.selectedSpreadLegs.isEmpty()) {
                postMessage("Select 1 to 4 legs on the chain first.")
                return@launch
            }
            val resolvedLegs = cur.selectedSpreadLegs.mapNotNull { sel ->
                val canonical = chain.contracts.firstOrNull {
                    it.symbol.equals(sel.contract.symbol, ignoreCase = true)
                } ?: return@mapNotNull null
                SelectedChainLeg(canonical, sel.side)
            }
            if (resolvedLegs.size != cur.selectedSpreadLegs.size) {
                postMessage("Selected spread legs do not match ${cur.symbol} option chain.")
                return@launch
            }
            spreadDraftAssembler.assemble(cur.symbol, cur.spotPrice, resolvedLegs)
                .onSuccess { assembled ->
                    stagedOrderHolder.stageDraft(assembled.draft)
                }
                .onFailure { err ->
                    postMessage(err.message ?: "Invalid leg combination for Schwab multi-leg order.")
                }
        }
    }

    fun selectRiskProfile(profile: OptimizerRiskProfile) {
        if (_state.value.riskProfile == profile) return
        _state.update { it.copy(riskProfile = profile) }
        recomputeOptimizer()
    }

    fun selectCapitalPreset(preset: OptimizerCapitalPreset) {
        _state.update { it.copy(capitalPreset = preset) }
        recomputeOptimizer()
    }

    fun stageOptimizerCandidate(candidate: OptimizedStrategyCandidate) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            if (!matchesSymbol(candidate.underlyingSymbol, cur.symbol)) {
                postMessage("Stale optimizer candidate for ${candidate.underlyingSymbol}. Reload ${cur.symbol}.")
                return@launch
            }
            val reportMatches = cur.optimizationReport?.rankedStrategies?.any {
                it.optimalCandidate == candidate
            } == true
            val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, cur.symbol) }
            val legsInActiveChain = chain != null && candidate.legs.isNotEmpty() && candidate.legs.all { leg ->
                chain.contracts.any { it.symbol.equals(leg.occSymbol, ignoreCase = true) }
            }
            if (!reportMatches || !legsInActiveChain) {
                postMessage("Stale optimizer candidate for ${candidate.underlyingSymbol}. Reload ${cur.symbol}.")
                return@launch
            }
            val isReportLive = cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData &&
                cur.optimizationReport?.isDemoData == false
            val blocked = computeStagingBlockedReason(
                mode = activeMode,
                accountHash = latestAccountSummary?.accountHash,
                isLiveData = isReportLive
            )
            if (blocked != null) {
                postMessage(blocked)
                return@launch
            }
            stagedOrderHolder.stageDraft(candidate.toOrderDraft())
        }
    }

    fun inspectOptimizerCandidateOnChain(candidate: OptimizedStrategyCandidate) {
        val cur = _state.value
        val targetExps = candidate.legs.map { it.expirationDate }.toSet()
        val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, cur.symbol) }
        val expanded = (cur.expandedExpirations + targetExps).toSet()

        // Expand strike window to All if any strategy strike falls outside the current slice
        val board = cur.chainBoard
        val legStrikes = candidate.legs.map { it.strike }.toSet()
        val allVisibleStrikes = board?.sections
            ?.filter { it.expirationDate in targetExps }
            ?.flatMap { it.rows.map { r -> r.strike } }
            ?.toSet()
            .orEmpty()
        val needsFullWindow = chain != null && !legStrikes.all { it in allVisibleStrikes }
        val nextWindow = if (needsFullWindow) StrikeWindowFilter.ALL else cur.strikeWindow
        val updatedBoard = if (needsFullWindow) {
            chainBoardBuilder.buildBoard(chain, nextWindow)
        } else {
            board
        }

        _state.update { latest ->
            if (!matchesSymbol(latest.symbol, cur.symbol)) {
                latest
            } else {
                latest.copy(
                    activeTab = MarketDetailTab.OPTIONS_CHAIN,
                    expandedExpirations = (latest.expandedExpirations + targetExps).toSet(),
                    strikeWindow = nextWindow,
                    chainBoard = updatedBoard
                )
            }
        }
    }

    fun previewOptimizerCandidateOnChart(candidate: OptimizedStrategyCandidate) {
        _state.update { cur ->
            val updated = cur.copy(
                activeTab = MarketDetailTab.CHART,
                previewStrategyLabel = "${candidate.strategyType.shortLabel}: ${candidate.summaryLine}",
                previewStrategyLines = candidate.toChartOverlayLines()
            )
            updated.copy(combinedPriceLines = buildCombinedPriceLines(updated))
        }
    }

    fun handoffAllSevenToGemini() {
        val cur = _state.value
        val report = cur.optimizationReport ?: run {
            postMessage("Optimizer results still loading.")
            return
        }
        val capLabel = resolveCapitalPresetLabel(cur.capitalPreset, cur.resolvedCapitalBudget)
        val packet = deepAnalysisFormatter.formatFullSevenStrategyPacket(
            report = report,
            dayChangeDollar = cur.dayChangeDollar,
            dayChangePct = cur.dayChangePct,
            capitalCapLabel = capLabel
        )
        val result = geminiHandoffManager.handoffPrompt(
            prompt = packet,
            subject = "SchwabQuant ${cur.symbol} 7-Strategy Matrix"
        )
        postMessage(result.message)
    }

    fun handoffSingleStrategyToGemini(result: StrategyOptimizationResult) {
        val cur = _state.value
        val report = cur.optimizationReport ?: return
        val packet = deepAnalysisFormatter.formatSingleStrategyPacket(
            result = result,
            report = report,
            dayChangeDollar = cur.dayChangeDollar,
            dayChangePct = cur.dayChangePct
        )
        val handoff = geminiHandoffManager.handoffPrompt(
            prompt = packet,
            subject = "SchwabQuant ${cur.symbol} #${result.rank} ${result.strategyType.shortLabel}"
        )
        postMessage(handoff.message)
    }

    fun stageEquityOrder() {
        val cur = _state.value
        val spot = cur.spotPrice.takeIf { it > 0.0 } ?: 100.0
        stagedOrderHolder.stageBlankOrder(symbol = cur.symbol, spotPrice = spot)
    }

    internal var sentinelServiceStarter: (Context?) -> Boolean = { ctx ->
        ctx != null && com.schwabquant.app.service.SentinelForegroundService.startSafely(ctx).isSuccess
    }

    fun addQuickSentinelRule(
        ruleType: SentinelRuleType,
        triggerPriceText: String,
        quantityText: String,
        context: Context? = null
    ) {
        val triggerPrice = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(triggerPriceText)
        val quantity = quantityText.trim().toIntOrNull()?.takeIf { it > 0 }
        if (triggerPrice == null || quantity == null) {
            postMessage("Enter a positive trigger price (>= 0.01) and share quantity.")
            return
        }
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val symbol = _state.value.symbol
            val isTakeProfit = ruleType == SentinelRuleType.TAKE_PROFIT
            val rule = SentinelRule(
                symbol = symbol,
                category = AssetCategory.EQUITY,
                ruleType = ruleType,
                triggerPrice = triggerPrice,
                quantity = quantity,
                holdSeconds = if (isTakeProfit) 0 else 15,
                minConsecutiveTicks = if (isTakeProfit) 1 else 3,
                sweepBufferPct = 0.0,
                isShortPosition = ruleType == SentinelRuleType.SHORT_STOP_LOSS,
                session = TradingSession.SEAMLESS,
                status = SentinelRuleStatus.ARMED,
                executionMode = activeMode,
                createdAtEpochMs = System.currentTimeMillis(),
                updatedAtEpochMs = System.currentTimeMillis()
            )
            val id = sentinelRepository.upsertRule(rule)
            sentinelRepository.recordAuditEvent(
                category = "SENTINEL_RULE_ARMED",
                severity = "INFO",
                symbol = symbol,
                executionMode = activeMode.name,
                message = "Quick-armed #${id} ${ruleType.displayName} on $symbol x$quantity @ \$${triggerPrice.toPlainString()} (${activeMode.name})."
            )
            val started = sentinelServiceStarter(context)
            if (started) {
                postMessage("Armed ${ruleType.shortTag} on $symbol @ \$${triggerPrice.toPlainString()} (${activeMode.name}) & started Sentinel.")
            } else {
                postMessage(
                    "Rule saved as ARMED, but Sentinel foreground service could not start automatically. Open the Sentinel tab to start monitoring."
                )
            }
        }
    }

    fun onScreenResumed() {
        isScreenVisible = true
        updateOverlaySubscriptionState()
        startSignalsRefreshIfNeeded()
    }

    fun onScreenPaused() {
        isScreenVisible = false
        streamerClient.setChartOverlaySymbol(null)
        quotePollJob?.cancel()
        quotePollJob = null
        signalsRefreshJob?.cancel()
        signalsRefreshJob = null
    }

    fun openHeldLeapsShortCallFinder() {
        val leaps = _state.value.heldLeapsForSymbol.firstOrNull() ?: return
        openHeldLeapsShortCallFinderFor(leaps)
    }

    internal fun openHeldLeapsShortCallFinderFor(leaps: PmccOptionLeg) {
        val session = shortCallSession ?: return
        val loadGen = tickerLoadGeneration.get()
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leaps.underlying)
        session.open(
            leapsLeg = leaps,
            currentShortLeg = null,
            contextProvider = {
                buildPmccFinderContext(
                    leaps = leaps,
                    allowDemoPreferredChain = false
                )
            },
            onChainFetched = { chainRes ->
                handleShortCallChainFetched(
                    chainResult = chainRes,
                    expectedGeneration = loadGen,
                    expectedSymbol = cleanUnderlying
                )
            }
        )
    }

    fun retryShortCallFinder() {
        val session = shortCallSession ?: return
        val sheet = _state.value.shortCallFinderState ?: return
        val loadGen = tickerLoadGeneration.get()
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(sheet.leapsLeg.underlying)
        session.retry(
            contextProvider = {
                buildPmccFinderContext(
                    leaps = sheet.leapsLeg,
                    allowDemoPreferredChain = false,
                    forceNetworkFetch = true
                )
            },
            onChainFetched = { chainRes ->
                handleShortCallChainFetched(
                    chainResult = chainRes,
                    expectedGeneration = loadGen,
                    expectedSymbol = cleanUnderlying
                )
            }
        )
    }

    fun updateShortCallFilter(config: ShortCallFilterConfig) {
        val session = shortCallSession ?: return
        val sheet = _state.value.shortCallFinderState ?: return
        val loadGen = tickerLoadGeneration.get()
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(sheet.leapsLeg.underlying)
        session.updateFilter(
            config = config,
            contextProvider = {
                buildPmccFinderContext(
                    leaps = sheet.leapsLeg,
                    allowDemoPreferredChain = true
                )
            },
            onChainFetched = { chainRes ->
                handleShortCallChainFetched(
                    chainResult = chainRes,
                    expectedGeneration = loadGen,
                    expectedSymbol = cleanUnderlying
                )
            }
        )
    }

    fun stageOptimalShortCall(candidate: OptimalShortCallCandidate) {
        val session = shortCallSession ?: return
        val sheet = _state.value.shortCallFinderState ?: return
        viewModelScope.launch {
            val cur = _state.value
            if (!matchesSymbol(sheet.leapsLeg.underlying, cur.symbol)) {
                postMessage("Stale short call candidate for ${sheet.leapsLeg.underlying}.")
                return@launch
            }
            when (
                val outcome = session.stage(
                    candidate = candidate,
                    requireCandidateInActiveChain = true,
                    contextProvider = {
                        buildPmccFinderContext(
                            leaps = sheet.leapsLeg,
                            allowDemoPreferredChain = true
                        )
                    }
                )
            ) {
                is PmccStageOutcome.Staged -> {
                    _state.update {
                        it.copy(
                            shortCallFinderState = null,
                            snackbarMessage = outcome.message
                        )
                    }
                }
                is PmccStageOutcome.Blocked -> {
                    _state.update { it.copy(snackbarMessage = outcome.reason) }
                }
                PmccStageOutcome.Ignored -> {
                    postMessage("Stale short call candidate for ${sheet.leapsLeg.underlying}.")
                }
            }
        }
    }

    fun copyShortCallAiPacket() {
        val session = shortCallSession ?: return
        val spot = _state.value.spotPrice.takeIf { it > 0.0 }
        val msg = session.copyAiPacket(
            spotPrice = spot,
            sensitiveValuesToRedact = listOfNotNull(latestAccountSummary?.accountHash)
        ) ?: return
        _state.update { it.copy(snackbarMessage = msg) }
    }

    fun dismissOptimalShortCallFinder() {
        shortCallSession?.dismiss()
        _state.update { it.copy(shortCallFinderState = null) }
    }

    private fun observeShortCallFinderSession() {
        val session = shortCallSession ?: return
        viewModelScope.launch {
            session.sheetState.collect { sheetState ->
                _state.update { cur ->
                    val effectiveSheet = if (
                        sheetState != null &&
                        sheetState.result == null &&
                        sheetState.errorMessage != null &&
                        cur.executionMode == ExecutionMode.LIVE &&
                        sheetState.stagingBlockedReason == null
                    ) {
                        sheetState.copy(stagingBlockedReason = LIVE_DEMO_STAGING_BLOCKED_MSG)
                    } else {
                        sheetState
                    }
                    cur.copy(shortCallFinderState = effectiveSheet)
                }
            }
        }
    }

    private suspend fun buildPmccFinderContext(
        leaps: PmccOptionLeg,
        allowDemoPreferredChain: Boolean,
        forceNetworkFetch: Boolean = false
    ): PmccFinderContext {
        val activeMode = preferences.executionMode.first()
        val authState = authRepository.observeAuthState().first()
        val canAttemptLiveFetch = authState.status == OAuthStatus.AUTHENTICATED ||
            authState.status == OAuthStatus.REFRESH_EXPIRING_SOON
        val cur = _state.value
        val isChainLive = latestChainOrigin.isLive &&
            cur.chainDataOrigin.isLive &&
            cur.isLiveMarketData
        val matchingChain = if (forceNetworkFetch) {
            null
        } else {
            latestParsedChain?.takeIf {
                matchesSymbol(it.symbol, cur.symbol) &&
                    matchesSymbol(it.symbol, leaps.underlying) &&
                    it.calls.isNotEmpty()
            }
        }
        val preferredChain = matchingChain?.takeIf {
            if (activeMode == ExecutionMode.LIVE) {
                isChainLive
            } else if (allowDemoPreferredChain) {
                true
            } else {
                isChainLive || !canAttemptLiveFetch
            }
        }
        val preferredChainIsDemo = preferredChain != null && !isChainLive
        val divYield = latestUnderlyingPositions
            .firstOrNull { (it.divYield ?: 0.0) > 0.0 }
            ?.divYield ?: 0.0
        val fallbackSpot = cur.spotPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: latestUnderlyingPositions.firstNotNullOfOrNull {
                it.underlyingSpot?.takeIf { s -> s.isFinite() && s > 0.0 }
            }
        return PmccFinderContext(
            executionMode = activeMode,
            selectedSource = null,
            accountHash = latestAccountSummary?.accountHash,
            allowLiveNetwork = canAttemptLiveFetch,
            divYield = divYield,
            pmccReport = latestPmccReport,
            positions = latestUnderlyingPositions.toList(),
            fallbackUnderlyingSpot = fallbackSpot,
            closedRollCreditsPerShare = latestClosedRollCredits[leaps.symbol],
            preferredChain = preferredChain,
            preferredChainIsDemo = preferredChainIsDemo
        )
    }

    private fun handleShortCallChainFetched(
        chainResult: OptionChainResult,
        expectedGeneration: Long,
        expectedSymbol: String
    ) {
        viewModelScope.launch {
            if (expectedGeneration != tickerLoadGeneration.get() ||
                !matchesSymbol(_state.value.symbol, expectedSymbol)
            ) {
                return@launch
            }
            val commitMode = preferences.executionMode.first()
            if (commitMode == ExecutionMode.LIVE && !chainResult.origin.isLive) {
                return@launch
            }
            val parsedChain = chainResult.chain
            val rebuiltBoard = withContext(defaultDispatcher) {
                chainBoardBuilder.buildBoard(parsedChain, _state.value.strikeWindow)
            }
            if (expectedGeneration != tickerLoadGeneration.get() ||
                !matchesSymbol(_state.value.symbol, expectedSymbol)
            ) {
                return@launch
            }
            val postBoardMode = preferences.executionMode.first()
            if (postBoardMode == ExecutionMode.LIVE && !chainResult.origin.isLive) {
                return@launch
            }
            latestParsedChain = parsedChain
            latestChainOrigin = chainResult.origin
            if (chainResult.origin.isLive && parsedChain.underlyingPrice > 0.0) {
                hasLiveSpot = true
            }
            _state.update { latest ->
                if (expectedGeneration != tickerLoadGeneration.get() ||
                    !matchesSymbol(latest.symbol, expectedSymbol)
                ) {
                    latest
                } else {
                    latest.copy(
                        isLiveMarketData = chainResult.origin.isLive,
                        chainDataOrigin = chainResult.origin,
                        isComputingOptimizer = true,
                        spotPrice = parsedChain.underlyingPrice.takeIf { it > 0.0 } ?: latest.spotPrice,
                        volRank52w = chainResult.volRank?.volRank ?: latest.volRank52w,
                        sma50 = chainResult.sma50 ?: latest.sma50,
                        chainBoard = rebuiltBoard,
                        optimizationReport = null,
                        selectedSpreadLegs = emptyList(),
                        assembledSpreadPreview = null,
                        chainErrorMessage = null
                    )
                }
            }
            recomputeOptimizer(
                isDemoData = !chainResult.origin.isLive,
                expectedGeneration = expectedGeneration,
                expectedSymbol = expectedSymbol
            )
        }
    }

    private fun computeStagingBlockedReason(
        mode: ExecutionMode,
        accountHash: String?,
        isLiveData: Boolean = _state.value.chainDataOrigin.isLive &&
            latestChainOrigin.isLive &&
            _state.value.isLiveMarketData
    ): String? {
        pmccShortCallFinder?.let { finder ->
            return finder.computeStagingBlockedReason(
                mode = mode,
                selectedSource = null,
                accountHash = accountHash,
                isDemoChain = !isLiveData
            )
        }
        if (mode == ExecutionMode.LIVE && !isLiveData) {
            return LIVE_DEMO_STAGING_BLOCKED_MSG
        }
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        return if (mode == ExecutionMode.LIVE && isShadowAccount) {
            "Live staging blocked while viewing Shadow Paper Ledger. Switch to Live Account or Shadow Mode."
        } else {
            null
        }
    }

    fun consumeSnackbar() {
        _state.update { it.copy(snackbarMessage = null) }
    }

    override fun onCleared() {
        super.onCleared()
        streamerClient.setChartOverlaySymbol(null)
        quotePollJob?.cancel()
        signalsRefreshJob?.cancel()
        studyComputeJob?.cancel()
        chandelierComputeJob?.cancel()
        newsLoadJob?.cancel()
        activeBridgeMinEpochSeconds = null
        pendingChartDataRebuild = false
    }

    private fun updateOverlaySubscriptionState() {
        if (!isScreenVisible) return
        val sym = _state.value.symbol
        if (_state.value.chainDataOrigin == MarketDataOrigin.LIVE ||
            _state.value.chartDataOrigin == MarketDataOrigin.LIVE
        ) {
            streamerClient.setChartOverlaySymbol(sym)
        } else {
            streamerClient.setChartOverlaySymbol(null)
        }
        startQuotePollingIfNeeded()
    }

    private fun startQuotePollingIfNeeded() {
        quotePollJob?.cancel()
        if (!isScreenVisible) return
        quotePollJob = viewModelScope.launch {
            while (isActive) {
                delay(QUOTE_POLL_INTERVAL_MS)
                val sym = _state.value.symbol
                val authState = authRepository.observeAuthState().first()
                val authed = authState.status == OAuthStatus.AUTHENTICATED ||
                    authState.status == OAuthStatus.REFRESH_EXPIRING_SOON
                val streamerAuthed = streamerClient.connectionState.value == StreamerConnectionState.AUTHENTICATED
                _state.update { it.copy(isChartStreamingLive = streamerAuthed) }
                if (authed && !streamerAuthed) {
                    val quotes = marketDataRepository.getQuotes(listOf(sym), forceRefresh = true).getOrNull()
                    if (!matchesSymbol(_state.value.symbol, sym)) {
                        continue
                    }
                    val dto = quotes?.get(sym)
                        ?: quotes?.get(SchwabSymbolNormalizer.toApiSymbol(sym))
                        ?: quotes?.values?.firstOrNull()
                    val last = dto?.quote?.lastPrice ?: dto?.quote?.mark
                    val netChg = dto?.quote?.netChange
                    val pctChg = dto?.quote?.netPercentChange
                    val tickMs = dto?.quote?.tradeTime ?: dto?.quote?.quoteTime ?: nowEpochMsProvider()
                    if (last != null && last > 0.0) {
                        applyLivePriceTick(
                            price = last,
                            dayChangeDollar = netChg,
                            dayChangePct = pctChg,
                            volumeDelta = null,
                            tickEpochSeconds = tickMs / 1000L
                        )
                    }
                }
            }
        }
    }

    private fun observeStreamerQuotes() {
        viewModelScope.launch {
            streamerClient.equityQuotes.collect { quote ->
                if (SchwabSymbolNormalizer.toDisplaySymbol(quote.symbol) == _state.value.symbol) {
                    val px = quote.lastPrice ?: quote.markPrice
                        ?: if (quote.bidPrice != null && quote.askPrice != null) {
                            (quote.bidPrice + quote.askPrice) * 0.5
                        } else null
                    val tickMs = quote.tradeTimeMs ?: quote.quoteTimeMs
                        ?: quote.receivedAtEpochMs.takeIf { it > 0L }
                        ?: nowEpochMsProvider()
                    if (px != null && px > 0.0) {
                        applyLivePriceTick(
                            price = px,
                            dayChangeDollar = null,
                            dayChangePct = null,
                            volumeDelta = quote.lastSize,
                            tickEpochSeconds = tickMs / 1000L
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            streamerClient.connectionState.collect { st ->
                _state.update {
                    it.copy(isChartStreamingLive = st == StreamerConnectionState.AUTHENTICATED)
                }
            }
        }
    }

    private fun observeRegimeChanges() {
        viewModelScope.launch {
            regimeStateHolder.currentEvaluation.collect { eval ->
                val regime = eval?.regime ?: MarketRegime.CAUTION_ELEVATED_VOL
                var changed = false
                _state.update { cur ->
                    if (regime != cur.activeRegime) {
                        changed = true
                        cur.copy(activeRegime = regime)
                    } else {
                        cur
                    }
                }
                if (changed) {
                    recomputeOptimizer()
                }
            }
        }
    }

    private fun observeSelectedTheme() {
        viewModelScope.launch {
            preferences.selectedTheme.collect { themeType ->
                val themeChanged = currentThemeType != themeType
                currentThemeType = themeType
                val themePayload = ChartRenderPipeline.themePayloadFor(themeType)
                _state.update { it.copy(chartThemePayload = themePayload) }
                if (themeChanged && _state.value.candles.isNotEmpty()) {
                    scheduleChartRender(
                        rebuildChartData = true,
                        fitContent = false,
                        recomputeCustomScripts = false
                    )
                }
            }
        }
    }

    private fun observeChartTimezone() {
        viewModelScope.launch {
            preferences.chartTimezoneId.collect { rawId ->
                val resolved = ChartTimezoneCatalog.resolveOption(rawId)
                _state.update { cur ->
                    val updated = cur.copy(chartTimezone = resolved)
                    updated.copy(chartLegend = renderCrosshairLegend(updated))
                }
            }
        }
    }

    private fun observeStudyWorkspace() {
        viewModelScope.launch {
            studyWorkspaceManager.state.collect { ws ->
                var studiesOrScriptsChanged = false
                _state.update { cur ->
                    studiesOrScriptsChanged = cur.activeStudies != ws.activeStudies ||
                        cur.customThinkScriptStudies != ws.customScripts
                    if (cur.customThinkScriptStudies != ws.customScripts) {
                        customScriptsDirty = true
                    }
                    cur.copy(
                        studySets = ws.studySets,
                        activeStudySetId = ws.activeStudySetId,
                        activeStudies = ws.activeStudies,
                        customThinkScriptStudies = ws.customScripts,
                        customStudyValidationsById = ws.customValidationsById,
                        activeLowerPaneCount = ws.activeLowerPaneCount
                    )
                }
                if (studiesOrScriptsChanged && _state.value.candles.isNotEmpty()) {
                    recomputeActiveStudies()
                }
            }
        }
        viewModelScope.launch {
            studyWorkspaceManager.messages.collect { message ->
                postMessage(message)
            }
        }
    }

    private fun recomputeActiveStudies() {
        scheduleChartRender(
            rebuildChartData = false,
            fitContent = false,
            recomputeCustomScripts = true
        )
    }

    private fun scheduleChartRender(
        rebuildChartData: Boolean,
        fitContent: Boolean,
        recomputeCustomScripts: Boolean
    ) {
        val snap = _state.value
        if (snap.candles.isEmpty()) {
            studyComputeJob?.cancel()
            pendingChartDataRebuild = false
            activeBridgeMinEpochSeconds = null
            _state.update { latest ->
                val cleared = latest.copy(
                    computedStudies = emptyList(),
                    computedCustomStudies = emptyList(),
                    customLowerPaneCapWarning = null,
                    studiesPayloadJson = null
                )
                cleared.copy(chartLegend = renderCrosshairLegend(cleared))
            }
            return
        }
        if (rebuildChartData) {
            pendingChartDataRebuild = true
        }
        if (recomputeCustomScripts) {
            customScriptsDirty = true
        }
        val targetSymbol = snap.symbol
        val targetResetCounter = snap.chartResetCounter
        val targetTimeframe = snap.timeframe
        val effectiveRebuildChartData = rebuildChartData || pendingChartDataRebuild || snap.chartDataJson == null
        val needCustomEval = recomputeCustomScripts || customScriptsDirty
        val candlesSnapshot = snap.candles
        val activeStudiesSnapshot = snap.activeStudies
        val customScriptsSnapshot = snap.customThinkScriptStudies
        val existingCustomOutputs = snap.computedCustomStudies
        val existingDiagnostics = snap.customStudyDiagnosticsById
        val togglesSnapshot = snap.overlayToggles
        val themeSnapshot = currentThemeType
        val timezoneSnapshot = snap.chartTimezone
        val analyzerOverlaysSnapshot = snap.analyzerChartOverlays
        val baseLinesSnapshot = snap.baseOverlayPriceLines
        val previewLinesSnapshot = snap.previewStrategyLines
        val modeSnapshot = snap.executionMode
        val accountHashSnapshot = latestAccountSummary?.accountHash
        val positionsSnapshot = latestUnderlyingPositions.toList()
        val anchorModeSnapshot = snap.chandelierAnchorMode
        val crosshairSnapshot = snap.crosshair
        val latestLiveBarSnapshot = snap.latestLiveBar
        val existingMinEpoch = if (effectiveRebuildChartData) null else activeBridgeMinEpochSeconds
        val precomputedChandelier = snap.chandelierTelemetry
        val isDemoChart = snap.chartDataOrigin.isDemo
        val gen = tickerLoadGeneration.get()

        studyComputeJob?.cancel()
        studyComputeJob = viewModelScope.launch {
            val (customEval, renderSnapshot) = withContext(defaultDispatcher) {
                val evalBatch = if (needCustomEval) {
                    evaluateEnabledCustomStudies(
                        symbol = targetSymbol,
                        timeframe = targetTimeframe,
                        isDemoMode = isDemoChart,
                        candles = candlesSnapshot,
                        scripts = customScriptsSnapshot
                    )
                } else {
                    CustomStudiesEvalBatch(existingCustomOutputs, existingDiagnostics)
                }
                val snapshot = chartRenderPipeline.render(
                    ChartRenderRequest(
                        candles = candlesSnapshot,
                        timeframe = targetTimeframe,
                        themeType = themeSnapshot,
                        chartTimezone = timezoneSnapshot,
                        overlayToggles = togglesSnapshot,
                        activeStudies = activeStudiesSnapshot,
                        customStudies = evalBatch.outputs,
                        analyzerOverlays = analyzerOverlaysSnapshot,
                        baseOverlayPriceLines = baseLinesSnapshot,
                        previewStrategyLines = previewLinesSnapshot,
                        executionMode = modeSnapshot,
                        accountHash = accountHashSnapshot,
                        positions = positionsSnapshot,
                        chandelierAnchorMode = anchorModeSnapshot,
                        crosshair = crosshairSnapshot,
                        fitContent = fitContent,
                        latestLiveBar = latestLiveBarSnapshot,
                        rebuildChartData = effectiveRebuildChartData,
                        existingMinEpochSeconds = existingMinEpoch,
                        precomputedChandelier = precomputedChandelier,
                        computeChandelier = false
                    )
                )
                evalBatch to snapshot
            }
            if (gen != tickerLoadGeneration.get()) return@launch
            if (renderSnapshot.chartDataJson != null) {
                pendingChartDataRebuild = false
            }
            if (needCustomEval) {
                customScriptsDirty = false
            }
            if (renderSnapshot.minEpochSeconds != null) {
                activeBridgeMinEpochSeconds = renderSnapshot.minEpochSeconds
            }
            val capWarning = formatLowerPaneCapWarning(renderSnapshot.skippedLowerCustomStudyNames)
            _state.update { latest ->
                if (gen != tickerLoadGeneration.get() ||
                    !matchesSymbol(latest.symbol, targetSymbol) ||
                    latest.timeframe != targetTimeframe ||
                    latest.chartResetCounter != targetResetCounter
                ) {
                    latest
                } else {
                    val updated = latest.copy(
                        chartThemePayload = renderSnapshot.themePayload,
                        computedStudies = renderSnapshot.computedStudies,
                        computedCustomStudies = customEval.outputs,
                        customStudyDiagnosticsById = customEval.diagnosticsById,
                        customLowerPaneCapWarning = capWarning,
                        chartDataJson = renderSnapshot.chartDataJson ?: latest.chartDataJson,
                        studiesPayloadJson = renderSnapshot.studiesPayloadJson,
                        liveBarUpdate = renderSnapshot.liveBarUpdate ?: latest.liveBarUpdate
                    )
                    val withLines = updated.copy(
                        combinedPriceLines = if (
                            latest.baseOverlayPriceLines == baseLinesSnapshot &&
                            latest.analyzerChartOverlays == analyzerOverlaysSnapshot &&
                            latest.previewStrategyLines == previewLinesSnapshot &&
                            latest.overlayToggles.showChandelierStop == togglesSnapshot.showChandelierStop
                        ) {
                            renderSnapshot.combinedPriceLines
                        } else {
                            buildCombinedPriceLines(updated)
                        }
                    )
                    val legend = if (
                        latest.crosshair == crosshairSnapshot &&
                        latest.chartTimezone == timezoneSnapshot &&
                        latest.analyzerChartOverlays == analyzerOverlaysSnapshot &&
                        latest.baseOverlayPriceLines == baseLinesSnapshot &&
                        latest.candles == candlesSnapshot
                    ) {
                        renderSnapshot.chartLegend
                    } else {
                        renderCrosshairLegend(withLines)
                    }
                    withLines.copy(chartLegend = legend)
                }
            }
        }
    }

    private fun observeRuntimeOverlays() {
        viewModelScope.launch {
            preferences.executionMode.flatMapLatest { mode ->
                combine(
                    portfolioRepository.observeAccountSummary(mode),
                    portfolioRepository.observePositions(mode),
                    sentinelRepository.observeActiveRules(),
                    orderRepository.observeWorkingOrders(),
                    activeSymbolFlow
                ) { acct, positions, rules, orders, sym ->
                    RuntimeOverlaySnapshot(mode, acct, positions, rules, orders, sym)
                }
            }.collect { snap ->
                latestAccountSummary = snap.accountSummary
                val normalizedSymbol = SchwabSymbolNormalizer.toDisplaySymbol(snap.symbol)
                val equityPos = snap.positions.firstOrNull {
                    SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == normalizedSymbol &&
                        it.category == AssetCategory.EQUITY
                }
                val qtySuggestion = equityPos?.quantity?.toDouble()?.let { kotlin.math.abs(it).toInt() }
                    ?.takeIf { it > 0 } ?: 10
                val lines = buildBasePriceLines(
                    symbol = snap.symbol,
                    executionMode = snap.mode,
                    accountHash = snap.accountSummary?.accountHash,
                    positions = snap.positions,
                    rules = snap.rules,
                    orders = snap.workingOrders
                )
                val symPositions = snap.positions.filter {
                    SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == normalizedSymbol
                }
                val (heldLeaps, hasUnhedgedLeaps, reportForSymbol) = if (symPositions.isNotEmpty()) {
                    val acctHash = snap.accountSummary?.accountHash?.trim().orEmpty()
                    val rollCredits = if (snap.mode == ExecutionMode.LIVE &&
                        acctHash.isNotEmpty() &&
                        !acctHash.equals("SHADOW_PAPER", ignoreCase = true)
                    ) {
                        pmccLedgerRepository?.getClosedRollCreditsByLongSymbol(acctHash)
                            ?.takeIf { it.isNotEmpty() }
                    } else {
                        null
                    }
                    latestClosedRollCredits = rollCredits.orEmpty()
                    latestUnderlyingPositions = symPositions
                    val explicitSpots = _state.value.spotPrice
                        .takeIf {
                            it.isFinite() && it > 0.0 &&
                                SchwabSymbolNormalizer.toDisplaySymbol(_state.value.symbol) == normalizedSymbol
                        }
                        ?.let { mapOf(normalizedSymbol to it) }
                        .orEmpty()
                    val pmccRep = portfolioAnalyticsEngine.validatePortfolioPmcc(
                        positions = symPositions,
                        rollCreditsByLongSymbol = rollCredits,
                        explicitSpots = explicitSpots
                    )
                    Triple(
                        (pmccRep.unhedgedLeaps + pmccRep.pairs.map { it.longLeg }).distinctBy { it.symbol },
                        pmccRep.unhedgedLeaps.isNotEmpty(),
                        pmccRep
                    )
                } else {
                    latestClosedRollCredits = emptyMap()
                    latestUnderlyingPositions = emptyList()
                    Triple(emptyList(), false, null)
                }
                latestPmccReport = reportForSymbol
                val prevMode = lastObservedMode
                lastObservedMode = snap.mode
                val transitionedShadowToLive = prevMode == ExecutionMode.SHADOW && snap.mode == ExecutionMode.LIVE
                val cur = _state.value
                val hasDemoChainCommitted = latestChainOrigin.isDemo ||
                    cur.chainDataOrigin.isDemo ||
                    cur.optimizationReport?.isDemoData == true
                val hasDemoChartCommitted = cur.chartDataOrigin.isDemo
                val hasDemoSignalsCommitted = cur.signalsDataOrigin.isDemo ||
                    cur.signalsReport?.origin?.isDemo == true
                val cancelShadowChainJob = snap.mode == ExecutionMode.LIVE &&
                    chainLoadJob?.isActive == true &&
                    activeChainLoadMode == ExecutionMode.SHADOW
                val cancelShadowChartJob = snap.mode == ExecutionMode.LIVE &&
                    chartLoadJob?.isActive == true &&
                    activeCandleLoadMode == ExecutionMode.SHADOW
                val cancelShadowSignalsJob = snap.mode == ExecutionMode.LIVE &&
                    signalsLoadJob?.isActive == true &&
                    activeSignalsLoadMode == ExecutionMode.SHADOW

                val shouldPurgeDemoChain = snap.mode == ExecutionMode.LIVE &&
                    (hasDemoChainCommitted || cancelShadowChainJob)
                val shouldPurgeDemoChart = snap.mode == ExecutionMode.LIVE &&
                    (hasDemoChartCommitted || cancelShadowChartJob)
                val shouldPurgeDemoSignals = snap.mode == ExecutionMode.LIVE &&
                    (hasDemoSignalsCommitted || cancelShadowSignalsJob)

                if (cancelShadowChainJob) {
                    chainLoadJob?.cancel()
                    activeChainLoadMode = null
                }
                if (shouldPurgeDemoChain) {
                    optimizerJob?.cancel()
                    latestParsedChain = null
                    latestChainOrigin = MarketDataOrigin.NONE
                }
                if (shouldPurgeDemoChart) {
                    studyComputeJob?.cancel()
                    chandelierComputeJob?.cancel()
                    activeBridgeMinEpochSeconds = null
                    pendingChartDataRebuild = false
                    customScriptsDirty = true
                }
                if (cancelShadowChartJob) {
                    chartLoadJob?.cancel()
                    activeCandleLoadMode = null
                }
                if (cancelShadowSignalsJob) {
                    signalsLoadJob?.cancel()
                    activeSignalsLoadMode = null
                }

                val initialShadowToLiveRace = prevMode == null &&
                    snap.mode == ExecutionMode.LIVE &&
                    (shouldPurgeDemoChain || shouldPurgeDemoChart || shouldPurgeDemoSignals)
                val shouldClearShortCallSheet = shouldPurgeDemoChain ||
                    transitionedShadowToLive ||
                    (snap.mode == ExecutionMode.LIVE && cur.shortCallFinderState?.isDemoChain == true)
                if (snap.mode == ExecutionMode.LIVE) {
                    shortCallSession?.purgeForLiveMode(clearSheet = shouldClearShortCallSheet)
                }
                val willReloadLiveChain = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (shouldPurgeDemoChain || cur.chainDataOrigin == MarketDataOrigin.NONE)
                val willReloadLiveChart = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (shouldPurgeDemoChart || cur.chartDataOrigin == MarketDataOrigin.NONE)
                val willReloadLiveSignals = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (cur.activeTab == MarketDetailTab.SIGNALS || cur.overlayToggles.anyAnalyzerOverlayEnabled) &&
                    (shouldPurgeDemoSignals || cur.signalsDataOrigin == MarketDataOrigin.NONE)

                _state.update { latest ->
                    val purgeSignals = snap.mode == ExecutionMode.LIVE &&
                        (latest.signalsDataOrigin.isDemo ||
                            latest.signalsReport?.origin?.isDemo == true ||
                            cancelShadowSignalsJob)
                    val updatedSignalsReport = when {
                        purgeSignals -> null
                        latest.signalsReport != null &&
                            stockAnalyzerEngine != null &&
                            matchesSymbol(latest.signalsReport.symbol, normalizedSymbol) -> {
                            val acctHash = snap.accountSummary?.accountHash?.trim().orEmpty()
                            val isShadowAccount = acctHash.equals("SHADOW_PAPER", ignoreCase = true) ||
                                acctHash.equals("SHADOW", ignoreCase = true)
                            val safePositions = if (snap.mode == ExecutionMode.LIVE && isShadowAccount) {
                                emptyList()
                            } else {
                                symPositions
                            }
                            val nextInvalidation = stockAnalyzerEngine.recomputePositionInvalidation(
                                report = latest.signalsReport,
                                positions = safePositions,
                                executionMode = snap.mode
                            )
                            latest.signalsReport.copy(positionInvalidation = nextInvalidation)
                        }
                        else -> latest.signalsReport
                    }
                    val overlayStateInput = latest.copy(
                        executionMode = snap.mode,
                        signalsDataOrigin = if (purgeSignals) MarketDataOrigin.NONE else latest.signalsDataOrigin,
                        signalsReport = updatedSignalsReport
                    )
                    val (nextOverlays, nextOverlayOrigin) = rebuildAnalyzerOverlaysForState(
                        state = overlayStateInput,
                        mode = snap.mode,
                        accountHash = snap.accountSummary?.accountHash,
                        positions = symPositions
                    )
                    val withOverlays = latest.copy(
                        executionMode = snap.mode,
                        baseOverlayPriceLines = lines,
                        suggestedStopQty = qtySuggestion,
                        heldLeapsForSymbol = heldLeaps,
                        hasUnhedgedLeapsForSymbol = hasUnhedgedLeaps,
                        isLiveMarketData = if (shouldPurgeDemoChain) false else latest.isLiveMarketData,
                        chainDataOrigin = if (shouldPurgeDemoChain) MarketDataOrigin.NONE else latest.chainDataOrigin,
                        chartDataOrigin = if (shouldPurgeDemoChart) MarketDataOrigin.NONE else latest.chartDataOrigin,
                        signalsDataOrigin = if (purgeSignals) MarketDataOrigin.NONE else latest.signalsDataOrigin,
                        isLoadingChain = if (cancelShadowChainJob && !willReloadLiveChain) false else latest.isLoadingChain,
                        isComputingOptimizer = if (shouldPurgeDemoChain && !willReloadLiveChain) false else latest.isComputingOptimizer,
                        isLoadingChart = if (cancelShadowChartJob && !willReloadLiveChart) false else latest.isLoadingChart,
                        isLoadingSignals = if (cancelShadowSignalsJob && !willReloadLiveSignals) false else latest.isLoadingSignals,
                        spotPrice = if ((shouldPurgeDemoChain || shouldPurgeDemoChart) && !hasLiveSpot) 0.0 else latest.spotPrice,
                        volRank52w = if (shouldPurgeDemoChain) null else latest.volRank52w,
                        sma50 = if (shouldPurgeDemoChain) null else latest.sma50,
                        candles = if (shouldPurgeDemoChart) emptyList() else latest.candles,
                        computedStudies = if (shouldPurgeDemoChart) emptyList() else latest.computedStudies,
                        computedCustomStudies = if (shouldPurgeDemoChart) emptyList() else latest.computedCustomStudies,
                        customStudyDiagnosticsById = if (shouldPurgeDemoChart) emptyMap() else latest.customStudyDiagnosticsById,
                        customLowerPaneCapWarning = if (shouldPurgeDemoChart) null else latest.customLowerPaneCapWarning,
                        chartDataJson = if (shouldPurgeDemoChart) null else latest.chartDataJson,
                        studiesPayloadJson = if (shouldPurgeDemoChart) null else latest.studiesPayloadJson,
                        latestLiveBar = if (shouldPurgeDemoChart) null else latest.latestLiveBar,
                        liveBarUpdate = if (shouldPurgeDemoChart) null else latest.liveBarUpdate,
                        chartResetCounter = if (shouldPurgeDemoChart) latest.chartResetCounter + 1 else latest.chartResetCounter,
                        chainBoard = if (shouldPurgeDemoChain) null else latest.chainBoard,
                        optimizationReport = if (shouldPurgeDemoChain) null else latest.optimizationReport,
                        shortCallFinderState = if (shouldClearShortCallSheet) null else latest.shortCallFinderState,
                        selectedSpreadLegs = if (shouldPurgeDemoChain) emptyList() else latest.selectedSpreadLegs,
                        assembledSpreadPreview = if (shouldPurgeDemoChain) null else latest.assembledSpreadPreview,
                        signalsReport = updatedSignalsReport,
                        signalsErrorMessage = if (purgeSignals && !willReloadLiveSignals) {
                            LIVE_SIGNALS_UNAVAILABLE_MSG
                        } else {
                            latest.signalsErrorMessage
                        },
                        analyzerChartOverlays = nextOverlays,
                        analyzerOverlayOrigin = nextOverlayOrigin,
                        analyzerOverlaysJson = ChartRenderPipeline.serializeAnalyzerOverlays(nextOverlays),
                        chandelierTelemetry = if (shouldPurgeDemoChart) null else latest.chandelierTelemetry
                    )
                    val withLines = withOverlays.copy(
                        combinedPriceLines = if (shouldPurgeDemoChart) emptyList() else buildCombinedPriceLines(withOverlays)
                    )
                    withLines.copy(chartLegend = renderCrosshairLegend(withLines))
                }
                if (willReloadLiveChart) {
                    loadCandles(_state.value.symbol, _state.value.timeframe, forceRefresh = true)
                } else if (!shouldPurgeDemoChart && _state.value.candles.isNotEmpty()) {
                    recomputeChandelierTelemetry()
                }
                if (willReloadLiveChain) {
                    loadChainAndOptimizer(_state.value.symbol, forceRefresh = true)
                } else if (!shouldPurgeDemoChain &&
                    _state.value.capitalPreset == OptimizerCapitalPreset.SAFE_CAP &&
                    latestParsedChain != null &&
                    (snap.mode != ExecutionMode.LIVE || latestChainOrigin == MarketDataOrigin.LIVE)
                ) {
                    recomputeOptimizer()
                }
                if (willReloadLiveSignals) {
                    loadSignals(_state.value.symbol, forceRefresh = true)
                }
            }
        }
    }

    private data class RuntimeOverlaySnapshot(
        val mode: ExecutionMode,
        val accountSummary: AccountSummary?,
        val positions: List<Position>,
        val rules: List<SentinelRule>,
        val workingOrders: List<WorkingOrder>,
        val symbol: String
    )

    private fun buildBasePriceLines(
        symbol: String,
        executionMode: ExecutionMode,
        accountHash: String?,
        positions: List<Position>,
        rules: List<SentinelRule>,
        orders: List<WorkingOrder>
    ): List<JsPriceLine> {
        val normalizedTarget = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val out = mutableListOf<JsPriceLine>()
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        if (executionMode == ExecutionMode.SHADOW || !isShadowAccount) {
            positions.firstOrNull {
                SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == normalizedTarget &&
                    it.category == AssetCategory.EQUITY &&
                    it.averageCost > BigDecimal.ZERO &&
                    (executionMode == ExecutionMode.SHADOW || !it.isShadowPosition)
            }?.let { eq ->
                out.add(
                    JsPriceLine(
                        price = eq.averageCost.toDouble(),
                        color = "#58A6FF",
                        lineWidth = 1,
                        dashed = true,
                        title = "AVG"
                    )
                )
            }
        }
        rules.filter {
            it.executionMode == executionMode &&
                SchwabSymbolNormalizer.toDisplaySymbol(it.symbol) == normalizedTarget
        }.forEach { rule ->
            val color = when (rule.ruleType) {
                SentinelRuleType.LONG_STOP_LOSS,
                SentinelRuleType.SHORT_STOP_LOSS -> "#FF5252"
                SentinelRuleType.TAKE_PROFIT -> "#00E676"
                SentinelRuleType.DIP_BUY_ANTI_KNIFE,
                SentinelRuleType.OVERNIGHT_PRICE_ALERT -> "#FFB300"
            }
            out.add(
                JsPriceLine(
                    price = rule.triggerPrice.toDouble(),
                    color = color,
                    lineWidth = 2,
                    dashed = true,
                    title = rule.ruleType.shortTag
                )
            )
        }
        orders.filter {
            it.executionMode == executionMode &&
                SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == normalizedTarget
        }.forEach { order ->
            order.limitPrice?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { lmt ->
                out.add(
                    JsPriceLine(
                        price = lmt,
                        color = "#2DD4BF",
                        lineWidth = 1,
                        dashed = false,
                        title = "LMT"
                    )
                )
            }
            order.stopPrice?.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { stp ->
                out.add(
                    JsPriceLine(
                        price = stp,
                        color = "#FB7185",
                        lineWidth = 1,
                        dashed = true,
                        title = "STP"
                    )
                )
            }
        }
        return out
    }

    private fun loadTicker(symbol: String, forceRefresh: Boolean) {
        loadCandles(symbol, _state.value.timeframe, forceRefresh)
        loadChainAndOptimizer(symbol, forceRefresh)
        val snap = _state.value
        if (snap.activeTab == MarketDetailTab.SIGNALS || snap.overlayToggles.anyAnalyzerOverlayEnabled) {
            loadSignals(symbol, forceRefresh)
            if (snap.activeTab == MarketDetailTab.SIGNALS) {
                startSignalsRefreshIfNeeded()
            }
        }
    }

    private fun loadSignalsIfNeeded() {
        val snap = _state.value
        val needsLoad = snap.signalsReport == null || !matchesSymbol(snap.signalsReport.symbol, snap.symbol)
        if (needsLoad && signalsLoadJob?.isActive != true) {
            loadSignals(snap.symbol, forceRefresh = false)
        }
    }

    private fun loadSignals(symbol: String, forceRefresh: Boolean) {
        val useCase = loadStockAnalyzerSignalsUseCase
        if (useCase == null) {
            _state.update {
                it.copy(
                    isLoadingSignals = false,
                    signalsErrorMessage = "Signals analyzer unavailable."
                )
            }
            return
        }
        val loadGen = tickerLoadGeneration.get()
        signalsLoadJob?.cancel()
        activeSignalsLoadMode = null
        signalsLoadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isLoadingSignals = true,
                    signalsErrorMessage = null
                )
            }
            val activeMode = preferences.executionMode.first()
            activeSignalsLoadMode = activeMode
            val myJob = currentCoroutineContext()[Job]
            try {
                val res = useCase.execute(
                    symbol = symbol,
                    executionMode = activeMode,
                    positions = latestUnderlyingPositions,
                    accountHash = latestAccountSummary?.accountHash,
                    forceRefresh = forceRefresh
                )
                val commitMode = preferences.executionMode.first()
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }
                val report = res.getOrNull()
                val failClosedLive = commitMode == ExecutionMode.LIVE &&
                    (report == null || report.origin != MarketDataOrigin.LIVE)
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, symbol)) {
                        latest
                    } else if (failClosedLive) {
                        val cleared = latest.copy(
                            isLoadingSignals = false,
                            signalsDataOrigin = MarketDataOrigin.NONE,
                            signalsReport = null,
                            signalsErrorMessage = LIVE_SIGNALS_UNAVAILABLE_MSG,
                            analyzerChartOverlays = null,
                            analyzerOverlayOrigin = MarketDataOrigin.NONE,
                            analyzerOverlaysJson = null
                        )
                        val withLines = cleared.copy(combinedPriceLines = buildCombinedPriceLines(cleared))
                        withLines.copy(chartLegend = renderCrosshairLegend(withLines))
                    } else if (report != null) {
                        val updated = latest.copy(
                            isLoadingSignals = false,
                            signalsDataOrigin = report.origin,
                            signalsReport = report,
                            signalsErrorMessage = null
                        )
                        val (overlays, overlayOrigin) = rebuildAnalyzerOverlaysForState(
                            state = updated,
                            mode = commitMode
                        )
                        val withOverlays = updated.copy(
                            analyzerChartOverlays = overlays,
                            analyzerOverlayOrigin = overlayOrigin,
                            analyzerOverlaysJson = ChartRenderPipeline.serializeAnalyzerOverlays(overlays)
                        )
                        val withLines = withOverlays.copy(combinedPriceLines = buildCombinedPriceLines(withOverlays))
                        withLines.copy(chartLegend = renderCrosshairLegend(withLines))
                    } else {
                        latest.copy(
                            isLoadingSignals = false,
                            signalsErrorMessage = res.exceptionOrNull()?.message ?: "Unable to load signals for $symbol."
                        )
                    }
                }
            } finally {
                if (signalsLoadJob == myJob) {
                    activeSignalsLoadMode = null
                }
            }
        }
    }

    private fun startSignalsRefreshIfNeeded() {
        signalsRefreshJob?.cancel()
        if (!isScreenVisible || _state.value.activeTab != MarketDetailTab.SIGNALS) {
            signalsRefreshJob = null
            return
        }
        signalsRefreshJob = viewModelScope.launch {
            while (isActive) {
                delay(SIGNALS_RTH_REFRESH_INTERVAL_MS)
                if (!isScreenVisible || _state.value.activeTab != MarketDetailTab.SIGNALS) {
                    break
                }
                if (loadStockAnalyzerSignalsUseCase?.isRegularTradingHours(nowEpochMsProvider()) == true) {
                    loadSignals(_state.value.symbol, forceRefresh = true)
                }
            }
        }
    }

    private fun loadCandles(symbol: String, timeframe: ChartTimeframe, forceRefresh: Boolean) {
        val loadGen = tickerLoadGeneration.get()
        chartLoadJob?.cancel()
        chandelierComputeJob?.cancel()
        activeCandleLoadMode = null
        chartLoadJob = viewModelScope.launch {
            _state.update { it.copy(isLoadingChart = true) }
            val activeMode = preferences.executionMode.first()
            activeCandleLoadMode = activeMode
            val myJob = currentCoroutineContext()[Job]
            try {
                val authState = authRepository.observeAuthState().first()
                val canUseLive = authState.status == OAuthStatus.AUTHENTICATED ||
                    authState.status == OAuthStatus.REFRESH_EXPIRING_SOON

                val candlesRes = marketDataRepository.getChartCandles(
                    symbol = symbol,
                    timeframe = timeframe,
                    executionMode = activeMode,
                    forceRefresh = forceRefresh,
                    allowLiveNetwork = canUseLive
                ).getOrNull()
                val rawOrigin = candlesRes?.origin ?: MarketDataOrigin.NONE
                val candles = candlesRes?.candles.orEmpty()
                val liveOk = rawOrigin.isLive && candles.isNotEmpty()

                if (canUseLive && isScreenVisible && liveOk) {
                    streamerClient.setChartOverlaySymbol(symbol)
                }

                var liveSpotFromQuote: Double? = null
                var liveDayDollar: Double? = _state.value.dayChangeDollar
                var liveDayPct: Double? = _state.value.dayChangePct
                if (canUseLive && liveDayDollar == null) {
                    val quotesMap = marketDataRepository.getQuotes(listOf(symbol), forceRefresh = forceRefresh).getOrNull()
                    val quoteDto = quotesMap?.get(symbol)
                        ?: quotesMap?.get(SchwabSymbolNormalizer.toApiSymbol(symbol))
                        ?: quotesMap?.values?.firstOrNull()
                    liveSpotFromQuote = (quoteDto?.quote?.lastPrice ?: quoteDto?.quote?.mark)?.takeIf { it > 0.0 }
                    liveDayDollar = quoteDto?.quote?.netChange
                    liveDayPct = quoteDto?.quote?.netPercentChange
                }
                val commitMode = preferences.executionMode.first()
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }
                if (liveOk || liveSpotFromQuote != null) {
                    hasLiveSpot = true
                }
                val failClosedLiveChart = !liveOk && commitMode == ExecutionMode.LIVE
                val finalCandles = if (failClosedLiveChart) emptyList() else candles
                val snapBeforeRender = _state.value
                val activeStudiesSnap = snapBeforeRender.activeStudies
                val customStudiesSnap = snapBeforeRender.customThinkScriptStudies
                val togglesSnap = snapBeforeRender.overlayToggles
                val anchorModeSnap = snapBeforeRender.chandelierAnchorMode
                val timezoneSnap = snapBeforeRender.chartTimezone
                val analyzerOverlaysSnap = snapBeforeRender.analyzerChartOverlays
                val baseLinesSnap = snapBeforeRender.baseOverlayPriceLines
                val previewLinesSnap = snapBeforeRender.previewStrategyLines
                val accountHashSnap = latestAccountSummary?.accountHash
                val positionsSnap = latestUnderlyingPositions.toList()
                val themeTypeSnap = currentThemeType
                val chartOutputs = if (finalCandles.isEmpty()) {
                    ChartComputationOutputs(
                        computedStudies = emptyList(),
                        computedCustomStudies = emptyList(),
                        customDiagnosticsById = emptyMap(),
                        customLowerPaneCapWarning = null,
                        renderSnapshot = null
                    )
                } else {
                    withContext(defaultDispatcher) {
                        val customEval = evaluateEnabledCustomStudies(
                            symbol = symbol,
                            timeframe = timeframe,
                            isDemoMode = !liveOk,
                            candles = finalCandles,
                            scripts = customStudiesSnap
                        )
                        val renderSnapshot = chartRenderPipeline.render(
                            ChartRenderRequest(
                                candles = finalCandles,
                                timeframe = timeframe,
                                themeType = themeTypeSnap,
                                chartTimezone = timezoneSnap,
                                overlayToggles = togglesSnap,
                                activeStudies = activeStudiesSnap,
                                customStudies = customEval.outputs,
                                analyzerOverlays = analyzerOverlaysSnap,
                                baseOverlayPriceLines = baseLinesSnap,
                                previewStrategyLines = previewLinesSnap,
                                executionMode = commitMode,
                                accountHash = accountHashSnap,
                                positions = positionsSnap,
                                chandelierAnchorMode = anchorModeSnap,
                                crosshair = CrosshairTelemetry(),
                                fitContent = true,
                                latestLiveBar = null,
                                rebuildChartData = true,
                                existingMinEpochSeconds = null,
                                precomputedChandelier = null,
                                computeChandelier = true
                            )
                        )
                        ChartComputationOutputs(
                            computedStudies = renderSnapshot.computedStudies,
                            computedCustomStudies = customEval.outputs,
                            customDiagnosticsById = customEval.diagnosticsById,
                            customLowerPaneCapWarning = formatLowerPaneCapWarning(renderSnapshot.skippedLowerCustomStudyNames),
                            renderSnapshot = renderSnapshot
                        )
                    }
                }
                val finalChartOrigin = when {
                    liveOk -> MarketDataOrigin.LIVE
                    failClosedLiveChart -> MarketDataOrigin.NONE
                    finalCandles.isNotEmpty() -> rawOrigin.takeIf { it.isDemo } ?: MarketDataOrigin.DEMO
                    else -> MarketDataOrigin.NONE
                }
                activeBridgeMinEpochSeconds = chartOutputs.renderSnapshot?.minEpochSeconds
                pendingChartDataRebuild = false
                customScriptsDirty = false
                var studiesChangedDuringLoad = false
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, symbol)) {
                        latest
                    } else {
                        studiesChangedDuringLoad = finalCandles.isNotEmpty() && (
                            latest.activeStudies != activeStudiesSnap ||
                                latest.customThinkScriptStudies != customStudiesSnap ||
                                latest.overlayToggles != togglesSnap
                            )
                        val nextSpot = when {
                            liveSpotFromQuote != null -> liveSpotFromQuote
                            liveOk -> candles.lastOrNull()?.close ?: latest.spotPrice
                            commitMode == ExecutionMode.LIVE -> if (hasLiveSpot) latest.spotPrice else 0.0
                            else -> if (hasLiveSpot && latest.spotPrice > 0.0) latest.spotPrice else (candles.lastOrNull()?.close ?: latest.spotPrice)
                        }
                        val rs = chartOutputs.renderSnapshot
                        val updated = latest.copy(
                            isLoadingChart = false,
                            chartDataOrigin = finalChartOrigin,
                            candles = finalCandles,
                            chartThemePayload = rs?.themePayload ?: latest.chartThemePayload,
                            computedStudies = chartOutputs.computedStudies,
                            computedCustomStudies = chartOutputs.computedCustomStudies,
                            customStudyDiagnosticsById = chartOutputs.customDiagnosticsById,
                            customLowerPaneCapWarning = chartOutputs.customLowerPaneCapWarning,
                            chartDataJson = rs?.chartDataJson,
                            studiesPayloadJson = rs?.studiesPayloadJson,
                            chandelierTelemetry = rs?.chandelierTelemetry,
                            chartResetCounter = latest.chartResetCounter + 1,
                            latestLiveBar = null,
                            liveBarUpdate = null,
                            spotPrice = nextSpot,
                            dayChangeDollar = if (canUseLive) (liveDayDollar ?: latest.dayChangeDollar) else null,
                            dayChangePct = if (canUseLive) (liveDayPct ?: latest.dayChangePct) else null
                        )
                        val withLines = updated.copy(
                            combinedPriceLines = if (finalCandles.isEmpty()) {
                                emptyList()
                            } else if (rs != null &&
                                latest.baseOverlayPriceLines == baseLinesSnap &&
                                latest.analyzerChartOverlays == analyzerOverlaysSnap &&
                                latest.previewStrategyLines == previewLinesSnap &&
                                latest.overlayToggles.showChandelierStop == togglesSnap.showChandelierStop
                            ) {
                                rs.combinedPriceLines
                            } else {
                                buildCombinedPriceLines(updated)
                            }
                        )
                        val legend = if (rs != null &&
                            latest.crosshair == CrosshairTelemetry() &&
                            latest.chartTimezone == timezoneSnap &&
                            latest.analyzerChartOverlays == analyzerOverlaysSnap &&
                            latest.baseOverlayPriceLines == baseLinesSnap
                        ) {
                            rs.chartLegend
                        } else {
                            renderCrosshairLegend(withLines)
                        }
                        withLines.copy(chartLegend = legend)
                    }
                }
                if (studiesChangedDuringLoad) {
                    recomputeActiveStudies()
                }
            } finally {
                if (chartLoadJob == myJob) {
                    activeCandleLoadMode = null
                }
            }
        }
    }

    private fun loadChainAndOptimizer(symbol: String, forceRefresh: Boolean) {
        val loadGen = tickerLoadGeneration.get()
        chainLoadJob?.cancel()
        activeChainLoadMode = null
        chainLoadJob = viewModelScope.launch {
            _state.update {
                it.copy(
                    isLoadingChain = true,
                    isComputingOptimizer = true,
                    chainErrorMessage = null
                )
            }
            val activeMode = preferences.executionMode.first()
            activeChainLoadMode = activeMode
            val myJob = currentCoroutineContext()[Job]
            try {
                val authState = authRepository.observeAuthState().first()
                val canUseLive = authState.status == OAuthStatus.AUTHENTICATED ||
                    authState.status == OAuthStatus.REFRESH_EXPIRING_SOON

                var divYield = latestUnderlyingPositions
                    .firstOrNull { (it.divYield ?: 0.0) > 0.0 }
                    ?.divYield ?: 0.0
                var dayDollar: Double? = null
                var dayPct: Double? = null

                if (canUseLive) {
                    val quotesMap = marketDataRepository.getQuotes(listOf(symbol), forceRefresh = forceRefresh).getOrNull()
                    val quoteDto = quotesMap?.get(symbol)
                        ?: quotesMap?.get(SchwabSymbolNormalizer.toApiSymbol(symbol))
                        ?: quotesMap?.values?.firstOrNull()
                    divYield = SchwabQuoteNormalizer.percentToDecimal(quoteDto?.fundamental?.divYield) ?: divYield
                    dayDollar = quoteDto?.quote?.netChange
                    dayPct = quoteDto?.quote?.netPercentChange
                }

                val chainAttempt = marketDataRepository.getSingleTickerOptionChain(
                    symbol = symbol,
                    executionMode = activeMode,
                    forceRefresh = forceRefresh,
                    allowLiveNetwork = canUseLive,
                    divYield = divYield
                )
                val chainRes = chainAttempt.getOrNull()

                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }

                val preBoardMode = preferences.executionMode.first()
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }

                val parsedChain = chainRes?.chain?.takeIf {
                    it.underlyingPrice > 0.0 && it.contracts.isNotEmpty()
                }
                if (chainRes == null || parsedChain == null) {
                    if (preBoardMode == ExecutionMode.LIVE) {
                        commitLiveChainUnavailable()
                    } else {
                        latestParsedChain = null
                        latestChainOrigin = MarketDataOrigin.NONE
                        _state.update { latest ->
                            latest.copy(
                                isLoadingChain = false,
                                isComputingOptimizer = false,
                                isLiveMarketData = false,
                                chainDataOrigin = MarketDataOrigin.NONE,
                                volRank52w = null,
                                sma50 = null,
                                chainBoard = null,
                                optimizationReport = null,
                                chainErrorMessage = chainAttempt.exceptionOrNull()?.message
                                    ?: "Unable to load $symbol option chain."
                            )
                        }
                    }
                    return@launch
                }

                val origin = chainRes.origin
                val isDemo = !origin.isLive
                if (isDemo && preBoardMode == ExecutionMode.LIVE) {
                    commitLiveChainUnavailable()
                    return@launch
                }

                var volRankValue: Double? = chainRes.volRank?.volRank
                var sma50Value: Double? = chainRes.sma50
                if (origin.isLive) {
                    val dailyCandles = marketDataRepository.getChartCandles(
                        symbol = symbol,
                        timeframe = ChartTimeframe.D1,
                        executionMode = activeMode,
                        forceRefresh = false,
                        allowLiveNetwork = canUseLive
                    ).getOrNull()?.candles.orEmpty()
                    latestDailyCloses = dailyCandles.map { it.close }
                    if (latestDailyCloses.isNotEmpty()) {
                        volRankValue = volRankCalculator.computeVolRank(latestDailyCloses, parsedChain.atm30DayIv).volRank
                        if (latestDailyCloses.size >= 50) {
                            sma50Value = latestDailyCloses.takeLast(50).average()
                        }
                    }
                }

                val board = withContext(defaultDispatcher) {
                    chainBoardBuilder.buildBoard(parsedChain, _state.value.strikeWindow)
                }
                val commitMode = preferences.executionMode.first()
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }
                if (isDemo && commitMode == ExecutionMode.LIVE) {
                    commitLiveChainUnavailable()
                    return@launch
                }

                latestParsedChain = parsedChain
                latestChainOrigin = origin
                if (origin.isLive && parsedChain.underlyingPrice > 0.0) {
                    hasLiveSpot = true
                }

                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, symbol)) {
                        latest
                    } else {
                        val autoExpanded = latest.expandedExpirations.ifEmpty {
                            val targetSection = board.sections.firstOrNull { it.dte in 25..45 }
                                ?: board.sections.firstOrNull()
                            if (targetSection != null) setOf(targetSection.expirationDate) else emptySet()
                        }
                        latest.copy(
                            isLoadingChain = false,
                            isLiveMarketData = !isDemo,
                            chainDataOrigin = origin,
                            spotPrice = parsedChain.underlyingPrice.takeIf { it > 0.0 } ?: latest.spotPrice,
                            dayChangeDollar = if (canUseLive) (dayDollar ?: latest.dayChangeDollar) else null,
                            dayChangePct = if (canUseLive) (dayPct ?: latest.dayChangePct) else null,
                            volRank52w = volRankValue,
                            sma50 = sma50Value,
                            chainBoard = board,
                            expandedExpirations = autoExpanded,
                            chainErrorMessage = null
                        )
                    }
                }
                recomputeOptimizer(
                    isDemoData = isDemo,
                    expectedGeneration = loadGen,
                    expectedSymbol = symbol
                )
            } finally {
                if (chainLoadJob == myJob) {
                    activeChainLoadMode = null
                }
            }
        }
    }

    private fun commitLiveChainUnavailable() {
        latestParsedChain = null
        latestChainOrigin = MarketDataOrigin.NONE
        _state.update { latest ->
            latest.copy(
                isLoadingChain = false,
                isComputingOptimizer = false,
                isLiveMarketData = false,
                chainDataOrigin = MarketDataOrigin.NONE,
                spotPrice = if (hasLiveSpot) latest.spotPrice else 0.0,
                volRank52w = null,
                sma50 = null,
                chainBoard = null,
                optimizationReport = null,
                chainErrorMessage = LIVE_CHAIN_UNAVAILABLE_MSG,
                snackbarMessage = LIVE_CHAIN_UNAVAILABLE_MSG
            )
        }
    }

    private fun recomputeOptimizer(
        isDemoData: Boolean = latestChainOrigin != MarketDataOrigin.LIVE ||
            _state.value.chainDataOrigin != MarketDataOrigin.LIVE,
        expectedGeneration: Long? = null,
        expectedSymbol: String? = null
    ) {
        val targetSymbol = expectedSymbol ?: _state.value.symbol
        val gen = expectedGeneration ?: tickerLoadGeneration.get()
        val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, targetSymbol) } ?: return
        optimizerJob?.cancel()
        optimizerJob = viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            if (activeMode == ExecutionMode.LIVE && (latestChainOrigin != MarketDataOrigin.LIVE || isDemoData)) {
                _state.update { latest ->
                    if (gen == tickerLoadGeneration.get() && matchesSymbol(latest.symbol, targetSymbol)) {
                        latest.copy(
                            isComputingOptimizer = false,
                            optimizationReport = null
                        )
                    } else {
                        latest
                    }
                }
                return@launch
            }
            _state.update { it.copy(isComputingOptimizer = true) }
            val cur = _state.value
            val resolvedBudget = resolveCapitalBudget(cur.capitalPreset, latestAccountSummary)
            val report = withContext(defaultDispatcher) {
                analyzeStrategiesUseCase.analyze(
                    chain = chain,
                    activeRegime = cur.activeRegime,
                    volRank52w = cur.volRank52w,
                    sma50 = cur.sma50,
                    maxCapitalBudget = resolvedBudget,
                    riskProfile = cur.riskProfile,
                    isDemoData = isDemoData
                )
            }
            val commitMode = preferences.executionMode.first()
            if (gen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, targetSymbol)) {
                return@launch
            }
            val failClosedLive = commitMode == ExecutionMode.LIVE &&
                (latestChainOrigin != MarketDataOrigin.LIVE || isDemoData || report.isDemoData)
            _state.update { latest ->
                if (gen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, targetSymbol)) {
                    latest
                } else if (failClosedLive) {
                    latest.copy(
                        isComputingOptimizer = false,
                        optimizationReport = null
                    )
                } else {
                    latest.copy(
                        isComputingOptimizer = false,
                        resolvedCapitalBudget = resolvedBudget,
                        optimizationReport = report
                    )
                }
            }
        }
    }

    private fun resolveCapitalBudget(
        preset: OptimizerCapitalPreset,
        summary: AccountSummary?
    ): Double? {
        if (preset == OptimizerCapitalPreset.SAFE_CAP) {
            val s = summary ?: return 5_000.0
            val settled = s.settledCash.toDouble().coerceAtLeast(0.0)
            val quarterLiq = (s.netLiquidationValue.toDouble() * 0.25).coerceAtLeast(0.0)
            return minOf(settled, quarterLiq).coerceAtLeast(500.0)
        }
        return preset.fixedLimitDollars
    }

    private fun resolveCapitalPresetLabel(
        preset: OptimizerCapitalPreset,
        resolvedBudget: Double?
    ): String = when {
        preset == OptimizerCapitalPreset.ALL -> "Unlimited (All)"
        preset == OptimizerCapitalPreset.SAFE_CAP && resolvedBudget != null ->
            "Safe Cap ($${String.format(Locale.US, "%.0f", resolvedBudget)})"
        else -> preset.label
    }

    private fun applyLivePriceTick(
        price: Double,
        dayChangeDollar: Double?,
        dayChangePct: Double?,
        volumeDelta: Long?,
        tickEpochSeconds: Long = nowEpochMsProvider() / 1000L
    ) {
        var applied = false
        _state.update { cur ->
            val lastBar = cur.candles.lastOrNull()
            val deltaVol = volumeDelta?.coerceAtLeast(0L) ?: 0L
            var nextCandles = cur.candles
            var updatedBar: ChartCandle? = null

            if (lastBar != null) {
                val lastBucket = ChartTimeframeMapper.alignEpochSecondsToBucket(
                    epochSeconds = lastBar.epochSeconds,
                    timeframe = cur.timeframe
                )
                val tickBucket = ChartTimeframeMapper.alignEpochSecondsToBucket(
                    epochSeconds = tickEpochSeconds,
                    timeframe = cur.timeframe
                )
                when {
                    tickBucket < lastBucket -> return@update cur
                    tickBucket == lastBucket -> {
                        val bar = lastBar.copy(
                            high = maxOf(lastBar.high, price),
                            low = minOf(lastBar.low, price),
                            close = price,
                            volume = lastBar.volume + deltaVol
                        )
                        updatedBar = bar
                        nextCandles = cur.candles.dropLast(1) + bar
                    }
                    else -> {
                        val barEpoch = maxOf(tickBucket, lastBar.epochSeconds + 1L)
                        val bar = ChartCandle(
                            epochSeconds = barEpoch,
                            open = price,
                            high = price,
                            low = price,
                            close = price,
                            volume = deltaVol
                        )
                        updatedBar = bar
                        nextCandles = cur.candles + bar
                    }
                }
            }

            applied = true
            val nextLiveBar = updatedBar ?: cur.latestLiveBar
            val nextLiveBarUpdate = nextLiveBar?.let {
                ChartRenderPipeline.buildLiveBarUpdate(it, cur.chartThemePayload)
            } ?: cur.liveBarUpdate
            val updated = cur.copy(
                spotPrice = price,
                dayChangeDollar = dayChangeDollar ?: cur.dayChangeDollar,
                dayChangePct = dayChangePct ?: cur.dayChangePct,
                candles = nextCandles,
                latestLiveBar = nextLiveBar,
                liveBarUpdate = nextLiveBarUpdate
            )
            updated.copy(chartLegend = renderCrosshairLegend(updated))
        }
        if (applied) {
            hasLiveSpot = true
        }
    }

    private fun updateToggles(transform: ChartOverlayToggles.() -> ChartOverlayToggles) {
        var studyTogglesChanged = false
        _state.update { cur ->
            val prev = cur.overlayToggles
            val next = prev.transform()
            studyTogglesChanged = prev.ema9 != next.ema9 ||
                prev.ema21 != next.ema21 ||
                prev.sma50 != next.sma50 ||
                prev.sma200 != next.sma200 ||
                prev.rma != next.rma ||
                prev.vwap != next.vwap ||
                prev.rsiMode != next.rsiMode
            val updated = cur.copy(overlayToggles = next)
            val (overlays, origin) = rebuildAnalyzerOverlaysForState(updated)
            val withOverlays = updated.copy(
                analyzerChartOverlays = overlays,
                analyzerOverlayOrigin = origin,
                analyzerOverlaysJson = ChartRenderPipeline.serializeAnalyzerOverlays(overlays)
            )
            val withLines = withOverlays.copy(combinedPriceLines = buildCombinedPriceLines(withOverlays))
            withLines.copy(chartLegend = renderCrosshairLegend(withLines))
        }
        if (studyTogglesChanged && _state.value.candles.isNotEmpty()) {
            scheduleChartRender(
                rebuildChartData = false,
                fitContent = false,
                recomputeCustomScripts = false
            )
        }
    }

    private fun renderCrosshairLegend(state: MarketDetailUiState): ChartLegendSnapshot =
        chartRenderPipeline.renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = state.candles,
                timeframe = state.timeframe,
                chartTimezone = state.chartTimezone,
                overlayToggles = state.overlayToggles,
                computedStudies = state.computedStudies,
                computedCustomStudies = state.computedCustomStudies,
                analyzerOverlays = state.analyzerChartOverlays,
                baseOverlayPriceLines = state.baseOverlayPriceLines,
                crosshair = state.crosshair
            )
        )

    private fun buildCombinedPriceLines(
        state: MarketDetailUiState,
        chandelier: ChandelierTelemetryUiModel? = state.chandelierTelemetry
    ): List<JsPriceLine> {
        val chandelierLine = ChartRenderPipeline.buildChandelierStopPriceLine(
            activeStop = chandelier?.activeStop,
            enabled = state.overlayToggles.showChandelierStop
        )
        val effectiveBaseLines = ChartRenderPipeline.resolveEffectiveBasePriceLines(
            baseLines = state.baseOverlayPriceLines,
            analyzerOverlays = state.analyzerChartOverlays,
            chandelierStopLine = chandelierLine
        )
        val strategyLines = state.previewStrategyLines.mapNotNull { line ->
            if (!line.price.isFinite() || line.price <= 0.0) return@mapNotNull null
            val roundedPrice = if (kotlin.math.abs(line.price) >= 1_000_000_000.0) {
                kotlin.math.round(line.price)
            } else {
                kotlin.math.round(line.price * 10_000.0) / 10_000.0
            }
            if (!roundedPrice.isFinite() || roundedPrice <= 0.0) return@mapNotNull null
            JsPriceLine(
                price = roundedPrice,
                color = if (line.isBreakeven) "#FFB300" else "#A78BFA",
                lineWidth = if (line.isBreakeven) 2 else 1,
                dashed = true,
                title = line.label
            )
        }
        return effectiveBaseLines + strategyLines
    }

    private fun rebuildAnalyzerOverlaysForState(
        state: MarketDetailUiState,
        mode: ExecutionMode = state.executionMode,
        accountHash: String? = latestAccountSummary?.accountHash,
        positions: List<Position> = latestUnderlyingPositions
    ): Pair<AnalyzerChartOverlaysPayload?, MarketDataOrigin> {
        val toggles = state.overlayToggles
        if (!toggles.anyAnalyzerOverlayEnabled) {
            return null to MarketDataOrigin.NONE
        }
        val report = state.signalsReport ?: return null to MarketDataOrigin.NONE
        if (!matchesSymbol(report.symbol, state.symbol)) {
            return null to MarketDataOrigin.NONE
        }
        if (mode == ExecutionMode.LIVE && report.origin != MarketDataOrigin.LIVE) {
            return null to MarketDataOrigin.NONE
        }
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        val normalizedTarget = SchwabSymbolNormalizer.toDisplaySymbol(state.symbol)
        val hasMatchingEquity = positions.any { pos ->
            SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                .equals(normalizedTarget, ignoreCase = true) &&
                pos.category == AssetCategory.EQUITY &&
                pos.averageCost > BigDecimal.ZERO &&
                (mode == ExecutionMode.SHADOW || !pos.isShadowPosition)
        }
        val allowPositionCostLine = !report.origin.isDemo &&
            hasMatchingEquity &&
            (mode == ExecutionMode.SHADOW || !isShadowAccount)
        val payload = AnalyzerChartOverlayBuilder.build(
            symbol = state.symbol,
            report = report,
            isIntradayTimeframe = state.timeframe.isIntraday,
            showZones = toggles.showAnalyzerZones,
            showAvwaps = toggles.showAnalyzerAvwap,
            showInvalidationLevels = toggles.showAnalyzerLevels,
            allowPositionCostLine = allowPositionCostLine
        )
        return payload to report.origin
    }

    private fun recomputeChandelierTelemetry() {
        val snap = _state.value
        val loadGen = tickerLoadGeneration.get()
        val targetSymbol = snap.symbol
        val candles = snap.candles
        val timeframe = snap.timeframe
        val mode = snap.executionMode
        val anchorMode = snap.chandelierAnchorMode
        val accountHash = latestAccountSummary?.accountHash
        val positions = latestUnderlyingPositions.toList()

        chandelierComputeJob?.cancel()
        if (candles.isEmpty()) {
            _state.update { cur ->
                val updated = cur.copy(chandelierTelemetry = null)
                updated.copy(combinedPriceLines = buildCombinedPriceLines(updated))
            }
            return
        }
        val activeStudiesSnap = snap.activeStudies
        val customOutputsSnap = snap.computedCustomStudies
        val togglesSnap = snap.overlayToggles
        val themeSnap = currentThemeType
        val timezoneSnap = snap.chartTimezone
        val analyzerOverlaysSnap = snap.analyzerChartOverlays
        val baseLinesSnap = snap.baseOverlayPriceLines
        val previewLinesSnap = snap.previewStrategyLines
        chandelierComputeJob = viewModelScope.launch {
            try {
                val renderSnapshot = withContext(defaultDispatcher) {
                    chartRenderPipeline.render(
                        ChartRenderRequest(
                            candles = candles,
                            timeframe = timeframe,
                            themeType = themeSnap,
                            chartTimezone = timezoneSnap,
                            overlayToggles = togglesSnap,
                            activeStudies = activeStudiesSnap,
                            customStudies = customOutputsSnap,
                            analyzerOverlays = analyzerOverlaysSnap,
                            baseOverlayPriceLines = baseLinesSnap,
                            previewStrategyLines = previewLinesSnap,
                            executionMode = mode,
                            accountHash = accountHash,
                            positions = positions,
                            chandelierAnchorMode = anchorMode,
                            fitContent = false,
                            rebuildChartData = false,
                            existingMinEpochSeconds = activeBridgeMinEpochSeconds,
                            precomputedChandelier = null,
                            computeChandelier = true
                        )
                    )
                }
                if (loadGen != tickerLoadGeneration.get() ||
                    !matchesSymbol(_state.value.symbol, targetSymbol)
                ) {
                    return@launch
                }
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() ||
                        !matchesSymbol(latest.symbol, targetSymbol) ||
                        latest.timeframe != timeframe ||
                        latest.chandelierAnchorMode != anchorMode ||
                        latest.executionMode != mode
                    ) {
                        latest
                    } else {
                        val updated = latest.copy(chandelierTelemetry = renderSnapshot.chandelierTelemetry)
                        updated.copy(combinedPriceLines = buildCombinedPriceLines(updated))
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun resolveThinkScriptCoordinator(): ThinkScriptExecutionCoordinator =
        thinkScriptExecutionCoordinator ?: ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepository,
            evaluator = thinkScriptEvaluator,
            ioDispatcher = defaultDispatcher,
            defaultDispatcher = defaultDispatcher
        )

    private suspend fun evaluateEnabledCustomStudies(
        symbol: String,
        timeframe: ChartTimeframe,
        isDemoMode: Boolean,
        candles: List<ChartCandle>,
        scripts: List<CustomThinkScriptStudy>
    ): CustomStudiesEvalBatch {
        if (candles.isEmpty() || scripts.isEmpty()) {
            return CustomStudiesEvalBatch(emptyList(), emptyMap())
        }
        val batch = resolveThinkScriptCoordinator().evaluateScripts(
            symbol = symbol,
            timeframe = timeframe,
            primaryCandles = candles,
            isDemoMode = isDemoMode,
            scripts = scripts,
            options = CHART_THINK_SCRIPT_OPTIONS
        )
        return CustomStudiesEvalBatch(batch.outputs, batch.diagnosticsById)
    }

    private fun formatLowerPaneCapWarning(skippedNames: List<String>): String? {
        if (skippedNames.isEmpty()) return null
        val maxPanes = StudyWorkspaceManager.MAX_LOWER_PANES
        return "Lower pane limit ($maxPanes/$maxPanes) reached; skipped: ${skippedNames.joinToString(", ")}"
    }

    private data class CustomStudiesEvalBatch(
        val outputs: List<ComputedCustomThinkScriptOutput>,
        val diagnosticsById: Map<String, List<ThinkScriptDiagnostic>>
    )

    private data class ChartComputationOutputs(
        val computedStudies: List<ComputedStudyOutput>,
        val computedCustomStudies: List<ComputedCustomThinkScriptOutput>,
        val customDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>>,
        val customLowerPaneCapWarning: String?,
        val renderSnapshot: ChartRenderSnapshot?
    )

    private fun postMessage(msg: String) {
        _state.update { it.copy(snackbarMessage = msg) }
    }

    private fun sanitizeTicker(raw: String): String {
        val clean = SchwabSymbolNormalizer.toDisplaySymbol(raw)
        return if (clean.isNotBlank() && !clean.contains("..") && TICKER_REGEX.matches(clean)) {
            clean
        } else {
            "SPY"
        }
    }

    private fun matchesSymbol(a: String?, b: String?): Boolean {
        if (a.isNullOrBlank() || b.isNullOrBlank()) return false
        return SchwabSymbolNormalizer.toDisplaySymbol(a)
            .equals(SchwabSymbolNormalizer.toDisplaySymbol(b), ignoreCase = true)
    }

    companion object {
        const val LIVE_CHAIN_UNAVAILABLE_MSG =
            "Live option chain unavailable — retry or switch to Shadow Mode."
        const val LIVE_SIGNALS_UNAVAILABLE_MSG =
            "Live signals unavailable — retry or switch to Shadow Mode."
        const val LIVE_DEMO_STAGING_BLOCKED_MSG =
            "Live staging blocked: demo option data is active. Reload live data or switch to Shadow Mode."
        private const val QUOTE_POLL_INTERVAL_MS = 5_000L
        private const val SIGNALS_RTH_REFRESH_INTERVAL_MS = 15 * 60_000L
        private val CHART_THINK_SCRIPT_OPTIONS = ThinkScriptEvalOptions(allowLookAhead = true)
        private val TICKER_REGEX = Regex("""^[A-Z0-9](?:[A-Z0-9.\-]{0,14}[A-Z0-9])?$""")
    }
}
