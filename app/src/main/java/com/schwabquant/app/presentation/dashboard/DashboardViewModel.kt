package com.schwabquant.app.presentation.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.quant.PortfolioStressCalculator
import com.schwabquant.app.core.quant.StressIvMode
import com.schwabquant.app.core.quant.StressMatrixSummary
import com.schwabquant.app.core.quant.StressScenarioResult
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OptimalShortCallSheetState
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
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.EvaluateExDivRadarUseCase
import com.schwabquant.app.domain.usecase.ExDivRadarAlert
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import com.schwabquant.app.domain.usecase.GeneratePortfolioAdviceUseCase
import com.schwabquant.app.domain.usecase.PortfolioAdviceCard
import com.schwabquant.app.domain.usecase.PortfolioAnalyticsEngine
import com.schwabquant.app.domain.usecase.TrackWashSalesUseCase
import com.schwabquant.app.domain.usecase.WashSaleFlag
import com.schwabquant.app.presentation.components.PmccFinderContext
import com.schwabquant.app.presentation.components.PmccShortCallFinder
import com.schwabquant.app.presentation.components.PmccStageOutcome
import com.schwabquant.app.service.ShortDteArmingStatus
import com.schwabquant.app.service.ShortDteSentinelCoordinator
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class DashboardUiState(
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val selectedSource: PortfolioDataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
    val activeShortDteProfile: ShortDteStrategyProfile = ShortDtePresetCatalog.defaultSeededProfiles().first(),
    val shortDteArmingStatus: ShortDteArmingStatus = ShortDteArmingStatus.DISARMED,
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
    private val portfolioStressCalculator: PortfolioStressCalculator,
    private val portfolioAnalyticsEngine: PortfolioAnalyticsEngine,
    private val pmccShortCallFinder: PmccShortCallFinder,
    private val trackWashSalesUseCase: TrackWashSalesUseCase,
    private val evaluateExDivRadarUseCase: EvaluateExDivRadarUseCase,
    private val generatePortfolioAdviceUseCase: GeneratePortfolioAdviceUseCase,
    private val geminiHandoffManager: GeminiHandoffManager,
    private val regimeStateHolder: RegimeStateHolder,
    private val stagedOrderHolder: StagedOrderHolder,
    private val shortDteConfigRepository: ShortDteConfigRepository,
    private val shortDteCoordinator: ShortDteSentinelCoordinator
) : ViewModel() {

    internal var nowProvider: () -> Long = System::currentTimeMillis

    private val shortCallSession = pmccShortCallFinder.createSession(
        scope = viewModelScope,
        nowProvider = { nowProvider() }
    )
    private var refreshJob: Job? = null
    private var refreshToken: Long = 0L
    private var syncRollsJob: Job? = null
    private var syncRollsToken: Long = 0L

    private val includeVolSkewShockState = MutableStateFlow(true)
    private val stressIvModeState = MutableStateFlow(StressIvMode.TERM_STRUCTURE_SQRT)
    private val expandedGroupsState = MutableStateFlow<Set<String>>(emptySet())
    private val isRefreshingState = MutableStateFlow(false)
    private val isSyncingRollsState = MutableStateFlow(false)
    private val snackbarState = MutableStateFlow<String?>(null)
    private val errorState = MutableStateFlow<String?>(null)

    private val snapshotFlow: Flow<PortfolioSnapshot?> = preferences.selectedPortfolioSource
        .distinctUntilChanged()
        .flatMapLatest { source ->
            portfolioRepository.observePortfolioSnapshot(source)
        }
        .distinctUntilChanged()
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = 0L,
                replayExpirationMillis = 0L
            ),
            replay = 1
        )

    private val ledgerSummaryFlow: Flow<PmccLedgerSummary?> = combine(
        preferences.selectedPortfolioSource.distinctUntilChanged(),
        snapshotFlow
    ) { selectedSource, snapshot ->
        if (selectedSource == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY) {
            ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(snapshot?.accountSummary?.accountHash).orEmpty()
        } else {
            ""
        }
    }
        .distinctUntilChanged()
        .flatMapLatest { hash ->
            if (hash.isEmpty()) flowOf(null) else pmccLedgerRepository.observeLedgerSummary(hash)
        }
        .distinctUntilChanged()

    private data class CoreTelemetryTuple(
        val mode: ExecutionMode,
        val source: PortfolioDataSource,
        val snapshot: PortfolioSnapshot?,
        val washFlags: List<WashSaleFlag>
    )

    private data class OrderUiTuple(
        val orders: List<WorkingOrder>,
        val logs: List<AuditLogEntity>,
        val expanded: Set<String>
    )

    private data class ChromeTuple(
        val refreshing: Boolean,
        val syncingRolls: Boolean,
        val snackbar: String?,
        val error: String?,
        val shortCallFinder: OptimalShortCallSheetState?
    )

    private data class StressUiTuple(
        val summary: StressMatrixSummary?,
        val includeVolSkew: Boolean,
        val ivMode: StressIvMode
    )

    private data class PmccUiTuple(
        val ledgerSummary: PmccLedgerSummary?,
        val report: PmccValidationReport?
    )

    private data class AnalyticsTuple(
        val stressSummary: StressMatrixSummary?,
        val includeVolSkew: Boolean,
        val stressIvMode: StressIvMode,
        val ledgerSummary: PmccLedgerSummary?,
        val pmccReport: PmccValidationReport?,
        val exDivAlerts: List<ExDivRadarAlert>,
        val adviceCards: List<PortfolioAdviceCard>
    )

    private val coreFlow = combine(
        preferences.executionMode,
        preferences.selectedPortfolioSource,
        snapshotFlow,
        trackWashSalesUseCase.observeWashSaleFlags()
    ) { mode, source, snapshot, washFlags ->
        CoreTelemetryTuple(mode, source, snapshot, washFlags)
    }

    private val orderAndUiFlow = combine(
        orderRepository.observeWorkingOrders(),
        orderRepository.observeRecentAuditLogs(25),
        expandedGroupsState
    ) { orders, logs, expanded ->
        OrderUiTuple(orders, logs, expanded)
    }

    private val chromeFlow = combine(
        isRefreshingState,
        isSyncingRollsState,
        snackbarState,
        errorState,
        shortCallSession.sheetState
    ) { refreshing, syncingRolls, snackbar, err, finder ->
        ChromeTuple(refreshing, syncingRolls, snackbar, err, finder)
    }

    // Scoped analytics flows prevent unrelated UI taps (group expand, snackbars, short-call sheet
    // filter changes, working orders) from re-running heavy PMCC, stress, or advice calculations.
    private val stressFlow = combine(
        snapshotFlow,
        includeVolSkewShockState,
        stressIvModeState
    ) { snapshot, includeVolSkew, ivMode ->
        val summary = if (snapshot != null && snapshot.positions.isNotEmpty()) {
            portfolioStressCalculator.computeStressSummary(
                positions = snapshot.positions,
                accountNetLiq = snapshot.accountSummary.netLiquidationValue.toDouble(),
                spySpot = snapshot.spySpot,
                spyBetaDelta = snapshot.aggregatedGreeks.spyBetaWeightedDelta,
                includeVolSkewShock = includeVolSkew,
                ivMode = ivMode
            )
        } else {
            null
        }
        StressUiTuple(summary, includeVolSkew, ivMode)
    }

    private val pmccFlow = combine(
        preferences.selectedPortfolioSource.distinctUntilChanged(),
        snapshotFlow,
        ledgerSummaryFlow
    ) { source, snapshot, ledgerSummary ->
        val rollCreditsMap = ledgerSummary?.closedRollCreditsByLongSymbol?.takeIf { it.isNotEmpty() }
            ?: snapshot?.closedRollCreditsByLongSymbol?.takeIf {
                source == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY && it.isNotEmpty()
            }
        val pmccReport = if (snapshot != null && snapshot.positions.isNotEmpty()) {
            portfolioAnalyticsEngine.validatePortfolioPmcc(
                positions = snapshot.positions,
                groups = snapshot.groups,
                rollCreditsByLongSymbol = rollCreditsMap
            )
        } else {
            null
        }
        PmccUiTuple(ledgerSummary, pmccReport)
    }

    private val exDivAlertsFlow = snapshotFlow
        .map { snapshot ->
            val alerts = if (snapshot != null) {
                evaluateExDivRadarUseCase(snapshot.positions)
            } else {
                emptyList()
            }
            snapshot to alerts
        }
        .shareIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(
                stopTimeoutMillis = 0L,
                replayExpirationMillis = 0L
            ),
            replay = 1
        )

    private val diagnosticsFlow = combine(
        exDivAlertsFlow,
        regimeStateHolder.currentEvaluation
    ) { (snapshot, exDivAlerts), regime ->
        exDivAlerts to generatePortfolioAdviceUseCase.generateAdviceCards(
            snapshot = snapshot,
            exDivAlerts = exDivAlerts,
            regime = regime
        )
    }

    private val analyticsFlow = combine(
        stressFlow,
        pmccFlow,
        diagnosticsFlow
    ) { stress, pmcc, diagnostics ->
        AnalyticsTuple(
            stressSummary = stress.summary,
            includeVolSkew = stress.includeVolSkew,
            stressIvMode = stress.ivMode,
            ledgerSummary = pmcc.ledgerSummary,
            pmccReport = pmcc.report,
            exDivAlerts = diagnostics.first,
            adviceCards = diagnostics.second
        )
    }

    private val shortDteBundleFlow = combine(
        shortDteConfigRepository.activeProfile,
        shortDteCoordinator.daemonState
    ) { profile, daemon ->
        profile to daemon
    }

    val uiState: StateFlow<DashboardUiState> = combine(
        coreFlow,
        orderAndUiFlow,
        chromeFlow,
        analyticsFlow,
        shortDteBundleFlow
    ) { core, orderUi, chrome, analytics, (activeShortDteProfile, shortDteDaemon) ->
        val rawFinder = chrome.shortCallFinder
        val effectiveFinder = when {
            rawFinder == null -> null
            core.mode == ExecutionMode.LIVE && rawFinder.isDemoChain -> null
            core.mode == ExecutionMode.LIVE &&
                rawFinder.result == null &&
                rawFinder.errorMessage != null &&
                rawFinder.stagingBlockedReason == null ->
                rawFinder.copy(stagingBlockedReason = PmccShortCallFinder.LIVE_DEMO_STAGING_BLOCKED_REASON)
            else -> rawFinder
        }
        DashboardUiState(
            executionMode = core.mode,
            selectedSource = core.source,
            activeShortDteProfile = activeShortDteProfile,
            shortDteArmingStatus = shortDteDaemon.armingStatusForMode(core.mode),
            snapshot = core.snapshot,
            stressMatrix = analytics.stressSummary?.scenarios.orEmpty(),
            stressSummary = analytics.stressSummary,
            stressIvMode = analytics.stressIvMode,
            pmccReport = analytics.pmccReport,
            pmccLedgerSummary = analytics.ledgerSummary,
            shortCallFinderState = effectiveFinder,
            includeVolSkewShock = analytics.includeVolSkew,
            washSaleFlags = core.washFlags,
            exDivAlerts = analytics.exDivAlerts,
            adviceCards = analytics.adviceCards,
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
                    shortCallSession.purgeForLiveMode(clearSheet = true)
                } else if (mode == ExecutionMode.LIVE) {
                    shortCallSession.purgeForLiveMode(
                        clearSheet = shortCallSession.sheetState.value?.isDemoChain == true
                    )
                }
                previousMode = mode
            }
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
            val blocked = pmccShortCallFinder.computeStagingBlockedReason(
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
            val hash = ExecutionDomainFirewall.resolveSafeTicketAccountHash(
                mode = mode,
                rawAccountHash = uiState.value.snapshot?.accountSummary?.accountHash
            )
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
                val hash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                    liveSnapshot?.accountSummary?.accountHash
                )
                if (activeMode != ExecutionMode.LIVE || hash == null) {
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
            val hash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                state.snapshot?.accountSummary?.accountHash
            )
            if (hash == null) {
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
        shortCallSession.open(
            leapsLeg = leapsLeg,
            currentShortLeg = currentShortLeg,
            contextProvider = { buildPmccFinderContext(leapsLeg) }
        )
    }

    fun retryShortCallFinder() {
        val sheet = shortCallSession.sheetState.value ?: return
        shortCallSession.retry(
            contextProvider = { buildPmccFinderContext(sheet.leapsLeg) }
        )
    }

    fun updateShortCallFilter(config: ShortCallFilterConfig) {
        val sheet = shortCallSession.sheetState.value ?: return
        shortCallSession.updateFilter(
            config = config,
            contextProvider = { buildPmccFinderContext(sheet.leapsLeg) }
        )
    }

    fun stageOptimalShortCall(candidate: OptimalShortCallCandidate) {
        val sheet = shortCallSession.sheetState.value ?: return
        viewModelScope.launch {
            when (
                val outcome = shortCallSession.stage(
                    candidate = candidate,
                    requireCandidateInActiveChain = true,
                    contextProvider = { buildPmccFinderContext(sheet.leapsLeg) }
                )
            ) {
                is PmccStageOutcome.Staged -> {
                    snackbarState.value = outcome.message
                }
                is PmccStageOutcome.Blocked -> {
                    snackbarState.value = outcome.reason
                }
                PmccStageOutcome.Ignored -> Unit
            }
        }
    }

    fun copyShortCallAiPacket() {
        val state = uiState.value
        val result = shortCallSession.sheetState.value?.result ?: return
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(result.leapsLeg.underlying)
        val spot = state.snapshot?.let { snap ->
            portfolioAnalyticsEngine.extractSpotByUnderlying(
                positions = snap.positions,
                groups = snap.groups
            )[cleanUnderlying]
        }
        val message = shortCallSession.copyAiPacket(
            spotPrice = spot,
            sensitiveValuesToRedact = listOfNotNull(
                state.snapshot?.accountSummary?.accountHash,
                state.pmccLedgerSummary?.accountHash
            )
        ) ?: return
        snackbarState.value = message
    }

    fun dismissOptimalShortCallFinder() {
        shortCallSession.dismiss()
    }

    private suspend fun buildPmccFinderContext(leapsLeg: PmccOptionLeg): PmccFinderContext {
        val activeMode = preferences.executionMode.first()
        val activeSource = preferences.selectedPortfolioSource.first()
        val activeSnapshot = resolveAuthoritativeSnapshot(activeSource)
        val acctHash = if (activeSource == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY) {
            ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(activeSnapshot?.accountSummary?.accountHash)
        } else {
            null
        }
        val ledgerSummary = if (acctHash != null) {
            uiState.value.pmccLedgerSummary?.takeIf { it.accountHash == acctHash }
                ?: pmccLedgerRepository.observeLedgerSummary(acctHash).first()
        } else {
            null
        }
        val rollCreditsMap = ledgerSummary?.closedRollCreditsByLongSymbol?.takeIf { it.isNotEmpty() }
            ?: activeSnapshot?.closedRollCreditsByLongSymbol?.takeIf {
                activeSource == PortfolioDataSource.LIVE_SCHWAB_READ_ONLY && it.isNotEmpty()
            }
        val positions = activeSnapshot?.positions.orEmpty()
        val groups = activeSnapshot?.groups.orEmpty()
        val pmccReport = uiState.value.pmccReport?.takeIf {
            uiState.value.snapshot == activeSnapshot && uiState.value.selectedSource == activeSource
        } ?: activeSnapshot?.takeIf { it.positions.isNotEmpty() }?.let { snap ->
            portfolioAnalyticsEngine.validatePortfolioPmcc(
                positions = snap.positions,
                groups = snap.groups,
                rollCreditsByLongSymbol = rollCreditsMap
            )
        }
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
        val spotByUnderlying = portfolioAnalyticsEngine.extractSpotByUnderlying(
            positions = positions,
            groups = groups
        )
        val divYieldByUnderlying = portfolioAnalyticsEngine.extractDividendYieldByUnderlying(
            positions = positions
        )
        return PmccFinderContext(
            executionMode = activeMode,
            selectedSource = activeSource,
            accountHash = activeSnapshot?.accountSummary?.accountHash,
            allowLiveNetwork = true,
            divYield = divYieldByUnderlying[cleanUnderlying] ?: 0.0,
            pmccReport = pmccReport,
            positions = positions,
            fallbackUnderlyingSpot = spotByUnderlying[cleanUnderlying],
            closedRollCreditsPerShare = rollCreditsMap?.get(leapsLeg.symbol)
        )
    }

    private suspend fun resolveAuthoritativeSnapshot(source: PortfolioDataSource): PortfolioSnapshot? =
        portfolioRepository.observePortfolioSnapshot(source).first()
            ?: uiState.value.snapshot?.takeIf { it.dataSource == source }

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
}
