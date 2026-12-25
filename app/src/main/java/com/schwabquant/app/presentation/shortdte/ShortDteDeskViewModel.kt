package com.schwabquant.app.presentation.shortdte

import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.shortdte.ExecutionVehicle
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteCycleInput
import com.schwabquant.app.core.quant.shortdte.ShortDteIvRankResolver
import com.schwabquant.app.core.quant.shortdte.ShortDteJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer2SignalEngine
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteSessionRiskTracker
import com.schwabquant.app.core.quant.shortdte.ShortDteSetupStateMachine
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainImportReport
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestChainMode
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestChainPort
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestComparisonResult
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestProgress
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestRunRequest
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestRunner
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGuideCategory
import com.schwabquant.app.core.security.BiometricAuthResult
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.ShortDteLiveLeaseManager
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.ShortDteBacktestDataRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import com.schwabquant.app.service.ShortDteDaemonState
import com.schwabquant.app.service.ShortDtePositionEvalSnapshot
import com.schwabquant.app.service.ShortDteSentinelCoordinator
import com.schwabquant.app.service.ShortDteSessionRiskSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import javax.inject.Inject

@HiltViewModel
class ShortDteDeskViewModel @Inject constructor(
    private val preferences: AppPreferencesDataStore,
    private val shortDteConfigRepository: ShortDteConfigRepository,
    private val marketDataRepository: MarketDataRepository,
    private val portfolioRepository: PortfolioRepository,
    private val evaluator: ShortDteStrategyEvaluator,
    private val stagedOrderHolder: StagedOrderHolder,
    private val credentialVault: CredentialVault,
    private val shortDteCoordinator: ShortDteSentinelCoordinator,
    private val liveLeaseManager: ShortDteLiveLeaseManager,
    private val biometricGate: BiometricGate,
    private val backtestDataRepository: ShortDteBacktestDataRepository,
    private val backtestRunner: ShortDteBacktestRunner
) : ViewModel() {

    internal var nowEpochMsProvider: () -> Long = System::currentTimeMillis
    internal var computeDispatcher: CoroutineDispatcher = Dispatchers.Default

    private val setupStateMachinesByKey =
        mutableMapOf<Triple<ExecutionMode, String, String>, ShortDteSetupStateMachine>()

    private var evaluateJob: Job? = null
    private var evaluateToken: Long = 0L
    private var backtestJob: Job? = null
    private var backtestToken: Long = 0L

    private val selectedTabState = MutableStateFlow(ShortDteDeskTab.LIVE_DESK)
    private val selectedSymbolState = MutableStateFlow(
        shortDteConfigRepository.activeProfile.value.config.primarySymbols
            .firstOrNull()?.trim()?.uppercase(Locale.US) ?: "SPY"
    )
    private val isEvaluatingState = MutableStateFlow(false)
    private val snapshotState = MutableStateFlow<ShortDteEvaluatedSnapshot?>(null)
    private val showLiveArmRiskDialogState = MutableStateFlow(false)
    private val guidedFormState = MutableStateFlow(
        ShortDteGuidedFormState.fromConfig(shortDteConfigRepository.activeProfile.value.config)
    )
    private val rawJsonTextState = MutableStateFlow(
        ShortDteJsonCodec.encodeConfig(shortDteConfigRepository.activeProfile.value.config)
    )
    private val customProfileNameState = MutableStateFlow(
        if (shortDteConfigRepository.activeProfile.value.isBuiltIn) {
            ""
        } else {
            shortDteConfigRepository.activeProfile.value.name
        }
    )
    private val validationErrorsState = MutableStateFlow<List<String>>(emptyList())
    private val statusState = MutableStateFlow<String?>(null)
    private val errorState = MutableStateFlow<String?>(null)
    private val latestModeState = MutableStateFlow(ExecutionMode.SHADOW)

    private val backtestOptionsState = MutableStateFlow(BacktestOptions())
    private val backtestRunningState = MutableStateFlow(false)
    private val backtestImportingState = MutableStateFlow(false)
    private val backtestProgressState = MutableStateFlow<ShortDteBacktestProgress?>(null)
    private val backtestImportReportState = MutableStateFlow<HistoricalChainImportReport?>(null)
    private val backtestResultState = MutableStateFlow<ShortDteBacktestComparisonResult?>(null)
    private val backtestUsedUnsavedFormState = MutableStateFlow(false)
    private val backtestErrorState = MutableStateFlow<String?>(null)
    private val guideState = MutableStateFlow(ShortDteGuideUiState())

    private val layer2Helper = ShortDteLayer2SignalEngine()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val accountSummaryFlow: StateFlow<AccountSummary?> = preferences.executionMode
        .flatMapLatest { mode -> portfolioRepository.observeAccountSummary(mode) }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null
        )

    private val coreStateFlow = combine(
        preferences.executionMode,
        shortDteConfigRepository.profiles,
        shortDteConfigRepository.activeProfile,
        selectedTabState,
        selectedSymbolState
    ) { mode, profiles, activeProfile, tab, symbol ->
        CoreBundle(mode, profiles, activeProfile, tab, symbol)
    }

    private val deskRuntimeFlow = combine(
        isEvaluatingState,
        snapshotState,
        shortDteCoordinator.daemonState,
        showLiveArmRiskDialogState
    ) { isEvaluating, snapshot, daemonState, showDialog ->
        RuntimeBundle(isEvaluating, snapshot, daemonState, showDialog)
    }

    private val labStateFlow = combine(
        guidedFormState,
        rawJsonTextState,
        customProfileNameState,
        validationErrorsState
    ) { guided, rawJson, nameInput, errors ->
        LabBundle(guided, rawJson, nameInput, errors)
    }

    private val bannerStateFlow = combine(
        statusState,
        errorState,
        accountSummaryFlow,
        guideState
    ) { status, error, accountSummary, guide ->
        BannerAndGuideBundle(status, error, accountSummary, guide)
    }

    private val backtestMetaFlow = combine(
        backtestOptionsState,
        backtestRunningState,
        backtestImportingState,
        backtestProgressState,
        backtestDataRepository.importedCoverage
    ) { opts, running, importing, progress, coverage ->
        BacktestMetaBundle(opts, running, importing, progress, coverage)
    }

    private val backtestOutputFlow = combine(
        backtestImportReportState,
        backtestResultState,
        backtestUsedUnsavedFormState,
        backtestErrorState
    ) { importReport, result, usedUnsaved, err ->
        BacktestOutputBundle(importReport, result, usedUnsaved, err)
    }

    private val backtestUiStateFlow = combine(
        backtestMetaFlow,
        backtestOutputFlow
    ) { meta, out ->
        ShortDteBacktestUiState(
            window = meta.options.window,
            chainMode = meta.options.chainMode,
            compareVsConfig9 = meta.options.compareVsConfig9,
            forceRefreshBars = meta.options.forceRefreshBars,
            isRunning = meta.isRunning,
            isImportingChains = meta.isImporting,
            progress = meta.progress,
            importedCoverage = meta.coverage,
            lastImportReport = out.importReport,
            result = out.result,
            evaluatedUsingUnsavedGuidedForm = out.usedUnsavedForm,
            errorMessage = out.errorMessage
        )
    }

    val uiState: StateFlow<ShortDteDeskUiState> = combine(
        coreStateFlow,
        deskRuntimeFlow,
        labStateFlow,
        bannerStateFlow,
        backtestUiStateFlow
    ) { core, runtime, lab, banners, backtestUi ->
        val safeSnapshot = runtime.snapshot?.takeIf { snap ->
            snap.evaluatedMode == core.mode &&
                (core.mode != ExecutionMode.LIVE || snap.isAllLiveOrigin)
        }
        val daemon = runtime.daemonState
        val accountSummary = banners.accountSummary?.takeIf { it.executionMode == core.mode }
        val nlv = accountSummary?.netLiquidationValue?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
        val optionBp = accountSummary?.optionBuyingPower?.toDouble()?.takeIf { it.isFinite() }
        val config = core.activeProfile.config
        val resolvedSizingEquity: Double? = when (config.risk.sizingMode) {
            ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
            ShortDteSizingMode.LIVE_BROKERAGE_NLV -> if (core.mode == ExecutionMode.LIVE) nlv else (nlv ?: config.accountEquity)
        }
        val etDate = currentEtDate()
        val daysUntilLatestCatalyst = ShortDteTradingCalendar.daysUntilLatestScheduledCatalyst(
            asOfDate = etDate,
            catalysts = config.macroCatalystsEt
        )
        val isCatalystCalendarStale = daysUntilLatestCatalyst == null || daysUntilLatestCatalyst < 14L
        val blockedReason = computeStagingBlockedReason(core.mode, safeSnapshot)
        val openPositions = daemon.openPositionsByMode[core.mode].orEmpty().map { it.toUi() }
        val sessionRisk = buildSessionRiskUi(
            config = config,
            snapshot = daemon.sessionRiskByMode[core.mode],
            fallbackEquity = resolvedSizingEquity
        )
        ShortDteDeskUiState(
            executionMode = core.mode,
            selectedTab = core.tab,
            profiles = core.profiles,
            activeProfile = core.activeProfile,
            selectedSymbol = core.symbol,
            isEvaluating = runtime.isEvaluating,
            snapshot = safeSnapshot,
            stagingBlockedReason = blockedReason,
            openPositions = openPositions,
            sessionRisk = sessionRisk,
            guidedForm = lab.guidedForm,
            rawJsonText = lab.rawJsonText,
            customProfileNameInput = lab.customProfileNameInput,
            validationErrors = lab.validationErrors,
            statusMessage = banners.status,
            errorMessage = banners.error,
            armingStatus = daemon.armingStatusForMode(core.mode),
            activeLiveLease = daemon.liveLease.takeIf { core.mode == ExecutionMode.LIVE },
            lastLeaseRevokeReason = daemon.lastLeaseRevokeReason,
            pendingEscalations = daemon.pendingEscalationsByMode[core.mode].orEmpty(),
            pendingEntryCount = daemon.pendingEntriesByMode[core.mode].orEmpty().size,
            showLiveArmRiskDialog = runtime.showLiveArmRiskDialog && core.mode == ExecutionMode.LIVE,
            lastDaemonCycleSummary = daemon.lastCycleSummaryByMode[core.mode],
            resolvedSizingEquity = resolvedSizingEquity,
            availableOptionBuyingPowerUsd = optionBp,
            ivRankSource = safeSnapshot?.ivRankSource ?: ShortDteIvRankResolver.SOURCE_UNAVAILABLE,
            daysUntilLatestCatalyst = daysUntilLatestCatalyst,
            isCatalystCalendarStale = isCatalystCalendarStale,
            backtest = backtestUi.let { bt ->
                if (core.mode == ExecutionMode.LIVE &&
                    bt.result?.candidate?.datasetOrigin == "DEMO_SYNTHETIC"
                ) {
                    bt.copy(result = null)
                } else {
                    bt
                }
            },
            guide = banners.guide
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ShortDteDeskUiState(
            activeProfile = shortDteConfigRepository.activeProfile.value,
            profiles = shortDteConfigRepository.profiles.value,
            selectedSymbol = selectedSymbolState.value,
            guidedForm = guidedFormState.value,
            rawJsonText = rawJsonTextState.value,
            customProfileNameInput = customProfileNameState.value
        )
    )

    init {
        viewModelScope.launch {
            var previousMode: ExecutionMode? = null
            preferences.executionMode.collect { mode ->
                latestModeState.value = mode
                if (previousMode != null && previousMode != mode) {
                    evaluateJob?.cancel()
                    evaluateToken++
                    isEvaluatingState.value = false
                    snapshotState.value = null
                    backtestJob?.cancel()
                    backtestToken++
                    backtestRunningState.value = false
                    backtestProgressState.value = null
                    if (mode == ExecutionMode.LIVE &&
                        backtestResultState.value?.candidate?.datasetOrigin == "DEMO_SYNTHETIC"
                    ) {
                        backtestResultState.value = null
                    }
                    showLiveArmRiskDialogState.value = false
                    errorState.value = null
                    statusState.value = null
                    shortDteCoordinator.clearCachedDraftsOnModeFlip()
                    if (mode == ExecutionMode.LIVE) {
                        setupStateMachinesByKey.keys.removeAll { it.first == ExecutionMode.LIVE }
                    }
                } else if (mode == ExecutionMode.LIVE) {
                    val cached = snapshotState.value
                    if (cached != null && (cached.evaluatedMode != ExecutionMode.LIVE || !cached.isAllLiveOrigin)) {
                        snapshotState.value = null
                    }
                }
                previousMode = mode
            }
        }

        viewModelScope.launch {
            shortDteConfigRepository.activeProfile.collect { profile ->
                guidedFormState.value = ShortDteGuidedFormState.fromConfig(profile.config)
                rawJsonTextState.value = ShortDteJsonCodec.encodeConfig(profile.config)
                customProfileNameState.value = if (profile.isBuiltIn) "" else profile.name
                validationErrorsState.value = emptyList()

                val normalizedSymbols = profile.config.primarySymbols
                    .map { it.trim().uppercase(Locale.US) }
                    .filter { it.isNotEmpty() }
                if (normalizedSymbols.isNotEmpty() && selectedSymbolState.value !in normalizedSymbols) {
                    selectedSymbolState.value = normalizedSymbols.first()
                }
            }
        }
    }

    fun selectTab(tab: ShortDteDeskTab) {
        selectedTabState.value = tab
    }

    fun openUserGuide(focusedEntryId: String? = null) {
        guideState.value = guideState.value.copy(
            focusedEntryId = focusedEntryId,
            selectedCategory = if (focusedEntryId != null) {
                ShortDteGuideCategory.ALL
            } else {
                guideState.value.selectedCategory
            }
        )
        selectedTabState.value = ShortDteDeskTab.GUIDE
    }

    fun updateGuideSearchQuery(query: String) {
        guideState.value = guideState.value.copy(searchQuery = query)
    }

    fun selectGuideCategory(category: ShortDteGuideCategory) {
        guideState.value = guideState.value.copy(selectedCategory = category)
    }

    fun clearGuideFocus() {
        guideState.value = guideState.value.copy(focusedEntryId = null)
    }

    fun selectSymbol(rawSymbol: String) {
        val clean = rawSymbol.trim().uppercase(Locale.US)
        if (clean.isEmpty()) return
        selectedSymbolState.value = clean
    }

    fun clearBanners() {
        statusState.value = null
        errorState.value = null
    }

    fun updateBacktestOptions(
        window: ShortDteBacktestWindow = backtestOptionsState.value.window,
        chainMode: ShortDteBacktestChainMode = backtestOptionsState.value.chainMode,
        compareVsConfig9: Boolean = backtestOptionsState.value.compareVsConfig9,
        forceRefreshBars: Boolean = backtestOptionsState.value.forceRefreshBars
    ) {
        backtestOptionsState.value = BacktestOptions(
            window = window,
            chainMode = chainMode,
            compareVsConfig9 = compareVsConfig9,
            forceRefreshBars = forceRefreshBars
        )
    }

    fun runBacktest() {
        backtestJob?.cancel()
        val token = ++backtestToken
        backtestJob = viewModelScope.launch {
            backtestRunningState.value = true
            backtestErrorState.value = null
            backtestProgressState.value = ShortDteBacktestProgress("Preparing backtest", 0.02f)
            try {
                val mode = preferences.executionMode.first()
                val activeProfile = shortDteConfigRepository.activeProfile.value
                val formApplied = guidedFormState.value.applyTo(activeProfile.config).getOrNull()
                val hasValidUnsavedGuidedChanges = formApplied != null && formApplied != activeProfile.config
                val effectiveConfig = formApplied ?: activeProfile.config
                val effectiveName = if (hasValidUnsavedGuidedChanges) {
                    "${activeProfile.name} (Unsaved Draft)"
                } else {
                    activeProfile.name
                }
                val opts = backtestOptionsState.value
                val datasetResult = backtestDataRepository.loadBacktestDataset(
                    symbols = effectiveConfig.primarySymbols,
                    window = opts.window,
                    executionMode = mode,
                    forceRefresh = opts.forceRefreshBars,
                    allowLiveNetwork = true,
                    onProgress = { progress ->
                        if (token == backtestToken) {
                            backtestProgressState.value = progress.copy(fraction = progress.fraction * 0.40f)
                        }
                    }
                )
                val dataset = datasetResult.getOrElse { err ->
                    if (token == backtestToken) {
                        backtestErrorState.value = err.message ?: "Failed to load historical 5m bars for backtest."
                    }
                    return@launch
                }
                if (mode == ExecutionMode.LIVE && dataset.originLabel == "DEMO_SYNTHETIC") {
                    if (token == backtestToken) {
                        backtestResultState.value = null
                        backtestErrorState.value = "LIVE backtest blocked: DEMO_SYNTHETIC dataset rejected."
                    }
                    return@launch
                }

                val request = ShortDteBacktestRunRequest(
                    config = effectiveConfig,
                    profileName = effectiveName,
                    window = opts.window,
                    chainMode = opts.chainMode,
                    compareVsConfig9 = opts.compareVsConfig9
                )
                val shardLoader = backtestDataRepository.createShardLoader()
                val comparison = withContext(computeDispatcher) {
                    backtestRunner.runComparison(
                        dataset = dataset,
                        request = request,
                        chainPortFactory = { chainMode ->
                            ShortDteBacktestChainPort(
                                chainMode = chainMode,
                                shardLoader = shardLoader
                            )
                        },
                        onProgress = { progress ->
                            if (token == backtestToken) {
                                backtestProgressState.value = progress.copy(
                                    fraction = 0.40f + progress.fraction * 0.60f
                                )
                            }
                        }
                    )
                }

                val modeNow = preferences.executionMode.first()
                if (token != backtestToken || modeNow != mode) return@launch
                if (modeNow == ExecutionMode.LIVE && comparison.candidate.datasetOrigin == "DEMO_SYNTHETIC") {
                    backtestResultState.value = null
                    backtestErrorState.value = "LIVE backtest blocked: DEMO_SYNTHETIC result rejected."
                    return@launch
                }

                backtestUsedUnsavedFormState.value = hasValidUnsavedGuidedChanges
                backtestResultState.value = comparison
                backtestErrorState.value = null
                statusState.value = "Backtest complete: ${comparison.candidate.tradeCount} trades (${comparison.candidate.datasetOrigin})."
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (token == backtestToken) {
                    backtestErrorState.value = t.message ?: "Short-DTE backtest failed."
                }
            } finally {
                if (token == backtestToken) {
                    backtestRunningState.value = false
                    backtestProgressState.value = null
                }
            }
        }
    }

    fun cancelBacktest() {
        backtestJob?.cancel()
        backtestToken++
        backtestRunningState.value = false
        backtestProgressState.value = null
        statusState.value = "Backtest cancelled."
    }

    fun importHistoricalChainUri(uriString: String, displayName: String) {
        viewModelScope.launch {
            backtestImportingState.value = true
            backtestErrorState.value = null
            try {
                backtestDataRepository.importHistoricalChainUri(
                    uriString = uriString,
                    displayName = displayName,
                    onProgress = { backtestProgressState.value = it }
                ).onSuccess { report ->
                    backtestImportReportState.value = report
                    statusState.value = "Imported ${report.sessionsWritten} sessions (${report.snapshotsWritten} snapshots) from ${report.sourceName}."
                }.onFailure { err ->
                    backtestErrorState.value = err.message ?: "Failed to import historical chain file."
                }
            } finally {
                backtestImportingState.value = false
                backtestProgressState.value = null
            }
        }
    }

    fun clearImportedHistoricalChains(symbol: String? = null) {
        viewModelScope.launch {
            backtestDataRepository.clearImportedHistoricalChains(symbol)
                .onSuccess {
                    backtestImportReportState.value = null
                    statusState.value = if (symbol.isNullOrBlank()) {
                        "Cleared all imported historical option chain shards."
                    } else {
                        "Cleared imported chain shards for $symbol."
                    }
                }
                .onFailure { err ->
                    backtestErrorState.value = err.message ?: "Failed to clear imported chains."
                }
        }
    }

    fun armShadowAutoExecution(onStartSentinelService: () -> Result<Unit>) {
        viewModelScope.launch {
            val mode = preferences.executionMode.first()
            if (mode != ExecutionMode.SHADOW) {
                errorState.value = "Shadow auto-execution can only be armed in SHADOW mode."
                return@launch
            }
            shortDteCoordinator.armShadow()
                .onFailure { err ->
                    errorState.value = err.message ?: "Failed to arm SHADOW auto-execution."
                    return@launch
                }
            onStartSentinelService()
                .onSuccess {
                    errorState.value = null
                    statusState.value = "Armed 24/5 SHADOW paper auto-execution."
                }
                .onFailure { err ->
                    shortDteCoordinator.disarmMode(ExecutionMode.SHADOW, "Sentinel service failed to start")
                    errorState.value = err.message ?: "Failed to start Sentinel Foreground Service."
                }
        }
    }

    fun requestLiveAutoExecutionArm() {
        val mode = latestModeState.value
        if (mode != ExecutionMode.LIVE) {
            errorState.value = "Switch to LIVE mode before requesting a biometric execution lease."
            return
        }
        val liveHash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
            credentialVault.getPrimaryAccountHash()
        )
        if (liveHash == null) {
            errorState.value = "LIVE lease blocked: no valid Schwab brokerage account hash in CredentialVault."
            return
        }
        val cutoffCheck = liveLeaseManager.computeSessionExpiryEpochMs(nowEpochMsProvider())
        if (cutoffCheck.isFailure) {
            errorState.value = cutoffCheck.exceptionOrNull()?.message
                ?: "LIVE lease unavailable outside NYSE RTH session window."
            return
        }
        val config = shortDteConfigRepository.activeProfile.value.config
        if (config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV) {
            val liveNlv = accountSummaryFlow.value
                ?.takeIf { it.executionMode == ExecutionMode.LIVE }
                ?.netLiquidationValue?.toDouble()
            if (liveNlv == null || !liveNlv.isFinite() || liveNlv <= 0.0) {
                errorState.value = "LIVE lease blocked: LIVE_BROKERAGE_NLV requires positive brokerage NLV."
                return
            }
        }
        errorState.value = null
        showLiveArmRiskDialogState.value = true
    }

    fun dismissLiveArmRiskDialog() {
        showLiveArmRiskDialogState.value = false
    }

    fun confirmLiveAutoExecutionWithBiometric(
        activity: FragmentActivity?,
        onStartSentinelService: () -> Result<Unit>
    ) {
        showLiveArmRiskDialogState.value = false
        if (activity == null) {
            shortDteCoordinator.revokeLiveLease("Missing FragmentActivity for BiometricPrompt")
            errorState.value = "LIVE lease blocked: host Activity unavailable for BiometricPrompt."
            return
        }
        viewModelScope.launch {
            val mode = preferences.executionMode.first()
            if (mode != ExecutionMode.LIVE) {
                shortDteCoordinator.revokeLiveLease("Mode changed away from LIVE")
                errorState.value = "LIVE lease blocked: execution mode is ${mode.name}."
                return@launch
            }
            if (!biometricGate.canAuthenticate()) {
                shortDteCoordinator.revokeLiveLease("Biometric hardware unavailable")
                errorState.value = "LIVE lease blocked: enroll biometrics/device credential first."
                return@launch
            }
            val profile = shortDteConfigRepository.activeProfile.value
            val authResult = biometricGate.authenticate(
                activity = activity,
                title = "Authorize Live Short-DTE Lease",
                subtitle = "${profile.name} · RAM-only until 16:15 ET"
            )
            when (authResult) {
                BiometricAuthResult.Cancelled -> {
                    shortDteCoordinator.revokeLiveLease("Biometric authorization cancelled")
                    errorState.value = "Biometric prompt cancelled — LIVE auto-execution remains DISARMED."
                }

                is BiometricAuthResult.Failed -> {
                    shortDteCoordinator.revokeLiveLease("Biometric authentication failed")
                    errorState.value = "Biometric authentication failed: ${authResult.message}"
                }

                BiometricAuthResult.Succeeded -> {
                    val modeAfter = preferences.executionMode.first()
                    if (modeAfter != ExecutionMode.LIVE) {
                        shortDteCoordinator.revokeLiveLease("Mode flipped during biometric prompt")
                        errorState.value = "LIVE lease aborted: mode changed to ${modeAfter.name}."
                        return@launch
                    }
                    val profileAfter = shortDteConfigRepository.activeProfile.value
                    if (profileAfter.config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV) {
                        val liveNlv = runCatching {
                            portfolioRepository.observeAccountSummary(ExecutionMode.LIVE).first()
                                ?.netLiquidationValue?.toDouble()
                        }.getOrNull()
                        if (liveNlv == null || !liveNlv.isFinite() || liveNlv <= 0.0) {
                            shortDteCoordinator.revokeLiveLease("LIVE_BROKERAGE_NLV requires positive brokerage NLV.")
                            errorState.value = "LIVE lease blocked: LIVE_BROKERAGE_NLV requires positive brokerage NLV."
                            return@launch
                        }
                    }
                    val liveHash = credentialVault.getPrimaryAccountHash()
                    val lease = liveLeaseManager.grantLiveLease(
                        rawAccountHash = liveHash,
                        profile = profileAfter,
                        nowEpochMs = nowEpochMsProvider()
                    ).getOrElse { err ->
                        shortDteCoordinator.revokeLiveLease(err.message ?: "Lease grant rejected")
                        errorState.value = err.message ?: "Failed to grant live execution lease."
                        return@launch
                    }
                    val armedRes = shortDteCoordinator.armLiveWithLease(lease.leaseId)
                    if (armedRes.isFailure) {
                        shortDteCoordinator.revokeLiveLease("Lease arming verification failed")
                        errorState.value = armedRes.exceptionOrNull()?.message
                            ?: "Failed to arm live execution lease."
                        return@launch
                    }
                    onStartSentinelService()
                        .onSuccess {
                            errorState.value = null
                            statusState.value = "LIVE RAM lease active for '${profileAfter.name}' until 16:15:00 ET."
                        }
                        .onFailure { err ->
                            shortDteCoordinator.revokeLiveLease("Sentinel service failed to start")
                            errorState.value = err.message ?: "Failed to start Sentinel Foreground Service."
                        }
                }
            }
        }
    }

    fun disarmAutoExecution() {
        val mode = latestModeState.value
        viewModelScope.launch {
            shortDteCoordinator.disarmMode(mode, "Disarmed from Short-DTE Desk")
            errorState.value = null
            statusState.value = if (mode == ExecutionMode.LIVE) {
                "Revoked LIVE execution lease and disarmed."
            } else {
                "Disarmed SHADOW auto-execution."
            }
        }
    }

    fun stageEscalatedOrder(escalationId: String): Boolean {
        val currentMode = latestModeState.value
        val escalation = shortDteCoordinator.daemonState.value.pendingEscalationsByMode[currentMode].orEmpty()
            .firstOrNull { it.escalationId == escalationId }
        if (escalation == null) {
            errorState.value = "Escalation '$escalationId' is no longer available in $currentMode mode."
            return false
        }
        if (escalation.mode != currentMode) {
            errorState.value = "Blocked escalation mode mismatch (${escalation.mode} != $currentMode)."
            return false
        }
        if (currentMode == ExecutionMode.LIVE) {
            val liveHash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                credentialVault.getPrimaryAccountHash()
            )
            if (liveHash == null) {
                errorState.value = "LIVE escalation staging blocked: no valid live account hash in CredentialVault."
                return false
            }
        }
        val domainPriorId = escalation.priorWorkingOrderId?.trim()?.takeIf { id ->
            id.isNotEmpty() && when (currentMode) {
                ExecutionMode.LIVE -> !ExecutionDomainFirewall.isShadowOrderId(id)
                ExecutionMode.SHADOW -> ExecutionDomainFirewall.isShadowOrderId(id)
            }
        }
        val safeDraft = escalation.orderDraft.copy(
            replacePriorOrderId = domainPriorId ?: escalation.orderDraft.replacePriorOrderId,
            isEscalatedReprice = true
        )
        stagedOrderHolder.stageDraft(safeDraft)
        errorState.value = null
        statusState.value = "Staged escalated ${escalation.symbol} order in Order Ticket."
        return true
    }

    fun dismissEscalation(escalationId: String) {
        shortDteCoordinator.dismissEscalation(latestModeState.value, escalationId)
    }

    fun evaluateSelectedSymbol(forceRefresh: Boolean = false) {
        evaluateJob?.cancel()
        val token = ++evaluateToken
        evaluateJob = viewModelScope.launch {
            isEvaluatingState.value = true
            errorState.value = null
            statusState.value = null
            try {
                val mode = preferences.executionMode.first()
                val profile = shortDteConfigRepository.activeProfile.value
                val config = profile.config
                val symbol = selectedSymbolState.value
                    .trim()
                    .uppercase(Locale.US)
                    .ifBlank { config.primarySymbols.firstOrNull()?.trim()?.uppercase(Locale.US) ?: "SPY" }

                val accountSummary = runCatching {
                    portfolioRepository.observeAccountSummary(mode).first()
                }.getOrNull()
                val nlv = accountSummary?.netLiquidationValue?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                val optionBp = accountSummary?.optionBuyingPower?.toDouble()?.takeIf { it.isFinite() }
                if (mode == ExecutionMode.LIVE &&
                    config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV &&
                    (nlv == null || nlv <= 0.0)
                ) {
                    if (token == evaluateToken) {
                        snapshotState.value = null
                        errorState.value =
                            "LIVE evaluation blocked: LIVE_BROKERAGE_NLV requires positive brokerage NLV."
                    }
                    return@launch
                }
                val effectiveEquity = when (config.risk.sizingMode) {
                    ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
                    ShortDteSizingMode.LIVE_BROKERAGE_NLV -> nlv ?: config.accountEquity
                }
                val availableOptionBpForSizing: Double? = if (mode == ExecutionMode.LIVE) {
                    optionBp ?: 0.0
                } else {
                    optionBp?.takeIf { it > 0.0 }
                }

                val chainSymbol = resolveChainFetchSymbol(symbol, config, effectiveEquity)
                val pairedSymbol = when (symbol) {
                    "SPY" -> "QQQ"
                    "QQQ" -> "SPY"
                    else -> null
                }

                val primaryRes = marketDataRepository.getChartCandles(
                    symbol = symbol,
                    timeframe = ChartTimeframe.M5,
                    executionMode = mode,
                    forceRefresh = forceRefresh
                )
                val primaryData = primaryRes.getOrNull()
                if (primaryData == null || primaryData.candles.isEmpty()) {
                    if (token == evaluateToken) {
                        snapshotState.value = null
                        errorState.value = primaryRes.exceptionOrNull()?.message
                            ?: "No 5m candles available for $symbol in $mode mode."
                    }
                    return@launch
                }
                if (mode == ExecutionMode.LIVE && primaryData.origin != MarketDataOrigin.LIVE) {
                    if (token == evaluateToken) {
                        snapshotState.value = null
                        errorState.value =
                            "LIVE evaluation blocked: primary 5m candles origin was ${primaryData.origin} (expected LIVE)."
                    }
                    return@launch
                }

                val chainRes = marketDataRepository.getSingleTickerOptionChain(
                    symbol = chainSymbol,
                    executionMode = mode,
                    forceRefresh = forceRefresh
                )
                val chainData = chainRes.getOrNull()
                if (chainData == null) {
                    if (token == evaluateToken) {
                        snapshotState.value = null
                        errorState.value = chainRes.exceptionOrNull()?.message
                            ?: "Option chain unavailable for $chainSymbol in $mode mode."
                    }
                    return@launch
                }
                if (mode == ExecutionMode.LIVE && chainData.origin != MarketDataOrigin.LIVE) {
                    if (token == evaluateToken) {
                        snapshotState.value = null
                        errorState.value =
                            "LIVE evaluation blocked: option chain origin was ${chainData.origin} (expected LIVE)."
                    }
                    return@launch
                }

                val pairedData = if (pairedSymbol != null) {
                    fetchOptionalCandles(pairedSymbol, mode, forceRefresh)
                } else {
                    null
                }
                val vixData = fetchOptionalCandles(VIX_SYMBOL, mode, forceRefresh)
                val tickData = fetchOptionalCandles(TICK_SYMBOL, mode, forceRefresh)

                val wallNowMs = nowEpochMsProvider()
                val wallNowSec = wallNowMs / 1_000L
                val asOfEpochSeconds = if (primaryData.candles.any { it.epochSeconds + BAR_5M_SECONDS <= wallNowSec }) {
                    wallNowSec
                } else {
                    (primaryData.candles.lastOrNull()?.epochSeconds ?: wallNowSec) + BAR_5M_SECONDS
                }

                val etDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
                shortDteCoordinator.ensureLoadedFromDisk()
                val spotPrice = causalBarsForSpot(primaryData.candles, asOfEpochSeconds, chainData.chain.underlyingPrice)
                val live1PlusDteAtmIv = ShortDteIvRankResolver.extractLive1PlusDteAtmIv(
                    chain = chainData.chain,
                    spot = spotPrice,
                    asOfDate = etDate
                )
                shortDteCoordinator.recordDailyAtmIvIfLive(symbol, etDate, live1PlusDteAtmIv, chainData.origin)
                val storedIvBySymbol = shortDteCoordinator.getStoredDailyAtmIvBySymbol()
                val priorStoredCount = storedIvBySymbol[symbol].orEmpty().count { pt ->
                    runCatching { LocalDate.parse(pt.dateIso).isBefore(etDate) }.getOrDefault(false)
                }
                val vxnDailyCandles = if (priorStoredCount < config.layer3.ivRankMinPeriods && symbol == "QQQ") {
                    fetchOptionalDailyCandles(VXN_SYMBOL, mode, forceRefresh)?.candles.orEmpty()
                } else {
                    emptyList()
                }
                val vixDailyCandles = if (priorStoredCount < config.layer3.ivRankMinPeriods) {
                    fetchOptionalDailyCandles(VIX_SYMBOL, mode, forceRefresh)?.candles.orEmpty()
                } else {
                    emptyList()
                }
                val liveVixClose = vixData?.candles
                    ?.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
                    ?.lastOrNull()?.close
                val ivRankInputs = ShortDteIvRankResolver.resolve(
                    symbol = symbol,
                    asOfDate = etDate,
                    liveChainAtmIv = live1PlusDteAtmIv,
                    storedDailyAtmIvBySymbol = storedIvBySymbol,
                    vxnDailyCandles = vxnDailyCandles,
                    vixDailyCandles = vixDailyCandles,
                    liveVixClose = liveVixClose,
                    lookbackSessions = config.layer3.ivRankLookbackSessions,
                    minPeriods = config.layer3.ivRankMinPeriods
                )

                val riskSnapshot = shortDteCoordinator.getOrCreateRiskSnapshot(mode, etDate, effectiveEquity, config)
                val riskTracker = ShortDteSessionRiskTracker(
                    startOfDayEquity = riskSnapshot.startOfDayEquity,
                    config = config.risk,
                    consecutiveFullStops = riskSnapshot.consecutiveFullStops,
                    callFullStopsToday = riskSnapshot.callFullStopsToday,
                    dailyRealizedPnlUsd = riskSnapshot.dailyRealizedPnlUsd
                )
                // Fresh state machine per manual Desk evaluation so intraday bar replay is deterministic.
                val setupSm = ShortDteSetupStateMachine(config = config.layer2)
                val causalTickCandles = tickData?.candles
                    ?.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
                    .orEmpty()

                val cycleInput = ShortDteCycleInput(
                    config = config,
                    symbol = symbol,
                    asOfEpochSeconds = asOfEpochSeconds,
                    accountEquity = effectiveEquity,
                    candles5m = primaryData.candles,
                    pairedCandles5m = pairedData?.candles.orEmpty(),
                    vixCandles5m = vixData?.candles.orEmpty(),
                    tickCandles5m = causalTickCandles,
                    priorSessionAtmIvs = ivRankInputs.priorSessionIvs,
                    ivRankComparisonValueOverride = ivRankInputs.comparisonAtmIv,
                    availableOptionBuyingPowerUsd = availableOptionBpForSizing,
                    optionChain = chainData.chain,
                    openPosition = null
                )

                val evaluation = withContext(computeDispatcher) {
                    evaluator.evaluateCycle(
                        input = cycleInput,
                        setupStateMachine = setupSm,
                        riskTracker = riskTracker
                    )
                }

                val causalBars = primaryData.candles.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
                val latestRvol = withContext(computeDispatcher) {
                    if (causalBars.isEmpty()) {
                        null
                    } else {
                        layer2Helper.computeRvol5m(
                            candles5m = causalBars,
                            lookbackSessions = config.layer2.rvolLookbackSessions,
                            minPeriods = config.layer2.rvolMinPeriods
                        ).lastOrNull()?.takeIf { it.isFinite() }
                    }
                }
                val latestTick = causalTickCandles
                    .filter { ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate() == etDate }
                    .lastOrNull()?.close?.takeIf { it.isFinite() }

                val candidateSnapshot = ShortDteEvaluatedSnapshot(
                    symbol = symbol,
                    executionSymbol = chainSymbol.removePrefix("$"),
                    evaluatedMode = mode,
                    evaluation = evaluation,
                    primaryCandlesOrigin = primaryData.origin,
                    optionChainOrigin = chainData.origin,
                    pairedCandlesOrigin = pairedData?.origin,
                    vixCandlesOrigin = vixData?.origin,
                    tickCandlesOrigin = tickData?.origin,
                    spotPrice = spotPrice,
                    latestRvol5m = latestRvol,
                    latestTickClose = latestTick,
                    ivRankSource = ivRankInputs.source,
                    evaluatedAtEpochMs = wallNowMs
                )

                val currentModeNow = preferences.executionMode.first()
                if (token != evaluateToken || currentModeNow != mode) {
                    return@launch
                }
                if (mode == ExecutionMode.LIVE && !candidateSnapshot.isAllLiveOrigin) {
                    snapshotState.value = null
                    errorState.value = "LIVE evaluation blocked: mixed non-LIVE telemetry detected."
                    return@launch
                }

                snapshotState.value = candidateSnapshot
                shortDteCoordinator.updateEvaluatedPositionsForMode(
                    mode = mode,
                    symbol = symbol,
                    executionSymbol = candidateSnapshot.executionSymbol,
                    spotPrice = spotPrice,
                    asOfEpochSeconds = asOfEpochSeconds,
                    chain = chainData.chain,
                    calendarGate = evaluation.calendarGate,
                    config = config
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (token == evaluateToken) {
                    snapshotState.value = null
                    errorState.value = e.message ?: "Short-DTE evaluation failed."
                }
            } finally {
                if (token == evaluateToken) {
                    isEvaluatingState.value = false
                }
            }
        }
    }

    fun stageEntryOrder(): Boolean {
        val currentMode = latestModeState.value
        val snapshot = snapshotState.value
        val blockReason = verifyStagingAllowedOrError(currentMode, snapshot)
        if (blockReason != null) {
            errorState.value = blockReason
            return false
        }
        val draft = snapshot?.evaluation?.orderDraft
        if (draft == null) {
            errorState.value = "No validated entry OrderDraft is available to stage."
            return false
        }
        stagedOrderHolder.stageDraft(draft)
        errorState.value = null
        statusState.value = "Staged ${draft.underlyingSymbol} ${draft.strategyCategory.name} in Order Ticket."
        return true
    }

    fun stageScaleOutOrder(tradeId: String): Boolean {
        val currentMode = latestModeState.value
        val snapshot = snapshotState.value
        val blockReason = verifyStagingAllowedOrError(currentMode, snapshot)
        if (blockReason != null) {
            errorState.value = blockReason
            return false
        }
        val draft = shortDteCoordinator.daemonState.value.openPositionsByMode[currentMode].orEmpty()
            .firstOrNull { it.position.tradeId == tradeId }
            ?.scaleOutDraft
        if (draft == null) {
            errorState.value = "No scale-out draft available for position $tradeId."
            return false
        }
        stagedOrderHolder.stageDraft(draft)
        errorState.value = null
        statusState.value = "Staged scale-out draft for $tradeId."
        return true
    }

    fun stageFlattenOrder(tradeId: String): Boolean {
        val currentMode = latestModeState.value
        val snapshot = snapshotState.value
        val blockReason = verifyStagingAllowedOrError(currentMode, snapshot)
        if (blockReason != null) {
            errorState.value = blockReason
            return false
        }
        val draft = shortDteCoordinator.daemonState.value.openPositionsByMode[currentMode].orEmpty()
            .firstOrNull { it.position.tradeId == tradeId }
            ?.flattenDraft
        if (draft == null) {
            errorState.value = "No stop/flatten draft triggered for position $tradeId."
            return false
        }
        stagedOrderHolder.stageDraft(draft)
        errorState.value = null
        statusState.value = "Staged flatten draft for $tradeId."
        return true
    }

    fun stageRunnerLockOrder(tradeId: String): Boolean {
        val currentMode = latestModeState.value
        val snapshot = snapshotState.value
        val blockReason = verifyStagingAllowedOrError(currentMode, snapshot)
        if (blockReason != null) {
            errorState.value = blockReason
            return false
        }
        val draft = shortDteCoordinator.daemonState.value.openPositionsByMode[currentMode].orEmpty()
            .firstOrNull { it.position.tradeId == tradeId }
            ?.runnerLockDraft
        if (draft == null) {
            errorState.value = "No runner-lock draft available for position $tradeId."
            return false
        }
        stagedOrderHolder.stageDraft(draft)
        errorState.value = null
        statusState.value = "Staged runner-lock draft for $tradeId."
        return true
    }

    fun trackPositionFromCurrentPlan(
        entryFillPriceOverride: Double? = null,
        contractsOverride: Int? = null
    ): Boolean {
        val mode = latestModeState.value
        val snapshot = snapshotState.value
        if (snapshot == null || snapshot.evaluatedMode != mode) {
            errorState.value = "Evaluate a valid cycle in $mode mode before tracking a position."
            return false
        }
        val plan = snapshot.evaluation.optionPlan
        val ladder = snapshot.evaluation.targetLadder
        val signal = snapshot.evaluation.selectedSignal
        val sizing = snapshot.evaluation.sizingDecision
        if (plan == null || ladder == null || signal == null) {
            errorState.value = "No selected option plan available to track."
            return false
        }
        val contracts = (contractsOverride ?: sizing?.contracts ?: 1).coerceAtLeast(1)
        val fillPrice = entryFillPriceOverride?.takeIf { it.isFinite() && it > 0.0 } ?: plan.entryLimitPrice
        val spec = plan.positionSpec
        val longLeg = spec.legs.firstOrNull() ?: return false
        val shortLeg = spec.legs.getOrNull(1)
        val pos = OpenShortDtePosition(
            tradeId = "sdte_${UUID.randomUUID().toString().take(8)}",
            symbol = snapshot.symbol,
            vehicle = plan.executionSymbol,
            direction = spec.direction,
            entryTimestampEpochSeconds = snapshot.evaluation.asOfEpochSeconds,
            dteAtEntry = plan.dteCalendar,
            isCall = spec.direction == TradeDirection.CALL,
            longStrike = spec.longStrike,
            longOptionSymbol = longLeg.contract.symbol,
            expiration = spec.expiration,
            entryFillPrice = fillPrice,
            initialContracts = contracts,
            remainingContracts = contracts,
            chartInvalidationLevel = signal.chartInvalidationLevel,
            t1Price = ladder.t1,
            t2Price = ladder.t2,
            shortStrike = spec.shortStrike,
            shortOptionSymbol = shortLeg?.contract?.symbol,
            maxHoldMinutes = plan.intendedMaxHoldMinutes,
            dteTradingAtEntry = plan.dteTradingSessions
        )
        trackManualOpenPosition(pos)
        statusState.value = "Tracking ${pos.tradeId} (${pos.remainingContracts}x ${pos.longOptionSymbol.trim()})."
        errorState.value = null
        return true
    }

    fun trackManualOpenPosition(position: OpenShortDtePosition) {
        shortDteCoordinator.trackManualOpenPosition(latestModeState.value, position)
    }

    fun recordScaleOutFill(tradeId: String, filledContracts: Int? = null): Boolean {
        val mode = latestModeState.value
        val config = shortDteConfigRepository.activeProfile.value.config
        return shortDteCoordinator.recordManualScaleOutFill(
            mode = mode,
            tradeId = tradeId,
            filledContracts = filledContracts,
            config = config,
            etDate = currentEtDate(),
            startOfDayEquityOverride = resolveManualRiskEquityOverride(mode, config)
        ).onSuccess { qty ->
            statusState.value = "Recorded scale-out fill ($qty) on $tradeId."
            errorState.value = null
        }.onFailure { err ->
            errorState.value = err.message ?: "Failed to record scale-out fill."
        }.isSuccess
    }

    fun recordRunnerLockFill(tradeId: String, fillPrice: Double? = null): Boolean {
        val mode = latestModeState.value
        return shortDteCoordinator.recordManualRunnerLockFill(
            mode = mode,
            tradeId = tradeId,
            fillPrice = fillPrice
        ).onSuccess { px ->
            statusState.value = "Recorded runner-lock fill @ $px on $tradeId."
            errorState.value = null
        }.onFailure { err ->
            errorState.value = err.message ?: "Failed to record runner-lock fill."
        }.isSuccess
    }

    fun closeTrackedPosition(
        tradeId: String,
        exitPricePerShare: Double? = null,
        isFullStop: Boolean = false
    ): Boolean {
        val mode = latestModeState.value
        val config = shortDteConfigRepository.activeProfile.value.config
        return shortDteCoordinator.closeManualPosition(
            mode = mode,
            tradeId = tradeId,
            exitPricePerShare = exitPricePerShare,
            isFullStop = isFullStop,
            config = config,
            etDate = currentEtDate(),
            startOfDayEquityOverride = resolveManualRiskEquityOverride(mode, config)
        ).onSuccess { realized ->
            statusState.value = "Closed $tradeId (realized $${String.format(Locale.US, "%.2f", realized)})."
            errorState.value = null
        }.onFailure { err ->
            errorState.value = err.message ?: "Failed to close position $tradeId."
        }.isSuccess
    }

    fun resetSessionRiskTracker() {
        val mode = latestModeState.value
        val config = shortDteConfigRepository.activeProfile.value.config
        val equityOverride = resolveManualRiskEquityOverride(mode, config)
        shortDteCoordinator.resetSessionRisk(
            mode = mode,
            config = config,
            etDate = currentEtDate(),
            startOfDayEquityOverride = equityOverride
        ).onSuccess {
            statusState.value = "Session risk circuit breaker reset for $mode mode."
            errorState.value = null
        }.onFailure { err ->
            statusState.value = null
            errorState.value = err.message ?: "Failed to reset session risk circuit breaker."
        }
    }

    private fun resolveManualRiskEquityOverride(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig
    ): Double? = when (config.risk.sizingMode) {
        ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
        ShortDteSizingMode.LIVE_BROKERAGE_NLV -> {
            val nlv = accountSummaryFlow.value
                ?.takeIf { it.executionMode == mode }
                ?.netLiquidationValue?.toDouble()
                ?.takeIf { it.isFinite() && it > 0.0 }
            if (mode == ExecutionMode.LIVE) nlv else (nlv ?: config.accountEquity)
        }
    }

    fun selectProfile(id: String) {
        viewModelScope.launch {
            shortDteConfigRepository.setActiveProfile(id)
                .onSuccess {
                    statusState.value = "Activated profile '${it.name}'."
                    errorState.value = null
                }
                .onFailure {
                    errorState.value = it.message ?: "Failed to activate profile."
                }
        }
    }

    fun deleteCustomProfile(id: String) {
        viewModelScope.launch {
            shortDteConfigRepository.deleteCustomProfile(id)
                .onSuccess {
                    statusState.value = "Deleted custom profile."
                    errorState.value = null
                }
                .onFailure {
                    errorState.value = it.message ?: "Cannot delete profile."
                }
        }
    }

    fun resetBuiltInPresets() {
        viewModelScope.launch {
            shortDteConfigRepository.resetBuiltInPresets()
                .onSuccess {
                    statusState.value = "Built-in presets restored."
                    errorState.value = null
                }
                .onFailure {
                    errorState.value = it.message ?: "Failed to reset built-in presets."
                }
        }
    }

    fun updateGuidedForm(transform: (ShortDteGuidedFormState) -> ShortDteGuidedFormState) {
        guidedFormState.value = transform(guidedFormState.value)
        if (validationErrorsState.value.isNotEmpty()) {
            validationErrorsState.value = emptyList()
        }
    }

    fun updateRawJsonText(raw: String) {
        rawJsonTextState.value = raw
        if (validationErrorsState.value.isNotEmpty()) {
            validationErrorsState.value = emptyList()
        }
    }

    fun updateCustomProfileName(name: String) {
        customProfileNameState.value = name
    }

    fun reloadRawJsonFromActive() {
        viewModelScope.launch {
            val active = shortDteConfigRepository.activeProfile.value
            shortDteConfigRepository.exportProfileJson(active.id)
                .onSuccess { json ->
                    rawJsonTextState.value = json
                    validationErrorsState.value = emptyList()
                    statusState.value = "Reloaded raw JSON from '${active.name}'."
                }
                .onFailure {
                    errorState.value = it.message ?: "Failed to reload JSON."
                }
        }
    }

    fun exportActiveProfileJson(onExported: (String) -> Unit) {
        viewModelScope.launch {
            val active = shortDteConfigRepository.activeProfile.value
            shortDteConfigRepository.exportProfileJson(active.id)
                .onSuccess { json ->
                    onExported(json)
                    statusState.value = "Exported '${active.name}' JSON."
                }
                .onFailure {
                    errorState.value = it.message ?: "Failed to export JSON."
                }
        }
    }

    fun saveGuidedForm() {
        val active = shortDteConfigRepository.activeProfile.value
        val applied = guidedFormState.value.applyTo(active.config)
        val updatedConfig = applied.getOrElse { err ->
            val errs = if (err is ShortDteValidationException) {
                err.errors
            } else {
                listOf(err.message ?: "Guided form validation failed.")
            }
            validationErrorsState.value = errs
            errorState.value = errs.firstOrNull()
            return
        }

        viewModelScope.launch {
            val isBuiltIn = active.isBuiltIn || active.id in BUILT_IN_PROFILE_IDS
            val targetName = customProfileNameState.value.trim()
                .ifBlank { if (isBuiltIn) "${active.name} (Custom)" else active.name }
                .take(MAX_PROFILE_NAME_CHARS)
            val targetProfile = if (isBuiltIn) {
                ShortDteStrategyProfile(
                    id = "custom_${UUID.randomUUID()}",
                    name = targetName,
                    isBuiltIn = false,
                    updatedAtEpochMillis = nowEpochMsProvider(),
                    config = updatedConfig
                )
            } else {
                active.copy(
                    name = targetName,
                    isBuiltIn = false,
                    updatedAtEpochMillis = nowEpochMsProvider(),
                    config = updatedConfig
                )
            }

            shortDteConfigRepository.upsertCustomProfile(targetProfile)
                .onSuccess { saved ->
                    if (isBuiltIn) {
                        shortDteConfigRepository.setActiveProfile(saved.id)
                            .onFailure { actErr ->
                                errorState.value = actErr.message ?: "Saved clone but failed to activate it."
                                return@launch
                            }
                    }
                    validationErrorsState.value = emptyList()
                    errorState.value = null
                    statusState.value = if (isBuiltIn) {
                        "Cloned & activated custom profile '${saved.name}'."
                    } else {
                        "Saved custom profile '${saved.name}'."
                    }
                }
                .onFailure { err ->
                    validationErrorsState.value = listOf(err.message ?: "Failed to save guided profile.")
                    errorState.value = err.message ?: "Failed to save guided profile."
                }
        }
    }

    fun importRawJson() {
        val active = shortDteConfigRepository.activeProfile.value
        val raw = rawJsonTextState.value
        val isBuiltIn = active.isBuiltIn || active.id in BUILT_IN_PROFILE_IDS
        val targetName = customProfileNameState.value.trim()
            .ifBlank { if (isBuiltIn) "${active.name} (JSON Custom)" else active.name }
            .take(MAX_PROFILE_NAME_CHARS)
        val targetId = if (isBuiltIn) null else active.id

        viewModelScope.launch {
            shortDteConfigRepository.importProfileJson(
                name = targetName,
                rawConfigJson = raw,
                id = targetId
            ).onSuccess { saved ->
                shortDteConfigRepository.setActiveProfile(saved.id)
                    .onFailure { actErr ->
                        errorState.value = actErr.message ?: "Imported JSON but failed to activate profile."
                        return@launch
                    }
                validationErrorsState.value = emptyList()
                errorState.value = null
                statusState.value = "Imported & activated '${saved.name}'."
            }.onFailure { err ->
                val message = err.message ?: "Invalid Short-DTE JSON configuration."
                validationErrorsState.value = listOf(message)
                errorState.value = message
            }
        }
    }

    private suspend fun fetchOptionalCandles(
        symbol: String,
        mode: ExecutionMode,
        forceRefresh: Boolean
    ): ChartCandlesResult? {
        val res = marketDataRepository.getChartCandles(
            symbol = symbol,
            timeframe = ChartTimeframe.M5,
            executionMode = mode,
            forceRefresh = forceRefresh
        ).getOrNull() ?: return null
        if (res.candles.isEmpty()) return null
        if (mode == ExecutionMode.LIVE && res.origin != MarketDataOrigin.LIVE) return null
        return res
    }

    private suspend fun fetchOptionalDailyCandles(
        symbol: String,
        mode: ExecutionMode,
        forceRefresh: Boolean
    ): ChartCandlesResult? {
        val res = marketDataRepository.getChartCandles(
            symbol = symbol,
            timeframe = ChartTimeframe.D1,
            executionMode = mode,
            forceRefresh = forceRefresh
        ).getOrNull() ?: return null
        if (res.candles.isEmpty()) return null
        if (mode == ExecutionMode.LIVE && res.origin != MarketDataOrigin.LIVE) return null
        return res
    }

    private fun causalBarsForSpot(
        candles: List<com.schwabquant.app.core.quant.ChartCandle>,
        asOfEpochSeconds: Long,
        fallbackSpot: Double
    ): Double = candles
        .lastOrNull { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
        ?.close
        ?: fallbackSpot

    private fun computeStagingBlockedReason(
        mode: ExecutionMode,
        snapshot: ShortDteEvaluatedSnapshot?
    ): String? {
        if (snapshot == null) {
            return "Run an evaluation cycle before staging desk or runner drafts."
        }
        if (snapshot.evaluatedMode != mode) {
            return "Evaluation mode mismatch (${snapshot.evaluatedMode} != $mode). Re-evaluate cycle."
        }
        if (mode == ExecutionMode.LIVE) {
            if (!snapshot.isAllLiveOrigin) {
                return "LIVE staging blocked: non-LIVE telemetry origin detected."
            }
            val liveHash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                credentialVault.getPrimaryAccountHash()
            )
            if (liveHash == null) {
                return "LIVE staging blocked: no valid live Schwab account hash in CredentialVault."
            }
        }
        return null
    }

    private fun verifyStagingAllowedOrError(
        currentMode: ExecutionMode,
        snapshot: ShortDteEvaluatedSnapshot?
    ): String? {
        if (snapshot == null) {
            return "Staging blocked: run an evaluation cycle first."
        }
        if (snapshot.evaluatedMode != currentMode) {
            return "Staging blocked: snapshot mode ${snapshot.evaluatedMode} does not match active mode $currentMode."
        }
        if (currentMode == ExecutionMode.LIVE) {
            if (!snapshot.isAllLiveOrigin) {
                return "LIVE staging blocked: requires 100% LIVE market data origin."
            }
            val liveHash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                credentialVault.getPrimaryAccountHash()
            )
            if (liveHash == null) {
                return "LIVE staging blocked: CredentialVault has no valid live Schwab account hash."
            }
        }
        return null
    }

    private fun resolveChainFetchSymbol(
        symbol: String,
        config: InstitutionalShortDteConfig,
        equity: Double
    ): String {
        val clean = symbol.trim().uppercase(Locale.US)
        if (config.executionVehicle == ExecutionVehicle.ETF) return clean
        return when (clean) {
            "SPY" -> if (equity >= config.layer3.largeAccountSpxThreshold) "\$SPX" else "\$XSP"
            "QQQ" -> "\$XND"
            else -> clean
        }
    }

    private fun currentEtDate(): LocalDate =
        ShortDteTradingCalendar.toEtZonedDateTime(nowEpochMsProvider() / 1_000L).toLocalDate()

    private fun buildSessionRiskUi(
        config: InstitutionalShortDteConfig,
        snapshot: ShortDteSessionRiskSnapshot?,
        fallbackEquity: Double?
    ): ShortDteSessionRiskUi {
        val etDate = currentEtDate()
        val cleanFallback = fallbackEquity?.takeIf { it.isFinite() && it > 0.0 }
        val tracker = if (snapshot != null && snapshot.sessionDate == etDate) {
            val isProvisionalUnknown =
                snapshot.startOfDayEquity <= ShortDteSentinelCoordinator.PROVISIONAL_UNKNOWN_LIVE_NLV_USD
            if (isProvisionalUnknown && cleanFallback == null) {
                return ShortDteSessionRiskUi(
                    sessionDateEt = etDate.toString(),
                    startOfDayEquity = 0.0,
                    dailyRealizedPnlUsd = snapshot.dailyRealizedPnlUsd,
                    consecutiveFullStops = snapshot.consecutiveFullStops,
                    maxConsecutiveStops = config.risk.globalMaxConsecutiveStops,
                    callFullStopsToday = snapshot.callFullStopsToday,
                    maxCallStopsPerDay = config.risk.callMaxStopsPerDay,
                    dailyDrawdownLimitUsd = 0.0,
                    isPutHalted = true,
                    isCallHalted = true,
                    haltReason = "LIVE_BROKERAGE_NLV unavailable (fail-closed) — awaiting positive brokerage NLV."
                )
            }
            ShortDteSessionRiskTracker(
                startOfDayEquity = if (isProvisionalUnknown) cleanFallback!! else snapshot.startOfDayEquity,
                config = config.risk,
                consecutiveFullStops = snapshot.consecutiveFullStops,
                callFullStopsToday = snapshot.callFullStopsToday,
                dailyRealizedPnlUsd = snapshot.dailyRealizedPnlUsd
            )
        } else if (cleanFallback != null) {
            ShortDteSessionRiskTracker(
                startOfDayEquity = cleanFallback,
                config = config.risk
            )
        } else {
            return ShortDteSessionRiskUi(
                sessionDateEt = etDate.toString(),
                startOfDayEquity = 0.0,
                dailyRealizedPnlUsd = 0.0,
                consecutiveFullStops = 0,
                maxConsecutiveStops = config.risk.globalMaxConsecutiveStops,
                callFullStopsToday = 0,
                maxCallStopsPerDay = config.risk.callMaxStopsPerDay,
                dailyDrawdownLimitUsd = 0.0,
                isPutHalted = true,
                isCallHalted = true,
                haltReason = "LIVE_BROKERAGE_NLV unavailable (fail-closed) — awaiting positive brokerage NLV."
            )
        }
        val putVerdict = tracker.canOpenTrade(TradeDirection.PUT)
        val callVerdict = tracker.canOpenTrade(TradeDirection.CALL)
        val haltReason = when {
            !putVerdict.allowed -> putVerdict.reason
            !callVerdict.allowed -> callVerdict.reason
            else -> null
        }
        return ShortDteSessionRiskUi(
            sessionDateEt = etDate.toString(),
            startOfDayEquity = tracker.startOfDayEquity,
            dailyRealizedPnlUsd = tracker.dailyRealizedPnlUsd,
            consecutiveFullStops = tracker.consecutiveFullStops,
            maxConsecutiveStops = config.risk.globalMaxConsecutiveStops,
            callFullStopsToday = tracker.callFullStopsToday,
            maxCallStopsPerDay = config.risk.callMaxStopsPerDay,
            dailyDrawdownLimitUsd = -config.risk.globalDailyDrawdownPct * tracker.startOfDayEquity,
            isPutHalted = !putVerdict.allowed,
            isCallHalted = !callVerdict.allowed,
            haltReason = haltReason
        )
    }

    private fun ShortDtePositionEvalSnapshot.toUi(): ShortDteTrackedPositionUi =
        ShortDteTrackedPositionUi(
            position = position,
            latestMarkMid = latestMarkMid,
            latestBid = latestBid,
            stopDecision = stopDecision,
            scaleAction = scaleAction,
            runnerLockOrder = runnerLockOrder,
            flattenDraft = flattenDraft,
            scaleOutDraft = scaleOutDraft,
            runnerLockDraft = runnerLockDraft
        )

    private data class CoreBundle(
        val mode: ExecutionMode,
        val profiles: List<ShortDteStrategyProfile>,
        val activeProfile: ShortDteStrategyProfile,
        val tab: ShortDteDeskTab,
        val symbol: String
    )

    private data class RuntimeBundle(
        val isEvaluating: Boolean,
        val snapshot: ShortDteEvaluatedSnapshot?,
        val daemonState: ShortDteDaemonState,
        val showLiveArmRiskDialog: Boolean
    )

    private data class LabBundle(
        val guidedForm: ShortDteGuidedFormState,
        val rawJsonText: String,
        val customProfileNameInput: String,
        val validationErrors: List<String>
    )

    private data class BannerAndGuideBundle(
        val status: String?,
        val error: String?,
        val accountSummary: AccountSummary?,
        val guide: ShortDteGuideUiState
    )

    private data class BacktestOptions(
        val window: ShortDteBacktestWindow = ShortDteBacktestWindow.SESSIONS_60,
        val chainMode: ShortDteBacktestChainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
        val compareVsConfig9: Boolean = true,
        val forceRefreshBars: Boolean = false
    )

    private data class BacktestMetaBundle(
        val options: BacktestOptions,
        val isRunning: Boolean,
        val isImporting: Boolean,
        val progress: ShortDteBacktestProgress?,
        val coverage: List<com.schwabquant.app.core.quant.shortdte.backtest.ImportedChainSymbolCoverage>
    )

    private data class BacktestOutputBundle(
        val importReport: HistoricalChainImportReport?,
        val result: ShortDteBacktestComparisonResult?,
        val usedUnsavedForm: Boolean,
        val errorMessage: String?
    )

    companion object {
        private const val BAR_5M_SECONDS = 300L
        private const val VIX_SYMBOL = "\$VIX"
        private const val VXN_SYMBOL = "\$VXN"
        private const val TICK_SYMBOL = "\$TICK"
        private const val MAX_PROFILE_NAME_CHARS = 80
        private val BUILT_IN_PROFILE_IDS = setOf(
            ShortDtePresetCatalog.CONFIG9_TIER13_ID,
            ShortDtePresetCatalog.BASELINE_DEFAULT_ID
        )
    }
}
