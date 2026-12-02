package com.schwabquant.app.presentation.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.BetaWeightingCalculator
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.PortfolioStressCalculator
import com.schwabquant.app.core.quant.StressIvMode
import com.schwabquant.app.core.quant.StressMatrixSummary
import com.schwabquant.app.core.quant.StressScenarioResult
import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.repository.DemoOptionChainProvider
import com.schwabquant.app.domain.model.BearChecklistEvaluation
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.PmccLedgerSummary
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccValidationReport
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.usecase.EvaluateExDivRadarUseCase
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import com.schwabquant.app.domain.usecase.ExDivRadarAlert
import com.schwabquant.app.domain.usecase.GeneratePortfolioAdviceUseCase
import com.schwabquant.app.domain.usecase.PortfolioAdviceCard
import com.schwabquant.app.domain.usecase.TrackWashSalesUseCase
import com.schwabquant.app.domain.usecase.ValidatePmccStructureUseCase
import com.schwabquant.app.domain.usecase.WashSaleFlag
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.roundToInt

data class DashboardUiState(
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val selectedSource: PortfolioDataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
    val snapshot: PortfolioSnapshot? = null,
    val stressMatrix: List<StressScenarioResult> = emptyList(),
    val stressSummary: StressMatrixSummary? = null,
    val stressIvMode: StressIvMode = StressIvMode.TERM_STRUCTURE_SQRT,
    val pmccReport: PmccValidationReport? = null,
    val pmccLedgerSummary: PmccLedgerSummary? = null,
    val shortCallFinderState: OptimalShortCallSheetState? = null,
    val includeVolSkewShock: Boolean = true,
    val washSaleFlags: List<WashSaleFlag> = emptyList(),
    val exDivAlerts: List<ExDivRadarAlert> = emptyList(),
    val adviceCards: List<PortfolioAdviceCard> = emptyList(),
    val workingOrders: List<WorkingOrder> = emptyList(),
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val expandedGroups: Set<String> = emptySet(),
    val isRefreshing: Boolean = false,
    val isSyncingRolls: Boolean = false,
    val snackbarMessage: String? = null,
    val errorMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val preferences: AppPreferencesDataStore,
    private val portfolioRepository: PortfolioRepository,
    private val orderRepository: OrderRepository,
    private val pmccLedgerRepository: PmccLedgerRepository,
    private val marketDataRepository: MarketDataRepository,
    private val optionChainParser: OptionChainParser,
    private val demoOptionChainProvider: DemoOptionChainProvider,
    private val evaluateOptimalShortCallsUseCase: EvaluateOptimalShortCallsUseCase,
    private val pmccShortCallHandoffFormatter: PmccShortCallHandoffFormatter,
    private val betaWeightingCalculator: BetaWeightingCalculator,
    private val portfolioStressCalculator: PortfolioStressCalculator,
    private val validatePmccStructureUseCase: ValidatePmccStructureUseCase,
    private val trackWashSalesUseCase: TrackWashSalesUseCase,
    private val evaluateExDivRadarUseCase: EvaluateExDivRadarUseCase,
    private val generatePortfolioAdviceUseCase: GeneratePortfolioAdviceUseCase,
    private val geminiHandoffManager: GeminiHandoffManager,
    private val regimeStateHolder: RegimeStateHolder,
    private val stagedOrderHolder: StagedOrderHolder
) : ViewModel() {

    internal var nowProvider: () -> Long = System::currentTimeMillis

    private data class CachedChainEntry(
        val chain: ParsedOptionChain,
        val fetchedAtEpochMs: Long,
        val isDemoChain: Boolean = false
    )

    private val chainCache = ConcurrentHashMap<Pair<ExecutionMode, String>, CachedChainEntry>()
    private var shortCallFinderJob: Job? = null
    private var shortCallRequestId: Long = 0L
    private var refreshJob: Job? = null
    private var refreshToken: Long = 0L
    private var syncRollsJob: Job? = null
    private var syncRollsToken: Long = 0L

    private val includeVolSkewShockState = MutableStateFlow(true)
    private val stressIvModeState = MutableStateFlow(StressIvMode.TERM_STRUCTURE_SQRT)
    private val expandedGroupsState = MutableStateFlow<Set<String>>(emptySet())
    private val shortCallFinderState = MutableStateFlow<OptimalShortCallSheetState?>(null)
    private val isRefreshingState = MutableStateFlow(false)
    private val isSyncingRollsState = MutableStateFlow(false)
    private val snackbarState = MutableStateFlow<String?>(null)
    private val errorState = MutableStateFlow<String?>(null)

    private val snapshotFlow = preferences.selectedPortfolioSource.flatMapLatest { source ->
        portfolioRepository.observePortfolioSnapshot(source)
    }

    private val ledgerSummaryFlow: Flow<PmccLedgerSummary?> = combine(
        preferences.selectedPortfolioSource,
        snapshotFlow
    ) { selectedSource, snapshot ->
        val hash = snapshot?.accountSummary?.accountHash?.trim().orEmpty()
        if (selectedSource != PortfolioDataSource.LIVE_SCHWAB_READ_ONLY ||
            hash.isEmpty() ||
            hash.equals("SHADOW_PAPER", ignoreCase = true) ||
            hash.equals("SHADOW", ignoreCase = true)
        ) {
            ""
        } else {
            hash
        }
    }
        .distinctUntilChanged()
        .flatMapLatest { hash ->
            if (hash.isEmpty()) flowOf(null) else pmccLedgerRepository.observeLedgerSummary(hash)
        }

    private data class CoreTelemetryTuple(
        val mode: ExecutionMode,
        val source: PortfolioDataSource,
        val snapshot: PortfolioSnapshot?,
        val washFlags: List<WashSaleFlag>,
        val regime: BearChecklistEvaluation?
    )

    private data class OrderUiTuple(
        val orders: List<WorkingOrder>,
        val logs: List<AuditLogEntity>,
        val includeVolSkew: Boolean,
        val stressIvMode: StressIvMode,
        val expanded: Set<String>
    )

    private data class ChromeTuple(
        val refreshing: Boolean,
        val syncingRolls: Boolean,
        val snackbar: String?,
        val error: String?,
        val ledgerSummary: PmccLedgerSummary?,
        val shortCallFinder: OptimalShortCallSheetState?
    )

    private val coreFlow = combine(
        preferences.executionMode,
        preferences.selectedPortfolioSource,
        snapshotFlow,
        trackWashSalesUseCase.observeWashSaleFlags(),
        regimeStateHolder.currentEvaluation
    ) { mode, source, snapshot, washFlags, regime ->
        CoreTelemetryTuple(mode, source, snapshot, washFlags, regime)
    }

    private val orderAndUiFlow = combine(
        orderRepository.observeWorkingOrders(),
        orderRepository.observeRecentAuditLogs(25),
        includeVolSkewShockState,
        stressIvModeState,
        expandedGroupsState
    ) { orders, logs, volSkew, ivMode, expanded ->
        OrderUiTuple(orders, logs, volSkew, ivMode, expanded)
    }

    private val chromeBaseFlow = combine(
        isRefreshingState,
        isSyncingRollsState,
        snackbarState,
        errorState,
        ledgerSummaryFlow
    ) { refreshing, syncingRolls, snackbar, err, ledgerSummary ->
        ChromeTuple(refreshing, syncingRolls, snackbar, err, ledgerSummary, null)
    }

    private val chromeFlow = combine(
        chromeBaseFlow,
        shortCallFinderState
    ) { base, finder ->
        base.copy(shortCallFinder = finder)
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        coreFlow,
        orderAndUiFlow,
        chromeFlow
    ) { core, orderUi, chrome ->
        val snapshot = core.snapshot
        val stressSummary = if (snapshot != null && snapshot.positions.isNotEmpty()) {
            portfolioStressCalculator.computeStressSummary(
                positions = snapshot.positions,
                accountNetLiq = snapshot.accountSummary.netLiquidationValue.toDouble(),
                spySpot = snapshot.spySpot,
                spyBetaDelta = snapshot.aggregatedGreeks.spyBetaWeightedDelta,
                includeVolSkewShock = orderUi.includeVolSkew,
                ivMode = orderUi.stressIvMode
            )
        } else {
            null
        }
        val stressMatrix = stressSummary?.scenarios.orEmpty()
        val rollCreditsMap = chrome.ledgerSummary?.closedRollCreditsByLongSymbol?.takeIf { it.isNotEmpty() }
            ?: snapshot?.closedRollCreditsByLongSymbol?.takeIf {
                core.source == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY && it.isNotEmpty()
            }
        val pmccReport = if (snapshot != null && snapshot.positions.isNotEmpty()) {
            val spotByUnderlying = buildMap<String, Double> {
                snapshot.groups.forEach { g ->
                    if (g.underlyingSpot.isFinite() && g.underlyingSpot > 0.0) {
                        put(SchwabSymbolNormalizer.toDisplaySymbol(g.underlyingSymbol), g.underlyingSpot)
                    }
                }
                snapshot.positions.forEach { pos ->
                    val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                    if (!containsKey(key)) {
                        val spot = pos.underlyingSpot?.takeIf { it.isFinite() && it > 0.0 }
                            ?: if (pos.category == com.schwabquant.app.domain.model.AssetCategory.EQUITY) {
                                pos.markPrice.toDouble().takeIf { it.isFinite() && it > 0.0 }
                            } else {
                                null
                            }
                        if (spot != null) put(key, spot)
                    }
                }
            }
            val dividendYieldByUnderlying = buildMap<String, Double> {
                snapshot.positions.forEach { pos ->
                    val div = pos.divYield?.takeIf { it.isFinite() && it >= 0.0 } ?: return@forEach
                    val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                    if (!containsKey(key)) put(key, div)
                }
            }
            validatePmccStructureUseCase.validatePortfolio(
                positions = snapshot.positions,
                rollCreditsByLongSymbol = rollCreditsMap,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            )
        } else {
            null
        }

        val exDivAlerts = if (snapshot != null) {
            evaluateExDivRadarUseCase(snapshot.positions)
        } else {
            emptyList()
        }

        val adviceCards = generatePortfolioAdviceUseCase.generateAdviceCards(
            snapshot = snapshot,
            exDivAlerts = exDivAlerts,
            regime = core.regime
        )

        DashboardUiState(
            executionMode = core.mode,
            selectedSource = core.source,
            snapshot = snapshot,
            stressMatrix = stressMatrix,
            stressSummary = stressSummary,
            stressIvMode = orderUi.stressIvMode,
            pmccReport = pmccReport,
            pmccLedgerSummary = chrome.ledgerSummary,
            shortCallFinderState = chrome.shortCallFinder,
            includeVolSkewShock = orderUi.includeVolSkew,
            washSaleFlags = core.washFlags,
            exDivAlerts = exDivAlerts,
            adviceCards = adviceCards,
            workingOrders = orderUi.orders,
            auditLogs = orderUi.logs,
            expandedGroups = orderUi.expanded,
            isRefreshing = chrome.refreshing,
            isSyncingRolls = chrome.syncingRolls,
            snackbarMessage = chrome.snackbar,
            errorMessage = chrome.error
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState()
    )

    init {
        viewModelScope.launch {
            var previousMode: ExecutionMode? = null
            preferences.executionMode.collect { mode ->
                if (previousMode == ExecutionMode.SHADOW && mode == ExecutionMode.LIVE) {
                    chainCache.clear()
                    shortCallRequestId++
                    shortCallFinderJob?.cancel()
                    shortCallFinderJob = null
                    shortCallFinderState.value = null
                } else if (mode == ExecutionMode.LIVE) {
                    purgeShadowAndDemoChainCache()
                }
                previousMode = mode
            }
        }
    }

    private fun purgeShadowAndDemoChainCache() {
        chainCache.entries.removeIf { entry ->
            entry.key.first == ExecutionMode.SHADOW || entry.value.isDemoChain
        }
    }

    private fun launchTrackedRefresh(block: suspend () -> Unit) {
        refreshJob?.cancel()
        val token = ++refreshToken
        isRefreshingState.value = true
        errorState.value = null
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                if (refreshToken == token) {
                    isRefreshingState.value = false
                    refreshJob = null
                }
            }
        }
        refreshJob = job
        job.start()
    }

    private suspend fun performRefresh(source: PortfolioDataSource) {
        val result = when (source) {
            PortfolioDataSource.LIVE_SCHWAB_READ_ONLY -> portfolioRepository.refreshLivePortfolio()
            PortfolioDataSource.SHADOW_PAPER_LEDGER -> portfolioRepository.refreshShadowPortfolio()
        }
        result.onFailure { err ->
            errorState.value = err.message ?: "Failed to refresh portfolio data."
        }
        orderRepository.getWorkingOrders(forceRefresh = true)
    }

    fun selectDataSource(source: PortfolioDataSource) {
        launchTrackedRefresh {
            preferences.setSelectedPortfolioSource(source)
            performRefresh(source)
        }
    }

    fun refresh(explicitSource: PortfolioDataSource = uiState.value.selectedSource) {
        launchTrackedRefresh {
            performRefresh(explicitSource)
        }
    }

    fun seedDemoPortfolio() {
        launchTrackedRefresh {
            portfolioRepository.seedDemoPortfolio()
                .onSuccess {
                    portfolioRepository.refreshShadowPortfolio()
                    snackbarState.value = "Seeded demo PMCC + NVDA LEAPS + Wash-Sale portfolio."
                }
                .onFailure { err ->
                    errorState.value = err.message ?: "Failed to seed demo portfolio."
                }
        }
    }

    fun openNewOrderTicket() {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val activeSource = preferences.selectedPortfolioSource.first()
            if (activeMode == ExecutionMode.LIVE && activeSource == PortfolioDataSource.SHADOW_PAPER_LEDGER) {
                stagedOrderHolder.stageBlankOrder(symbol = "GOOG", spotPrice = 270.0)
                return@launch
            }
            val activeSnapshot = resolveAuthoritativeSnapshot(activeSource)
            val firstGroup = activeSnapshot?.groups?.firstOrNull()
            val firstSym = firstGroup?.underlyingSymbol ?: "GOOG"
            val spot = firstGroup?.underlyingSpot ?: 270.0
            stagedOrderHolder.stageBlankOrder(symbol = firstSym, spotPrice = spot)
        }
    }

    fun stageAdviceOrder(draft: OrderDraft) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val activeSource = preferences.selectedPortfolioSource.first()
            val activeSnapshot = portfolioRepository.observePortfolioSnapshot(activeSource).first()
                ?: uiState.value.snapshot
            val effectiveSource = if (activeSnapshot?.dataSource == PortfolioDataSource.SHADOW_PAPER_LEDGER) {
                PortfolioDataSource.SHADOW_PAPER_LEDGER
            } else {
                activeSource
            }
            val activeAcctHash = activeSnapshot?.accountSummary?.accountHash
                ?: uiState.value.snapshot?.accountSummary?.accountHash
            val blocked = computeStagingBlockedReason(
                mode = activeMode,
                selectedSource = effectiveSource,
                accountHash = activeAcctHash,
                isDemoChain = false
            )
            if (blocked != null) {
                snackbarState.value = blocked
                return@launch
            }
            stagedOrderHolder.stageDraft(draft)
        }
    }

    fun cancelWorkingOrder(orderId: String) {
        viewModelScope.launch {
            val targetOrder = uiState.value.workingOrders.firstOrNull { it.orderId == orderId }
            val mode = targetOrder?.executionMode ?: uiState.value.executionMode
            val hash = if (mode == ExecutionMode.LIVE) {
                uiState.value.snapshot?.accountSummary?.accountHash
                    ?.takeUnless { it.equals("SHADOW_PAPER", ignoreCase = true) || it.equals("SHADOW", ignoreCase = true) }
                    .orEmpty()
            } else {
                "SHADOW_PAPER"
            }
            orderRepository.cancelOrder(hash, orderId, mode)
                .onSuccess { snackbarState.value = "Canceled order $orderId." }
                .onFailure { err -> errorState.value = err.message ?: "Cancel failed." }
        }
    }

    fun simulateShadowFill(orderId: String) {
        viewModelScope.launch {
            orderRepository.simulateShadowFill(orderId)
                .onSuccess { res ->
                    portfolioRepository.refreshShadowPortfolio()
                    snackbarState.value = res.message
                }
                .onFailure { err ->
                    errorState.value = err.message ?: "Simulated fill failed."
                }
        }
    }

    fun refreshWorkingOrders() {
        viewModelScope.launch {
            orderRepository.getWorkingOrders(forceRefresh = true)
                .onFailure { err -> errorState.value = err.message ?: "Failed to load working orders." }
        }
    }

    fun toggleVolSkewShock(enabled: Boolean) {
        includeVolSkewShockState.value = enabled
    }

    fun selectStressIvMode(mode: StressIvMode) {
        stressIvModeState.value = mode
    }

    fun toggleGroupExpanded(underlyingSymbol: String) {
        val current = expandedGroupsState.value.toMutableSet()
        if (!current.add(underlyingSymbol)) {
            current.remove(underlyingSymbol)
        }
        expandedGroupsState.value = current
    }

    fun logManualWashSaleTrade(
        underlyingSymbol: String,
        symbol: String,
        assetType: String,
        instruction: String,
        quantity: Int,
        price: Double,
        realizedPnl: Double?
    ) {
        viewModelScope.launch {
            runCatching {
                trackWashSalesUseCase.logManualTrade(
                    underlyingSymbol = underlyingSymbol,
                    symbol = symbol,
                    assetType = assetType,
                    instruction = instruction,
                    quantity = quantity,
                    price = price,
                    realizedPnl = realizedPnl
                )
            }.onSuccess {
                snackbarState.value = "Trade logged to 61-day Wash-Sale ledger."
            }.onFailure { err ->
                errorState.value = err.message ?: "Failed to log trade."
            }
        }
    }

    fun syncWashSalesFromSchwab() {
        launchTrackedRefresh {
            trackWashSalesUseCase.syncFilledOrdersFromSchwab()
                .onSuccess { inserted ->
                    snackbarState.value = "Synced $inserted filled order leg(s) from Schwab (65d)."
                }
                .onFailure { err ->
                    errorState.value = err.message ?: "Schwab order sync failed."
                }
        }
    }

    fun syncPmccRolls() {
        syncRollsJob?.cancel()
        val token = ++syncRollsToken
        isSyncingRollsState.value = true
        errorState.value = null
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                val activeMode = preferences.executionMode.first()
                val liveSnapshot = portfolioRepository
                    .observePortfolioSnapshot(PortfolioDataSource.LIVE_SCHWAB_READ_ONLY)
                    .first()
                    ?: uiState.value.snapshot
                val hash = liveSnapshot?.accountSummary?.accountHash?.trim().orEmpty()
                if (activeMode != ExecutionMode.LIVE ||
                    hash.isEmpty() ||
                    hash.equals("SHADOW_PAPER", ignoreCase = true) ||
                    hash.equals("SHADOW", ignoreCase = true)
                ) {
                    snackbarState.value = "Switch to LIVE Mode with a connected Schwab account to sync PMCC rolls."
                    return@launch
                }
                pmccLedgerRepository.syncFromSchwab(
                    accountHash = hash,
                    livePositions = liveSnapshot?.positions.orEmpty()
                )
                    .onSuccess { summary ->
                        snackbarState.value = if (summary.lastStatus == "EMPTY_ANOMALY") {
                            "TX_SYNC_EMPTY_ANOMALY: Schwab returned 0 transactions; preserved existing ledger."
                        } else {
                            "Synced ${summary.shortCycles.size} short cycle(s) across ${summary.leapsLots.size} LEAPS lot(s)."
                        }
                    }
                    .onFailure { err ->
                        errorState.value = err.message ?: "PMCC roll ledger sync failed."
                    }
            } finally {
                if (syncRollsToken == token) {
                    isSyncingRollsState.value = false
                    syncRollsJob = null
                }
            }
        }
        syncRollsJob = job
        job.start()
    }

    fun assignManualRollLink(shortCycleId: String, leapsLotId: String) {
        viewModelScope.launch {
            val state = uiState.value
            val hash = state.snapshot?.accountSummary?.accountHash?.trim().orEmpty()
            if (hash.isEmpty() ||
                hash.equals("SHADOW_PAPER", ignoreCase = true) ||
                hash.equals("SHADOW", ignoreCase = true)
            ) {
                snackbarState.value = "Manual roll attribution requires an active LIVE account ledger."
                return@launch
            }
            pmccLedgerRepository.assignManualRollLink(
                accountHash = hash,
                shortCycleId = shortCycleId,
                leapsLotId = leapsLotId,
                livePositions = state.snapshot?.positions.orEmpty()
            )
                .onSuccess {
                    snackbarState.value = "Assigned manual roll attribution override."
                }
                .onFailure { err ->
                    errorState.value = err.message ?: "Failed to update manual roll link."
                }
        }
    }

    fun openOptimalShortCallFinder(
        leapsLeg: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg? = null
    ) {
        shortCallFinderJob?.cancel()
        shortCallFinderJob = null
        val requestId = ++shortCallRequestId

        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
        val existingSheet = shortCallFinderState.value
        val filterConfig = existingSheet
            ?.takeIf { it.leapsLeg.symbol == leapsLeg.symbol }
            ?.filterConfig
            ?: ShortCallFilterConfig()

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val activeMode = preferences.executionMode.first()
            val activeSource = preferences.selectedPortfolioSource.first()
            if (requestId != shortCallRequestId) return@launch
            if (activeMode == ExecutionMode.LIVE) {
                purgeShadowAndDemoChainCache()
            }

            val activeSnapshot = resolveAuthoritativeSnapshot(activeSource)
            val activeAcctHash = activeSnapshot?.accountSummary?.accountHash
            val effectiveState = buildEffectiveDashboardState(activeMode, activeSource, activeSnapshot)

            val (resolvedShortLeg, uncoveredLots) = if (currentShortLeg != null) {
                currentShortLeg to abs(leapsLeg.quantity).roundToInt().coerceAtLeast(1)
            } else {
                resolveLeapsRollContext(leapsLeg, effectiveState.pmccReport)
            }

            val nowMs = nowProvider()
            val cacheKey = activeMode to cleanUnderlying
            val cached = chainCache[cacheKey]?.takeIf {
                nowMs - it.fetchedAtEpochMs < CHAIN_CACHE_TTL_MS &&
                    it.chain.calls.isNotEmpty() &&
                    !(activeMode == ExecutionMode.LIVE && it.isDemoChain)
            }
            if (cached != null) {
                val blockedReason = computeStagingBlockedReason(
                    mode = activeMode,
                    selectedSource = activeSource,
                    accountHash = activeAcctHash,
                    isDemoChain = cached.isDemoChain
                )
                val evaluated = evaluateShortCallsForLeaps(
                    leaps = leapsLeg,
                    currentShortLeg = resolvedShortLeg,
                    chain = cached.chain,
                    config = filterConfig,
                    state = effectiveState
                )
                if (requestId != shortCallRequestId) return@launch
                shortCallFinderState.value = OptimalShortCallSheetState(
                    leapsLeg = leapsLeg,
                    currentShortLeg = resolvedShortLeg,
                    filterConfig = filterConfig,
                    isLoading = false,
                    errorMessage = null,
                    result = evaluated,
                    availableUncoveredLots = uncoveredLots,
                    stagingBlockedReason = blockedReason,
                    isDemoChain = cached.isDemoChain
                )
                return@launch
            }

            val initialBlockedReason = computeStagingBlockedReason(
                mode = activeMode,
                selectedSource = activeSource,
                accountHash = activeAcctHash,
                isDemoChain = false
            )
            shortCallFinderState.value = OptimalShortCallSheetState(
                leapsLeg = leapsLeg,
                currentShortLeg = resolvedShortLeg,
                filterConfig = filterConfig,
                isLoading = true,
                errorMessage = null,
                result = null,
                availableUncoveredLots = uncoveredLots,
                stagingBlockedReason = initialBlockedReason,
                isDemoChain = false
            )

            val chainResult = marketDataRepository.getSingleTickerOptionChain(
                symbol = cleanUnderlying,
                forceRefresh = false
            )
            if (requestId != shortCallRequestId) return@launch

            val fetchTimeMs = nowProvider()
            val modeNow = preferences.executionMode.first()
            val sourceNow = preferences.selectedPortfolioSource.first()
            val snapshotNow = resolveAuthoritativeSnapshot(sourceNow)
            val divYield = snapshotNow?.positions
                ?.firstOrNull {
                    SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying &&
                        (it.divYield ?: 0.0) > 0.0
                }
                ?.divYield ?: 0.0

            val parsedFromNetwork = chainResult.getOrNull()?.let { dto ->
                optionChainParser.parse(dto, divYield = divYield, fetchedAtEpochMs = fetchTimeMs)
            }?.takeIf { it.calls.isNotEmpty() }

            val resolvedChain: ParsedOptionChain?
            val isDemoChain: Boolean
            if (parsedFromNetwork != null) {
                chainCache[modeNow to cleanUnderlying] = CachedChainEntry(
                    chain = parsedFromNetwork,
                    fetchedAtEpochMs = fetchTimeMs,
                    isDemoChain = false
                )
                resolvedChain = parsedFromNetwork
                isDemoChain = false
            } else if (modeNow == ExecutionMode.SHADOW) {
                val demoChain = demoOptionChainProvider.buildDemoData(cleanUnderlying).chain
                    .takeIf { it.calls.isNotEmpty() }
                if (demoChain != null) {
                    chainCache[ExecutionMode.SHADOW to cleanUnderlying] = CachedChainEntry(
                        chain = demoChain,
                        fetchedAtEpochMs = fetchTimeMs,
                        isDemoChain = true
                    )
                }
                resolvedChain = demoChain
                isDemoChain = demoChain != null
            } else {
                resolvedChain = null
                isDemoChain = false
            }

            val commitMode = preferences.executionMode.first()
            val commitSource = preferences.selectedPortfolioSource.first()
            val commitSnapshot = resolveAuthoritativeSnapshot(commitSource)
            if (requestId != shortCallRequestId) return@launch

            if (commitMode == ExecutionMode.LIVE && isDemoChain) {
                purgeShadowAndDemoChainCache()
                shortCallFinderState.value = null
                return@launch
            }

            val commitState = buildEffectiveDashboardState(commitMode, commitSource, commitSnapshot)
            val commitBlockedReason = computeStagingBlockedReason(
                mode = commitMode,
                selectedSource = commitSource,
                accountHash = commitSnapshot?.accountSummary?.accountHash,
                isDemoChain = isDemoChain
            )

            val currentSheet = shortCallFinderState.value ?: return@launch
            if (resolvedChain == null) {
                val errMsg = chainResult.exceptionOrNull()?.message
                    ?: "Unable to load $cleanUnderlying option chain."
                shortCallFinderState.value = currentSheet.copy(
                    isLoading = false,
                    errorMessage = errMsg,
                    result = null,
                    stagingBlockedReason = commitBlockedReason,
                    isDemoChain = false
                )
                return@launch
            }

            val evaluated = evaluateShortCallsForLeaps(
                leaps = leapsLeg,
                currentShortLeg = currentSheet.currentShortLeg,
                chain = resolvedChain,
                config = currentSheet.filterConfig,
                state = commitState
            )
            shortCallFinderState.value = currentSheet.copy(
                isLoading = false,
                errorMessage = null,
                result = evaluated,
                stagingBlockedReason = commitBlockedReason,
                isDemoChain = isDemoChain
            )
        }
        shortCallFinderJob = job
        job.start()
    }

    fun updateShortCallFilter(config: ShortCallFilterConfig) {
        val current = shortCallFinderState.value ?: return
        val requestId = ++shortCallRequestId
        shortCallFinderJob?.cancel()
        shortCallFinderJob = null

        val updatedSheet = current.copy(filterConfig = config)
        shortCallFinderState.value = updatedSheet

        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val activeMode = preferences.executionMode.first()
            val activeSource = preferences.selectedPortfolioSource.first()
            if (requestId != shortCallRequestId) return@launch
            if (activeMode == ExecutionMode.LIVE) {
                purgeShadowAndDemoChainCache()
            }

            val activeSnapshot = resolveAuthoritativeSnapshot(activeSource)
            val effectiveState = buildEffectiveDashboardState(activeMode, activeSource, activeSnapshot)
            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(updatedSheet.leapsLeg.underlying)
            val nowMs = nowProvider()
            val cached = chainCache[activeMode to cleanUnderlying]?.takeIf {
                nowMs - it.fetchedAtEpochMs < CHAIN_CACHE_TTL_MS &&
                    it.chain.calls.isNotEmpty() &&
                    !(activeMode == ExecutionMode.LIVE && it.isDemoChain)
            }
            if (cached != null) {
                val evaluated = evaluateShortCallsForLeaps(
                    leaps = updatedSheet.leapsLeg,
                    currentShortLeg = updatedSheet.currentShortLeg,
                    chain = cached.chain,
                    config = config,
                    state = effectiveState
                )
                val blockedReason = computeStagingBlockedReason(
                    mode = activeMode,
                    selectedSource = activeSource,
                    accountHash = activeSnapshot?.accountSummary?.accountHash,
                    isDemoChain = cached.isDemoChain
                )
                if (requestId != shortCallRequestId) return@launch
                val latestSheet = shortCallFinderState.value ?: return@launch
                shortCallFinderState.value = latestSheet.copy(
                    filterConfig = config,
                    isLoading = false,
                    errorMessage = null,
                    result = evaluated,
                    stagingBlockedReason = blockedReason,
                    isDemoChain = cached.isDemoChain
                )
            } else {
                shortCallFinderJob = null
                openOptimalShortCallFinder(updatedSheet.leapsLeg, updatedSheet.currentShortLeg)
            }
        }
        shortCallFinderJob = job
        job.start()
    }

    fun stageOptimalShortCall(candidate: OptimalShortCallCandidate) {
        val sheet = shortCallFinderState.value ?: return
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val activeSource = preferences.selectedPortfolioSource.first()
            val currentSheet = shortCallFinderState.value
            if (currentSheet == null || currentSheet !== sheet) {
                return@launch
            }
            val canonicalCandidate = currentSheet.result?.candidates?.firstOrNull {
                it.occSymbol == candidate.occSymbol
            } ?: return@launch

            val activeSnapshot = resolveAuthoritativeSnapshot(activeSource)
            val verifiedSheet = shortCallFinderState.value
            if (verifiedSheet == null || verifiedSheet !== sheet) {
                return@launch
            }
            val acctHash = activeSnapshot?.accountSummary?.accountHash
            val blocked = computeStagingBlockedReason(
                mode = activeMode,
                selectedSource = activeSource,
                accountHash = acctHash,
                isDemoChain = verifiedSheet.isDemoChain
            )
            if (blocked != null) {
                shortCallFinderState.value = verifiedSheet.copy(stagingBlockedReason = blocked)
                snackbarState.value = blocked
                return@launch
            }
            val safeAcctHash = evaluateOptimalShortCallsUseCase.resolveSafeAccountHash(
                executionMode = activeMode,
                accountHash = acctHash
            )
            val draft = evaluateOptimalShortCallsUseCase.buildOrderDraft(
                candidate = canonicalCandidate,
                leapsLeg = verifiedSheet.leapsLeg,
                currentShortLeg = verifiedSheet.currentShortLeg,
                executionMode = activeMode,
                accountHash = safeAcctHash,
                availableUncoveredLots = verifiedSheet.availableUncoveredLots
            )
            stagedOrderHolder.stageDraft(draft)
            shortCallFinderState.value = null
            snackbarState.value = "Staged ${canonicalCandidate.occSymbol} (${activeMode.name}) in Order Ticket."
        }
    }

    fun copyShortCallAiPacket() {
        val state = uiState.value
        val result = shortCallFinderState.value?.result ?: return
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(result.leapsLeg.underlying)
        val spot = state.snapshot?.groups
            ?.firstOrNull { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
            ?.underlyingSpot
            ?.takeIf { it > 0.0 }
        val prompt = pmccShortCallHandoffFormatter.format(result, spotPrice = spot)
        val handoff = geminiHandoffManager.handoffPrompt(
            prompt = prompt,
            subject = "SchwabQuant $cleanUnderlying Optimal Short Call",
            sensitiveValuesToRedact = listOfNotNull(
                state.snapshot?.accountSummary?.accountHash,
                state.pmccLedgerSummary?.accountHash
            )
        )
        snackbarState.value = handoff.message
    }

    fun dismissOptimalShortCallFinder() {
        shortCallRequestId++
        shortCallFinderJob?.cancel()
        shortCallFinderJob = null
        shortCallFinderState.value = null
    }

    private fun resolveLeapsRollContext(
        leaps: PmccOptionLeg,
        report: PmccValidationReport?
    ): Pair<PmccOptionLeg?, Int> {
        val unhedgedMatch = report?.unhedgedLeaps?.firstOrNull {
            it.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (unhedgedMatch != null && unhedgedMatch.quantity > 0.0) {
            val lots = abs(unhedgedMatch.quantity).roundToInt().coerceAtLeast(1)
            return null to lots
        }
        val matchingPair = report?.pairs?.firstOrNull {
            it.longLeg.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (matchingPair != null) {
            return matchingPair.shortLeg to matchingPair.contracts.coerceAtLeast(1)
        }
        val fallbackLots = abs(leaps.quantity).roundToInt().coerceAtLeast(1)
        return null to fallbackLots
    }

    private suspend fun resolveAuthoritativeSnapshot(source: PortfolioDataSource): PortfolioSnapshot? =
        portfolioRepository.observePortfolioSnapshot(source).first()
            ?: uiState.value.snapshot?.takeIf { it.dataSource == source }

    private fun buildEffectiveDashboardState(
        mode: ExecutionMode,
        source: PortfolioDataSource,
        snapshot: PortfolioSnapshot?
    ): DashboardUiState = uiState.value.copy(
        executionMode = mode,
        selectedSource = source,
        snapshot = snapshot,
        pmccLedgerSummary = if (
            source == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY &&
            snapshot != null &&
            uiState.value.pmccLedgerSummary?.accountHash == snapshot.accountSummary.accountHash
        ) {
            uiState.value.pmccLedgerSummary
        } else {
            null
        }
    )

    private fun computeStagingBlockedReason(
        mode: ExecutionMode,
        selectedSource: PortfolioDataSource,
        accountHash: String?,
        isDemoChain: Boolean
    ): String? {
        if (mode == ExecutionMode.LIVE && isDemoChain) {
            return "Live staging blocked for simulated demo option chain."
        }
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        return if (mode == ExecutionMode.LIVE &&
            (selectedSource == PortfolioDataSource.SHADOW_PAPER_LEDGER || isShadowAccount)
        ) {
            "Live staging blocked while viewing Shadow Paper Ledger. Switch to Live Account or Shadow Mode."
        } else {
            null
        }
    }

    private fun evaluateShortCallsForLeaps(
        leaps: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg?,
        chain: ParsedOptionChain,
        config: ShortCallFilterConfig,
        state: DashboardUiState
    ): com.schwabquant.app.domain.model.ShortCallEvaluationResult {
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leaps.underlying)
        val closedCredits = state.pmccLedgerSummary?.closedRollCreditsByLongSymbol?.get(leaps.symbol)
            ?: state.snapshot?.takeIf { state.selectedSource == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY }
                ?.closedRollCreditsByLongSymbol?.get(leaps.symbol)
        val underlyingPositions = state.snapshot?.positions
            ?.filter { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
            .orEmpty()
        val exDivDate = underlyingPositions.firstNotNullOfOrNull { pos ->
            pos.divDate?.trim()?.takeIf { it.length >= 10 }?.let { raw ->
                runCatching { LocalDate.parse(raw.substring(0, 10)) }.getOrNull()
            }
        }
        val upcomingDiv = underlyingPositions.firstNotNullOfOrNull {
            it.divAmount?.takeIf { amt -> amt > 0.0 }
        }
        val underlyingSpot = chain.underlyingPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: state.snapshot?.groups
                ?.firstOrNull { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
                ?.underlyingSpot
                ?.takeIf { it.isFinite() && it > 0.0 }
            ?: underlyingPositions.firstNotNullOfOrNull { it.underlyingSpot?.takeIf { s -> s.isFinite() && s > 0.0 } }
        val dividendYield = underlyingPositions.firstNotNullOfOrNull {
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

    fun handoffPortfolioToGemini() {
        val state = uiState.value
        val prompt = generatePortfolioAdviceUseCase(
            snapshot = state.snapshot,
            executionMode = state.executionMode,
            stressMatrix = state.stressMatrix,
            washSaleFlags = state.washSaleFlags,
            exDivAlerts = state.exDivAlerts,
            regime = regimeStateHolder.currentEvaluation.value,
            stressSummary = state.stressSummary,
            pmccReport = state.pmccReport,
            pmccLedgerSummary = state.pmccLedgerSummary
        )
        val result = geminiHandoffManager.handoffPrompt(
            prompt = prompt,
            sensitiveValuesToRedact = listOfNotNull(
                state.snapshot?.accountSummary?.accountHash,
                state.pmccLedgerSummary?.accountHash
            )
        )
        snackbarState.value = result.message
    }

    fun consumeSnackbar() {
        snackbarState.value = null
    }

    companion object {
        private const val CHAIN_CACHE_TTL_MS = 60_000L
    }
}
