package com.schwabquant.app.presentation.scanner

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.BearChecklistEvaluation
import com.schwabquant.app.domain.model.CapitalFilterTier
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.RegimeStateHolder
import com.schwabquant.app.domain.model.ScanProgress
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.model.StrategyCandidate
import com.schwabquant.app.domain.model.StrategyFilterChip
import com.schwabquant.app.domain.model.Watchlist
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.usecase.EvaluateBearChecklistUseCase
import com.schwabquant.app.domain.usecase.ScanOptionsStrategiesUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class ScannerUiState(
    val watchlists: List<Watchlist> = emptyList(),
    val selectedWatchlist: Watchlist? = null,
    val selectedCapitalTier: CapitalFilterTier = CapitalFilterTier.ALL,
    val selectedStrategyFilters: Set<StrategyFilterChip> = setOf(StrategyFilterChip.ALL),
    val candidates: List<StrategyCandidate> = emptyList(),
    val totalUnfilteredCount: Int = 0,
    val selectedCandidate: StrategyCandidate? = null,
    val activeRegime: BearChecklistEvaluation? = null,
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val hasLiveAuth: Boolean = false,
    val useDemoChains: Boolean = false,
    val isScanning: Boolean = false,
    val scanProgress: ScanProgress? = null,
    val snackbarMessage: String? = null,
    val errorMessage: String? = null
)

@HiltViewModel
class ScannerViewModel @Inject constructor(
    private val marketDataRepository: MarketDataRepository,
    private val scanOptionsStrategiesUseCase: ScanOptionsStrategiesUseCase,
    private val evaluateBearChecklistUseCase: EvaluateBearChecklistUseCase,
    private val regimeStateHolder: RegimeStateHolder,
    private val stagedOrderHolder: StagedOrderHolder,
    private val credentialVault: CredentialVault,
    private val geminiHandoffManager: GeminiHandoffManager,
    private val preferences: AppPreferencesDataStore
) : ViewModel() {

    private val selectedWatchlistIdState = MutableStateFlow<Long?>(null)
    private val selectedCapitalTierState = MutableStateFlow(CapitalFilterTier.ALL)
    private val selectedStrategyFiltersState = MutableStateFlow(setOf(StrategyFilterChip.ALL))
    private val rawCandidatesState = MutableStateFlow<List<StrategyCandidate>>(emptyList())
    private val selectedCandidateState = MutableStateFlow<StrategyCandidate?>(null)
    private val explicitDemoOverrideState = MutableStateFlow<Boolean?>(null)
    private val isScanningState = MutableStateFlow(false)
    private val scanProgressState = MutableStateFlow<ScanProgress?>(null)
    private val snackbarState = MutableStateFlow<String?>(null)
    private val errorState = MutableStateFlow<String?>(null)

    private var scanJob: Job? = null
    private var lastScanUsedDemo: Boolean? = null
    private var activeScanUsedDemo: Boolean? = null

    val uiState: StateFlow<ScannerUiState> = combine(
        marketDataRepository.observeWatchlists(),
        selectedWatchlistIdState,
        selectedCapitalTierState,
        selectedStrategyFiltersState,
        rawCandidatesState,
        selectedCandidateState,
        regimeStateHolder.currentEvaluation,
        credentialVault.authSnapshotFlow,
        explicitDemoOverrideState,
        isScanningState,
        scanProgressState,
        snackbarState,
        errorState,
        preferences.executionMode
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val watchlists = values[0] as List<Watchlist>
        val selectedId = values[1] as Long?
        val capitalTier = values[2] as CapitalFilterTier
        @Suppress("UNCHECKED_CAST")
        val strategyFilters = values[3] as Set<StrategyFilterChip>
        @Suppress("UNCHECKED_CAST")
        val rawCandidates = values[4] as List<StrategyCandidate>
        val selectedCandidate = values[5] as StrategyCandidate?
        val activeRegime = values[6] as BearChecklistEvaluation?
        val auth = values[7] as StoredAuthSnapshot
        val demoOverride = values[8] as Boolean?
        val scanning = values[9] as Boolean
        val progress = values[10] as ScanProgress?
        val snackbar = values[11] as String?
        val err = values[12] as String?
        val mode = values[13] as ExecutionMode

        val selectedWatchlist = watchlists.firstOrNull { it.id == selectedId }
            ?: watchlists.firstOrNull { it.isDefault }
            ?: watchlists.firstOrNull()

        val useDemo = if (mode == ExecutionMode.LIVE) {
            false
        } else {
            demoOverride ?: !auth.hasAccessToken
        }

        val maxCapital = capitalTier.maxCapitalDollars
        val filtered = rawCandidates.filter { candidate ->
            val capOk = maxCapital == null || candidate.metrics.buyingPowerRequirement <= maxCapital
            val stratOk = StrategyFilterChip.ALL in strategyFilters ||
                candidate.strategyType.filterChip in strategyFilters
            capOk && stratOk
        }

        ScannerUiState(
            watchlists = watchlists,
            selectedWatchlist = selectedWatchlist,
            selectedCapitalTier = capitalTier,
            selectedStrategyFilters = strategyFilters,
            candidates = filtered,
            totalUnfilteredCount = rawCandidates.size,
            selectedCandidate = selectedCandidate,
            activeRegime = activeRegime,
            executionMode = mode,
            hasLiveAuth = auth.hasAccessToken,
            useDemoChains = useDemo,
            isScanning = scanning,
            scanProgress = progress,
            snackbarMessage = snackbar,
            errorMessage = err
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScannerUiState()
    )

    init {
        viewModelScope.launch {
            marketDataRepository.ensureDefaultWatchlistsSeeded()
            val initialMode = preferences.executionMode.first()
            if (initialMode != ExecutionMode.LIVE &&
                regimeStateHolder.currentEvaluation.value == null &&
                !evaluateBearChecklistUseCase.hasLiveAuth()
            ) {
                evaluateBearChecklistUseCase.evaluateDemo()
            }
        }
        viewModelScope.launch {
            var prevMode: ExecutionMode? = null
            preferences.executionMode.collect { mode ->
                val wasShadow = prevMode == ExecutionMode.SHADOW
                prevMode = mode
                if (mode == ExecutionMode.LIVE) {
                    val hadDemoState = explicitDemoOverrideState.value == true ||
                        lastScanUsedDemo == true ||
                        activeScanUsedDemo == true ||
                        rawCandidatesState.value.any { it.isDemoData } ||
                        selectedCandidateState.value?.isDemoData == true
                    if (activeScanUsedDemo == true) {
                        scanJob?.cancel()
                        scanJob = null
                        isScanningState.value = false
                        scanProgressState.value = null
                        activeScanUsedDemo = null
                    }
                    explicitDemoOverrideState.value = null
                    if (wasShadow || hadDemoState) {
                        rawCandidatesState.value = emptyList()
                        selectedCandidateState.value = null
                        lastScanUsedDemo = null
                    }
                }
            }
        }
    }

    fun selectWatchlist(watchlistId: Long) {
        selectedWatchlistIdState.value = watchlistId
    }

    fun selectCapitalTier(tier: CapitalFilterTier) {
        selectedCapitalTierState.value = tier
    }

    fun toggleStrategyFilter(chip: StrategyFilterChip) {
        if (chip == StrategyFilterChip.ALL) {
            selectedStrategyFiltersState.value = setOf(StrategyFilterChip.ALL)
            return
        }
        val current = selectedStrategyFiltersState.value.toMutableSet()
        current.remove(StrategyFilterChip.ALL)
        if (!current.add(chip)) {
            current.remove(chip)
        }
        selectedStrategyFiltersState.value = if (current.isEmpty()) {
            setOf(StrategyFilterChip.ALL)
        } else {
            current
        }
    }

    fun setUseDemoChains(useDemo: Boolean) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            if (useDemo && activeMode == ExecutionMode.LIVE) {
                explicitDemoOverrideState.value = null
                errorState.value = LIVE_DEMO_CHAINS_BLOCKED_MSG
                snackbarState.value = LIVE_DEMO_CHAINS_BLOCKED_MSG
                return@launch
            }
            if (explicitDemoOverrideState.value != useDemo) {
                cancelScan()
                activeScanUsedDemo = null
                rawCandidatesState.value = emptyList()
                selectedCandidateState.value = null
                lastScanUsedDemo = null
                errorState.value = null
            }
            explicitDemoOverrideState.value = useDemo
        }
    }

    fun runScan(forceRefresh: Boolean = false) {
        val currentState = uiState.value
        val tickers = currentState.selectedWatchlist?.tickers.orEmpty()
        if (tickers.isEmpty()) {
            snackbarState.value = "Selected watchlist has no tickers. Add a ticker first."
            return
        }

        scanJob?.cancel()
        scanJob = viewModelScope.launch {
            isScanningState.value = true
            errorState.value = null
            scanProgressState.value = ScanProgress(completed = 0, total = tickers.size, currentTicker = tickers.first())
            var useDemoForScan: Boolean? = null

            try {
                val activeMode = preferences.executionMode.first()
                val hasLiveAuth = credentialVault.authSnapshotFlow.value.hasAccessToken
                if (activeMode == ExecutionMode.LIVE && !hasLiveAuth) {
                    errorState.value = LIVE_AUTH_REQUIRED_MSG
                    snackbarState.value = LIVE_AUTH_REQUIRED_MSG
                    return@launch
                }
                val resolvedUseDemo = activeMode != ExecutionMode.LIVE &&
                    (explicitDemoOverrideState.value ?: !hasLiveAuth)
                useDemoForScan = resolvedUseDemo
                activeScanUsedDemo = resolvedUseDemo

                val regimeEval = if (activeMode == ExecutionMode.LIVE) {
                    regimeStateHolder.currentEvaluation.value?.takeIf { !it.isDemoData }
                        ?: evaluateBearChecklistUseCase.evaluateLive(forceRefresh = false).getOrNull()
                        ?: run {
                            errorState.value = LIVE_REGIME_UNAVAILABLE_MSG
                            snackbarState.value = LIVE_REGIME_UNAVAILABLE_MSG
                            return@launch
                        }
                } else {
                    regimeStateHolder.currentEvaluation.value
                        ?: evaluateBearChecklistUseCase.evaluateDemo()
                }

                // Scan all 6 strategies + unlimited capital on cached chains so UI filter chips
                // re-slice candidates instantaneously without re-hitting Schwab.
                val scanned = scanOptionsStrategiesUseCase.scanWatchlist(
                    tickers = tickers,
                    regimeEvaluation = regimeEval,
                    maxCapitalDollars = null,
                    selectedFilters = setOf(StrategyFilterChip.ALL),
                    useDemoData = resolvedUseDemo,
                    forceRefresh = forceRefresh,
                    onProgress = { progress ->
                        scanProgressState.value = progress
                    }
                )
                val postScanMode = preferences.executionMode.first()
                if (postScanMode == ExecutionMode.LIVE &&
                    (resolvedUseDemo || scanned.any { it.isDemoData })
                ) {
                    rawCandidatesState.value = emptyList()
                    selectedCandidateState.value = null
                    lastScanUsedDemo = null
                    errorState.value = LIVE_DEMO_CHAINS_BLOCKED_MSG
                    snackbarState.value = LIVE_DEMO_CHAINS_BLOCKED_MSG
                    return@launch
                }
                lastScanUsedDemo = resolvedUseDemo
                rawCandidatesState.value = scanned
                if (scanned.isEmpty()) {
                    snackbarState.value = "Scan completed: no liquid strategy candidates found."
                }
            } catch (_: CancellationException) {
                snackbarState.value = "Scan cancelled."
            } catch (t: Throwable) {
                errorState.value = t.message ?: "Option chain scan failed."
            } finally {
                isScanningState.value = false
                scanProgressState.value = null
                if (useDemoForScan != null && activeScanUsedDemo == useDemoForScan) {
                    activeScanUsedDemo = null
                }
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        isScanningState.value = false
        scanProgressState.value = null
    }

    fun createWatchlist(name: String, initialTickersRaw: String) {
        viewModelScope.launch {
            val tickers = initialTickersRaw
                .split(",", " ", "\n")
                .map { it.trim().uppercase() }
                .filter { it.isNotEmpty() }
            marketDataRepository.createWatchlist(name, tickers)
                .onSuccess { newId ->
                    selectedWatchlistIdState.value = newId
                    snackbarState.value = "Created watchlist '$name'."
                }
                .onFailure { err ->
                    snackbarState.value = err.message ?: "Could not create watchlist."
                }
        }
    }

    fun renameWatchlist(watchlistId: Long, newName: String) {
        viewModelScope.launch {
            marketDataRepository.renameWatchlist(watchlistId, newName)
                .onSuccess { snackbarState.value = "Renamed watchlist to '$newName'." }
                .onFailure { err -> snackbarState.value = err.message ?: "Rename failed." }
        }
    }

    fun deleteWatchlist(watchlistId: Long) {
        viewModelScope.launch {
            marketDataRepository.deleteWatchlist(watchlistId)
                .onSuccess {
                    if (selectedWatchlistIdState.value == watchlistId) {
                        selectedWatchlistIdState.value = null
                    }
                    snackbarState.value = "Deleted watchlist."
                }
                .onFailure { err -> snackbarState.value = err.message ?: "Delete failed." }
        }
    }

    fun addTickerToWatchlist(watchlistId: Long, ticker: String) {
        viewModelScope.launch {
            marketDataRepository.addTickerToWatchlist(watchlistId, ticker)
                .onSuccess { snackbarState.value = "Added ${ticker.trim().uppercase()}." }
                .onFailure { err -> snackbarState.value = err.message ?: "Could not add ticker." }
        }
    }

    fun removeTickerFromWatchlist(watchlistId: Long, ticker: String) {
        viewModelScope.launch {
            marketDataRepository.removeTickerFromWatchlist(watchlistId, ticker)
                .onFailure { err -> snackbarState.value = err.message ?: "Could not remove ticker." }
        }
    }

    fun selectCandidate(candidate: StrategyCandidate?) {
        selectedCandidateState.value = candidate
    }

    fun handoffCandidateToGemini(candidate: StrategyCandidate) {
        val result = geminiHandoffManager.handoffPrompt(
            prompt = candidate.explainer.geminiMarkdownPacket,
            subject = "Schwab Quant — ${candidate.underlyingSymbol} ${candidate.strategyType.shortLabel}"
        )
        snackbarState.value = result.message
    }

    fun stageOrder(candidate: StrategyCandidate) {
        viewModelScope.launch {
            val activeMode = preferences.executionMode.first()
            val hasLiveAuth = credentialVault.authSnapshotFlow.value.hasAccessToken
            val demoActive = uiState.value.useDemoChains ||
                explicitDemoOverrideState.value == true ||
                lastScanUsedDemo == true ||
                candidate.isDemoData
            if (activeMode == ExecutionMode.LIVE && (demoActive || !hasLiveAuth)) {
                selectedCandidateState.value = null
                errorState.value = LIVE_DEMO_STAGING_BLOCKED_MSG
                snackbarState.value = LIVE_DEMO_STAGING_BLOCKED_MSG
                return@launch
            }
            if (activeMode == ExecutionMode.LIVE &&
                rawCandidatesState.value.none { it.id == candidate.id }
            ) {
                selectedCandidateState.value = null
                errorState.value = LIVE_STALE_CANDIDATE_BLOCKED_MSG
                snackbarState.value = LIVE_STALE_CANDIDATE_BLOCKED_MSG
                return@launch
            }
            stagedOrderHolder.stage(candidate)
            selectedCandidateState.value = null
        }
    }

    fun consumeSnackbar() {
        snackbarState.value = null
    }

    companion object {
        const val LIVE_DEMO_STAGING_BLOCKED_MSG =
            "Live staging blocked: Demo Chains are active. Disable Demo Chains or switch to Shadow Mode."
        const val LIVE_DEMO_CHAINS_BLOCKED_MSG =
            "Demo Chains are disabled in LIVE mode. Switch to Shadow Mode to scan synthetic chains."
        const val LIVE_AUTH_REQUIRED_MSG =
            "Live Schwab authentication required to scan option chains in LIVE mode."
        const val LIVE_REGIME_UNAVAILABLE_MSG =
            "Live market regime unavailable — refresh Bear Checklist or retry in LIVE mode."
        const val LIVE_STALE_CANDIDATE_BLOCKED_MSG =
            "Live staging blocked: candidate is stale or no longer in current scan results. Re-run live scan."
    }
}
