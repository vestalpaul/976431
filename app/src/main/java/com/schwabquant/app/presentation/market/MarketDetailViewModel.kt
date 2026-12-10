package com.schwabquant.app.presentation.market

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.OptimizerDeepAnalysisFormatter
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.AssembledSpreadResult
import com.schwabquant.app.core.quant.ChainColumnPreset
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartIndicatorBundle
import com.schwabquant.app.core.quant.ChartIndicatorCalculator
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.ChartTimezoneOption
import com.schwabquant.app.core.quant.IndicatorPoint
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.OptionChainParser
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
import com.schwabquant.app.core.quant.chandelier.ChandelierBar
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierEvent
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTickRounder
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyBarInput
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.studies.StudySet
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnostic
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalOptions
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabQuoteNormalizer
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.data.repository.DemoChartCandleProvider
import com.schwabquant.app.data.repository.DemoOptionChainProvider
import com.schwabquant.app.data.repository.ThinkScriptExecutionCoordinator
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartStrategyOverlayLine
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketNewsFeedResult
import com.schwabquant.app.domain.model.MarketRegime
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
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
import com.schwabquant.app.domain.model.ShortCallEvaluationResult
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
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.LoadStockAnalyzerSignalsUseCase
import com.schwabquant.app.domain.usecase.ValidatePmccStructureUseCase
import com.schwabquant.app.presentation.dashboard.OptimalShortCallSheetState
import com.schwabquant.app.presentation.market.chart.ChartBridgePayloadBuilder
import com.schwabquant.app.presentation.market.chart.ChartLegendFormatter
import com.schwabquant.app.presentation.market.chart.ChartLegendInput
import com.schwabquant.app.presentation.market.chart.ChartLegendItem
import com.schwabquant.app.presentation.market.chart.ChartLegendSnapshot
import com.schwabquant.app.presentation.market.chart.ChartOverlayToggles
import com.schwabquant.app.presentation.market.chart.ChartThemeMapper
import com.schwabquant.app.presentation.market.chart.ComputedCustomThinkScriptOutput
import com.schwabquant.app.presentation.market.chart.CrosshairTelemetry
import com.schwabquant.app.presentation.market.chart.JsPriceLine
import com.schwabquant.app.presentation.market.chart.RsiPaneMode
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.abs

enum class MarketDetailTab(val label: String) {
    CHART("Chart"),
    OPTIONS_CHAIN("Chain"),
    OPTIMIZER("Optimizer"),
    SIGNALS("Signals")
}

typealias MarketDataOrigin = com.schwabquant.app.domain.model.MarketDataOrigin

data class ChandelierTelemetryUiModel(
    val side: PositionSide,
    val anchorMode: ChandelierAnchorMode,
    val phase: ChandelierPhase,
    val activeStop: Double,
    val entryReferencePrice: Double,
    val initialStop: Double,
    val peakR: Double,
    val activeK: Double,
    val atr: Double?,
    val atrReady: Boolean,
    val atrPeriod: Int,
    val stopDistancePct: Double?,
    val isPositionAnchored: Boolean,
    val triggered: Boolean
)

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
    val indicators: ChartIndicatorBundle = ChartIndicatorBundle(),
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
    val previewStrategyLabel: String? = null,
    val previewStrategyLines: List<ChartStrategyOverlayLine> = emptyList(),
    val baseOverlayPriceLines: List<JsPriceLine> = emptyList(),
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
    val customStudyDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>> = emptyMap(),
    val customLowerPaneCapWarning: String? = null,
    val newsFeed: MarketNewsFeedResult? = null,
    val isLoadingNews: Boolean = false,
    val newsErrorMessage: String? = null,
    val chandelierAnchorMode: ChandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
    val chandelierTelemetry: ChandelierTelemetryUiModel? = null,
    val snackbarMessage: String? = null
) {
    val isShowingDemoData: Boolean
        get() = chainDataOrigin == MarketDataOrigin.DEMO ||
            chartDataOrigin == MarketDataOrigin.DEMO ||
            signalsDataOrigin == MarketDataOrigin.DEMO ||
            analyzerOverlayOrigin == MarketDataOrigin.DEMO
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class MarketDetailViewModel(
    savedStateHandle: SavedStateHandle,
    private val marketDataRepository: MarketDataRepository,
    private val optionChainParser: OptionChainParser,
    private val volRankCalculator: VolRankCalculator,
    private val indicatorCalculator: ChartIndicatorCalculator,
    private val demoChartCandleProvider: DemoChartCandleProvider,
    private val demoOptionChainProvider: DemoOptionChainProvider,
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
    private val validatePmccStructureUseCase: ValidatePmccStructureUseCase = ValidatePmccStructureUseCase(),
    private val evaluateOptimalShortCallsUseCase: EvaluateOptimalShortCallsUseCase = EvaluateOptimalShortCallsUseCase(),
    private val pmccShortCallHandoffFormatter: PmccShortCallHandoffFormatter = PmccShortCallHandoffFormatter(),
    private val pmccLedgerRepository: PmccLedgerRepository? = null,
    private val loadStockAnalyzerSignalsUseCase: LoadStockAnalyzerSignalsUseCase? = null,
    private val stockAnalyzerEngine: StockAnalyzerEngine? = null,
    private val toSStudyEngine: ToSStudyEngine = ToSStudyEngine(),
    private val marketNewsRepository: MarketNewsRepository? = null,
    private val customThinkScriptRepository: CustomThinkScriptRepository? = null,
    private val thinkScriptEvaluator: ThinkScriptEvaluator = ThinkScriptEvaluator(),
    private val thinkScriptExecutionCoordinator: ThinkScriptExecutionCoordinator? = null,
    internal var nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) : ViewModel() {

    @Inject
    constructor(
        savedStateHandle: SavedStateHandle,
        marketDataRepository: MarketDataRepository,
        optionChainParser: OptionChainParser,
        volRankCalculator: VolRankCalculator,
        indicatorCalculator: ChartIndicatorCalculator,
        demoChartCandleProvider: DemoChartCandleProvider,
        demoOptionChainProvider: DemoOptionChainProvider,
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
        validatePmccStructureUseCase: ValidatePmccStructureUseCase,
        evaluateOptimalShortCallsUseCase: EvaluateOptimalShortCallsUseCase,
        pmccShortCallHandoffFormatter: PmccShortCallHandoffFormatter,
        pmccLedgerRepository: PmccLedgerRepository,
        loadStockAnalyzerSignalsUseCase: LoadStockAnalyzerSignalsUseCase,
        stockAnalyzerEngine: StockAnalyzerEngine,
        toSStudyEngine: ToSStudyEngine,
        marketNewsRepository: MarketNewsRepository,
        customThinkScriptRepository: CustomThinkScriptRepository,
        thinkScriptEvaluator: ThinkScriptEvaluator,
        thinkScriptExecutionCoordinator: ThinkScriptExecutionCoordinator
    ) : this(
        savedStateHandle = savedStateHandle,
        marketDataRepository = marketDataRepository,
        optionChainParser = optionChainParser,
        volRankCalculator = volRankCalculator,
        indicatorCalculator = indicatorCalculator,
        demoChartCandleProvider = demoChartCandleProvider,
        demoOptionChainProvider = demoOptionChainProvider,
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
        validatePmccStructureUseCase = validatePmccStructureUseCase,
        evaluateOptimalShortCallsUseCase = evaluateOptimalShortCallsUseCase,
        pmccShortCallHandoffFormatter = pmccShortCallHandoffFormatter,
        pmccLedgerRepository = pmccLedgerRepository as PmccLedgerRepository?,
        loadStockAnalyzerSignalsUseCase = loadStockAnalyzerSignalsUseCase as LoadStockAnalyzerSignalsUseCase?,
        stockAnalyzerEngine = stockAnalyzerEngine as StockAnalyzerEngine?,
        toSStudyEngine = toSStudyEngine,
        marketNewsRepository = marketNewsRepository as MarketNewsRepository?,
        customThinkScriptRepository = customThinkScriptRepository as CustomThinkScriptRepository?,
        thinkScriptEvaluator = thinkScriptEvaluator,
        thinkScriptExecutionCoordinator = thinkScriptExecutionCoordinator as ThinkScriptExecutionCoordinator?,
        nowEpochMsProvider = System::currentTimeMillis,
        defaultDispatcher = Dispatchers.Default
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
            chartResetCounter = 0,
            indicators = ChartIndicatorBundle()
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
    private var bridgeSerializeJob: Job? = null
    private var chandelierComputeJob: Job? = null
    private var newsLoadJob: Job? = null
    private var isScreenVisible = false
    private var currentThemeType: AppThemeType = AppThemeType.OLED_NIGHT
    private var activeBridgeMinEpochSeconds: Long? = null
    private val studySetsJsonCodec = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    init {
        observeSelectedTheme()
        observeChartTimezone()
        observeStudySets()
        observeCustomThinkScriptStudies()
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
        bridgeSerializeJob?.cancel()
        chandelierComputeJob?.cancel()
        newsLoadJob?.cancel()
        activeBridgeMinEpochSeconds = null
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
        _state.update { cur ->
            cur.copy(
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
                indicators = ChartIndicatorBundle(),
                computedStudies = emptyList(),
                computedCustomStudies = emptyList(),
                customStudyDiagnosticsById = emptyMap(),
                customLowerPaneCapWarning = null,
                chartDataJson = null,
                studiesPayloadJson = null,
                latestLiveBar = null,
                chartResetCounter = cur.chartResetCounter + 1,
                chainBoard = null,
                optimizationReport = null,
                chainErrorMessage = null,
                previewStrategyLabel = null,
                previewStrategyLines = emptyList(),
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
            ).withUpdatedLegend()
        }
        activeSymbolFlow.value = clean
        updateOverlaySubscriptionState()
        loadTicker(clean, forceRefresh = false)
    }

    fun selectTimeframe(timeframe: ChartTimeframe) {
        if (_state.value.timeframe == timeframe) return
        studyComputeJob?.cancel()
        bridgeSerializeJob?.cancel()
        chandelierComputeJob?.cancel()
        activeBridgeMinEpochSeconds = null
        _state.update { cur ->
            val updated = cur.copy(timeframe = timeframe, crosshair = CrosshairTelemetry())
            val (overlays, origin) = rebuildAnalyzerOverlaysForState(updated)
            updated.copy(
                analyzerChartOverlays = overlays,
                analyzerOverlayOrigin = origin,
                analyzerOverlaysJson = ChartBridgePayloadBuilder.serializeAnalyzerOverlays(overlays)
            ).withUpdatedLegend()
        }
        loadCandles(_state.value.symbol, timeframe, forceRefresh = false)
    }

    fun setChartTimezone(storedId: String) {
        viewModelScope.launch {
            preferences.setChartTimezoneId(storedId)
        }
    }

    fun selectStudySet(setId: String) {
        val targetSet = _state.value.studySets.firstOrNull { it.id == setId } ?: return
        val capped = ToSStudyCatalog.enforceLowerPaneCap(targetSet.studies)
        _state.update { cur ->
            cur.copy(
                activeStudySetId = targetSet.id,
                activeStudies = capped
            )
        }
        recomputeActiveStudies()
        viewModelScope.launch {
            preferences.setActiveStudySetId(targetSet.id)
        }
    }

    fun addStudy(type: StudyType) {
        val meta = ToSStudyCatalog.metadataFor(type)
        val curState = _state.value
        val curStudies = curState.activeStudies
        if (meta.defaultPane == StudyPane.LOWER &&
            activeCombinedLowerPaneCount(curState) >= MAX_LOWER_PANES
        ) {
            postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
            return
        }
        val instanceId = "study_${type.name.lowercase(Locale.US)}_${nowEpochMsProvider()}_${curStudies.size}"
        val nextStudy = ToSStudyCatalog.createDefaultInstance(type = type, instanceId = instanceId)
        val updatedStudies = ToSStudyCatalog.enforceLowerPaneCap(curStudies + nextStudy, MAX_LOWER_PANES)
        applyActiveStudiesMutation(updatedStudies)
    }

    fun toggleStudyEnabled(instanceId: String) {
        val curState = _state.value
        val curStudies = curState.activeStudies
        val target = curStudies.firstOrNull { it.instanceId == instanceId } ?: return
        if (!target.enabled &&
            target.pane == StudyPane.LOWER &&
            activeCombinedLowerPaneCount(curState) >= MAX_LOWER_PANES
        ) {
            postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
            return
        }
        val updatedStudies = ToSStudyCatalog.enforceLowerPaneCap(
            curStudies.map { if (it.instanceId == instanceId) it.copy(enabled = !it.enabled) else it },
            MAX_LOWER_PANES
        )
        applyActiveStudiesMutation(updatedStudies)
    }

    fun updateStudyInstance(updated: StudyInstance) {
        val curStudies = _state.value.activeStudies
        val replaced = curStudies.map { if (it.instanceId == updated.instanceId) updated else it }
        val capped = ToSStudyCatalog.enforceLowerPaneCap(replaced, MAX_LOWER_PANES)
        applyActiveStudiesMutation(capped)
    }

    fun removeStudy(instanceId: String) {
        val updatedStudies = _state.value.activeStudies.filterNot { it.instanceId == instanceId }
        applyActiveStudiesMutation(updatedStudies)
    }

    fun saveCurrentStudySet() {
        val cur = _state.value
        val activeId = cur.activeStudySetId
        val activeSet = cur.studySets.firstOrNull { it.id == activeId } ?: return
        val updatedSet = activeSet.copy(studies = cur.activeStudies)
        val updatedSets = cur.studySets.map { if (it.id == activeId) updatedSet else it }
        _state.update { it.copy(studySets = updatedSets) }
        persistCustomStudySets(updatedSets, activeId)
        postMessage("Saved study set \"${updatedSet.name}\".")
    }

    fun saveStudySetAs(name: String) {
        val cleanName = name.trim()
        if (cleanName.isEmpty()) return
        val cur = _state.value
        val newId = "custom_${nowEpochMsProvider()}"
        val newSet = StudySet(
            id = newId,
            name = cleanName,
            isBuiltIn = false,
            studies = cur.activeStudies
        )
        val updatedSets = cur.studySets + newSet
        _state.update {
            it.copy(
                studySets = updatedSets,
                activeStudySetId = newId
            )
        }
        persistCustomStudySets(updatedSets, newId)
        postMessage("Saved new study set \"$cleanName\".")
    }

    fun deleteStudySet(setId: String) {
        val cur = _state.value
        val target = cur.studySets.firstOrNull { it.id == setId } ?: return
        if (target.isBuiltIn) {
            postMessage("Built-in presets cannot be deleted. Use Reset to restore defaults.")
            return
        }
        val remaining = cur.studySets.filterNot { it.id == setId }
        val nextActive = if (cur.activeStudySetId == setId) {
            remaining.firstOrNull { it.id == ToSStudyCatalog.DEFAULT_SWING_SET_ID } ?: remaining.first()
        } else {
            remaining.firstOrNull { it.id == cur.activeStudySetId } ?: remaining.first()
        }
        val capped = ToSStudyCatalog.enforceLowerPaneCap(nextActive.studies, MAX_LOWER_PANES)
        _state.update {
            it.copy(
                studySets = remaining,
                activeStudySetId = nextActive.id,
                activeStudies = capped
            )
        }
        recomputeActiveStudies()
        persistCustomStudySets(remaining, nextActive.id)
    }

    fun resetStudySetsToDefaults() {
        val builtIns = ToSStudyCatalog.builtInStudySets()
        val defaultSet = builtIns.first()
        _state.update {
            it.copy(
                studySets = builtIns,
                activeStudySetId = defaultSet.id,
                activeStudies = ToSStudyCatalog.enforceLowerPaneCap(defaultSet.studies, MAX_LOWER_PANES)
            )
        }
        recomputeActiveStudies()
        persistCustomStudySets(builtIns, defaultSet.id)
        postMessage("Study sets reset to ThinkorSwim defaults.")
    }

    fun validateThinkScript(sourceCode: String): ThinkScriptValidationResult =
        thinkScriptEvaluator.validate(sourceCode, CHART_THINK_SCRIPT_OPTIONS)

    fun saveCustomThinkScriptStudy(study: CustomThinkScriptStudy) {
        val repo = customThinkScriptRepository ?: return
        viewModelScope.launch {
            repo.upsertStudy(study)
                .onSuccess { saved ->
                    postMessage("Saved script \"${saved.name}\".")
                }
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to save custom script.")
                }
        }
    }

    fun toggleCustomThinkScriptStudy(studyId: String) {
        val repo = customThinkScriptRepository ?: return
        val cur = _state.value
        val target = cur.customThinkScriptStudies.firstOrNull { it.id == studyId } ?: return
        if (!target.isEnabled) {
            val validation = thinkScriptEvaluator.validate(target.sourceCode, CHART_THINK_SCRIPT_OPTIONS)
            if (!validation.hasErrors &&
                validation.placement == ThinkScriptPlacement.LOWER &&
                activeCombinedLowerPaneCount(cur) >= MAX_LOWER_PANES
            ) {
                postMessage("Maximum $MAX_LOWER_PANES lower subgraph panes allowed (3/3 active).")
                return
            }
        }
        viewModelScope.launch {
            repo.setStudyEnabled(studyId, !target.isEnabled)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to update custom script.")
                }
        }
    }

    fun updateCustomThinkScriptInputs(studyId: String, overrides: Map<String, String>) {
        val repo = customThinkScriptRepository ?: return
        viewModelScope.launch {
            repo.updateInputOverrides(studyId, overrides)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to update script inputs.")
                }
        }
    }

    fun deleteCustomThinkScriptStudy(studyId: String) {
        val repo = customThinkScriptRepository ?: return
        viewModelScope.launch {
            repo.deleteStudy(studyId)
                .onFailure { t ->
                    if (t is CancellationException) throw t
                    postMessage(t.message ?: "Unable to delete custom script.")
                }
        }
    }

    fun importCustomThinkScript(name: String, sourceCode: String): ThinkScriptValidationResult {
        val validation = thinkScriptEvaluator.validate(sourceCode, CHART_THINK_SCRIPT_OPTIONS)
        if (!validation.hasErrors) {
            val cleanName = name.trim().ifBlank { "Imported Script" }
            val newStudy = CustomThinkScriptStudy(
                id = "ts_${nowEpochMsProvider()}_${_state.value.customThinkScriptStudies.size}",
                name = cleanName,
                sourceCode = sourceCode,
                isEnabled = true,
                inputOverrides = emptyMap(),
                updatedAtEpochMillis = nowEpochMsProvider()
            )
            saveCustomThinkScriptStudy(newStudy)
        }
        return validation
    }

    fun showCustomScriptMessage(message: String) {
        postMessage(message)
    }

    private fun activeCombinedLowerPaneCount(state: MarketDetailUiState): Int {
        val tosLower = state.activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
        val customLower = state.customThinkScriptStudies.count { script ->
            script.isEnabled && !thinkScriptEvaluator.validate(script.sourceCode, CHART_THINK_SCRIPT_OPTIONS).let {
                it.hasErrors || it.placement != ThinkScriptPlacement.LOWER
            }
        }
        return tosLower + customLower
    }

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
        _state.update { it.copy(crosshair = telemetry).withUpdatedLegend() }
    }

    fun clearStrategyOverlay() {
        _state.update {
            it.copy(
                previewStrategyLabel = null,
                previewStrategyLines = emptyList()
            )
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
        _state.update {
            it.copy(
                activeTab = MarketDetailTab.CHART,
                previewStrategyLabel = "${candidate.strategyType.shortLabel}: ${candidate.summaryLine}",
                previewStrategyLines = candidate.toChartOverlayLines()
            )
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
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            val loadGen = tickerLoadGeneration.get()
            val filterConfig = cur.shortCallFinderState
                ?.takeIf { it.leapsLeg.symbol == leaps.symbol }
                ?.filterConfig
                ?: ShortCallFilterConfig()
            val (resolvedShortLeg, uncoveredLots) = resolveLeapsRollContext(leaps)
            val isChainLive = latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData
            val authState = authRepository.observeAuthState().first()
            val canAttemptLiveFetch = authState.status == OAuthStatus.AUTHENTICATED ||
                authState.status == OAuthStatus.REFRESH_EXPIRING_SOON
            val cachedChain = latestParsedChain?.takeIf {
                matchesSymbol(it.symbol, cur.symbol) &&
                    matchesSymbol(it.symbol, leaps.underlying) &&
                    it.calls.isNotEmpty() &&
                    (isChainLive || (activeMode != ExecutionMode.LIVE && !canAttemptLiveFetch))
            }
            val demoFallbackChain = latestParsedChain?.takeIf {
                activeMode != ExecutionMode.LIVE &&
                    matchesSymbol(it.symbol, cur.symbol) &&
                    matchesSymbol(it.symbol, leaps.underlying) &&
                    it.calls.isNotEmpty()
            }
            if (cachedChain != null) {
                val blockedReason = computeStagingBlockedReason(
                    mode = activeMode,
                    accountHash = latestAccountSummary?.accountHash,
                    isLiveData = activeMode != ExecutionMode.LIVE || isChainLive
                )
                val evaluated = evaluateHeldLeapsWithChain(
                    leaps = leaps,
                    currentShortLeg = resolvedShortLeg,
                    chain = cachedChain,
                    config = filterConfig
                )
                _state.update { latest ->
                    latest.copy(
                        shortCallFinderState = OptimalShortCallSheetState(
                            leapsLeg = leaps,
                            currentShortLeg = resolvedShortLeg,
                            filterConfig = filterConfig,
                            isLoading = false,
                            errorMessage = null,
                            result = evaluated,
                            availableUncoveredLots = uncoveredLots,
                            stagingBlockedReason = blockedReason
                        )
                    )
                }
                return@launch
            }

            val initialBlockedReason = computeStagingBlockedReason(
                mode = activeMode,
                accountHash = latestAccountSummary?.accountHash,
                isLiveData = activeMode != ExecutionMode.LIVE || isChainLive
            )
            _state.update { latest ->
                latest.copy(
                    shortCallFinderState = OptimalShortCallSheetState(
                        leapsLeg = leaps,
                        currentShortLeg = resolvedShortLeg,
                        filterConfig = filterConfig,
                        isLoading = true,
                        errorMessage = null,
                        result = null,
                        availableUncoveredLots = uncoveredLots,
                        stagingBlockedReason = initialBlockedReason
                    )
                )
            }
            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leaps.underlying)
            val divYield = latestUnderlyingPositions
                .firstOrNull { (it.divYield ?: 0.0) > 0.0 }
                ?.divYield ?: 0.0
            val chainResult = marketDataRepository.getSingleTickerOptionChain(
                symbol = cleanUnderlying,
                forceRefresh = false
            )
            val parsedChain = chainResult.getOrNull()?.let { dto ->
                optionChainParser.parse(dto, divYield = divYield, fetchedAtEpochMs = nowEpochMsProvider())
            }?.takeIf {
                it.calls.isNotEmpty() &&
                    it.underlyingPrice > 0.0 &&
                    matchesSymbol(it.symbol, cleanUnderlying)
            }
            if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, cleanUnderlying)) {
                return@launch
            }
            if (parsedChain == null) {
                val failMode = preferences.executionMode.first()
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, cleanUnderlying)) {
                    return@launch
                }
                val currentSheet = _state.value.shortCallFinderState
                if (currentSheet == null || currentSheet.leapsLeg.symbol != leaps.symbol) return@launch
                if (failMode != ExecutionMode.LIVE && demoFallbackChain != null) {
                    val evaluated = evaluateHeldLeapsWithChain(
                        leaps = leaps,
                        currentShortLeg = currentSheet.currentShortLeg,
                        chain = demoFallbackChain,
                        config = currentSheet.filterConfig
                    )
                    _state.update { latest ->
                        latest.copy(
                            shortCallFinderState = (latest.shortCallFinderState ?: currentSheet).copy(
                                isLoading = false,
                                errorMessage = null,
                                result = evaluated
                            )
                        )
                    }
                    return@launch
                }
                val errMsg = if (failMode == ExecutionMode.LIVE) {
                    LIVE_CHAIN_UNAVAILABLE_MSG
                } else {
                    chainResult.exceptionOrNull()?.message ?: "Unable to load $cleanUnderlying option chain."
                }
                _state.update { latest ->
                    val targetSheet = latest.shortCallFinderState ?: currentSheet
                    latest.copy(
                        shortCallFinderState = targetSheet.copy(
                            isLoading = false,
                            errorMessage = errMsg,
                            result = null,
                            stagingBlockedReason = if (failMode == ExecutionMode.LIVE) {
                                LIVE_DEMO_STAGING_BLOCKED_MSG
                            } else {
                                targetSheet.stagingBlockedReason
                            }
                        )
                    )
                }
                return@launch
            }
            val rebuiltBoard = withContext(defaultDispatcher) {
                chainBoardBuilder.buildBoard(parsedChain, _state.value.strikeWindow)
            }
            val commitMode = preferences.executionMode.first()
            if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, cleanUnderlying)) {
                return@launch
            }
            val commitSheet = _state.value.shortCallFinderState
            if (commitSheet == null || commitSheet.leapsLeg.symbol != leaps.symbol) return@launch
            latestParsedChain = parsedChain
            latestChainOrigin = MarketDataOrigin.LIVE
            hasLiveSpot = true
            val refreshedBlocked = computeStagingBlockedReason(
                mode = commitMode,
                accountHash = latestAccountSummary?.accountHash,
                isLiveData = true
            )
            val evaluated = evaluateHeldLeapsWithChain(
                leaps = leaps,
                currentShortLeg = commitSheet.currentShortLeg,
                chain = parsedChain,
                config = commitSheet.filterConfig
            )
            _state.update { latest ->
                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, cleanUnderlying)) {
                    latest
                } else {
                    val targetSheet = latest.shortCallFinderState ?: commitSheet
                    latest.copy(
                        isLiveMarketData = true,
                        chainDataOrigin = MarketDataOrigin.LIVE,
                        isComputingOptimizer = true,
                        spotPrice = parsedChain.underlyingPrice.takeIf { it > 0.0 } ?: latest.spotPrice,
                        chainBoard = rebuiltBoard,
                        optimizationReport = null,
                        selectedSpreadLegs = emptyList(),
                        assembledSpreadPreview = null,
                        chainErrorMessage = null,
                        shortCallFinderState = targetSheet.copy(
                            isLoading = false,
                            errorMessage = null,
                            result = evaluated,
                            stagingBlockedReason = refreshedBlocked
                        )
                    )
                }
            }
            recomputeOptimizer(
                isDemoData = false,
                expectedGeneration = loadGen,
                expectedSymbol = cleanUnderlying
            )
        }
    }

    fun updateShortCallFilter(config: ShortCallFilterConfig) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            val current = cur.shortCallFinderState ?: return@launch
            val isChainLive = latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData
            val cachedChain = latestParsedChain?.takeIf {
                matchesSymbol(it.symbol, cur.symbol) &&
                    matchesSymbol(it.symbol, current.leapsLeg.underlying) &&
                    it.calls.isNotEmpty() &&
                    (activeMode != ExecutionMode.LIVE || isChainLive)
            }
            if (cachedChain != null) {
                val blockedReason = computeStagingBlockedReason(
                    mode = activeMode,
                    accountHash = latestAccountSummary?.accountHash,
                    isLiveData = activeMode != ExecutionMode.LIVE || isChainLive
                )
                val evaluated = evaluateHeldLeapsWithChain(
                    leaps = current.leapsLeg,
                    currentShortLeg = current.currentShortLeg,
                    chain = cachedChain,
                    config = config
                )
                _state.update { latest ->
                    val target = latest.shortCallFinderState ?: current
                    latest.copy(
                        shortCallFinderState = target.copy(
                            filterConfig = config,
                            isLoading = false,
                            errorMessage = null,
                            result = evaluated,
                            stagingBlockedReason = blockedReason
                        )
                    )
                }
            } else {
                _state.update { latest ->
                    val target = latest.shortCallFinderState ?: current
                    latest.copy(
                        shortCallFinderState = target.copy(filterConfig = config)
                    )
                }
                openHeldLeapsShortCallFinderFor(current.leapsLeg)
            }
        }
    }

    fun stageOptimalShortCall(candidate: OptimalShortCallCandidate) {
        val sheet = _state.value.shortCallFinderState ?: return
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val cur = _state.value
            if (cur.shortCallFinderState !== sheet || !matchesSymbol(sheet.leapsLeg.underlying, cur.symbol)) {
                postMessage("Stale short call candidate for ${sheet.leapsLeg.underlying}.")
                return@launch
            }
            val candidateInSheet = sheet.result?.candidates?.any {
                it.occSymbol.equals(candidate.occSymbol, ignoreCase = true)
            } == true
            val chain = latestParsedChain?.takeIf { matchesSymbol(it.symbol, cur.symbol) }
            val contractInActiveChain = chain?.calls?.any {
                it.symbol.equals(candidate.occSymbol, ignoreCase = true)
            } == true
            if (!candidateInSheet || !contractInActiveChain) {
                postMessage("Stale short call candidate for ${sheet.leapsLeg.underlying}.")
                return@launch
            }
            val acctHash = latestAccountSummary?.accountHash
            val isChainLive = cur.chainDataOrigin == MarketDataOrigin.LIVE &&
                latestChainOrigin == MarketDataOrigin.LIVE &&
                cur.isLiveMarketData
            val blocked = computeStagingBlockedReason(
                mode = activeMode,
                accountHash = acctHash,
                isLiveData = isChainLive
            )
            if (blocked != null) {
                _state.update { latest ->
                    latest.copy(
                        shortCallFinderState = (latest.shortCallFinderState ?: sheet).copy(stagingBlockedReason = blocked),
                        snackbarMessage = blocked
                    )
                }
                return@launch
            }
            val safeAcctHash = if (activeMode == ExecutionMode.LIVE) {
                acctHash
            } else {
                "SHADOW_PAPER"
            }
            val draft = evaluateOptimalShortCallsUseCase.buildOrderDraft(
                candidate = candidate,
                leapsLeg = sheet.leapsLeg,
                currentShortLeg = sheet.currentShortLeg,
                executionMode = activeMode,
                accountHash = safeAcctHash,
                availableUncoveredLots = sheet.availableUncoveredLots
            )
            stagedOrderHolder.stageDraft(draft)
            _state.update {
                it.copy(
                    shortCallFinderState = null,
                    snackbarMessage = "Staged ${candidate.occSymbol} (${activeMode.name}) in Order Ticket."
                )
            }
        }
    }

    fun copyShortCallAiPacket() {
        val result = _state.value.shortCallFinderState?.result ?: return
        val spot = _state.value.spotPrice.takeIf { it > 0.0 }
        val prompt = pmccShortCallHandoffFormatter.format(result, spotPrice = spot)
        val handoff = geminiHandoffManager.handoffPrompt(
            prompt = prompt,
            subject = "SchwabQuant ${result.leapsLeg.underlying} Optimal Short Call",
            sensitiveValuesToRedact = listOfNotNull(latestAccountSummary?.accountHash)
        )
        _state.update { it.copy(snackbarMessage = handoff.message) }
    }

    fun dismissOptimalShortCallFinder() {
        _state.update { it.copy(shortCallFinderState = null) }
    }

    private fun resolveLeapsRollContext(leaps: PmccOptionLeg): Pair<PmccOptionLeg?, Int> {
        val report = latestPmccReport
        val unhedgedMatch = report?.unhedgedLeaps?.firstOrNull {
            it.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (unhedgedMatch != null && unhedgedMatch.quantity > 0.0) {
            val lots = kotlin.math.abs(unhedgedMatch.quantity).let { kotlin.math.round(it).toInt() }.coerceAtLeast(1)
            return null to lots
        }
        val matchingPair = report?.pairs?.firstOrNull {
            it.longLeg.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (matchingPair != null) {
            return matchingPair.shortLeg to matchingPair.contracts.coerceAtLeast(1)
        }
        val fallbackLots = kotlin.math.abs(leaps.quantity).let { kotlin.math.round(it).toInt() }.coerceAtLeast(1)
        return null to fallbackLots
    }

    private fun computeStagingBlockedReason(
        mode: ExecutionMode,
        accountHash: String?,
        isLiveData: Boolean = _state.value.chainDataOrigin == MarketDataOrigin.LIVE &&
            latestChainOrigin == MarketDataOrigin.LIVE &&
            _state.value.isLiveMarketData
    ): String? {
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

    private fun evaluateHeldLeapsWithChain(
        leaps: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg?,
        chain: ParsedOptionChain,
        config: ShortCallFilterConfig
    ): ShortCallEvaluationResult {
        val closedCredits = latestClosedRollCredits[leaps.symbol]
        val exDivDate = latestUnderlyingPositions
            .firstNotNullOfOrNull { pos ->
                pos.divDate?.trim()?.takeIf { it.length >= 10 }?.let { raw ->
                    runCatching { LocalDate.parse(raw.substring(0, 10)) }.getOrNull()
                }
            }
        val upcomingDiv = latestUnderlyingPositions.firstNotNullOfOrNull {
            it.divAmount?.takeIf { amt -> amt > 0.0 }
        }
        val underlyingSpot = chain.underlyingPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: _state.value.spotPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: latestUnderlyingPositions.firstNotNullOfOrNull { it.underlyingSpot?.takeIf { s -> s.isFinite() && s > 0.0 } }
        val dividendYield = latestUnderlyingPositions.firstNotNullOfOrNull {
            it.divYield?.takeIf { d -> d.isFinite() && d >= 0.0 }
        } ?: 0.0
        return evaluateOptimalShortCallsUseCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain.calls,
            currentShortLeg = currentShortLeg,
            closedRollCreditsPerShare = closedCredits,
            config = config,
            exDivDate = exDivDate,
            upcomingDividendAmount = upcomingDiv,
            underlyingSpot = underlyingSpot,
            dividendYield = dividendYield
        )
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
        bridgeSerializeJob?.cancel()
        chandelierComputeJob?.cancel()
        newsLoadJob?.cancel()
        activeBridgeMinEpochSeconds = null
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
                if (currentThemeType != themeType) {
                    currentThemeType = themeType
                    if (_state.value.candles.isNotEmpty()) {
                        scheduleBridgeSerialization(
                            rebuildChartData = true,
                            rebuildStudies = true,
                            fitContent = false
                        )
                    }
                }
            }
        }
    }

    private fun observeChartTimezone() {
        viewModelScope.launch {
            preferences.chartTimezoneId.collect { rawId ->
                val resolved = ChartTimezoneCatalog.resolveOption(rawId)
                _state.update { it.copy(chartTimezone = resolved).withUpdatedLegend() }
            }
        }
    }

    private fun observeStudySets() {
        viewModelScope.launch {
            combine(
                preferences.customStudySetsJson,
                preferences.activeStudySetId
            ) { customJson, activeId ->
                customJson to activeId
            }.collect { (customJson, activeId) ->
                val builtIns = ToSStudyCatalog.builtInStudySets()
                val parsed = if (customJson.isNullOrBlank()) {
                    emptyList()
                } else {
                    runCatching {
                        studySetsJsonCodec.decodeFromString(
                            ListSerializer(StudySet.serializer()),
                            customJson
                        )
                    }.getOrDefault(emptyList())
                }
                val parsedById = parsed.associateBy { it.id }
                val mergedBuiltIns = builtIns.map { preset ->
                    parsedById[preset.id]?.copy(isBuiltIn = true, name = preset.name) ?: preset
                }
                val builtInIds = builtIns.mapTo(HashSet()) { it.id }
                val customOnly = parsed.filter { it.id !in builtInIds }.map { it.copy(isBuiltIn = false) }
                val mergedSets = mergedBuiltIns + customOnly
                val resolvedActive = mergedSets.firstOrNull { it.id == activeId } ?: mergedSets.first()
                val cappedStudies = ToSStudyCatalog.enforceLowerPaneCap(resolvedActive.studies, MAX_LOWER_PANES)

                _state.update { cur ->
                    cur.copy(
                        studySets = mergedSets,
                        activeStudySetId = resolvedActive.id,
                        activeStudies = cappedStudies
                    )
                }
                recomputeActiveStudies()
            }
        }
    }

    private fun observeCustomThinkScriptStudies() {
        val repo = customThinkScriptRepository ?: return
        viewModelScope.launch {
            repo.studies.collect { scripts ->
                _state.update { it.copy(customThinkScriptStudies = scripts) }
                recomputeActiveStudies()
            }
        }
    }

    private fun applyActiveStudiesMutation(updatedStudies: List<StudyInstance>) {
        val cur = _state.value
        val activeId = cur.activeStudySetId
        val updatedSets = cur.studySets.map { set ->
            if (set.id == activeId) set.copy(studies = updatedStudies) else set
        }
        _state.update { latest ->
            latest.copy(
                studySets = updatedSets,
                activeStudies = updatedStudies
            )
        }
        recomputeActiveStudies()
        persistCustomStudySets(updatedSets, activeId)
    }

    private fun persistCustomStudySets(sets: List<StudySet>, activeSetId: String) {
        val defaultMap = ToSStudyCatalog.builtInStudySets().associateBy { it.id }
        val toPersist = sets.filter { set ->
            !set.isBuiltIn || defaultMap[set.id] != set
        }
        val encoded = runCatching {
            studySetsJsonCodec.encodeToString(ListSerializer(StudySet.serializer()), toPersist)
        }.getOrNull() ?: return
        viewModelScope.launch {
            preferences.saveStudySets(customSetsJson = encoded, activeSetId = activeSetId)
        }
    }

    private fun recomputeActiveStudies() {
        val snap = _state.value
        if (snap.candles.isEmpty()) {
            studyComputeJob?.cancel()
            bridgeSerializeJob?.cancel()
            activeBridgeMinEpochSeconds = null
            _state.update {
                it.copy(
                    computedStudies = emptyList(),
                    computedCustomStudies = emptyList(),
                    customLowerPaneCapWarning = null,
                    studiesPayloadJson = null
                ).withUpdatedLegend()
            }
            return
        }
        val targetSymbol = snap.symbol
        val targetResetCounter = snap.chartResetCounter
        val targetTimeframe = snap.timeframe
        val studiesToCompute = snap.activeStudies
        val customStudiesToCompute = snap.customThinkScriptStudies
        val previousStudies = snap.computedStudies
        val candlesSnapshot = snap.candles
        val indicatorsSnapshot = snap.indicators
        val togglesSnapshot = snap.overlayToggles
        val themeSnapshot = ChartThemeMapper.fromAppTheme(currentThemeType)
        val zoneId = ChartTimeframeMapper.NEW_YORK_ZONE
        val gen = tickerLoadGeneration.get()

        studyComputeJob?.cancel()
        bridgeSerializeJob?.cancel()
        studyComputeJob = viewModelScope.launch {
            val result = withContext(defaultDispatcher) {
                val bars = toStudyBarInputs(candlesSnapshot, targetTimeframe.isIntraday, zoneId)
                val studyBars = toSStudyEngine.computeAll(
                    bars = bars,
                    studies = studiesToCompute,
                    isIntradayTimeframe = targetTimeframe.isIntraday,
                    zoneId = zoneId
                )
                val customEval = evaluateEnabledCustomStudies(
                    symbol = targetSymbol,
                    timeframe = targetTimeframe,
                    isDemoMode = snap.chartDataOrigin == MarketDataOrigin.DEMO,
                    candles = candlesSnapshot,
                    scripts = customStudiesToCompute
                )
                val prevUpperTypes = previousStudies
                    .filter { !it.intradayOnlySkipped && it.pane == StudyPane.UPPER }
                    .mapTo(HashSet()) { it.type }
                val nextUpperTypes = studyBars
                    .filter { !it.intradayOnlySkipped && it.pane == StudyPane.UPPER }
                    .mapTo(HashSet()) { it.type }
                val upperDedupChanged = prevUpperTypes != nextUpperTypes || snap.chartDataJson == null
                val chartResult = if (upperDedupChanged) {
                    ChartBridgePayloadBuilder.buildSerializedChartData(
                        candles = candlesSnapshot,
                        indicators = indicatorsSnapshot,
                        toggles = togglesSnapshot,
                        computedStudies = studyBars,
                        timeframe = targetTimeframe,
                        theme = themeSnapshot,
                        fitContent = false,
                        initialVisibleBars = ChartTimeframeMapper.initialVisibleBars(targetTimeframe)
                    )
                } else {
                    null
                }
                val minEpoch = chartResult?.minEpochSeconds ?: activeBridgeMinEpochSeconds
                val studiesRes = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
                    computedStudies = studyBars,
                    customStudies = customEval.outputs,
                    barTimestamps = candlesSnapshot.map { it.epochSeconds },
                    indicators = indicatorsSnapshot,
                    rsiMode = togglesSnapshot.rsiMode,
                    accentColor = themeSnapshot.accentColor,
                    timeframe = targetTimeframe,
                    minEpochSeconds = minEpoch
                )
                RecomputeStudiesOutputs(
                    computedStudies = studyBars,
                    customOutputs = customEval.outputs,
                    diagnosticsById = customEval.diagnosticsById,
                    chartDataResult = chartResult,
                    studiesResult = studiesRes
                )
            }
            if (gen != tickerLoadGeneration.get()) return@launch
            if (result.chartDataResult != null) {
                activeBridgeMinEpochSeconds = result.chartDataResult.minEpochSeconds
            }
            val capWarning = formatLowerPaneCapWarning(result.studiesResult.skippedLowerCustomStudyNames)
            _state.update { latest ->
                if (gen != tickerLoadGeneration.get() ||
                    !matchesSymbol(latest.symbol, targetSymbol) ||
                    latest.timeframe != targetTimeframe ||
                    latest.chartResetCounter != targetResetCounter
                ) {
                    latest
                } else {
                    latest.copy(
                        computedStudies = result.computedStudies,
                        computedCustomStudies = result.customOutputs,
                        customStudyDiagnosticsById = result.diagnosticsById,
                        customLowerPaneCapWarning = capWarning,
                        chartDataJson = result.chartDataResult?.json ?: latest.chartDataJson,
                        studiesPayloadJson = result.studiesResult.json
                    ).withUpdatedLegend()
                }
            }
        }
    }

    private fun scheduleBridgeSerialization(
        rebuildChartData: Boolean,
        rebuildStudies: Boolean,
        fitContent: Boolean
    ) {
        val snap = _state.value
        if (snap.candles.isEmpty()) return
        val targetSymbol = snap.symbol
        val targetResetCounter = snap.chartResetCounter
        val targetTimeframe = snap.timeframe
        val candlesSnapshot = snap.candles
        val indicatorsSnapshot = snap.indicators
        val togglesSnapshot = snap.overlayToggles
        val studiesSnapshot = snap.computedStudies
        val customStudiesSnapshot = snap.computedCustomStudies
        val themeSnapshot = ChartThemeMapper.fromAppTheme(currentThemeType)
        val gen = tickerLoadGeneration.get()

        bridgeSerializeJob?.cancel()
        bridgeSerializeJob = viewModelScope.launch {
            val serialized = withContext(defaultDispatcher) {
                val chartRes = if (rebuildChartData) {
                    ChartBridgePayloadBuilder.buildSerializedChartData(
                        candles = candlesSnapshot,
                        indicators = indicatorsSnapshot,
                        toggles = togglesSnapshot,
                        computedStudies = studiesSnapshot,
                        timeframe = targetTimeframe,
                        theme = themeSnapshot,
                        fitContent = fitContent,
                        initialVisibleBars = ChartTimeframeMapper.initialVisibleBars(targetTimeframe)
                    )
                } else {
                    null
                }
                val minEpoch = chartRes?.minEpochSeconds ?: activeBridgeMinEpochSeconds
                val studiesRes = if (rebuildStudies) {
                    ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
                        computedStudies = studiesSnapshot,
                        customStudies = customStudiesSnapshot,
                        barTimestamps = candlesSnapshot.map { it.epochSeconds },
                        indicators = indicatorsSnapshot,
                        rsiMode = togglesSnapshot.rsiMode,
                        accentColor = themeSnapshot.accentColor,
                        timeframe = targetTimeframe,
                        minEpochSeconds = minEpoch
                    )
                } else {
                    null
                }
                chartRes to studiesRes
            }
            if (gen != tickerLoadGeneration.get()) return@launch
            val (chartRes, studiesRes) = serialized
            if (chartRes != null) {
                activeBridgeMinEpochSeconds = chartRes.minEpochSeconds
            }
            _state.update { latest ->
                if (gen != tickerLoadGeneration.get() ||
                    !matchesSymbol(latest.symbol, targetSymbol) ||
                    latest.timeframe != targetTimeframe ||
                    latest.chartResetCounter != targetResetCounter
                ) {
                    latest
                } else {
                    latest.copy(
                        chartDataJson = chartRes?.json ?: latest.chartDataJson,
                        studiesPayloadJson = studiesRes?.json ?: latest.studiesPayloadJson,
                        customLowerPaneCapWarning = if (studiesRes != null) {
                            formatLowerPaneCapWarning(studiesRes.skippedLowerCustomStudyNames)
                        } else {
                            latest.customLowerPaneCapWarning
                        }
                    )
                }
            }
        }
    }

    private fun toStudyBarInputs(
        candles: List<ChartCandle>,
        isIntraday: Boolean,
        zoneId: ZoneId
    ): List<StudyBarInput> = candles.map { bar ->
        val dateStr = if (isIntraday) {
            Instant.ofEpochSecond(bar.epochSeconds).atZone(zoneId).toLocalDate().toString()
        } else {
            Instant.ofEpochSecond(bar.epochSeconds).atZone(ZoneOffset.UTC).toLocalDate().toString()
        }
        StudyBarInput(
            epochSeconds = bar.epochSeconds,
            isoDate = dateStr,
            open = bar.open,
            high = bar.high,
            low = bar.low,
            close = bar.close,
            volume = bar.volume
        )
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
                    val spotFromUi = _state.value.spotPrice.takeIf {
                        it.isFinite() && it > 0.0 &&
                            SchwabSymbolNormalizer.toDisplaySymbol(_state.value.symbol) == normalizedSymbol
                    }
                    val spotFromPos = symPositions.firstNotNullOfOrNull { pos ->
                        pos.underlyingSpot?.takeIf { it.isFinite() && it > 0.0 }
                            ?: if (pos.category == AssetCategory.EQUITY) {
                                pos.markPrice.toDouble().takeIf { it.isFinite() && it > 0.0 }
                            } else {
                                null
                            }
                    }
                    val resolvedSpot = spotFromUi ?: spotFromPos
                    val spotByUnderlying = resolvedSpot?.let { mapOf(normalizedSymbol to it) }.orEmpty()
                    val divByUnderlying = symPositions.firstNotNullOfOrNull {
                        it.divYield?.takeIf { d -> d.isFinite() && d >= 0.0 }
                    }?.let { mapOf(normalizedSymbol to it) }.orEmpty()
                    val pmccRep = validatePmccStructureUseCase.validatePortfolio(
                        positions = symPositions,
                        rollCreditsByLongSymbol = rollCredits,
                        spotByUnderlying = spotByUnderlying,
                        dividendYieldByUnderlying = divByUnderlying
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
                val hasDemoChainCommitted = latestChainOrigin == MarketDataOrigin.DEMO ||
                    cur.chainDataOrigin == MarketDataOrigin.DEMO ||
                    cur.optimizationReport?.isDemoData == true
                val hasDemoChartCommitted = cur.chartDataOrigin == MarketDataOrigin.DEMO
                val hasDemoSignalsCommitted = cur.signalsDataOrigin == MarketDataOrigin.DEMO ||
                    cur.signalsReport?.origin == MarketDataOrigin.DEMO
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
                    bridgeSerializeJob?.cancel()
                    chandelierComputeJob?.cancel()
                    activeBridgeMinEpochSeconds = null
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
                val shouldClearShortCallSheet = shouldPurgeDemoChain || transitionedShadowToLive
                val willReloadLiveChain = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (shouldPurgeDemoChain || cur.chainDataOrigin == MarketDataOrigin.NONE)
                val willReloadLiveChart = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (shouldPurgeDemoChart || cur.chartDataOrigin == MarketDataOrigin.NONE)
                val willReloadLiveSignals = (transitionedShadowToLive || initialShadowToLiveRace) &&
                    (cur.activeTab == MarketDetailTab.SIGNALS || cur.overlayToggles.anyAnalyzerOverlayEnabled) &&
                    (shouldPurgeDemoSignals || cur.signalsDataOrigin == MarketDataOrigin.NONE)

                _state.update { latest ->
                    val purgeSignals = snap.mode == ExecutionMode.LIVE &&
                        (latest.signalsDataOrigin == MarketDataOrigin.DEMO ||
                            latest.signalsReport?.origin == MarketDataOrigin.DEMO ||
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
                    latest.copy(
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
                        indicators = if (shouldPurgeDemoChart) ChartIndicatorBundle() else latest.indicators,
                        computedStudies = if (shouldPurgeDemoChart) emptyList() else latest.computedStudies,
                        computedCustomStudies = if (shouldPurgeDemoChart) emptyList() else latest.computedCustomStudies,
                        customStudyDiagnosticsById = if (shouldPurgeDemoChart) emptyMap() else latest.customStudyDiagnosticsById,
                        customLowerPaneCapWarning = if (shouldPurgeDemoChart) null else latest.customLowerPaneCapWarning,
                        chartDataJson = if (shouldPurgeDemoChart) null else latest.chartDataJson,
                        studiesPayloadJson = if (shouldPurgeDemoChart) null else latest.studiesPayloadJson,
                        latestLiveBar = if (shouldPurgeDemoChart) null else latest.latestLiveBar,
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
                        analyzerOverlaysJson = ChartBridgePayloadBuilder.serializeAnalyzerOverlays(nextOverlays),
                        chandelierTelemetry = if (shouldPurgeDemoChart) null else latest.chandelierTelemetry
                    ).withUpdatedLegend()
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
                        latest.copy(
                            isLoadingSignals = false,
                            signalsDataOrigin = MarketDataOrigin.NONE,
                            signalsReport = null,
                            signalsErrorMessage = LIVE_SIGNALS_UNAVAILABLE_MSG,
                            analyzerChartOverlays = null,
                            analyzerOverlayOrigin = MarketDataOrigin.NONE,
                            analyzerOverlaysJson = null
                        ).withUpdatedLegend()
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
                        updated.copy(
                            analyzerChartOverlays = overlays,
                            analyzerOverlayOrigin = overlayOrigin,
                            analyzerOverlaysJson = ChartBridgePayloadBuilder.serializeAnalyzerOverlays(overlays)
                        ).withUpdatedLegend()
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

                var liveOk = false
                val rawCandles = if (canUseLive) {
                    val res = marketDataRepository.getChartCandles(symbol, timeframe, forceRefresh)
                    val data = res.getOrNull()
                    if (!data.isNullOrEmpty()) {
                        liveOk = true
                        data
                    } else if (preferences.executionMode.first() == ExecutionMode.LIVE) {
                        emptyList()
                    } else {
                        demoChartCandleProvider.buildDemoCandles(symbol, timeframe)
                    }
                } else if (preferences.executionMode.first() == ExecutionMode.LIVE) {
                    emptyList()
                } else {
                    demoChartCandleProvider.buildDemoCandles(symbol, timeframe)
                }

                val candles = if (timeframe.isIntraday && rawCandles.isNotEmpty()) {
                    withContext(defaultDispatcher) {
                        IntradayCandleSanitizer.sanitizeChartCandles(rawCandles).candles
                    }
                } else {
                    rawCandles
                }

                if (canUseLive && isScreenVisible && liveOk) {
                    streamerClient.setChartOverlaySymbol(symbol)
                }

                val indicators = if (candles.isEmpty()) {
                    ChartIndicatorBundle()
                } else {
                    withContext(defaultDispatcher) {
                        indicatorCalculator.computeAll(
                            candles = candles,
                            includeSessionVwap = timeframe.isIntraday
                        )
                    }
                }
                val latestClose = candles.lastOrNull()?.close ?: _state.value.spotPrice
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
                val finalIndicators = if (failClosedLiveChart) ChartIndicatorBundle() else indicators
                val studyZone = ChartTimeframeMapper.NEW_YORK_ZONE
                val activeStudiesSnap = _state.value.activeStudies
                val customStudiesSnap = _state.value.customThinkScriptStudies
                val togglesSnap = _state.value.overlayToggles
                val anchorModeSnap = _state.value.chandelierAnchorMode
                val accountHashSnap = latestAccountSummary?.accountHash
                val positionsSnap = latestUnderlyingPositions.toList()
                val themeSnap = ChartThemeMapper.fromAppTheme(currentThemeType)
                val chartOutputs = if (finalCandles.isEmpty()) {
                    ChartComputationOutputs(
                        computedStudies = emptyList(),
                        computedCustomStudies = emptyList(),
                        customDiagnosticsById = emptyMap(),
                        customLowerPaneCapWarning = null,
                        chartDataResult = null,
                        studiesPayloadJson = null,
                        chandelierTelemetry = null
                    )
                } else {
                    withContext(defaultDispatcher) {
                        val computed = toSStudyEngine.computeAll(
                            bars = toStudyBarInputs(finalCandles, timeframe.isIntraday, studyZone),
                            studies = activeStudiesSnap,
                            isIntradayTimeframe = timeframe.isIntraday,
                            zoneId = studyZone
                        )
                        val customEval = evaluateEnabledCustomStudies(
                            symbol = symbol,
                            timeframe = timeframe,
                            isDemoMode = !liveOk,
                            candles = finalCandles,
                            scripts = customStudiesSnap
                        )
                        val chartRes = ChartBridgePayloadBuilder.buildSerializedChartData(
                            candles = finalCandles,
                            indicators = finalIndicators,
                            toggles = togglesSnap,
                            computedStudies = computed,
                            timeframe = timeframe,
                            theme = themeSnap,
                            fitContent = true,
                            initialVisibleBars = ChartTimeframeMapper.initialVisibleBars(timeframe)
                        )
                        val studiesRes = ChartBridgePayloadBuilder.buildSerializedStudiesWithMeta(
                            computedStudies = computed,
                            customStudies = customEval.outputs,
                            barTimestamps = finalCandles.map { it.epochSeconds },
                            indicators = finalIndicators,
                            rsiMode = togglesSnap.rsiMode,
                            accentColor = themeSnap.accentColor,
                            timeframe = timeframe,
                            minEpochSeconds = chartRes.minEpochSeconds
                        )
                        val chandelier = computeChandelierTelemetry(
                            candles = finalCandles,
                            timeframe = timeframe,
                            executionMode = commitMode,
                            accountHash = accountHashSnap,
                            positions = positionsSnap,
                            anchorMode = anchorModeSnap
                        )
                        ChartComputationOutputs(
                            computedStudies = computed,
                            computedCustomStudies = customEval.outputs,
                            customDiagnosticsById = customEval.diagnosticsById,
                            customLowerPaneCapWarning = formatLowerPaneCapWarning(studiesRes.skippedLowerCustomStudyNames),
                            chartDataResult = chartRes,
                            studiesPayloadJson = studiesRes.json,
                            chandelierTelemetry = chandelier
                        )
                    }
                }
                val finalChartOrigin = when {
                    liveOk -> MarketDataOrigin.LIVE
                    finalCandles.isNotEmpty() -> MarketDataOrigin.DEMO
                    else -> MarketDataOrigin.NONE
                }
                activeBridgeMinEpochSeconds = chartOutputs.chartDataResult?.minEpochSeconds
                _state.update { latest ->
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(latest.symbol, symbol)) {
                        latest
                    } else {
                        val nextSpot = when {
                            liveSpotFromQuote != null -> liveSpotFromQuote
                            liveOk -> candles.lastOrNull()?.close ?: latest.spotPrice
                            commitMode == ExecutionMode.LIVE -> if (hasLiveSpot) latest.spotPrice else 0.0
                            else -> if (hasLiveSpot && latest.spotPrice > 0.0) latest.spotPrice else (candles.lastOrNull()?.close ?: latest.spotPrice)
                        }
                        latest.copy(
                            isLoadingChart = false,
                            chartDataOrigin = finalChartOrigin,
                            candles = finalCandles,
                            indicators = finalIndicators,
                            computedStudies = chartOutputs.computedStudies,
                            computedCustomStudies = chartOutputs.computedCustomStudies,
                            customStudyDiagnosticsById = chartOutputs.customDiagnosticsById,
                            customLowerPaneCapWarning = chartOutputs.customLowerPaneCapWarning,
                            chartDataJson = chartOutputs.chartDataResult?.json,
                            studiesPayloadJson = chartOutputs.studiesPayloadJson,
                            chandelierTelemetry = chartOutputs.chandelierTelemetry,
                            chartResetCounter = latest.chartResetCounter + 1,
                            latestLiveBar = null,
                            spotPrice = nextSpot,
                            dayChangeDollar = if (canUseLive) (liveDayDollar ?: latest.dayChangeDollar) else null,
                            dayChangePct = if (canUseLive) (liveDayPct ?: latest.dayChangePct) else null
                        ).withUpdatedLegend()
                    }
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

                var isDemo = true
                var parsedChain: ParsedOptionChain? = null
                var volRankValue: Double? = null
                var sma50Value: Double? = null
                var dayDollar: Double? = null
                var dayPct: Double? = null

                if (canUseLive) {
                    val chainRes = marketDataRepository.getSingleTickerOptionChain(symbol, forceRefresh)
                    val chainDto = chainRes.getOrNull()
                    if (chainDto != null) {
                        val quotesMap = marketDataRepository.getQuotes(listOf(symbol), forceRefresh = forceRefresh).getOrNull()
                        val quoteDto = quotesMap?.get(symbol)
                            ?: quotesMap?.get(SchwabSymbolNormalizer.toApiSymbol(symbol))
                            ?: quotesMap?.values?.firstOrNull()
                        val divYield = SchwabQuoteNormalizer.percentToDecimal(quoteDto?.fundamental?.divYield) ?: 0.0
                        val parsed = withContext(defaultDispatcher) {
                            optionChainParser.parse(chainDto, divYield = divYield)
                        }
                        if (parsed.underlyingPrice > 0.0 && parsed.contracts.isNotEmpty()) {
                            isDemo = false
                            parsedChain = parsed
                            dayDollar = quoteDto?.quote?.netChange
                            dayPct = quoteDto?.quote?.netPercentChange
                            val dailyCandles = marketDataRepository.getChartCandles(symbol, ChartTimeframe.D1, forceRefresh = false)
                                .getOrNull().orEmpty()
                            latestDailyCloses = dailyCandles.map { it.close }
                            if (latestDailyCloses.isNotEmpty()) {
                                volRankValue = volRankCalculator.computeVolRank(latestDailyCloses, parsed.atm30DayIv).volRank
                                if (latestDailyCloses.size >= 50) {
                                    sma50Value = latestDailyCloses.takeLast(50).average()
                                }
                            }
                        }
                    }
                }

                if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                    return@launch
                }

                if (parsedChain == null) {
                    val preDemoMode = preferences.executionMode.first()
                    if (loadGen != tickerLoadGeneration.get() || !matchesSymbol(_state.value.symbol, symbol)) {
                        return@launch
                    }
                    if (preDemoMode == ExecutionMode.LIVE) {
                        commitLiveChainUnavailable()
                        return@launch
                    }
                    val demo = demoOptionChainProvider.buildDemoData(symbol)
                    parsedChain = demo.chain
                    volRankValue = demo.volRank.volRank
                    sma50Value = demo.sma50
                    isDemo = true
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

                val origin = if (isDemo) MarketDataOrigin.DEMO else MarketDataOrigin.LIVE
                latestParsedChain = parsedChain
                latestChainOrigin = origin
                if (!isDemo && parsedChain.underlyingPrice > 0.0) {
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
            cur.copy(
                spotPrice = price,
                dayChangeDollar = dayChangeDollar ?: cur.dayChangeDollar,
                dayChangePct = dayChangePct ?: cur.dayChangePct,
                candles = nextCandles,
                latestLiveBar = updatedBar ?: cur.latestLiveBar
            ).withUpdatedLegend()
        }
        if (applied) {
            hasLiveSpot = true
        }
    }

    private fun updateToggles(transform: ChartOverlayToggles.() -> ChartOverlayToggles) {
        var canvasTogglesChanged = false
        var rsiChanged = false
        _state.update { cur ->
            val prev = cur.overlayToggles
            val next = prev.transform()
            canvasTogglesChanged = prev.ema9 != next.ema9 ||
                prev.ema21 != next.ema21 ||
                prev.sma50 != next.sma50 ||
                prev.sma200 != next.sma200 ||
                prev.rma != next.rma ||
                prev.vwap != next.vwap
            rsiChanged = prev.rsiMode != next.rsiMode
            val updated = cur.copy(overlayToggles = next)
            val (overlays, origin) = rebuildAnalyzerOverlaysForState(updated)
            updated.copy(
                analyzerChartOverlays = overlays,
                analyzerOverlayOrigin = origin,
                analyzerOverlaysJson = ChartBridgePayloadBuilder.serializeAnalyzerOverlays(overlays)
            ).withUpdatedLegend()
        }
        if (canvasTogglesChanged || rsiChanged) {
            scheduleBridgeSerialization(
                rebuildChartData = canvasTogglesChanged || rsiChanged,
                rebuildStudies = rsiChanged,
                fitContent = false
            )
        }
    }

    private fun MarketDetailUiState.withUpdatedLegend(): MarketDetailUiState =
        copy(chartLegend = buildChartLegend(this))

    private fun buildChartLegend(state: MarketDetailUiState): ChartLegendSnapshot {
        val toggles = state.overlayToggles
        val isIntraday = state.timeframe.isIntraday
        val hovering = state.crosshair.active && state.crosshair.epochSeconds != null
        val hoveredEpoch = if (hovering) state.crosshair.epochSeconds else null
        val hoveredCandle = hoveredEpoch?.let { findCandleByEpoch(state.candles, it) }
        val activeBar = hoveredCandle ?: state.candles.lastOrNull()
        val displayEpoch = hoveredEpoch ?: activeBar?.epochSeconds

        val open = if (hovering) state.crosshair.open ?: hoveredCandle?.open else activeBar?.open
        val high = if (hovering) state.crosshair.high ?: hoveredCandle?.high else activeBar?.high
        val low = if (hovering) state.crosshair.low ?: hoveredCandle?.low else activeBar?.low
        val close = if (hovering) state.crosshair.close ?: hoveredCandle?.close else activeBar?.close
        val volume = if (hovering) state.crosshair.volume ?: hoveredCandle?.volume else activeBar?.volume
        val timestampLabel = displayEpoch?.let {
            formatLegendTimestamp(
                epochSeconds = it,
                isIntraday = isIntraday,
                zoneId = ChartTimezoneCatalog.resolveZoneId(state.chartTimezone.ianaId)
            )
        }

        val ema9Val = if (hovering && hoveredEpoch != null) {
            state.crosshair.ema9 ?: findIndicatorAt(state.indicators.ema9, hoveredEpoch)
        } else {
            state.indicators.ema9.lastOrNull()?.value
        }
        val ema21Val = if (hovering && hoveredEpoch != null) {
            state.crosshair.ema21 ?: findIndicatorAt(state.indicators.ema21, hoveredEpoch)
        } else {
            state.indicators.ema21.lastOrNull()?.value
        }
        val sma50Val = if (hovering && hoveredEpoch != null) {
            state.crosshair.sma50 ?: findIndicatorAt(state.indicators.sma50, hoveredEpoch)
        } else {
            state.indicators.sma50.lastOrNull()?.value
        }
        val sma200Val = if (hovering && hoveredEpoch != null) {
            state.crosshair.sma200 ?: findIndicatorAt(state.indicators.sma200, hoveredEpoch)
        } else {
            state.indicators.sma200.lastOrNull()?.value
        }
        val rmaFastVal = if (hovering && hoveredEpoch != null) {
            state.crosshair.rmaFast ?: findIndicatorAt(state.indicators.rmaFast9, hoveredEpoch)
        } else {
            state.indicators.rmaFast9.lastOrNull()?.value
        }
        val rmaSlowVal = if (hovering && hoveredEpoch != null) {
            state.crosshair.rmaSlow ?: findIndicatorAt(state.indicators.rmaSlow21, hoveredEpoch)
        } else {
            state.indicators.rmaSlow21.lastOrNull()?.value
        }
        val vwapVal = if (!isIntraday) {
            null
        } else if (hovering && hoveredEpoch != null) {
            state.crosshair.vwap ?: findIndicatorAt(state.indicators.sessionVwap, hoveredEpoch)
        } else {
            state.indicators.sessionVwap.lastOrNull()?.value
        }

        val rsiSeries = when (toggles.rsiMode) {
            RsiPaneMode.OFF -> emptyList()
            RsiPaneMode.RSI_14 -> state.indicators.rsi14
            RsiPaneMode.RSI_2 -> state.indicators.rsi2
        }
        val rsiVal = if (toggles.rsiMode == RsiPaneMode.OFF) {
            null
        } else if (hovering && hoveredEpoch != null) {
            state.crosshair.rsi ?: findIndicatorAt(rsiSeries, hoveredEpoch)
        } else {
            rsiSeries.lastOrNull()?.value
        }

        val avwapLevels = if (!toggles.showAnalyzerAvwap) {
            emptyList()
        } else if (isIntraday) {
            state.analyzerChartOverlays?.keyLevels.orEmpty()
                .filter { it.style == AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF }
                .map { it.label to it.price }
        } else if (hovering && hoveredEpoch != null) {
            val hoveredDate = Instant.ofEpochSecond(hoveredEpoch).atZone(ZoneOffset.UTC).toLocalDate()
            val hoveredIso = hoveredDate.toString()
            state.analyzerChartOverlays?.avwapCurves.orEmpty().mapNotNull { curve ->
                if (hoveredIso < curve.anchorDate) {
                    null
                } else {
                    val exact = curve.points.firstOrNull { it.isoDate == hoveredIso }
                    val resolved = exact ?: curve.points.lastOrNull { pt ->
                        pt.isoDate <= hoveredIso && runCatching {
                            ChronoUnit.DAYS.between(LocalDate.parse(pt.isoDate), hoveredDate) <= 6L
                        }.getOrDefault(false)
                    }
                    resolved?.let { curve.label to it.value }
                }
            }
        } else {
            state.analyzerChartOverlays?.avwapCurves.orEmpty().map { it.label to it.latestValue }
        }

        val keyLevels = state.analyzerChartOverlays?.keyLevels.orEmpty()
        val wrongIfLine = keyLevels.firstOrNull { it.style == AnalyzerChartOverlayBuilder.STYLE_WRONG_IF }
        val structuralLowLine = keyLevels.firstOrNull { it.style == AnalyzerChartOverlayBuilder.STYLE_STRUCTURAL_LOW }
        val wrongIfPrice = wrongIfLine?.price ?: structuralLowLine?.price
        val wrongIfLabel = when {
            wrongIfLine != null -> "Wrong If"
            structuralLowLine != null -> "Swing Low"
            else -> "Wrong If"
        }
        val positionAvgCost = keyLevels.firstOrNull {
            it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST
        }?.price ?: state.baseOverlayPriceLines.firstOrNull { it.title == "AVG" }?.price

        val studyLegendItems = buildStudyLegendItems(
            computedStudies = state.computedStudies,
            computedCustomStudies = state.computedCustomStudies,
            candles = state.candles,
            hovering = hovering,
            hoveredEpoch = hoveredEpoch
        )

        val activeUpperStudyTypes = state.computedStudies
            .filter { !it.intradayOnlySkipped && it.pane == StudyPane.UPPER }
            .mapTo(HashSet()) { it.type }
        val hasToSRsi = state.computedStudies.any {
            !it.intradayOnlySkipped && it.pane == StudyPane.LOWER && it.type == StudyType.RSI
        }

        return ChartLegendFormatter.buildLegend(
            ChartLegendInput(
                isHovering = hovering,
                timestampLabel = timestampLabel,
                open = open,
                high = high,
                low = low,
                close = close,
                volume = volume,
                showEma9 = toggles.ema9 && StudyType.EMA !in activeUpperStudyTypes,
                ema9 = ema9Val,
                showEma21 = toggles.ema21 && StudyType.EMA !in activeUpperStudyTypes,
                ema21 = ema21Val,
                showSma50 = toggles.sma50 && StudyType.SMA !in activeUpperStudyTypes,
                sma50 = sma50Val,
                showSma200 = toggles.sma200 && StudyType.SMA !in activeUpperStudyTypes,
                sma200 = sma200Val,
                showRma = toggles.rma && StudyType.RMA !in activeUpperStudyTypes,
                rmaFast = rmaFastVal,
                rmaSlow = rmaSlowVal,
                showVwap = toggles.vwap && StudyType.VWAP_BANDS !in activeUpperStudyTypes,
                isIntradayTimeframe = isIntraday,
                vwap = vwapVal,
                showRsi = toggles.rsiMode != RsiPaneMode.OFF && !hasToSRsi,
                rsi14 = rsiVal,
                showAvwap = toggles.showAnalyzerAvwap,
                avwapLevels = avwapLevels,
                showLevels = toggles.showAnalyzerLevels,
                wrongIfPrice = wrongIfPrice,
                positionAvgCost = positionAvgCost,
                rsiLabel = toggles.rsiMode.label,
                wrongIfLabel = wrongIfLabel,
                studyItems = studyLegendItems
            )
        )
    }

    private fun buildStudyLegendItems(
        computedStudies: List<ComputedStudyOutput>,
        computedCustomStudies: List<ComputedCustomThinkScriptOutput>,
        candles: List<ChartCandle>,
        hovering: Boolean,
        hoveredEpoch: Long?
    ): List<ChartLegendItem> {
        if (computedStudies.isEmpty() && computedCustomStudies.isEmpty()) return emptyList()
        val items = mutableListOf<ChartLegendItem>()
        for (study in computedStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.type == StudyType.TTM_SQUEEZE) {
                val momSeries = study.series.firstOrNull { it.plotKey == "momentum" }
                val sqzSeries = study.series.firstOrNull { it.plotKey == "squeeze" }
                val momPt = momSeries?.let { s ->
                    if (hovering && hoveredEpoch != null) findStudyPointAt(s.points, hoveredEpoch) else s.points.lastOrNull()
                }
                val sqzPt = sqzSeries?.let { s ->
                    if (hovering && hoveredEpoch != null) findStudyPointAt(s.points, hoveredEpoch) else s.points.lastOrNull()
                }
                items += ChartLegendFormatter.formatTtmSqueezeLegendItems(
                    instanceId = study.instanceId,
                    momentumPoint = momPt,
                    squeezePoint = sqzPt,
                    momentumFallbackColor = momSeries?.colorHex ?: "#00E5FF"
                )
                continue
            }
            val meta = ToSStudyCatalog.metadataFor(study.type)
            val singleSeries = study.series.size == 1
            for (series in study.series) {
                val pt = if (hovering && hoveredEpoch != null) {
                    findStudyPointAt(series.points, hoveredEpoch)
                } else {
                    series.points.lastOrNull()
                }
                val valNum = pt?.value?.takeIf { it.isFinite() } ?: continue
                val formatted = when (meta.yAxisFormat) {
                    "volume" -> formatCompactStudyNumber(valNum)
                    "percent" -> String.format(Locale.US, "%.1f", valNum)
                    else -> String.format(Locale.US, "%.2f", valNum)
                }
                val label = if (singleSeries) study.title else series.label
                items += ChartLegendItem(
                    key = "study_${study.instanceId}_${series.plotKey}",
                    label = label,
                    formattedValue = formatted,
                    colorHex = pt.colorHex ?: series.colorHex
                )
            }
            study.volumeProfile?.let { vp ->
                if (vp.vpocPrice.isFinite() && vp.vpocPrice > 0.0) {
                    items += ChartLegendItem(
                        key = "study_${study.instanceId}_vpoc",
                        label = "VPOC",
                        formattedValue = String.format(Locale.US, "%.2f", vp.vpocPrice),
                        colorHex = "#FFCA28"
                    )
                }
            }
        }
        val customBarIdx = if (candles.isEmpty()) {
            -1
        } else if (hovering && hoveredEpoch != null) {
            candles.binarySearchBy(hoveredEpoch) { it.epochSeconds }
        } else {
            candles.lastIndex
        }
        if (customBarIdx >= 0) {
            for (custom in computedCustomStudies) {
                val res = custom.result
                if (res.hasErrors || res.abortedByCancellation) continue
                for (plot in res.plots) {
                    if (plot.isHidden || plot.hideTitle) continue
                    val plotIdx = if (hovering) customBarIdx else minOf(customBarIdx, plot.values.lastIndex)
                    val v = plot.values.getOrNull(plotIdx) ?: continue
                    if (!v.isFinite()) continue
                    val dynamicColor = plot.barColorsArgb?.getOrNull(plotIdx)
                        ?.takeIf { it != 0 }
                        ?.let { ThinkScriptSanitizer.argbToHex(it) }
                        ?: plot.colorHex
                    items += ChartLegendItem(
                        key = "custom_${custom.studyId}_${plot.name}",
                        label = plot.name,
                        formattedValue = String.format(Locale.US, "%.2f", v),
                        colorHex = dynamicColor
                    )
                }
            }
        }
        return items
    }

    private fun findStudyPointAt(points: List<StudyPoint>, epochSeconds: Long): StudyPoint? {
        if (points.isEmpty()) return null
        val idx = points.binarySearchBy(epochSeconds) { it.time }
        return if (idx >= 0) points[idx] else null
    }

    private fun formatCompactStudyNumber(value: Double): String {
        val absVal = kotlin.math.abs(value)
        return when {
            absVal >= 1_000_000_000.0 -> String.format(Locale.US, "%.2fB", value / 1_000_000_000.0)
            absVal >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", value / 1_000_000.0)
            absVal >= 1_000.0 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
            else -> String.format(Locale.US, "%.0f", value)
        }
    }

    private fun findCandleByEpoch(candles: List<ChartCandle>, epochSeconds: Long): ChartCandle? {
        if (candles.isEmpty()) return null
        val idx = candles.binarySearchBy(epochSeconds) { it.epochSeconds }
        return if (idx >= 0) candles[idx] else null
    }

    private fun findIndicatorAt(points: List<IndicatorPoint>, epochSeconds: Long): Double? {
        if (points.isEmpty()) return null
        val idx = points.binarySearchBy(epochSeconds) { it.epochSeconds }
        return if (idx >= 0) points[idx].value.takeIf { it.isFinite() } else null
    }

    private fun formatLegendTimestamp(
        epochSeconds: Long,
        isIntraday: Boolean,
        zoneId: ZoneId
    ): String {
        val instant = Instant.ofEpochSecond(epochSeconds)
        return if (isIntraday) {
            INTRADAY_LEGEND_FMT.withZone(zoneId).format(instant)
        } else {
            DAILY_LEGEND_FMT.format(instant)
        }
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
        val allowPositionCostLine = report.origin != MarketDataOrigin.DEMO &&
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
            _state.update { it.copy(chandelierTelemetry = null) }
            return
        }
        chandelierComputeJob = viewModelScope.launch {
            try {
                val computed = withContext(defaultDispatcher) {
                    computeChandelierTelemetry(
                        candles = candles,
                        timeframe = timeframe,
                        executionMode = mode,
                        accountHash = accountHash,
                        positions = positions,
                        anchorMode = anchorMode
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
                        latest.copy(chandelierTelemetry = computed)
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            }
        }
    }

    private fun computeChandelierTelemetry(
        candles: List<ChartCandle>,
        timeframe: ChartTimeframe,
        executionMode: ExecutionMode,
        accountHash: String?,
        positions: List<Position>,
        anchorMode: ChandelierAnchorMode
    ): ChandelierTelemetryUiModel? {
        val bars = candles.mapNotNull { candle ->
            val o = candle.open
            val h = candle.high
            val l = candle.low
            val c = candle.close
            if (!o.isFinite() || !h.isFinite() || !l.isFinite() || !c.isFinite() ||
                o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0 ||
                h < maxOf(o, c) || l > minOf(o, c)
            ) {
                null
            } else {
                ChandelierBar(
                    epochSeconds = candle.epochSeconds,
                    open = o,
                    high = h,
                    low = l,
                    close = c,
                    isSettled = true,
                    isEntryBar = false
                )
            }
        }
        if (bars.size < 2) return null

        val isIntraday = timeframe.isIntraday
        val atrPeriod = if (isIntraday) {
            ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD
        } else {
            ChandelierConfig.DEFAULT_SWING_ATR_PERIOD
        }
        val kTiers = if (isIntraday) {
            ChandelierConfig.DEFAULT_INTRADAY_K_TIERS
        } else {
            ChandelierConfig.DEFAULT_SWING_K_TIERS
        }

        // Shadow-Mode Firewall: never leak SHADOW_PAPER or shadow positions into LIVE mode.
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        val allowPosition = executionMode == ExecutionMode.SHADOW || !isShadowAccount
        val heldEquity = if (allowPosition) {
            positions.firstOrNull { pos ->
                pos.category == AssetCategory.EQUITY &&
                    pos.averageCost > BigDecimal.ZERO &&
                    pos.quantity.compareTo(BigDecimal.ZERO) != 0 &&
                    (executionMode == ExecutionMode.SHADOW || !pos.isShadowPosition)
            }
        } else {
            null
        }

        val side: PositionSide
        val isPositionAnchored: Boolean
        val startIdx: Int
        val entryPrice: Double
        val rawInitialStop: Double

        if (heldEquity != null) {
            side = if (heldEquity.quantity < BigDecimal.ZERO) PositionSide.SHORT else PositionSide.LONG
            isPositionAnchored = true
            entryPrice = heldEquity.averageCost.toDouble()
            if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
            startIdx = if (bars.size > atrPeriod) {
                maxOf(atrPeriod, bars.size - 20).coerceAtMost(bars.size - 1)
            } else {
                0
            }
            val warmSeed = if (startIdx > 0) {
                ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
            } else {
                null
            }
            val atrOffset = if (warmSeed?.atrReady == true && warmSeed.atr.isFinite() && warmSeed.atr > 0.0) {
                warmSeed.atr * 2.0
            } else {
                entryPrice * 0.02
            }
            val offset = maxOf(atrOffset, entryPrice * 0.02, 0.02)
            rawInitialStop = if (side == PositionSide.LONG) {
                (entryPrice - offset).coerceAtLeast(entryPrice * 0.5)
            } else {
                entryPrice + offset
            }
        } else {
            side = PositionSide.LONG
            isPositionAnchored = false
            val baseSplit = if (bars.size > atrPeriod) {
                maxOf(atrPeriod, bars.size - 20).coerceAtMost(bars.size - 1)
            } else {
                0
            }
            val searchEndExclusive = (bars.size - 1).coerceAtLeast(baseSplit + 1)
            var swingLowIdx = baseSplit
            var minLow = bars[baseSplit].low
            for (idx in (baseSplit + 1) until searchEndExclusive) {
                if (bars[idx].low < minLow) {
                    minLow = bars[idx].low
                    swingLowIdx = idx
                }
            }
            startIdx = swingLowIdx
            val warmSeed = if (startIdx > 0) {
                ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
            } else {
                null
            }
            val anchorBar = bars[startIdx]
            entryPrice = anchorBar.close
            if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
            val atrOffset = if (warmSeed?.atrReady == true && warmSeed.atr.isFinite() && warmSeed.atr > 0.0) {
                warmSeed.atr * 2.0
            } else {
                entryPrice * 0.015
            }
            rawInitialStop = if (anchorBar.low < entryPrice - 0.02) {
                anchorBar.low
            } else {
                (entryPrice - maxOf(atrOffset, 0.02)).coerceAtLeast(entryPrice * 0.5)
            }
        }

        val warmSeed = if (startIdx > 0) {
            ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
        } else {
            null
        }
        val safeInitialStop = run {
            val rounded = ChandelierTickRounder.roundConservative(rawInitialStop, side)
            val validSide = if (side == PositionSide.LONG) rounded < entryPrice else rounded > entryPrice
            if (validSide && rounded.isFinite() && rounded > 0.0) {
                rounded
            } else {
                val fallback = if (side == PositionSide.LONG) entryPrice * 0.95 else entryPrice * 1.05
                val roundedFallback = ChandelierTickRounder.roundConservative(fallback, side)
                val fallbackValid = if (side == PositionSide.LONG) {
                    roundedFallback < entryPrice
                } else {
                    roundedFallback > entryPrice
                }
                if (!fallbackValid || !roundedFallback.isFinite() || roundedFallback <= 0.0) return null
                roundedFallback
            }
        }

        val config = ChandelierConfig(
            side = side,
            atrPeriod = atrPeriod,
            anchorMode = anchorMode,
            kTiers = kTiers
        )
        var state = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = entryPrice,
            initialStop = safeInitialStop,
            entryEpochSeconds = bars[startIdx].epochSeconds,
            atrSeed = warmSeed
        )
        var lastEvent: ChandelierEvent? = null
        for (idx in startIdx until bars.size) {
            val bar = if (idx == startIdx) bars[idx].copy(isEntryBar = true) else bars[idx]
            val result = ChandelierExitEngine.step(state, bar)
            state = result.nextState
            lastEvent = result.event
        }

        val finalStop = state.activeStop
        if (!finalStop.isFinite() || finalStop <= 0.0) return null
        val atrVal = state.atr?.takeIf { state.atrReady && it.isFinite() }
        val peakRVal = state.peakR.takeIf { it.isFinite() } ?: 0.0
        val activeKVal = state.activeK.takeIf { it.isFinite() } ?: kTiers.first().kMultiplier
        val stopDist = lastEvent?.stopDistancePct?.takeIf { it.isFinite() }

        return ChandelierTelemetryUiModel(
            side = side,
            anchorMode = anchorMode,
            phase = state.phase,
            activeStop = finalStop,
            entryReferencePrice = state.entryPrice,
            initialStop = state.initialStop,
            peakR = peakRVal,
            activeK = activeKVal,
            atr = atrVal,
            atrReady = state.atrReady && atrVal != null,
            atrPeriod = atrPeriod,
            stopDistancePct = stopDist,
            isPositionAnchored = isPositionAnchored,
            triggered = state.phase == ChandelierPhase.TRIGGERED
        )
    }

    private fun resolveThinkScriptCoordinator(): ThinkScriptExecutionCoordinator =
        thinkScriptExecutionCoordinator ?: ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepository,
            demoChartCandleProvider = demoChartCandleProvider,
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
        return "Lower pane limit ($MAX_LOWER_PANES/$MAX_LOWER_PANES) reached; skipped: ${skippedNames.joinToString(", ")}"
    }

    private data class CustomStudiesEvalBatch(
        val outputs: List<ComputedCustomThinkScriptOutput>,
        val diagnosticsById: Map<String, List<ThinkScriptDiagnostic>>
    )

    private data class RecomputeStudiesOutputs(
        val computedStudies: List<ComputedStudyOutput>,
        val customOutputs: List<ComputedCustomThinkScriptOutput>,
        val diagnosticsById: Map<String, List<ThinkScriptDiagnostic>>,
        val chartDataResult: ChartBridgePayloadBuilder.SerializedChartDataResult?,
        val studiesResult: ChartBridgePayloadBuilder.SerializedStudiesResult
    )

    private data class ChartComputationOutputs(
        val computedStudies: List<ComputedStudyOutput>,
        val computedCustomStudies: List<ComputedCustomThinkScriptOutput>,
        val customDiagnosticsById: Map<String, List<ThinkScriptDiagnostic>>,
        val customLowerPaneCapWarning: String?,
        val chartDataResult: ChartBridgePayloadBuilder.SerializedChartDataResult?,
        val studiesPayloadJson: String?,
        val chandelierTelemetry: ChandelierTelemetryUiModel?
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
        private const val MAX_LOWER_PANES = 3
        private val CHART_THINK_SCRIPT_OPTIONS = ThinkScriptEvalOptions(allowLookAhead = true)
        private val TICKER_REGEX = Regex("""^[A-Z0-9](?:[A-Z0-9.\-]{0,14}[A-Z0-9])?$""")
        private val INTRADAY_LEGEND_FMT = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.US)
        private val DAILY_LEGEND_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
            .withZone(ZoneOffset.UTC)
    }
}
