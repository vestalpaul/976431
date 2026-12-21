package com.schwabquant.app.presentation.shortdte

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.shortdte.CalendarGateState
import com.schwabquant.app.core.quant.shortdte.ExecutionVehicle
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteCycleInput
import com.schwabquant.app.core.quant.shortdte.ShortDteJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer2SignalEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteOccRootValidator
import com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteSessionRiskTracker
import com.schwabquant.app.core.quant.shortdte.ShortDteSetupStateMachine
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlin.math.abs
import kotlin.math.max

@HiltViewModel
class ShortDteDeskViewModel @Inject constructor(
    private val preferences: AppPreferencesDataStore,
    private val shortDteConfigRepository: ShortDteConfigRepository,
    private val marketDataRepository: MarketDataRepository,
    private val portfolioRepository: PortfolioRepository,
    private val evaluator: ShortDteStrategyEvaluator,
    private val lifecycleEngine: ShortDtePositionLifecycleEngine,
    private val orderDraftBuilder: ShortDteOrderDraftBuilder,
    private val stagedOrderHolder: StagedOrderHolder,
    private val credentialVault: CredentialVault
) : ViewModel() {

    internal var nowEpochMsProvider: () -> Long = System::currentTimeMillis
    internal var computeDispatcher: CoroutineDispatcher = Dispatchers.Default

    private val setupStateMachinesByKey =
        mutableMapOf<Triple<ExecutionMode, String, String>, ShortDteSetupStateMachine>()
    private val riskTrackersByMode =
        mutableMapOf<ExecutionMode, Pair<LocalDate, ShortDteSessionRiskTracker>>()
    private val openPositionsByMode =
        mutableMapOf<ExecutionMode, List<ShortDteTrackedPositionUi>>()

    private var evaluateJob: Job? = null
    private var evaluateToken: Long = 0L

    private val selectedTabState = MutableStateFlow(ShortDteDeskTab.LIVE_DESK)
    private val selectedSymbolState = MutableStateFlow(
        shortDteConfigRepository.activeProfile.value.config.primarySymbols
            .firstOrNull()?.trim()?.uppercase(Locale.US) ?: "SPY"
    )
    private val isEvaluatingState = MutableStateFlow(false)
    private val snapshotState = MutableStateFlow<ShortDteEvaluatedSnapshot?>(null)
    private val openPositionsState = MutableStateFlow<List<ShortDteTrackedPositionUi>>(emptyList())
    private val sessionRiskState = MutableStateFlow(ShortDteSessionRiskUi())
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

    private val layer2Helper = ShortDteLayer2SignalEngine()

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
        openPositionsState,
        sessionRiskState
    ) { isEvaluating, snapshot, openPositions, sessionRisk ->
        RuntimeBundle(isEvaluating, snapshot, openPositions, sessionRisk)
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
        errorState
    ) { status, error ->
        status to error
    }

    val uiState: StateFlow<ShortDteDeskUiState> = combine(
        coreStateFlow,
        deskRuntimeFlow,
        labStateFlow,
        bannerStateFlow
    ) { core, runtime, lab, banners ->
        val safeSnapshot = runtime.snapshot?.takeIf { snap ->
            snap.evaluatedMode == core.mode &&
                (core.mode != ExecutionMode.LIVE || snap.isAllLiveOrigin)
        }
        val blockedReason = computeStagingBlockedReason(core.mode, safeSnapshot)
        ShortDteDeskUiState(
            executionMode = core.mode,
            selectedTab = core.tab,
            profiles = core.profiles,
            activeProfile = core.activeProfile,
            selectedSymbol = core.symbol,
            isEvaluating = runtime.isEvaluating,
            snapshot = safeSnapshot,
            stagingBlockedReason = blockedReason,
            openPositions = runtime.openPositions,
            sessionRisk = runtime.sessionRisk,
            guidedForm = lab.guidedForm,
            rawJsonText = lab.rawJsonText,
            customProfileNameInput = lab.customProfileNameInput,
            validationErrors = lab.validationErrors,
            statusMessage = banners.first,
            errorMessage = banners.second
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
                    errorState.value = null
                    statusState.value = null
                    if (mode == ExecutionMode.LIVE) {
                        setupStateMachinesByKey.keys.removeAll { it.first == ExecutionMode.LIVE }
                    }
                } else if (mode == ExecutionMode.LIVE) {
                    val cached = snapshotState.value
                    if (cached != null && (cached.evaluatedMode != ExecutionMode.LIVE || !cached.isAllLiveOrigin)) {
                        snapshotState.value = null
                    }
                }
                openPositionsState.value = openPositionsByMode[mode].orEmpty()
                publishSessionRisk(mode, shortDteConfigRepository.activeProfile.value.config)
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
                publishSessionRisk(latestModeState.value, profile.config)
            }
        }
    }

    fun selectTab(tab: ShortDteDeskTab) {
        selectedTabState.value = tab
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

                val effectiveEquity = runCatching {
                    portfolioRepository.observeAccountSummary(mode).first()?.netLiquidationValue?.toDouble()
                }.getOrNull()
                    ?.takeIf { it.isFinite() && it > 0.0 }
                    ?: config.accountEquity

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
                val riskTracker = getOrCreateRiskTracker(mode, etDate, effectiveEquity, config)
                val setupSm = setupStateMachinesByKey.getOrPut(Triple(mode, profile.id, symbol)) {
                    ShortDteSetupStateMachine(config = config.layer2)
                }

                val cycleInput = ShortDteCycleInput(
                    config = config,
                    symbol = symbol,
                    asOfEpochSeconds = asOfEpochSeconds,
                    accountEquity = effectiveEquity,
                    candles5m = primaryData.candles,
                    pairedCandles5m = pairedData?.candles.orEmpty(),
                    vixCandles5m = vixData?.candles.orEmpty(),
                    tickValues = tickData?.candles?.map { it.close }.orEmpty(),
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
                val spotPrice = causalBars.lastOrNull()?.close ?: chainData.chain.underlyingPrice
                val latestTick = tickData?.candles?.lastOrNull()?.close?.takeIf { it.isFinite() }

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
                refreshTrackedPositionsForCycle(
                    mode = mode,
                    symbol = symbol,
                    executionSymbol = candidateSnapshot.executionSymbol,
                    spotPrice = spotPrice,
                    asOfEpochSeconds = asOfEpochSeconds,
                    chain = chainData.chain,
                    calendarGate = evaluation.calendarGate,
                    config = config
                )
                publishSessionRisk(mode, config)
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
        val draft = openPositionsByMode[currentMode].orEmpty()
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
        val draft = openPositionsByMode[currentMode].orEmpty()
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
        val draft = openPositionsByMode[currentMode].orEmpty()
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
        val mode = latestModeState.value
        val existing = openPositionsByMode[mode].orEmpty()
        val updated = existing.filterNot { it.position.tradeId == position.tradeId } +
            ShortDteTrackedPositionUi(position = position.copy())
        openPositionsByMode[mode] = updated
        openPositionsState.value = updated
    }

    fun recordScaleOutFill(tradeId: String, filledContracts: Int? = null): Boolean {
        val mode = latestModeState.value
        val currentList = openPositionsByMode[mode].orEmpty()
        val idx = currentList.indexOfFirst { it.position.tradeId == tradeId }
        if (idx < 0) return false
        val item = currentList[idx]
        val action = item.scaleAction ?: run {
            errorState.value = "No active scale-out action for $tradeId."
            return false
        }
        return runCatching {
            val posCopy = item.position.copy()
            val qty = filledContracts ?: action.contractsToClose
            lifecycleEngine.applyScaleOutFill(posCopy, action, qty)
            val config = shortDteConfigRepository.activeProfile.value.config
            if (qty > 0) {
                val fallbackExitPx = if (posCopy.runnerLockActive) {
                    max(0.01, posCopy.entryFillPrice - posCopy.lockedShortCreditPerShare)
                } else {
                    posCopy.entryFillPrice
                }
                val exitPx = item.latestBid ?: item.latestMarkMid ?: fallbackExitPx
                val realized = (exitPx + posCopy.lockedShortCreditPerShare - posCopy.entryFillPrice) *
                    qty * config.risk.contractMultiplier.toDouble()
                val tracker = getOrCreateRiskTracker(mode, currentEtDate(), config.accountEquity, config)
                tracker.recordTradeClose(posCopy.direction, realized, isFullStop = false)
                publishSessionRisk(mode, config)
            }
            val nextList = currentList.toMutableList()
            if (posCopy.remainingContracts <= 0) {
                nextList.removeAt(idx)
            } else {
                nextList[idx] = item.copy(position = posCopy, scaleAction = null, scaleOutDraft = null)
            }
            openPositionsByMode[mode] = nextList
            openPositionsState.value = nextList
            statusState.value = "Recorded scale-out fill ($qty) on $tradeId."
            errorState.value = null
            true
        }.getOrElse { err ->
            errorState.value = err.message ?: "Failed to record scale-out fill."
            false
        }
    }

    fun recordRunnerLockFill(tradeId: String, fillPrice: Double? = null): Boolean {
        val mode = latestModeState.value
        val currentList = openPositionsByMode[mode].orEmpty()
        val idx = currentList.indexOfFirst { it.position.tradeId == tradeId }
        if (idx < 0) return false
        val item = currentList[idx]
        val lock = item.runnerLockOrder ?: run {
            errorState.value = "No active runner-lock order for $tradeId."
            return false
        }
        return runCatching {
            val posCopy = item.position.copy()
            val px = fillPrice ?: lock.shortLegBid
            lifecycleEngine.applyRunnerLockFill(posCopy, lock, px)
            val nextList = currentList.toMutableList()
            nextList[idx] = item.copy(position = posCopy, runnerLockOrder = null, runnerLockDraft = null)
            openPositionsByMode[mode] = nextList
            openPositionsState.value = nextList
            statusState.value = "Recorded runner-lock fill @ $px on $tradeId."
            errorState.value = null
            true
        }.getOrElse { err ->
            errorState.value = err.message ?: "Failed to record runner-lock fill."
            false
        }
    }

    fun closeTrackedPosition(
        tradeId: String,
        exitPricePerShare: Double? = null,
        isFullStop: Boolean = false
    ): Boolean {
        val mode = latestModeState.value
        val currentList = openPositionsByMode[mode].orEmpty()
        val item = currentList.firstOrNull { it.position.tradeId == tradeId } ?: return false
        val pos = item.position
        val config = shortDteConfigRepository.activeProfile.value.config
        val fallbackExitPx = if (pos.runnerLockActive) {
            max(0.01, pos.entryFillPrice - pos.lockedShortCreditPerShare)
        } else {
            pos.entryFillPrice
        }
        val exitPx = exitPricePerShare?.takeIf { it.isFinite() && it >= 0.0 }
            ?: item.stopDecision?.takeIf { it.triggered && it.exitLimitPrice.isFinite() && it.exitLimitPrice > 0.0 }?.exitLimitPrice
            ?: item.latestBid
            ?: item.latestMarkMid
            ?: fallbackExitPx
        val realized = (exitPx + pos.lockedShortCreditPerShare - pos.entryFillPrice) *
            pos.remainingContracts * config.risk.contractMultiplier.toDouble()
        val tracker = getOrCreateRiskTracker(mode, currentEtDate(), config.accountEquity, config)
        tracker.recordTradeClose(pos.direction, realized, isFullStop = isFullStop)
        val updated = currentList.filterNot { it.position.tradeId == tradeId }
        openPositionsByMode[mode] = updated
        openPositionsState.value = updated
        publishSessionRisk(mode, config)
        statusState.value = "Closed $tradeId (realized $${String.format(Locale.US, "%.2f", realized)})."
        errorState.value = null
        return true
    }

    fun resetSessionRiskTracker() {
        val mode = latestModeState.value
        val config = shortDteConfigRepository.activeProfile.value.config
        val tracker = getOrCreateRiskTracker(mode, currentEtDate(), config.accountEquity, config)
        tracker.resetDay(config.accountEquity)
        publishSessionRisk(mode, config)
        statusState.value = "Session risk circuit breaker reset for $mode mode."
        errorState.value = null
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

    private fun refreshTrackedPositionsForCycle(
        mode: ExecutionMode,
        symbol: String,
        executionSymbol: String,
        spotPrice: Double,
        asOfEpochSeconds: Long,
        chain: ParsedOptionChain,
        calendarGate: CalendarGateState,
        config: InstitutionalShortDteConfig
    ) {
        val existing = openPositionsByMode[mode].orEmpty()
        if (existing.isEmpty()) return
        val updated = existing.map { item ->
            val pos = item.position
            if (!pos.symbol.equals(symbol, ignoreCase = true) &&
                !pos.vehicle.equals(executionSymbol, ignoreCase = true)
            ) {
                return@map item
            }
            val posCopy = pos.copy()
            val (markMid, markBid) = resolveTrackedPositionMark(posCopy, chain)
            val stopDecision = lifecycleEngine.evaluateThreeLayerStops(
                position = posCopy,
                asOfEpochSeconds = asOfEpochSeconds,
                currentMarkMid = markMid,
                currentBid = markBid,
                spot5mClose = spotPrice,
                is5mBarClose = true,
                executionVehicle = config.executionVehicle,
                calendarGate = calendarGate,
                config = config.risk
            )
            val scaleAction = if (!stopDecision.triggered) {
                lifecycleEngine.evaluateProfitScaling(
                    position = posCopy,
                    currentMarkMid = markMid,
                    spotPrice = spotPrice,
                    config = config.risk
                )
            } else {
                null
            }
            lifecycleEngine.armProfitRatchetIfEligible(posCopy, config.risk)
            val runnerLock = if (!stopDecision.triggered && (scaleAction == null || scaleAction.contractsToClose == 0)) {
                lifecycleEngine.evaluateFreeSpreadRunnerLock(
                    position = posCopy,
                    currentLongMark = markMid,
                    chain = chain,
                    config = config.risk
                )
            } else {
                null
            }
            val flattenDraft = if (stopDecision.triggered) {
                runCatching { orderDraftBuilder.buildFlattenOrderDraft(posCopy, stopDecision) }.getOrNull()
            } else {
                null
            }
            val scaleOutDraft = if (scaleAction != null && scaleAction.contractsToClose > 0) {
                runCatching {
                    orderDraftBuilder.buildScaleOutOrderDraft(posCopy, scaleAction, max(0.01, markBid))
                }.getOrNull()
            } else {
                null
            }
            val lockDraft = runnerLock?.let {
                runCatching { orderDraftBuilder.buildRunnerLockOrderDraft(it) }.getOrNull()
            }
            ShortDteTrackedPositionUi(
                position = posCopy,
                latestMarkMid = markMid,
                latestBid = markBid,
                stopDecision = stopDecision,
                scaleAction = scaleAction,
                runnerLockOrder = runnerLock,
                flattenDraft = flattenDraft,
                scaleOutDraft = scaleOutDraft,
                runnerLockDraft = lockDraft
            )
        }
        openPositionsByMode[mode] = updated
        openPositionsState.value = updated
    }

    private fun resolveTrackedPositionMark(
        position: OpenShortDtePosition,
        chain: ParsedOptionChain
    ): Pair<Double, Double> {
        val canFallbackByStrike = chain.symbol.isBlank() ||
            ShortDteOccRootValidator.matchesUnderlying(
                chain.symbol,
                position.vehicle.ifBlank { position.symbol }
            )
        val longOcc = position.longOptionSymbol.trim()
        val longQ = chain.contracts.firstOrNull {
            it.symbol.trim().equals(longOcc, ignoreCase = true)
        } ?: if (canFallbackByStrike) {
            chain.contracts.firstOrNull {
                it.isCall == position.isCall &&
                    it.expirationDate == position.expiration &&
                    abs(it.strike - position.longStrike) <= 1e-6
            }
        } else {
            null
        }
        val shortOcc = position.shortOptionSymbol?.trim()
        val shortStrike = position.shortStrike
        val hasShortLeg = !shortOcc.isNullOrBlank() || shortStrike != null
        val fallbackMid = if (position.runnerLockActive) {
            max(0.01, position.entryFillPrice - position.lockedShortCreditPerShare)
        } else {
            max(0.01, position.entryFillPrice)
        }
        val fallbackBid = max(0.01, fallbackMid - 0.01)

        if (hasShortLeg) {
            val shortQ = when {
                !shortOcc.isNullOrBlank() -> chain.contracts.firstOrNull {
                    it.symbol.trim().equals(shortOcc, ignoreCase = true)
                } ?: if (shortStrike != null && canFallbackByStrike) {
                    chain.contracts.firstOrNull {
                        it.isCall == position.isCall &&
                            it.expirationDate == position.expiration &&
                            abs(it.strike - shortStrike) <= 1e-6
                    }
                } else {
                    null
                }
                shortStrike != null && canFallbackByStrike -> chain.contracts.firstOrNull {
                    it.isCall == position.isCall &&
                        it.expirationDate == position.expiration &&
                        abs(it.strike - shortStrike) <= 1e-6
                }
                else -> null
            }
            val netMid = if (longQ != null && shortQ != null &&
                longQ.mid.isFinite() && shortQ.mid.isFinite() &&
                longQ.mid > 0.0 && shortQ.mid >= 0.0
            ) {
                max(0.01, longQ.mid - shortQ.mid)
            } else {
                fallbackMid
            }
            val netBid = if (longQ != null && shortQ != null &&
                longQ.bid.isFinite() && shortQ.ask.isFinite() &&
                longQ.bid >= 0.0 && shortQ.ask >= 0.0 &&
                (longQ.bid > 0.0 || longQ.ask > 0.0)
            ) {
                max(0.01, longQ.bid - shortQ.ask)
            } else {
                fallbackBid
            }
            return netMid to netBid
        }

        val singleMid = longQ?.mid?.takeIf { it.isFinite() && it > 0.0 } ?: fallbackMid
        val singleBid = longQ?.bid?.takeIf { it.isFinite() && it > 0.0 } ?: max(0.01, singleMid - 0.01)
        return singleMid to singleBid
    }

    private fun computeStagingBlockedReason(
        mode: ExecutionMode,
        snapshot: ShortDteEvaluatedSnapshot?
    ): String? {
        if (snapshot == null) return null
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

    private fun getOrCreateRiskTracker(
        mode: ExecutionMode,
        etDate: LocalDate,
        equity: Double,
        config: InstitutionalShortDteConfig
    ): ShortDteSessionRiskTracker {
        val existing = riskTrackersByMode[mode]
        if (existing != null && existing.first == etDate) {
            return ShortDteSessionRiskTracker(
                startOfDayEquity = existing.second.startOfDayEquity,
                config = config.risk,
                consecutiveFullStops = existing.second.consecutiveFullStops,
                callFullStopsToday = existing.second.callFullStopsToday,
                dailyRealizedPnlUsd = existing.second.dailyRealizedPnlUsd
            ).also { riskTrackersByMode[mode] = etDate to it }
        }
        val fresh = ShortDteSessionRiskTracker(
            startOfDayEquity = equity,
            config = config.risk
        )
        riskTrackersByMode[mode] = etDate to fresh
        return fresh
    }

    private fun publishSessionRisk(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig
    ) {
        val etDate = currentEtDate()
        val tracker = getOrCreateRiskTracker(mode, etDate, config.accountEquity, config)
        val putVerdict = tracker.canOpenTrade(TradeDirection.PUT)
        val callVerdict = tracker.canOpenTrade(TradeDirection.CALL)
        val haltReason = when {
            !putVerdict.allowed -> putVerdict.reason
            !callVerdict.allowed -> callVerdict.reason
            else -> null
        }
        sessionRiskState.value = ShortDteSessionRiskUi(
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
        val openPositions: List<ShortDteTrackedPositionUi>,
        val sessionRisk: ShortDteSessionRiskUi
    )

    private data class LabBundle(
        val guidedForm: ShortDteGuidedFormState,
        val rawJsonText: String,
        val customProfileNameInput: String,
        val validationErrors: List<String>
    )

    companion object {
        private const val BAR_5M_SECONDS = 300L
        private const val VIX_SYMBOL = "\$VIX"
        private const val TICK_SYMBOL = "\$TICK"
        private const val MAX_PROFILE_NAME_CHARS = 80
        private val BUILT_IN_PROFILE_IDS = setOf(
            ShortDtePresetCatalog.CONFIG9_TIER13_ID,
            ShortDtePresetCatalog.BASELINE_DEFAULT_ID
        )
    }
}
