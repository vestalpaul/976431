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
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.core.quant.OptionsChainBoard
import com.schwabquant.app.core.quant.OptionsChainBoardBuilder
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.SelectedChainLeg
import com.schwabquant.app.core.quant.SpreadDraftAssembler
import com.schwabquant.app.core.quant.StrikeWindowFilter
import com.schwabquant.app.core.quant.VolRankCalculator
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabQuoteNormalizer
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.data.repository.DemoChartCandleProvider
import com.schwabquant.app.data.repository.DemoOptionChainProvider
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartStrategyOverlayLine
import com.schwabquant.app.domain.model.ExecutionMode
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
import com.schwabquant.app.domain.model.StrategyOptimizationResult
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OAuthStatus
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AnalyzeSingleTickerStrategiesUseCase
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.ValidatePmccStructureUseCase
import com.schwabquant.app.presentation.dashboard.OptimalShortCallSheetState
import com.schwabquant.app.presentation.market.chart.ChartOverlayToggles
import com.schwabquant.app.presentation.market.chart.CrosshairTelemetry
import com.schwabquant.app.presentation.market.chart.JsPriceLine
import com.schwabquant.app.presentation.market.chart.RsiPaneMode
import com.schwabquant.app.presentation.navigation.NavRoutes
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import kotlin.math.abs

enum class MarketDetailTab(val label: String) {
    CHART("Chart"),
    OPTIONS_CHAIN("Options Chain"),
    OPTIMIZER("Optimizer (7)")
}

data class MarketDetailUiState(
    val symbol: String = "SPY",
    val activeTab: MarketDetailTab = MarketDetailTab.CHART,
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val isLiveMarketData: Boolean = false,
    val isChartStreamingLive: Boolean = false,
    val isLoadingChart: Boolean = true,
    val isLoadingChain: Boolean = true,
    val isComputingOptimizer: Boolean = false,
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
    val crosshair: CrosshairTelemetry = CrosshairTelemetry(),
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
    val suggestedStopQty: Int = 10,
    val heldLeapsForSymbol: List<PmccOptionLeg> = emptyList(),
    val hasUnhedgedLeapsForSymbol: Boolean = false,
    val shortCallFinderState: OptimalShortCallSheetState? = null,
    val snackbarMessage: String? = null
)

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
    internal var nowEpochMsProvider: () -> Long = System::currentTimeMillis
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
        pmccLedgerRepository: PmccLedgerRepository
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
        nowEpochMsProvider = System::currentTimeMillis
    )

    private val initialSymbol = sanitizeTicker(
        savedStateHandle.get<String>(NavRoutes.MARKET_DETAIL_ARG_SYMBOL).orEmpty()
    )

    private val initialSeedCandles = demoChartCandleProvider.buildDemoCandles(initialSymbol, ChartTimeframe.D1)
    private val initialSeedIndicators = indicatorCalculator.computeAll(
        candles = initialSeedCandles,
        includeSessionVwap = false
    )

    private val _state = MutableStateFlow(
        MarketDetailUiState(
            symbol = initialSymbol,
            isLoadingChart = false,
            spotPrice = initialSeedCandles.lastOrNull()?.close ?: 0.0,
            candles = initialSeedCandles,
            chartResetCounter = 1,
            indicators = initialSeedIndicators
        )
    )
    val uiState: StateFlow<MarketDetailUiState> = _state

    private val activeSymbolFlow = MutableStateFlow(initialSymbol)
    private var latestParsedChain: ParsedOptionChain? = null
    private var latestDailyCloses: List<Double> = emptyList()
    private var latestAccountSummary: AccountSummary? = null
    private var latestClosedRollCredits: Map<String, Double> = emptyMap()
    private var latestUnderlyingPositions: List<Position> = emptyList()
    private var latestPmccReport: com.schwabquant.app.domain.model.PmccValidationReport? = null
    private var chartLoadJob: Job? = null
    private var chainLoadJob: Job? = null
    private var optimizerJob: Job? = null
    private var quotePollJob: Job? = null
    private var isScreenVisible = false

    init {
        observeRuntimeOverlays()
        observeStreamerQuotes()
        observeRegimeChanges()
        loadTicker(initialSymbol, forceRefresh = false)
    }

    fun selectTab(tab: MarketDetailTab) {
        _state.value = _state.value.copy(activeTab = tab)
    }

    fun switchTicker(rawSymbol: String) {
        val clean = sanitizeTicker(rawSymbol)
        if (clean == _state.value.symbol) return
        _state.value = _state.value.copy(
            symbol = clean,
            spotPrice = 0.0,
            dayChangeDollar = null,
            dayChangePct = null,
            previewStrategyLabel = null,
            previewStrategyLines = emptyList(),
            selectedSpreadLegs = emptyList(),
            assembledSpreadPreview = null,
            expandedExpirations = emptySet(),
            crosshair = CrosshairTelemetry(),
            heldLeapsForSymbol = emptyList(),
            hasUnhedgedLeapsForSymbol = false,
            shortCallFinderState = null
        )
        latestPmccReport = null
        activeSymbolFlow.value = clean
        updateOverlaySubscriptionState()
        loadTicker(clean, forceRefresh = false)
    }

    fun selectTimeframe(timeframe: ChartTimeframe) {
        if (_state.value.timeframe == timeframe) return
        _state.value = _state.value.copy(timeframe = timeframe, crosshair = CrosshairTelemetry())
        loadCandles(_state.value.symbol, timeframe, forceRefresh = false)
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

    fun cycleRsiMode() {
        val next = when (_state.value.overlayToggles.rsiMode) {
            RsiPaneMode.RSI_14 -> RsiPaneMode.RSI_2
            RsiPaneMode.RSI_2 -> RsiPaneMode.OFF
            RsiPaneMode.OFF -> RsiPaneMode.RSI_14
        }
        updateToggles { copy(rsiMode = next) }
    }

    fun updateCrosshair(telemetry: CrosshairTelemetry) {
        _state.value = _state.value.copy(crosshair = telemetry)
    }

    fun clearStrategyOverlay() {
        _state.value = _state.value.copy(
            previewStrategyLabel = null,
            previewStrategyLines = emptyList()
        )
    }

    fun selectStrikeWindow(window: StrikeWindowFilter) {
        val chain = latestParsedChain ?: return
        val board = chainBoardBuilder.buildBoard(chain, window)
        _state.value = _state.value.copy(strikeWindow = window, chainBoard = board)
    }

    fun selectColumnPreset(preset: ChainColumnPreset) {
        _state.value = _state.value.copy(columnPreset = preset)
    }

    fun toggleExpirationExpanded(expDate: LocalDate) {
        val current = _state.value.expandedExpirations.toMutableSet()
        if (!current.add(expDate)) current.remove(expDate)
        _state.value = _state.value.copy(expandedExpirations = current)
    }

    fun setSpreadBuilderEnabled(enabled: Boolean) {
        _state.value = _state.value.copy(
            spreadBuilderEnabled = enabled,
            selectedSpreadLegs = if (enabled) _state.value.selectedSpreadLegs else emptyList(),
            assembledSpreadPreview = if (enabled) _state.value.assembledSpreadPreview else null
        )
    }

    fun clearSpreadSelection() {
        _state.value = _state.value.copy(
            selectedSpreadLegs = emptyList(),
            assembledSpreadPreview = null
        )
    }

    fun onChainQuoteTapped(contract: ParsedOptionContract, side: OrderSide) {
        val cur = _state.value
        if (!cur.spreadBuilderEnabled) {
            val res = spreadDraftAssembler.assemble(
                underlyingSymbol = cur.symbol,
                underlyingSpot = cur.spotPrice,
                selectedLegs = listOf(SelectedChainLeg(contract, side))
            )
            res.onSuccess { assembled ->
                stagedOrderHolder.stageDraft(assembled.draft)
            }.onFailure { err ->
                postMessage(err.message ?: "Unable to stage option order.")
            }
            return
        }

        val updated = cur.selectedSpreadLegs.toMutableList()
        val existingIdx = updated.indexOfFirst { it.contract.symbol == contract.symbol }
        if (existingIdx >= 0) {
            if (updated[existingIdx].side == side) {
                updated.removeAt(existingIdx)
            } else {
                updated[existingIdx] = SelectedChainLeg(contract, side)
            }
        } else {
            if (updated.size >= SpreadDraftAssembler.MAX_LEGS) {
                postMessage("Spread Builder supports up to ${SpreadDraftAssembler.MAX_LEGS} legs.")
                return
            }
            updated.add(SelectedChainLeg(contract, side))
        }

        val preview = if (updated.isNotEmpty()) {
            spreadDraftAssembler.assemble(cur.symbol, cur.spotPrice, updated).getOrNull()
        } else {
            null
        }
        _state.value = cur.copy(
            selectedSpreadLegs = updated,
            assembledSpreadPreview = preview
        )
    }

    fun stageAssembledSpread() {
        val cur = _state.value
        if (cur.selectedSpreadLegs.isEmpty()) {
            postMessage("Select 1 to 4 legs on the chain first.")
            return
        }
        spreadDraftAssembler.assemble(cur.symbol, cur.spotPrice, cur.selectedSpreadLegs)
            .onSuccess { assembled ->
                stagedOrderHolder.stageDraft(assembled.draft)
            }
            .onFailure { err ->
                postMessage(err.message ?: "Invalid leg combination for Schwab multi-leg order.")
            }
    }

    fun selectRiskProfile(profile: OptimizerRiskProfile) {
        if (_state.value.riskProfile == profile) return
        _state.value = _state.value.copy(riskProfile = profile)
        recomputeOptimizer()
    }

    fun selectCapitalPreset(preset: OptimizerCapitalPreset) {
        _state.value = _state.value.copy(capitalPreset = preset)
        recomputeOptimizer()
    }

    fun stageOptimizerCandidate(candidate: OptimizedStrategyCandidate) {
        stagedOrderHolder.stageDraft(candidate.toOrderDraft())
    }

    fun inspectOptimizerCandidateOnChain(candidate: OptimizedStrategyCandidate) {
        val targetExps = candidate.legs.map { it.expirationDate }.toSet()
        val chain = latestParsedChain
        val cur = _state.value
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

        _state.value = cur.copy(
            activeTab = MarketDetailTab.OPTIONS_CHAIN,
            expandedExpirations = expanded,
            strikeWindow = nextWindow,
            chainBoard = updatedBoard
        )
    }

    fun previewOptimizerCandidateOnChart(candidate: OptimizedStrategyCandidate) {
        _state.value = _state.value.copy(
            activeTab = MarketDetailTab.CHART,
            previewStrategyLabel = "${candidate.strategyType.shortLabel}: ${candidate.summaryLine}",
            previewStrategyLines = candidate.toChartOverlayLines()
        )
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
            val rule = SentinelRule(
                symbol = symbol,
                category = AssetCategory.EQUITY,
                ruleType = ruleType,
                triggerPrice = triggerPrice,
                quantity = quantity,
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
    }

    fun onScreenPaused() {
        isScreenVisible = false
        streamerClient.setChartOverlaySymbol(null)
        quotePollJob?.cancel()
        quotePollJob = null
    }

    fun openHeldLeapsShortCallFinder() {
        val leaps = _state.value.heldLeapsForSymbol.firstOrNull() ?: return
        openHeldLeapsShortCallFinderFor(leaps)
    }

    internal fun openHeldLeapsShortCallFinderFor(leaps: PmccOptionLeg) {
        val filterConfig = _state.value.shortCallFinderState
            ?.takeIf { it.leapsLeg.symbol == leaps.symbol }
            ?.filterConfig
            ?: ShortCallFilterConfig()
        val (resolvedShortLeg, uncoveredLots) = resolveLeapsRollContext(leaps)
        val blockedReason = computeStagingBlockedReason(
            mode = _state.value.executionMode,
            accountHash = latestAccountSummary?.accountHash
        )
        val cachedChain = latestParsedChain?.takeIf {
            it.symbol.equals(_state.value.symbol, ignoreCase = true) && it.calls.isNotEmpty()
        }
        if (cachedChain != null) {
            val evaluated = evaluateHeldLeapsWithChain(
                leaps = leaps,
                currentShortLeg = resolvedShortLeg,
                chain = cachedChain,
                config = filterConfig
            )
            _state.value = _state.value.copy(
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
            return
        }

        _state.value = _state.value.copy(
            shortCallFinderState = OptimalShortCallSheetState(
                leapsLeg = leaps,
                currentShortLeg = resolvedShortLeg,
                filterConfig = filterConfig,
                isLoading = true,
                errorMessage = null,
                result = null,
                availableUncoveredLots = uncoveredLots,
                stagingBlockedReason = blockedReason
            )
        )
        viewModelScope.launch {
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
            }?.takeIf { it.calls.isNotEmpty() }
            val currentSheet = _state.value.shortCallFinderState
            if (currentSheet == null || currentSheet.leapsLeg.symbol != leaps.symbol) return@launch
            if (parsedChain == null) {
                val errMsg = chainResult.exceptionOrNull()?.message
                    ?: "Unable to load $cleanUnderlying option chain."
                _state.value = _state.value.copy(
                    shortCallFinderState = currentSheet.copy(
                        isLoading = false,
                        errorMessage = errMsg
                    )
                )
                return@launch
            }
            latestParsedChain = parsedChain
            val evaluated = evaluateHeldLeapsWithChain(
                leaps = leaps,
                currentShortLeg = currentSheet.currentShortLeg,
                chain = parsedChain,
                config = currentSheet.filterConfig
            )
            _state.value = _state.value.copy(
                shortCallFinderState = currentSheet.copy(
                    isLoading = false,
                    errorMessage = null,
                    result = evaluated
                )
            )
        }
    }

    fun updateShortCallFilter(config: ShortCallFilterConfig) {
        val current = _state.value.shortCallFinderState ?: return
        val cachedChain = latestParsedChain?.takeIf { it.calls.isNotEmpty() }
        if (cachedChain != null) {
            val evaluated = evaluateHeldLeapsWithChain(
                leaps = current.leapsLeg,
                currentShortLeg = current.currentShortLeg,
                chain = cachedChain,
                config = config
            )
            _state.value = _state.value.copy(
                shortCallFinderState = current.copy(
                    filterConfig = config,
                    isLoading = false,
                    errorMessage = null,
                    result = evaluated
                )
            )
        } else {
            _state.value = _state.value.copy(
                shortCallFinderState = current.copy(filterConfig = config)
            )
            openHeldLeapsShortCallFinderFor(current.leapsLeg)
        }
    }

    fun stageOptimalShortCall(candidate: OptimalShortCallCandidate) {
        val sheet = _state.value.shortCallFinderState ?: return
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val acctHash = latestAccountSummary?.accountHash
            val blocked = computeStagingBlockedReason(activeMode, acctHash)
            if (blocked != null) {
                _state.value = _state.value.copy(
                    shortCallFinderState = sheet.copy(stagingBlockedReason = blocked),
                    snackbarMessage = blocked
                )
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
            _state.value = _state.value.copy(
                shortCallFinderState = null,
                snackbarMessage = "Staged ${candidate.occSymbol} (${activeMode.name}) in Order Ticket."
            )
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
        _state.value = _state.value.copy(snackbarMessage = handoff.message)
    }

    fun dismissOptimalShortCallFinder() {
        _state.value = _state.value.copy(shortCallFinderState = null)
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
        accountHash: String?
    ): String? {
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
        return evaluateOptimalShortCallsUseCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain.calls,
            currentShortLeg = currentShortLeg,
            closedRollCreditsPerShare = closedCredits,
            config = config,
            exDivDate = exDivDate,
            upcomingDividendAmount = upcomingDiv
        )
    }

    fun consumeSnackbar() {
        _state.value = _state.value.copy(snackbarMessage = null)
    }

    override fun onCleared() {
        super.onCleared()
        streamerClient.setChartOverlaySymbol(null)
        quotePollJob?.cancel()
    }

    private fun updateOverlaySubscriptionState() {
        if (!isScreenVisible) return
        val sym = _state.value.symbol
        if (_state.value.isLiveMarketData) {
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
                _state.value = _state.value.copy(isChartStreamingLive = streamerAuthed)
                if (authed && !streamerAuthed) {
                    val quotes = marketDataRepository.getQuotes(listOf(sym), forceRefresh = true).getOrNull()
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
                _state.value = _state.value.copy(
                    isChartStreamingLive = st == StreamerConnectionState.AUTHENTICATED
                )
            }
        }
    }

    private fun observeRegimeChanges() {
        viewModelScope.launch {
            regimeStateHolder.currentEvaluation.collect { eval ->
                val regime = eval?.regime ?: MarketRegime.CAUTION_ELEVATED_VOL
                if (regime != _state.value.activeRegime) {
                    _state.value = _state.value.copy(activeRegime = regime)
                    recomputeOptimizer()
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
                val lines = buildBasePriceLines(snap.symbol, snap.mode, snap.positions, snap.rules, snap.workingOrders)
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
                    val pmccRep = validatePmccStructureUseCase.validatePortfolio(
                        positions = symPositions,
                        rollCreditsByLongSymbol = rollCredits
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
                _state.value = _state.value.copy(
                    executionMode = snap.mode,
                    baseOverlayPriceLines = lines,
                    suggestedStopQty = qtySuggestion,
                    heldLeapsForSymbol = heldLeaps,
                    hasUnhedgedLeapsForSymbol = hasUnhedgedLeaps
                )
                if (_state.value.capitalPreset == OptimizerCapitalPreset.SAFE_CAP && latestParsedChain != null) {
                    recomputeOptimizer()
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
        positions: List<Position>,
        rules: List<SentinelRule>,
        orders: List<WorkingOrder>
    ): List<JsPriceLine> {
        val normalizedTarget = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val out = mutableListOf<JsPriceLine>()
        positions.firstOrNull {
            SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == normalizedTarget &&
                it.category == AssetCategory.EQUITY &&
                it.averageCost > BigDecimal.ZERO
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
    }

    private fun loadCandles(symbol: String, timeframe: ChartTimeframe, forceRefresh: Boolean) {
        chartLoadJob?.cancel()
        chartLoadJob = viewModelScope.launch {
            _state.value = _state.value.copy(isLoadingChart = true)
            val authState = authRepository.observeAuthState().first()
            val canUseLive = authState.status == OAuthStatus.AUTHENTICATED ||
                authState.status == OAuthStatus.REFRESH_EXPIRING_SOON

            var liveOk = false
            val candles = if (canUseLive) {
                val res = marketDataRepository.getChartCandles(symbol, timeframe, forceRefresh)
                val data = res.getOrNull()
                if (!data.isNullOrEmpty()) {
                    liveOk = true
                    data
                } else {
                    demoChartCandleProvider.buildDemoCandles(symbol, timeframe)
                }
            } else {
                demoChartCandleProvider.buildDemoCandles(symbol, timeframe)
            }

            if (canUseLive && isScreenVisible && liveOk) {
                streamerClient.setChartOverlaySymbol(symbol)
            }

            val indicators = withContext(Dispatchers.Default) {
                indicatorCalculator.computeAll(
                    candles = candles,
                    includeSessionVwap = timeframe.isIntraday
                )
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

            _state.value = _state.value.copy(
                isLoadingChart = false,
                isLiveMarketData = liveOk || _state.value.isLiveMarketData,
                candles = candles,
                indicators = indicators,
                chartResetCounter = _state.value.chartResetCounter + 1,
                latestLiveBar = null,
                spotPrice = when {
                    _state.value.spotPrice > 0.0 -> _state.value.spotPrice
                    liveSpotFromQuote != null -> liveSpotFromQuote
                    else -> latestClose
                },
                dayChangeDollar = if (canUseLive) liveDayDollar else null,
                dayChangePct = if (canUseLive) liveDayPct else null
            )
        }
    }

    private fun loadChainAndOptimizer(symbol: String, forceRefresh: Boolean) {
        chainLoadJob?.cancel()
        chainLoadJob = viewModelScope.launch {
            _state.value = _state.value.copy(isLoadingChain = true, isComputingOptimizer = true)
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
                    val parsed = withContext(Dispatchers.Default) {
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

            if (parsedChain == null) {
                val demo = demoOptionChainProvider.buildDemoData(symbol)
                parsedChain = demo.chain
                volRankValue = demo.volRank.volRank
                sma50Value = demo.sma50
                isDemo = true
            }

            latestParsedChain = parsedChain
            val board = withContext(Dispatchers.Default) {
                chainBoardBuilder.buildBoard(parsedChain, _state.value.strikeWindow)
            }

            val autoExpanded = _state.value.expandedExpirations.ifEmpty {
                val targetSection = board.sections.firstOrNull { it.dte in 25..45 }
                    ?: board.sections.firstOrNull()
                if (targetSection != null) setOf(targetSection.expirationDate) else emptySet()
            }

            _state.value = _state.value.copy(
                isLoadingChain = false,
                isLiveMarketData = !isDemo,
                spotPrice = parsedChain.underlyingPrice.takeIf { it > 0.0 } ?: _state.value.spotPrice,
                dayChangeDollar = if (canUseLive) (dayDollar ?: _state.value.dayChangeDollar) else null,
                dayChangePct = if (canUseLive) (dayPct ?: _state.value.dayChangePct) else null,
                volRank52w = volRankValue,
                sma50 = sma50Value,
                chainBoard = board,
                expandedExpirations = autoExpanded
            )
            recomputeOptimizer(isDemoData = isDemo)
        }
    }

    private fun recomputeOptimizer(isDemoData: Boolean = !_state.value.isLiveMarketData) {
        val chain = latestParsedChain ?: return
        optimizerJob?.cancel()
        optimizerJob = viewModelScope.launch {
            _state.value = _state.value.copy(isComputingOptimizer = true)
            val cur = _state.value
            val resolvedBudget = resolveCapitalBudget(cur.capitalPreset, latestAccountSummary)
            val report = withContext(Dispatchers.Default) {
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
            _state.value = _state.value.copy(
                isComputingOptimizer = false,
                resolvedCapitalBudget = resolvedBudget,
                optimizationReport = report
            )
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
        val cur = _state.value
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
                tickBucket < lastBucket -> return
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

        _state.value = cur.copy(
            spotPrice = price,
            dayChangeDollar = dayChangeDollar ?: cur.dayChangeDollar,
            dayChangePct = dayChangePct ?: cur.dayChangePct,
            candles = nextCandles,
            latestLiveBar = updatedBar ?: cur.latestLiveBar
        )
    }

    private fun updateToggles(transform: ChartOverlayToggles.() -> ChartOverlayToggles) {
        _state.value = _state.value.copy(overlayToggles = _state.value.overlayToggles.transform())
    }

    private fun postMessage(msg: String) {
        _state.value = _state.value.copy(snackbarMessage = msg)
    }

    private fun sanitizeTicker(raw: String): String {
        val clean = SchwabSymbolNormalizer.toDisplaySymbol(raw)
        return if (clean.isNotBlank() && !clean.contains("..") && TICKER_REGEX.matches(clean)) {
            clean
        } else {
            "SPY"
        }
    }

    companion object {
        private const val QUOTE_POLL_INTERVAL_MS = 5_000L
        private val TICKER_REGEX = Regex("""^[A-Z0-9](?:[A-Z0-9.\-]{0,14}[A-Z0-9])?$""")
    }
}
