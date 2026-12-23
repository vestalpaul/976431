package com.schwabquant.app.service

import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.shortdte.CalendarGateState
import com.schwabquant.app.core.quant.shortdte.ExecutionVehicle
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.PersistedDailyAtmIvPoint
import com.schwabquant.app.core.quant.shortdte.PersistedShortDteLifecycleOrder
import com.schwabquant.app.core.quant.shortdte.PersistedShortDtePosition
import com.schwabquant.app.core.quant.shortdte.PersistedShortDteSessionRisk
import com.schwabquant.app.core.quant.shortdte.RunnerLockOrder
import com.schwabquant.app.core.quant.shortdte.ScaleAction
import com.schwabquant.app.core.quant.shortdte.SelectedOptionPlan
import com.schwabquant.app.core.quant.shortdte.SetupSignal
import com.schwabquant.app.core.quant.shortdte.ShortDteCycleInput
import com.schwabquant.app.core.quant.shortdte.ShortDteDailyAtmIvHistorySanitizer
import com.schwabquant.app.core.quant.shortdte.ShortDteIvRankResolver
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer1RegimeEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer3ExecutionEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLifecycleOrderKind
import com.schwabquant.app.core.quant.shortdte.ShortDteOccRootValidator
import com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteRuntimeStorePayload
import com.schwabquant.app.core.quant.shortdte.ShortDteSessionRiskTracker
import com.schwabquant.app.core.quant.shortdte.ShortDteSetupStateMachine
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.StopDecision
import com.schwabquant.app.core.quant.shortdte.StopLayer
import com.schwabquant.app.core.quant.shortdte.TargetLadder
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.ShortDteLiveExecutionLease
import com.schwabquant.app.core.security.ShortDteLiveLeaseManager
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.repository.ShortDteRuntimeStore
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderStatusSnapshot
import com.schwabquant.app.domain.model.OrderSubmissionResult
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import com.schwabquant.app.domain.usecase.WorkingOrderConflictDetector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ShortDteArmingStatus {
    DISARMED,
    SHADOW_AUTO,
    LIVE_LEASED
}

data class ShortDteSessionRiskSnapshot(
    val sessionDate: LocalDate,
    val startOfDayEquity: Double,
    val consecutiveFullStops: Int = 0,
    val callFullStopsToday: Int = 0,
    val dailyRealizedPnlUsd: Double = 0.0
)

data class PendingShortDteEntry(
    val orderId: String,
    val mode: ExecutionMode,
    val symbol: String,
    val executionSymbol: String,
    val signalClose: Double,
    val submittedAtEpochMs: Long,
    val minObservedSpot: Double,
    val maxObservedSpot: Double,
    val plan: SelectedOptionPlan,
    val ladder: TargetLadder,
    val signal: SetupSignal,
    val contracts: Int,
    val asOfEpochSeconds: Long,
    val antiChaseCancelAttempts: Int = 0
)

data class PendingShortDteEscalation(
    val escalationId: String,
    val mode: ExecutionMode,
    val tradeId: String,
    val symbol: String,
    val title: String,
    val reason: String,
    val orderDraft: OrderDraft,
    val createdAtEpochMs: Long,
    val priorWorkingOrderId: String? = null
)

data class ShortDtePositionEvalSnapshot(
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

data class ShortDteDaemonState(
    val shadowArmed: Boolean = false,
    val liveLease: ShortDteLiveExecutionLease? = null,
    val lastLeaseRevokeReason: String? = null,
    val openPositionsByMode: Map<ExecutionMode, List<ShortDtePositionEvalSnapshot>> = emptyMap(),
    val sessionRiskByMode: Map<ExecutionMode, ShortDteSessionRiskSnapshot> = emptyMap(),
    val pendingEntriesByMode: Map<ExecutionMode, List<PendingShortDteEntry>> = emptyMap(),
    val pendingLifecycleOrdersByMode: Map<ExecutionMode, List<PersistedShortDteLifecycleOrder>> = emptyMap(),
    val pendingEscalationsByMode: Map<ExecutionMode, List<PendingShortDteEscalation>> = emptyMap(),
    val lastCycleSummaryByMode: Map<ExecutionMode, String?> = emptyMap(),
    val lastErrorByMode: Map<ExecutionMode, String?> = emptyMap(),
    val activeProfileSymbols: Set<String> = emptySet()
) {
    fun isArmedForMode(mode: ExecutionMode): Boolean = when (mode) {
        ExecutionMode.SHADOW -> shadowArmed
        ExecutionMode.LIVE -> liveLease != null
    }

    fun armingStatusForMode(mode: ExecutionMode): ShortDteArmingStatus = when {
        mode == ExecutionMode.SHADOW && shadowArmed -> ShortDteArmingStatus.SHADOW_AUTO
        mode == ExecutionMode.LIVE && liveLease != null -> ShortDteArmingStatus.LIVE_LEASED
        else -> ShortDteArmingStatus.DISARMED
    }

    fun hasMonitoringWorkForMode(mode: ExecutionMode): Boolean =
        isArmedForMode(mode) ||
            !openPositionsByMode[mode].isNullOrEmpty() ||
            !pendingEntriesByMode[mode].isNullOrEmpty() ||
            !pendingLifecycleOrdersByMode[mode].isNullOrEmpty()

    fun hasAnyMonitoringWork(): Boolean =
        hasMonitoringWorkForMode(ExecutionMode.SHADOW) ||
            hasMonitoringWorkForMode(ExecutionMode.LIVE)

    fun monitoredSymbolsForMode(mode: ExecutionMode): Set<String> {
        if (!hasMonitoringWorkForMode(mode)) return emptySet()
        return buildSet {
            if (isArmedForMode(mode)) {
                addAll(activeProfileSymbols)
            }
            openPositionsByMode[mode].orEmpty().forEach { snap ->
                snap.position.symbol.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() }?.let(::add)
            }
            pendingEntriesByMode[mode].orEmpty().forEach { entry ->
                entry.symbol.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() }?.let(::add)
            }
            pendingLifecycleOrdersByMode[mode].orEmpty().forEach { pending ->
                pending.symbol.trim().uppercase(Locale.US).takeIf { it.isNotEmpty() }?.let(::add)
            }
        }
    }

    fun armedCountForMode(mode: ExecutionMode): Int = if (isArmedForMode(mode)) 1 else 0
}

/**
 * 24/5 background coordinator for the 3-Layer Institutional Short-DTE Options Engine.
 *
 * Intentionally has zero dependency on `SentinelRuntimeCoordinator` to preserve an acyclic Hilt
 * graph (`SentinelRuntimeCoordinator` injects `ShortDteSentinelCoordinator`).
 */
@Singleton
class ShortDteSentinelCoordinator(
    private val preferences: AppPreferencesDataStore,
    private val shortDteConfigRepository: ShortDteConfigRepository,
    private val marketDataRepository: MarketDataRepository,
    private val portfolioRepository: PortfolioRepository,
    private val orderRepository: OrderRepository,
    private val sentinelRepository: SentinelRepository,
    private val credentialVault: CredentialVault,
    private val liveLeaseManager: ShortDteLiveLeaseManager,
    private val runtimeStore: ShortDteRuntimeStore,
    private val evaluator: ShortDteStrategyEvaluator,
    private val layer1Engine: ShortDteLayer1RegimeEngine,
    private val layer3Engine: ShortDteLayer3ExecutionEngine,
    private val lifecycleEngine: ShortDtePositionLifecycleEngine,
    private val orderDraftBuilder: ShortDteOrderDraftBuilder,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val computeDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val cancelConfirmTimeoutMs: Long = DEFAULT_CANCEL_CONFIRM_TIMEOUT_MS,
    private val cancelPollIntervalMs: Long = DEFAULT_CANCEL_POLL_INTERVAL_MS,
    private val exitFillTimeoutMs: Long = DEFAULT_EXIT_FILL_TIMEOUT_MS,
    private val exitFillPollIntervalMs: Long = DEFAULT_EXIT_FILL_POLL_INTERVAL_MS,
    private val quoteEvalDebounceMs: Long = DEFAULT_QUOTE_EVAL_DEBOUNCE_MS,
    private val autoStartWatchers: Boolean = true
) {
    @Inject
    constructor(
        preferences: AppPreferencesDataStore,
        shortDteConfigRepository: ShortDteConfigRepository,
        marketDataRepository: MarketDataRepository,
        portfolioRepository: PortfolioRepository,
        orderRepository: OrderRepository,
        sentinelRepository: SentinelRepository,
        credentialVault: CredentialVault,
        liveLeaseManager: ShortDteLiveLeaseManager,
        runtimeStore: ShortDteRuntimeStore,
        evaluator: ShortDteStrategyEvaluator,
        layer1Engine: ShortDteLayer1RegimeEngine,
        layer3Engine: ShortDteLayer3ExecutionEngine,
        lifecycleEngine: ShortDtePositionLifecycleEngine,
        orderDraftBuilder: ShortDteOrderDraftBuilder
    ) : this(
        preferences = preferences,
        shortDteConfigRepository = shortDteConfigRepository,
        marketDataRepository = marketDataRepository,
        portfolioRepository = portfolioRepository,
        orderRepository = orderRepository,
        sentinelRepository = sentinelRepository,
        credentialVault = credentialVault,
        liveLeaseManager = liveLeaseManager,
        runtimeStore = runtimeStore,
        evaluator = evaluator,
        layer1Engine = layer1Engine,
        layer3Engine = layer3Engine,
        lifecycleEngine = lifecycleEngine,
        orderDraftBuilder = orderDraftBuilder,
        ioDispatcher = Dispatchers.IO,
        computeDispatcher = Dispatchers.Default,
        nowEpochMsProvider = System::currentTimeMillis,
        cancelConfirmTimeoutMs = DEFAULT_CANCEL_CONFIRM_TIMEOUT_MS,
        cancelPollIntervalMs = DEFAULT_CANCEL_POLL_INTERVAL_MS,
        exitFillTimeoutMs = DEFAULT_EXIT_FILL_TIMEOUT_MS,
        exitFillPollIntervalMs = DEFAULT_EXIT_FILL_POLL_INTERVAL_MS,
        quoteEvalDebounceMs = DEFAULT_QUOTE_EVAL_DEBOUNCE_MS,
        autoStartWatchers = true
    )

    private val stateLock = Any()
    private val loadMutex = Mutex()
    private val persistMutex = Mutex()
    private val pollingLock = Any()
    private val quoteEvalLock = Any()
    private val symbolMutexes = ConcurrentHashMap<String, Mutex>()
    private val lastProcessedBarEpochByKey = ConcurrentHashMap<Pair<ExecutionMode, String>, Long>()
    private val setupStateMachinesByKey =
        ConcurrentHashMap<Triple<ExecutionMode, String, String>, ShortDteSetupStateMachine>()
    private val quoteTriggerJobs = ConcurrentHashMap<String, Job>()
    private val quotePendingRerun = ConcurrentHashMap<String, Boolean>()
    private val lastQuoteEvalEpochMsBySymbol = ConcurrentHashMap<String, Long>()

    private var loadedFromDisk = false
    private var shadowArmedExplicitlySet = false
    private var dailyAtmIvDirty = false
    private var dailyAtmIvBySymbol: Map<String, List<PersistedDailyAtmIvPoint>> = emptyMap()
    private val dirtyPositionModes = mutableSetOf<ExecutionMode>()
    private val dirtyRiskModes = mutableSetOf<ExecutionMode>()
    private val dirtyLifecycleOrderModes = mutableSetOf<ExecutionMode>()
    private val provisionalLiveRiskDateByMode = mutableMapOf<ExecutionMode, LocalDate>()

    private var watcherScope: CoroutineScope? = null
    private var persistScope: CoroutineScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private var pollingJob: Job? = null
    private var pollSleepJob: Job? = null
    private var pollingGeneration: Long = 0L
    private var pollingSignature: String? = null
    @Volatile
    private var latestMode: ExecutionMode = ExecutionMode.SHADOW

    private val _daemonState = MutableStateFlow(
        ShortDteDaemonState(
            liveLease = liveLeaseManager.activeLease.value,
            lastLeaseRevokeReason = liveLeaseManager.lastRevokeReason.value,
            activeProfileSymbols = normalizedSymbols(shortDteConfigRepository.activeProfile.value)
        )
    )
    val daemonState: StateFlow<ShortDteDaemonState> = _daemonState.asStateFlow()

    private val _activeExecutionCount = MutableStateFlow(0)
    val activeExecutionCount: StateFlow<Int> = _activeExecutionCount.asStateFlow()

    init {
        if (autoStartWatchers) {
            startWatchers()
        }
    }

    private fun startWatchers() {
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        watcherScope = scope
        persistScope = scope

        scope.launch {
            runCatching { ensureLoadedFromDisk() }
                .onFailure { if (it is CancellationException) throw it }
        }

        scope.launch {
            var previousMode: ExecutionMode? = null
            preferences.executionMode.collect { mode ->
                latestMode = mode
                if (previousMode != null && previousMode != mode) {
                    clearCachedDraftsOnModeFlip()
                }
                if (mode != ExecutionMode.LIVE) {
                    if (liveLeaseManager.activeLease.value != null) {
                        revokeLiveLease("Execution mode switched away from LIVE to ${mode.name}.")
                    }
                    setupStateMachinesByKey.keys.removeAll { it.first == ExecutionMode.LIVE }
                }
                previousMode = mode
            }
        }

        scope.launch {
            shortDteConfigRepository.activeProfile.collect { profile ->
                val syms = normalizedSymbols(profile)
                _daemonState.update { it.copy(activeProfileSymbols = syms) }
                val lease = liveLeaseManager.activeLease.value ?: return@collect
                val currentSha = runCatching { liveLeaseManager.computeConfigSha256(profile.config) }.getOrNull()
                if (profile.id != lease.profileId ||
                    currentSha == null ||
                    !constantTimeEqualsUtf8(currentSha, lease.configSha256)
                ) {
                    revokeLiveLease("Active Short-DTE profile or config changed.")
                }
            }
        }

        scope.launch {
            credentialVault.authSnapshotFlow.collect { snapshot ->
                val lease = liveLeaseManager.activeLease.value ?: return@collect
                val normalizedHash = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
                    snapshot.primaryAccountHash
                )
                val shouldRevoke = snapshot.vaultCorruptionDetected ||
                    (!snapshot.hasAccessToken && !snapshot.hasRefreshToken && !snapshot.vaultUnavailableTransient) ||
                    normalizedHash == null ||
                    !constantTimeEqualsUtf8(normalizedHash, lease.accountHash)
                if (shouldRevoke) {
                    val reason = when {
                        snapshot.vaultCorruptionDetected -> "Credential vault corruption detected."
                        !snapshot.hasAccessToken && !snapshot.hasRefreshToken && !snapshot.vaultUnavailableTransient ->
                            "Schwab OAuth tokens cleared or invalidated."
                        else -> "Schwab live account hash changed or unavailable."
                    }
                    revokeLiveLease(reason)
                }
            }
        }

        scope.launch {
            combine(
                liveLeaseManager.activeLease,
                liveLeaseManager.lastRevokeReason
            ) { lease, reason ->
                lease to reason
            }.collect { (lease, reason) ->
                _daemonState.update {
                    it.copy(
                        liveLease = lease,
                        lastLeaseRevokeReason = reason
                    )
                }
            }
        }
    }

    internal fun stopWatchers() {
        stopPolling()
        synchronized(quoteEvalLock) {
            quotePendingRerun.clear()
            quoteTriggerJobs.values.forEach { it.cancel() }
            quoteTriggerJobs.clear()
        }
        watcherScope?.cancel()
        watcherScope = null
    }

    internal suspend fun ensureLoadedFromDisk() {
        loadMutex.withLock {
            if (loadedFromDisk) return
            val payload = runtimeStore.load()
            val config = shortDteConfigRepository.activeProfile.value.config
            val loadedShadowPositions = payload.shadowOpenPositions.mapNotNull { it.toDomainOrNull() }
                .map { ShortDtePositionEvalSnapshot(position = it) }
            val loadedLivePositions = payload.liveOpenPositions.mapNotNull { it.toDomainOrNull() }
                .map { ShortDtePositionEvalSnapshot(position = it) }
            val loadedShadowPendingLifecycle = payload.shadowPendingLifecycleOrders.mapNotNull { it.toValidOrNull() }
            val loadedLivePendingLifecycle = payload.livePendingLifecycleOrders.mapNotNull { it.toValidOrNull() }
            val loadedShadowRisk = payload.shadowRisk?.toDomainPairOrNull(config.risk)?.let { (d, t) ->
                ShortDteSessionRiskSnapshot(
                    sessionDate = d,
                    startOfDayEquity = t.startOfDayEquity,
                    consecutiveFullStops = t.consecutiveFullStops,
                    callFullStopsToday = t.callFullStopsToday,
                    dailyRealizedPnlUsd = t.dailyRealizedPnlUsd
                )
            }
            val loadedLiveRisk = payload.liveRisk?.toDomainPairOrNull(config.risk)?.let { (d, t) ->
                ShortDteSessionRiskSnapshot(
                    sessionDate = d,
                    startOfDayEquity = t.startOfDayEquity,
                    consecutiveFullStops = t.consecutiveFullStops,
                    callFullStopsToday = t.callFullStopsToday,
                    dailyRealizedPnlUsd = t.dailyRealizedPnlUsd
                )
            }
            val loadedDailyIv = ShortDteDailyAtmIvHistorySanitizer.sanitize(payload.dailyAtmIvBySymbol)
            synchronized(stateLock) {
                loadedFromDisk = true
                dailyAtmIvBySymbol = if (!dailyAtmIvDirty) {
                    loadedDailyIv
                } else {
                    val merged = loadedDailyIv.toMutableMap()
                    dailyAtmIvBySymbol.forEach { (sym, pts) ->
                        merged[sym] = merged[sym].orEmpty() + pts
                    }
                    ShortDteDailyAtmIvHistorySanitizer.sanitize(merged)
                }
                _daemonState.update { current ->
                    val nextPositions = current.openPositionsByMode.toMutableMap()
                    if (ExecutionMode.SHADOW !in dirtyPositionModes && loadedShadowPositions.isNotEmpty()) {
                        nextPositions[ExecutionMode.SHADOW] = loadedShadowPositions
                    }
                    if (ExecutionMode.LIVE !in dirtyPositionModes && loadedLivePositions.isNotEmpty()) {
                        nextPositions[ExecutionMode.LIVE] = loadedLivePositions
                    }
                    val nextPendingLifecycle = current.pendingLifecycleOrdersByMode.toMutableMap()
                    if (ExecutionMode.SHADOW !in dirtyLifecycleOrderModes && loadedShadowPendingLifecycle.isNotEmpty()) {
                        nextPendingLifecycle[ExecutionMode.SHADOW] = loadedShadowPendingLifecycle
                    }
                    if (ExecutionMode.LIVE !in dirtyLifecycleOrderModes && loadedLivePendingLifecycle.isNotEmpty()) {
                        nextPendingLifecycle[ExecutionMode.LIVE] = loadedLivePendingLifecycle
                    }
                    val nextRisks = current.sessionRiskByMode.toMutableMap()
                    if (ExecutionMode.SHADOW !in dirtyRiskModes && loadedShadowRisk != null) {
                        nextRisks[ExecutionMode.SHADOW] = loadedShadowRisk
                    }
                    if (ExecutionMode.LIVE !in dirtyRiskModes && loadedLiveRisk != null) {
                        nextRisks[ExecutionMode.LIVE] = loadedLiveRisk
                        if (loadedLiveRisk.startOfDayEquity <= PROVISIONAL_UNKNOWN_LIVE_NLV_USD) {
                            provisionalLiveRiskDateByMode[ExecutionMode.LIVE] = loadedLiveRisk.sessionDate
                        }
                    }
                    val nextShadowArmed = if (shadowArmedExplicitlySet) {
                        current.shadowArmed
                    } else {
                        payload.shadowArmed
                    }
                    current.copy(
                        shadowArmed = nextShadowArmed,
                        openPositionsByMode = nextPositions,
                        pendingLifecycleOrdersByMode = nextPendingLifecycle,
                        sessionRiskByMode = nextRisks,
                        // Never arm LIVE from disk — liveLease comes strictly from RAM lease manager
                        liveLease = liveLeaseManager.activeLease.value
                    )
                }
            }
        }
    }

    suspend fun armShadow(): Result<Unit> = runCatching {
        ensureLoadedFromDisk()
        synchronized(stateLock) {
            shadowArmedExplicitlySet = true
            _daemonState.update {
                it.copy(
                    shadowArmed = true,
                    lastErrorByMode = it.lastErrorByMode - ExecutionMode.SHADOW
                )
            }
        }
        persistRuntimeStateNow()
        recordAuditBestEffort(
            category = "SENTINEL_SHORT_DTE_ARMED",
            severity = "INFO",
            symbol = null,
            mode = ExecutionMode.SHADOW,
            message = "Armed Short-DTE 24/5 SHADOW paper auto-execution."
        )
    }.onFailure { if (it is CancellationException) throw it }

    suspend fun armLiveWithLease(expectedLeaseId: String): Result<ShortDteLiveExecutionLease> {
        ensureLoadedFromDisk()
        val mode = try {
            preferences.executionMode.first()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            return Result.failure(IllegalStateException("Unable to verify execution mode."))
        }
        if (mode != ExecutionMode.LIVE) {
            liveLeaseManager.revokeLease("Execution mode is not LIVE.")
            return Result.failure(
                IllegalStateException("Cannot arm LIVE Short-DTE auto-execution in ${mode.name} mode.")
            )
        }
        val currentProfile = shortDteConfigRepository.activeProfile.value
        val verifyResult = liveLeaseManager.verifyActiveLease(
            expectedAccountHash = credentialVault.getPrimaryAccountHash(),
            currentProfile = currentProfile,
            nowEpochMs = nowEpochMsProvider()
        )
        val lease = verifyResult.getOrElse { err ->
            syncLeaseIntoState()
            return Result.failure(err)
        }
        if (!constantTimeEqualsUtf8(lease.leaseId, expectedLeaseId)) {
            revokeLiveLease("Live lease ID mismatch during arming.")
            return Result.failure(IllegalStateException("Live lease ID mismatch; please re-authenticate."))
        }
        if (currentProfile.config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV) {
            val liveNlv = runCatching {
                portfolioRepository.observeAccountSummary(ExecutionMode.LIVE).first()?.netLiquidationValue?.toDouble()
            }.getOrNull()
            if (liveNlv == null || !liveNlv.isFinite() || liveNlv <= 0.0) {
                revokeLiveLease("LIVE_BROKERAGE_NLV requires positive brokerage NLV.")
                return Result.failure(
                    IllegalStateException("Cannot arm LIVE Short-DTE lease: LIVE_BROKERAGE_NLV requires positive brokerage NLV.")
                )
            }
        }
        syncLeaseIntoState()
        _daemonState.update { it.copy(lastErrorByMode = it.lastErrorByMode - ExecutionMode.LIVE) }
        recordAuditBestEffort(
            category = "SENTINEL_SHORT_DTE_LIVE_LEASED",
            severity = "WARNING",
            symbol = null,
            mode = ExecutionMode.LIVE,
            message = "Authorized RAM-only Short-DTE LIVE execution lease for profile '${lease.profileId}' until 16:15:00 ET."
        )
        return Result.success(lease)
    }

    suspend fun disarmMode(mode: ExecutionMode, reason: String) {
        ensureLoadedFromDisk()
        when (mode) {
            ExecutionMode.SHADOW -> {
                val wasArmed = synchronized(stateLock) {
                    val prev = _daemonState.value.shadowArmed
                    shadowArmedExplicitlySet = true
                    _daemonState.update { it.copy(shadowArmed = false) }
                    prev
                }
                persistRuntimeStateNow()
                if (wasArmed) {
                    recordAuditBestEffort(
                        category = "SENTINEL_SHORT_DTE_DISARMED",
                        severity = "INFO",
                        symbol = null,
                        mode = ExecutionMode.SHADOW,
                        message = reason.ifBlank { "Short-DTE SHADOW auto-execution disarmed." }
                    )
                }
            }

            ExecutionMode.LIVE -> {
                val hadLease = revokeLiveLease(reason)
                if (hadLease) {
                    recordAuditBestEffort(
                        category = "SENTINEL_SHORT_DTE_DISARMED",
                        severity = "WARNING",
                        symbol = null,
                        mode = ExecutionMode.LIVE,
                        message = reason.ifBlank { "Short-DTE LIVE execution lease revoked." }
                    )
                }
            }
        }
    }

    fun revokeLiveLease(reason: String): Boolean {
        val revoked = liveLeaseManager.revokeLease(reason)
        syncLeaseIntoState()
        return revoked
    }

    fun clearCachedDraftsOnModeFlip() {
        synchronized(stateLock) {
            _daemonState.update { current ->
                val clearedPositions = current.openPositionsByMode.mapValues { (_, list) ->
                    list.map { snap ->
                        ShortDtePositionEvalSnapshot(position = snap.position.copy())
                    }
                }
                current.copy(openPositionsByMode = clearedPositions)
            }
        }
    }

    fun trackManualOpenPosition(mode: ExecutionMode, position: OpenShortDtePosition) {
        synchronized(stateLock) {
            dirtyPositionModes.add(mode)
            _daemonState.update { current ->
                val existing = current.openPositionsByMode[mode].orEmpty()
                val updated = existing.filterNot { it.position.tradeId == position.tradeId } +
                    ShortDtePositionEvalSnapshot(position = position.copy())
                current.copy(
                    openPositionsByMode = current.openPositionsByMode + (mode to updated)
                )
            }
        }
        persistRuntimeStateAsync()
    }

    fun updateEvaluatedPositionsForMode(
        mode: ExecutionMode,
        symbol: String,
        executionSymbol: String,
        spotPrice: Double,
        asOfEpochSeconds: Long,
        chain: ParsedOptionChain,
        calendarGate: CalendarGateState,
        config: InstitutionalShortDteConfig
    ) {
        var positionMutated = false
        synchronized(stateLock) {
            val existing = _daemonState.value.openPositionsByMode[mode].orEmpty()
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
                    is5mBarClose = false,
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
                if (posCopy != pos) {
                    positionMutated = true
                }
                ShortDtePositionEvalSnapshot(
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
            dirtyPositionModes.add(mode)
            _daemonState.update { current ->
                current.copy(
                    openPositionsByMode = current.openPositionsByMode + (mode to updated)
                )
            }
        }
        if (positionMutated) {
            persistRuntimeStateAsync()
        }
    }

    fun recordManualScaleOutFill(
        mode: ExecutionMode,
        tradeId: String,
        filledContracts: Int?,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        startOfDayEquityOverride: Double? = null
    ): Result<Int> {
        var shouldRevokeLive = false
        val result = runCatching {
            synchronized(stateLock) {
                val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
                val idx = currentList.indexOfFirst { it.position.tradeId == tradeId }
                require(idx >= 0) { "Tracked position '$tradeId' not found in $mode mode." }
                val item = currentList[idx]
                val action = item.scaleAction
                    ?: error("No active scale-out action for $tradeId.")
                val posCopy = item.position.copy()
                val qty = filledContracts ?: action.contractsToClose
                lifecycleEngine.applyScaleOutFill(posCopy, action, qty)
                if (qty > 0) {
                    val fallbackExitPx = defaultExitFallbackPrice(posCopy)
                    val exitPx = item.latestBid ?: item.latestMarkMid ?: fallbackExitPx
                    val realized = computeRealizedPnlUsd(
                        exitPx = exitPx,
                        lockedShortCreditPerShare = posCopy.lockedShortCreditPerShare,
                        entryFillPrice = posCopy.entryFillPrice,
                        contracts = qty,
                        contractMultiplier = config.risk.contractMultiplier,
                        commissionPerContract = config.risk.commissionPerContract,
                        legsCount = legsCountForPosition(posCopy)
                    )
                    val tracker = getOrCreateRiskTrackerLocked(mode, etDate, startOfDayEquityOverride, config)
                    tracker.recordTradeClose(posCopy.direction, realized, isFullStop = false)
                    storeRiskTrackerLocked(mode, etDate, tracker)
                    if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                        shouldRevokeLive = true
                    }
                }
                val nextList = currentList.toMutableList()
                if (posCopy.remainingContracts <= 0) {
                    nextList.removeAt(idx)
                } else {
                    nextList[idx] = item.copy(
                        position = posCopy,
                        scaleAction = null,
                        scaleOutDraft = null
                    )
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to nextList)
                    )
                }
                qty
            }
        }
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        if (result.isSuccess) {
            persistRuntimeStateAsync()
        }
        return result
    }

    fun recordManualRunnerLockFill(
        mode: ExecutionMode,
        tradeId: String,
        fillPrice: Double?
    ): Result<Double> {
        val result = runCatching {
            synchronized(stateLock) {
                val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
                val idx = currentList.indexOfFirst { it.position.tradeId == tradeId }
                require(idx >= 0) { "Tracked position '$tradeId' not found in $mode mode." }
                val item = currentList[idx]
                val lock = item.runnerLockOrder
                    ?: error("No active runner-lock order for $tradeId.")
                val posCopy = item.position.copy()
                val px = fillPrice ?: lock.shortLegBid
                lifecycleEngine.applyRunnerLockFill(posCopy, lock, px)
                val nextList = currentList.toMutableList()
                nextList[idx] = item.copy(
                    position = posCopy,
                    runnerLockOrder = null,
                    runnerLockDraft = null
                )
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to nextList)
                    )
                }
                px
            }
        }
        if (result.isSuccess) {
            persistRuntimeStateAsync()
        }
        return result
    }

    fun closeManualPosition(
        mode: ExecutionMode,
        tradeId: String,
        exitPricePerShare: Double?,
        isFullStop: Boolean,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        startOfDayEquityOverride: Double? = null
    ): Result<Double> {
        var shouldRevokeLive = false
        val result = runCatching {
            synchronized(stateLock) {
                val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
                val item = currentList.firstOrNull { it.position.tradeId == tradeId }
                    ?: error("Tracked position '$tradeId' not found in $mode mode.")
                val pos = item.position
                val fallbackExitPx = defaultExitFallbackPrice(pos)
                val exitPx = exitPricePerShare?.takeIf { it.isFinite() && it >= 0.0 }
                    ?: item.stopDecision
                        ?.takeIf { it.triggered && it.exitLimitPrice.isFinite() && it.exitLimitPrice > 0.0 }
                        ?.exitLimitPrice
                    ?: item.latestBid
                    ?: item.latestMarkMid
                    ?: fallbackExitPx
                val realized = computeRealizedPnlUsd(
                    exitPx = exitPx,
                    lockedShortCreditPerShare = pos.lockedShortCreditPerShare,
                    entryFillPrice = pos.entryFillPrice,
                    contracts = pos.remainingContracts,
                    contractMultiplier = config.risk.contractMultiplier,
                    commissionPerContract = config.risk.commissionPerContract,
                    legsCount = legsCountForPosition(pos)
                )
                val tracker = getOrCreateRiskTrackerLocked(mode, etDate, startOfDayEquityOverride, config)
                tracker.recordTradeClose(pos.direction, realized, isFullStop = isFullStop)
                storeRiskTrackerLocked(mode, etDate, tracker)
                if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                    shouldRevokeLive = true
                }
                val updated = currentList.filterNot { it.position.tradeId == tradeId }
                dirtyPositionModes.add(mode)
                dirtyLifecycleOrderModes.add(mode)
                _daemonState.update { current ->
                    val nextEscalations = current.pendingEscalationsByMode[mode].orEmpty()
                        .filterNot { it.tradeId == tradeId }
                    val nextPendingLifecycle = current.pendingLifecycleOrdersByMode[mode].orEmpty()
                        .filterNot { it.tradeId == tradeId }
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to updated),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations),
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPendingLifecycle)
                    )
                }
                realized
            }
        }
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        if (result.isSuccess) {
            persistRuntimeStateAsync()
        }
        return result
    }

    fun resetSessionRisk(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        startOfDayEquityOverride: Double? = null
    ): Result<Double> {
        val equity = synchronized(stateLock) {
            val cleanOverride = startOfDayEquityOverride?.takeIf { it.isFinite() && it > 0.0 }
            val isLiveNlvMode = mode == ExecutionMode.LIVE &&
                config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV
            if (isLiveNlvMode && cleanOverride == null) {
                return Result.failure(
                    IllegalStateException(
                        "LIVE session risk reset blocked: LIVE_BROKERAGE_NLV requires positive brokerage NLV."
                    )
                )
            }
            val resolved = cleanOverride ?: defaultSizingEquityForMode(config)
            provisionalLiveRiskDateByMode.remove(mode)
            val fresh = ShortDteSessionRiskTracker(
                startOfDayEquity = resolved,
                config = config.risk
            )
            storeRiskTrackerLocked(mode, etDate, fresh)
            resolved
        }
        persistRuntimeStateAsync()
        return Result.success(equity)
    }

    fun getStoredDailyAtmIvBySymbol(): Map<String, List<PersistedDailyAtmIvPoint>> =
        synchronized(stateLock) { dailyAtmIvBySymbol }

    fun recordDailyAtmIvIfLive(
        symbol: String,
        etDate: LocalDate,
        atmIv: Double?,
        origin: MarketDataOrigin
    ): Boolean {
        if (origin != MarketDataOrigin.LIVE || atmIv == null) return false
        val mutated = synchronized(stateLock) {
            val (next, changed) = ShortDteDailyAtmIvHistorySanitizer.recordOncePerDay(
                current = dailyAtmIvBySymbol,
                symbol = symbol,
                date = etDate,
                atmIv = atmIv
            )
            if (changed) {
                dailyAtmIvBySymbol = next
                dailyAtmIvDirty = true
            }
            changed
        }
        if (mutated) {
            persistRuntimeStateAsync()
        }
        return mutated
    }

    fun dismissEscalation(mode: ExecutionMode, escalationId: String) {
        synchronized(stateLock) {
            _daemonState.update { current ->
                val list = current.pendingEscalationsByMode[mode].orEmpty()
                val next = list.filterNot { it.escalationId == escalationId }
                current.copy(
                    pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to next)
                )
            }
        }
    }

    fun getOrCreateRiskSnapshot(
        mode: ExecutionMode,
        etDate: LocalDate,
        equity: Double,
        config: InstitutionalShortDteConfig
    ): ShortDteSessionRiskSnapshot = synchronized(stateLock) {
        val existing = _daemonState.value.sessionRiskByMode[mode]
        val isLiveNlvMode = mode == ExecutionMode.LIVE &&
            config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV
        if (existing != null && existing.sessionDate == etDate) {
            if (isLiveNlvMode &&
                equity.isFinite() && equity > 0.0 &&
                (provisionalLiveRiskDateByMode[mode] == etDate || existing.startOfDayEquity <= PROVISIONAL_UNKNOWN_LIVE_NLV_USD)
            ) {
                provisionalLiveRiskDateByMode.remove(mode)
                val reconciled = existing.copy(startOfDayEquity = equity)
                dirtyRiskModes.add(mode)
                _daemonState.update { current ->
                    current.copy(sessionRiskByMode = current.sessionRiskByMode + (mode to reconciled))
                }
                reconciled
            } else {
                existing
            }
        } else {
            provisionalLiveRiskDateByMode.remove(mode)
            val fresh = ShortDteSessionRiskSnapshot(
                sessionDate = etDate,
                startOfDayEquity = equity
            )
            dirtyRiskModes.add(mode)
            _daemonState.update { current ->
                current.copy(
                    sessionRiskByMode = current.sessionRiskByMode + (mode to fresh)
                )
            }
            fresh
        }
    }

    fun syncPollingLoop(
        scope: CoroutineScope,
        activeMode: ExecutionMode,
        platformAdapter: SentinelPlatformAdapter,
        isShuttingDown: () -> Boolean = { false }
    ) {
        val state = _daemonState.value
        if (!state.hasMonitoringWorkForMode(activeMode) || isShuttingDown()) {
            stopPolling()
            return
        }
        val symbols = state.monitoredSymbolsForMode(activeMode).sorted().joinToString(",")
        val signature = "${activeMode.name}:${state.isArmedForMode(activeMode)}:$symbols"
        synchronized(pollingLock) {
            if (pollingJob?.isActive == true && pollingSignature == signature) {
                return
            }
            val prevJob = pollingJob
            val myGeneration = ++pollingGeneration
            pollingSignature = signature
            pollSleepJob?.cancel()
            pollSleepJob = null
            pollingJob = scope.launch {
                // Drain any in-flight poll cycle cooperatively instead of canceling active executions
                prevJob?.join()
                while (isActive && !isShuttingDown() && isCurrentPollingGeneration(myGeneration)) {
                    try {
                        ensureLoadedFromDisk()
                        val nowMs = nowEpochMsProvider()
                        enforceSessionCutoffIfNeeded(nowMs)
                        if (!_daemonState.value.hasMonitoringWorkForMode(activeMode)) break
                        evaluateAllMonitoredSymbolsOnce(
                            activeMode = activeMode,
                            platformAdapter = platformAdapter,
                            triggerClosedBarEntry = true,
                            shouldContinue = { isCurrentPollingGeneration(myGeneration) && !isShuttingDown() }
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        updateLastError(activeMode, t.message ?: "Short-DTE daemon poll error.")
                    }
                    if (!isActive || isShuttingDown() || !isCurrentPollingGeneration(myGeneration)) break
                    val hasActivePosOrPending = _daemonState.value.let {
                        !it.openPositionsByMode[activeMode].isNullOrEmpty() ||
                            !it.pendingEntriesByMode[activeMode].isNullOrEmpty() ||
                            !it.pendingLifecycleOrdersByMode[activeMode].isNullOrEmpty()
                    }
                    val delayMs = computeNextPollDelayMs(
                        nowEpochMs = nowEpochMsProvider(),
                        hasActivePositionOrPending = hasActivePosOrPending
                    )
                    val sleepJob = synchronized(pollingLock) {
                        if (!isCurrentPollingGeneration(myGeneration) || isShuttingDown()) {
                            null
                        } else {
                            scope.launch { delay(delayMs) }.also { pollSleepJob = it }
                        }
                    } ?: break
                    sleepJob.join()
                }
            }
        }
    }

    private fun isCurrentPollingGeneration(generation: Long): Boolean =
        synchronized(pollingLock) { pollingGeneration == generation }

    fun stopPolling() {
        synchronized(pollingLock) {
            pollingGeneration++
            pollingSignature = null
            pollSleepJob?.cancel()
            pollSleepJob = null
        }
    }

    fun onIncomingEquityQuote(
        quote: LiveEquityQuote,
        scope: CoroutineScope,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val spot = quote.midPrice ?: quote.lastPrice ?: return
        if (!spot.isFinite() || spot <= 0.0) return
        val cleanSym = quote.symbol.trim().uppercase(Locale.US)
        if (cleanSym.isEmpty()) return

        val mode = latestMode
        val nowMs = quote.receivedAtEpochMs.takeIf { it > 0L } ?: nowEpochMsProvider()
        val config = shortDteConfigRepository.activeProfile.value.config

        var shouldTriggerImmediateAntiChase = false
        var shouldTriggerDebouncedRunnerEval = false

        synchronized(stateLock) {
            val entries = _daemonState.value.pendingEntriesByMode[mode].orEmpty()
            if (entries.any { it.symbol.equals(cleanSym, ignoreCase = true) }) {
                val updatedEntries = entries.map { entry ->
                    if (!entry.symbol.equals(cleanSym, ignoreCase = true)) {
                        entry
                    } else {
                        val nextMin = min(entry.minObservedSpot, spot)
                        val nextMax = max(entry.maxObservedSpot, spot)
                        val elapsedSec = max(0.0, (nowMs - entry.submittedAtEpochMs) / 1_000.0)
                        val antiChase = layer3Engine.checkAntiChaseCancel(
                            signalClose = entry.signalClose,
                            bar1mHigh = nextMax,
                            bar1mLow = nextMin,
                            elapsedSeconds = elapsedSec,
                            config = config.risk
                        )
                        if (antiChase.shouldCancel) {
                            shouldTriggerImmediateAntiChase = true
                        }
                        entry.copy(minObservedSpot = nextMin, maxObservedSpot = nextMax)
                    }
                }
                _daemonState.update { current ->
                    current.copy(
                        pendingEntriesByMode = current.pendingEntriesByMode + (mode to updatedEntries)
                    )
                }
            }

            val openPositions = _daemonState.value.openPositionsByMode[mode].orEmpty()
            for (item in openPositions) {
                val pos = item.position
                if (!pos.symbol.equals(cleanSym, ignoreCase = true)) continue
                val crossedInvalidation = if (pos.direction == TradeDirection.PUT) {
                    spot > pos.chartInvalidationLevel
                } else {
                    spot < pos.chartInvalidationLevel
                }
                val crossedT1 = if (pos.direction == TradeDirection.PUT) {
                    !pos.t1Done && spot <= pos.t1Price
                } else {
                    !pos.t1Done && spot >= pos.t1Price
                }
                val crossedT2 = if (pos.direction == TradeDirection.PUT) {
                    pos.t1Done && !pos.t2Done && spot <= pos.t2Price
                } else {
                    pos.t1Done && !pos.t2Done && spot >= pos.t2Price
                }
                if (crossedInvalidation || crossedT1 || crossedT2) {
                    shouldTriggerDebouncedRunnerEval = true
                    break
                }
            }
        }

        if (shouldTriggerImmediateAntiChase) {
            scheduleQuoteEval(
                key = "${mode.name}:$cleanSym",
                scope = scope
            ) {
                evaluateSymbolOnce(
                    symbol = cleanSym,
                    mode = mode,
                    platformAdapter = platformAdapter,
                    triggerClosedBarEntry = false
                )
            }
        } else if (shouldTriggerDebouncedRunnerEval) {
            val key = "${mode.name}:$cleanSym"
            val isActiveNow = synchronized(quoteEvalLock) { quoteTriggerJobs[key]?.isActive == true }
            if (isActiveNow) {
                synchronized(quoteEvalLock) { quotePendingRerun[key] = true }
            } else {
                val lastEval = lastQuoteEvalEpochMsBySymbol[key] ?: 0L
                if ((nowMs - lastEval) >= quoteEvalDebounceMs) {
                    lastQuoteEvalEpochMsBySymbol[key] = nowMs
                    scheduleQuoteEval(
                        key = key,
                        scope = scope
                    ) {
                        evaluateSymbolOnce(
                            symbol = cleanSym,
                            mode = mode,
                            platformAdapter = platformAdapter,
                            triggerClosedBarEntry = false
                        )
                    }
                }
            }
        }
    }

    suspend fun evaluateAllMonitoredSymbolsOnce(
        activeMode: ExecutionMode,
        platformAdapter: SentinelPlatformAdapter,
        triggerClosedBarEntry: Boolean = true,
        shouldContinue: () -> Boolean = { true }
    ) {
        ensureLoadedFromDisk()
        enforceSessionCutoffIfNeeded(nowEpochMsProvider())
        val symbols = _daemonState.value.monitoredSymbolsForMode(activeMode)
        if (symbols.isEmpty()) return
        for (sym in symbols) {
            if (!shouldContinue()) return
            evaluateSymbolOnce(
                symbol = sym,
                mode = activeMode,
                platformAdapter = platformAdapter,
                triggerClosedBarEntry = triggerClosedBarEntry
            )
        }
    }

    suspend fun evaluateSymbolOnce(
        symbol: String,
        mode: ExecutionMode,
        platformAdapter: SentinelPlatformAdapter,
        triggerClosedBarEntry: Boolean = true
    ) {
        ensureLoadedFromDisk()
        val cleanSym = symbol.trim().uppercase(Locale.US)
        if (cleanSym.isEmpty()) return
        val mutex = symbolMutexes.getOrPut("${mode.name}:$cleanSym") { Mutex() }
        mutex.withLock {
            _activeExecutionCount.update { it + 1 }
            try {
                evaluateSymbolLocked(cleanSym, mode, platformAdapter, triggerClosedBarEntry)
            } finally {
                _activeExecutionCount.update { (it - 1).coerceAtLeast(0) }
            }
        }
    }

    private suspend fun evaluateSymbolLocked(
        cleanSym: String,
        mode: ExecutionMode,
        platformAdapter: SentinelPlatformAdapter,
        triggerClosedBarEntry: Boolean
    ) {
        val nowMs = nowEpochMsProvider()
        val wallNowSec = nowMs / 1_000L
        if (mode == ExecutionMode.LIVE) {
            enforceSessionCutoffIfNeeded(nowMs)
        }

        val profile = shortDteConfigRepository.activeProfile.value
        val config = profile.config
        val accountSummary = readAccountSummaryOrNull(mode)
        val resolvedRiskEquity = resolveRiskStartEquityFromSummary(mode, config, accountSummary)
        val sizingCtxRes = resolveSizingContextFromSummary(mode, config, accountSummary)
        val chainEquity = sizingCtxRes.getOrNull()?.sizingEquityUsd
            ?: resolvedRiskEquity
            ?: defaultSizingEquityForMode(config)

        // Priority 1: Poll pending entries & enforce 90s / 0.15% anti-chase cancel
        processPendingEntriesForSymbol(cleanSym, mode, config, platformAdapter, nowMs)

        // Priority 1B: Reconcile durable pending lifecycle orders (EXIT / SCALE_OUT / RUNNER_LOCK)
        // before fetching candles/chain or allowing any automated open-position submission.
        val etDateNow = ShortDteTradingCalendar.toEtZonedDateTime(wallNowSec).toLocalDate()
        if (mode == ExecutionMode.LIVE &&
            config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV &&
            resolvedRiskEquity != null
        ) {
            reconcileProvisionalLiveRiskIfNeeded(mode, etDateNow, resolvedRiskEquity, config)
        }
        reconcilePendingLifecycleOrdersForSymbol(
            cleanSym = cleanSym,
            mode = mode,
            config = config,
            etDate = etDateNow,
            resolvedRiskEquity = resolvedRiskEquity,
            platformAdapter = platformAdapter
        )

        // Check whether we still have work to do on this symbol
        val hasOpenPos = _daemonState.value.openPositionsByMode[mode].orEmpty()
            .any { it.position.symbol.equals(cleanSym, ignoreCase = true) }
        val hasPendingEntry = _daemonState.value.pendingEntriesByMode[mode].orEmpty()
            .any { it.symbol.equals(cleanSym, ignoreCase = true) }
        val hasPendingLifecycle = _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
            .any { it.symbol.equals(cleanSym, ignoreCase = true) }
        val isArmed = _daemonState.value.isArmedForMode(mode)
        if (!hasOpenPos && !hasPendingLifecycle && (!isArmed || hasPendingEntry || !triggerClosedBarEntry)) {
            return
        }
        if (!hasOpenPos && hasPendingLifecycle) {
            return
        }

        val chainSymbol = resolveChainFetchSymbol(cleanSym, config, chainEquity)
        val pairedSymbol = when (cleanSym) {
            "SPY" -> "QQQ"
            "QQQ" -> "SPY"
            else -> null
        }

        // Fetch market feeds with strict LIVE origin firewall
        val primaryRes = marketDataRepository.getChartCandles(
            symbol = cleanSym,
            timeframe = ChartTimeframe.M5,
            executionMode = mode,
            forceRefresh = true
        )
        val primaryData = primaryRes.getOrNull()
        if (primaryData == null || primaryData.candles.isEmpty()) {
            updateLastError(
                mode,
                primaryRes.exceptionOrNull()?.message ?: "No 5m candles available for $cleanSym."
            )
            return
        }
        if (mode == ExecutionMode.LIVE && primaryData.origin != MarketDataOrigin.LIVE) {
            updateLastError(mode, "LIVE cycle blocked: primary 5m candles origin was ${primaryData.origin}.")
            return
        }

        val chainRes = marketDataRepository.getSingleTickerOptionChain(
            symbol = chainSymbol,
            executionMode = mode,
            forceRefresh = true
        )
        val chainData = chainRes.getOrNull()
        if (chainData == null) {
            updateLastError(
                mode,
                chainRes.exceptionOrNull()?.message ?: "Option chain unavailable for $chainSymbol."
            )
            return
        }
        if (mode == ExecutionMode.LIVE && chainData.origin != MarketDataOrigin.LIVE) {
            updateLastError(mode, "LIVE cycle blocked: option chain origin was ${chainData.origin}.")
            return
        }

        val pairedData = if (pairedSymbol != null) fetchAuxiliaryCandles(pairedSymbol, mode) else null
        if (mode == ExecutionMode.LIVE && pairedData != null && pairedData.origin != MarketDataOrigin.LIVE) {
            updateLastError(mode, "LIVE cycle blocked: paired candles origin was ${pairedData.origin}.")
            return
        }
        val vixData = fetchAuxiliaryCandles(VIX_SYMBOL, mode)
        if (mode == ExecutionMode.LIVE && vixData != null && vixData.origin != MarketDataOrigin.LIVE) {
            updateLastError(mode, "LIVE cycle blocked: VIX candles origin was ${vixData.origin}.")
            return
        }
        val tickData = fetchAuxiliaryCandles(TICK_SYMBOL, mode)
        if (mode == ExecutionMode.LIVE && tickData != null && tickData.origin != MarketDataOrigin.LIVE) {
            updateLastError(mode, "LIVE cycle blocked: TICK candles origin was ${tickData.origin}.")
            return
        }

        val asOfEpochSeconds = when {
            primaryData.candles.any { it.epochSeconds + BAR_5M_SECONDS <= wallNowSec } -> wallNowSec
            mode == ExecutionMode.LIVE -> wallNowSec
            else -> (primaryData.candles.lastOrNull()?.epochSeconds ?: wallNowSec) + BAR_5M_SECONDS
        }
        val causalBars = primaryData.candles.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
        val latestClosedBarEpoch = causalBars.lastOrNull()?.epochSeconds
        val isNewClosed5mBar = latestClosedBarEpoch != null &&
            lastProcessedBarEpochByKey[mode to cleanSym] != latestClosedBarEpoch
        val spotPrice = causalBars.lastOrNull()?.close ?: chainData.chain.underlyingPrice
        val etDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
        val calendarGate = layer1Engine.evaluateCalendarGates(asOfEpochSeconds, config)
        val live1PlusDteAtmIv = ShortDteIvRankResolver.extractLive1PlusDteAtmIv(
            chain = chainData.chain,
            spot = spotPrice,
            asOfDate = etDate
        )
        recordDailyAtmIvIfLive(cleanSym, etDate, live1PlusDteAtmIv, chainData.origin)

        // Priority 2: Open position management (stops, T1/T2 scaling, profit ratchet, runner lock)
        if (hasOpenPos) {
            manageOpenPositionsForSymbol(
                cleanSym = cleanSym,
                mode = mode,
                profile = profile,
                config = config,
                etDate = etDate,
                asOfEpochSeconds = asOfEpochSeconds,
                spotPrice = spotPrice,
                isClosed5mBar = isNewClosed5mBar,
                chain = chainData.chain,
                calendarGate = calendarGate,
                resolvedRiskEquity = resolvedRiskEquity,
                platformAdapter = platformAdapter
            )
            if (isNewClosed5mBar) {
                lastProcessedBarEpochByKey[mode to cleanSym] = latestClosedBarEpoch
            }
            updateLastSummary(
                mode,
                "$cleanSym managed @ ${fmt2(spotPrice)} (${ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalTime()})"
            )
            return
        }

        // Priority 3: New entry (strictly on closed 5m bar close, armed, no open pos/pending entry/unresolved entry lock)
        val hasUnresolvedEntryLock = _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
            .any { it.tradeId == "entry_$cleanSym" }
        if (!triggerClosedBarEntry || !isNewClosed5mBar || !isArmed || hasPendingEntry || hasUnresolvedEntryLock) {
            return
        }

        if (mode == ExecutionMode.LIVE) {
            val leaseCheck = liveLeaseManager.verifyActiveLease(
                expectedAccountHash = credentialVault.getPrimaryAccountHash(),
                currentProfile = profile,
                nowEpochMs = nowMs
            )
            if (leaseCheck.isFailure) {
                syncLeaseIntoState()
                updateLastError(mode, leaseCheck.exceptionOrNull()?.message)
                return
            }
        }

        val sizingCtx = sizingCtxRes.getOrElse { err ->
            updateLastError(mode, err.message)
            updateLastSummary(mode, "$cleanSym entry blocked: ${err.message}")
            return
        }
        val accountEquity = sizingCtx.sizingEquityUsd
        val storedIvBySymbol = getStoredDailyAtmIvBySymbol()
        val priorStoredCount = storedIvBySymbol[cleanSym].orEmpty().count { pt ->
            runCatching { LocalDate.parse(pt.dateIso).isBefore(etDate) }.getOrDefault(false)
        }
        val vxnDailyCandles = if (priorStoredCount < config.layer3.ivRankMinPeriods && cleanSym == "QQQ") {
            fetchAuxiliaryDailyCandles(VXN_SYMBOL, mode)?.candles.orEmpty()
        } else {
            emptyList()
        }
        val vixDailyCandles = if (priorStoredCount < config.layer3.ivRankMinPeriods) {
            fetchAuxiliaryDailyCandles(VIX_SYMBOL, mode)?.candles.orEmpty()
        } else {
            emptyList()
        }
        val liveVixClose = vixData?.candles
            ?.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
            ?.lastOrNull()?.close
        val ivRankInputs = ShortDteIvRankResolver.resolve(
            symbol = cleanSym,
            asOfDate = etDate,
            liveChainAtmIv = live1PlusDteAtmIv,
            storedDailyAtmIvBySymbol = storedIvBySymbol,
            vxnDailyCandles = vxnDailyCandles,
            vixDailyCandles = vixDailyCandles,
            liveVixClose = liveVixClose,
            lookbackSessions = config.layer3.ivRankLookbackSessions,
            minPeriods = config.layer3.ivRankMinPeriods
        )

        val riskSnapshot = getOrCreateRiskSnapshot(mode, etDate, accountEquity, config)
        val riskTracker = ShortDteSessionRiskTracker(
            startOfDayEquity = riskSnapshot.startOfDayEquity,
            config = config.risk,
            consecutiveFullStops = riskSnapshot.consecutiveFullStops,
            callFullStopsToday = riskSnapshot.callFullStopsToday,
            dailyRealizedPnlUsd = riskSnapshot.dailyRealizedPnlUsd
        )
        val setupSm = setupStateMachinesByKey.getOrPut(Triple(mode, profile.id, cleanSym)) {
            ShortDteSetupStateMachine(config = config.layer2)
        }
        val causalTickCandles = tickData?.candles
            ?.filter { it.epochSeconds + BAR_5M_SECONDS <= asOfEpochSeconds }
            .orEmpty()

        val evaluation = withContext(computeDispatcher) {
            evaluator.evaluateCycle(
                input = ShortDteCycleInput(
                    config = config,
                    symbol = cleanSym,
                    asOfEpochSeconds = asOfEpochSeconds,
                    accountEquity = accountEquity,
                    candles5m = primaryData.candles,
                    pairedCandles5m = pairedData?.candles.orEmpty(),
                    vixCandles5m = vixData?.candles.orEmpty(),
                    tickCandles5m = causalTickCandles,
                    priorSessionAtmIvs = ivRankInputs.priorSessionIvs,
                    ivRankComparisonValueOverride = ivRankInputs.comparisonAtmIv,
                    availableOptionBuyingPowerUsd = sizingCtx.availableOptionBuyingPowerUsd,
                    optionChain = chainData.chain,
                    openPosition = null,
                    isClosed5mBar = true
                ),
                setupStateMachine = setupSm,
                riskTracker = riskTracker
            )
        }
        lastProcessedBarEpochByKey[mode to cleanSym] = latestClosedBarEpoch

        val entryDraft = evaluation.orderDraft
        val plan = evaluation.optionPlan
        val ladder = evaluation.targetLadder
        val signal = evaluation.selectedSignal
        val sizing = evaluation.sizingDecision
        if (entryDraft == null || plan == null || ladder == null || signal == null || sizing == null || !sizing.accepted) {
            val rejectSummary = evaluation.rejectReasons.firstOrNull() ?: "No setup"
            updateLastSummary(mode, "$cleanSym 5m close: $rejectSummary")
            return
        }

        submitEntryOrder(
            mode = mode,
            profile = profile,
            cleanSym = cleanSym,
            entryDraft = entryDraft,
            plan = plan,
            ladder = ladder,
            signal = signal,
            contracts = sizing.contracts,
            asOfEpochSeconds = asOfEpochSeconds,
            platformAdapter = platformAdapter
        )
    }

    private suspend fun processPendingEntriesForSymbol(
        cleanSym: String,
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        platformAdapter: SentinelPlatformAdapter,
        nowMs: Long
    ) {
        val pendingList = _daemonState.value.pendingEntriesByMode[mode].orEmpty()
            .filter { it.symbol.equals(cleanSym, ignoreCase = true) }
        if (pendingList.isEmpty()) return

        val accountHash = resolveAccountHashForMode(mode) ?: return
        for (entry in pendingList) {
            val statusRes = orderRepository.getOrderStatus(accountHash, entry.orderId)
            val snap = statusRes.getOrNull()
            if (snap != null && (snap.isConfirmedFullyFilled || snap.isFullyFilled)) {
                val fillQty = snap.filledQuantity.takeIf { it >= 1.0 }?.roundToInt() ?: entry.contracts
                val fillPx = entry.plan.entryLimitPrice
                val pos = buildOpenPositionFromPlan(
                    symbol = entry.symbol,
                    plan = entry.plan,
                    ladder = entry.ladder,
                    signal = entry.signal,
                    contracts = fillQty,
                    fillPrice = fillPx,
                    asOfEpochSeconds = entry.asOfEpochSeconds
                )
                removePendingEntry(mode, entry.orderId)
                trackManualOpenPosition(mode, pos)
                platformAdapter.postShortDteAlertNotification(
                    title = "Short-DTE Entry Filled (${entry.symbol})",
                    body = "${mode.name}: ${fillQty}x ${pos.longOptionSymbol.trim()} @ \$${fmt2(fillPx)}",
                    isCritical = false
                )
                continue
            }

            if (snap != null && snap.normalizedStatus in TERMINAL_NON_FILL_STATUSES) {
                if (snap.filledQuantity >= 1.0) {
                    val fillQty = snap.filledQuantity.roundToInt().coerceAtMost(entry.contracts)
                    val fillPx = entry.plan.entryLimitPrice
                    val pos = buildOpenPositionFromPlan(
                        symbol = entry.symbol,
                        plan = entry.plan,
                        ladder = entry.ladder,
                        signal = entry.signal,
                        contracts = fillQty,
                        fillPrice = fillPx,
                        asOfEpochSeconds = entry.asOfEpochSeconds
                    )
                    removePendingEntry(mode, entry.orderId)
                    trackManualOpenPosition(mode, pos)
                    platformAdapter.postShortDteAlertNotification(
                        title = "Short-DTE Partial Entry Filled (${entry.symbol})",
                        body = "${mode.name}: ${fillQty}x ${pos.longOptionSymbol.trim()} @ \$${fmt2(fillPx)} (order ${snap.normalizedStatus})",
                        isCritical = false
                    )
                } else {
                    removePendingEntry(mode, entry.orderId)
                    recordAuditBestEffort(
                        category = "SENTINEL_SHORT_DTE_ENTRY_TERMINATED",
                        severity = "INFO",
                        symbol = entry.symbol,
                        mode = mode,
                        message = "Pending entry ${entry.orderId} ended with status ${snap.normalizedStatus} (0 filled)."
                    )
                    updateLastSummary(mode, "${entry.symbol} entry ${snap.normalizedStatus}")
                }
                continue
            }

            val elapsedSec = max(0.0, (nowMs - entry.submittedAtEpochMs) / 1_000.0)
            val antiChase = layer3Engine.checkAntiChaseCancel(
                signalClose = entry.signalClose,
                bar1mHigh = entry.maxObservedSpot,
                bar1mLow = entry.minObservedSpot,
                elapsedSeconds = elapsedSec,
                config = config.risk
            )
            if (antiChase.shouldCancel) {
                val cancelRes = orderRepository.cancelOrder(accountHash, entry.orderId, mode)
                val finalStatus = awaitCancelOrFillStatus(
                    accountHash = accountHash,
                    orderId = entry.orderId,
                    stopOnPartialFill = false
                )
                val isTerminalFill = finalStatus != null && (
                    finalStatus.isConfirmedFullyFilled ||
                        finalStatus.isFullyFilled ||
                        (finalStatus.normalizedStatus in TERMINAL_NON_FILL_STATUSES && finalStatus.filledQuantity >= 1.0)
                    )
                val isTerminalZeroFill = finalStatus != null && (
                    finalStatus.isCanceledWithZeroFill ||
                        (finalStatus.normalizedStatus in TERMINAL_NON_FILL_STATUSES && finalStatus.filledQuantity < 1.0)
                    )
                when {
                    isTerminalFill -> {
                        val fillQty = finalStatus!!.filledQuantity.takeIf { it >= 1.0 }?.roundToInt()
                            ?.coerceAtMost(entry.contracts)
                            ?: entry.contracts
                        val fillPx = entry.plan.entryLimitPrice
                        val pos = buildOpenPositionFromPlan(
                            symbol = entry.symbol,
                            plan = entry.plan,
                            ladder = entry.ladder,
                            signal = entry.signal,
                            contracts = fillQty,
                            fillPrice = fillPx,
                            asOfEpochSeconds = entry.asOfEpochSeconds
                        )
                        removePendingEntry(mode, entry.orderId)
                        trackManualOpenPosition(mode, pos)
                        platformAdapter.postShortDteAlertNotification(
                            title = "Short-DTE Entry Filled on Cancel Race (${entry.symbol})",
                            body = "${mode.name}: ${fillQty}x ${pos.longOptionSymbol.trim()} @ \$${fmt2(fillPx)}",
                            isCritical = false
                        )
                    }

                    isTerminalZeroFill -> {
                        removePendingEntry(mode, entry.orderId)
                        recordAuditBestEffort(
                            category = "SENTINEL_SHORT_DTE_ANTI_CHASE_CANCEL",
                            severity = "INFO",
                            symbol = entry.symbol,
                            mode = mode,
                            message = "Canceled working entry ${entry.orderId}: ${antiChase.reason}"
                        )
                        updateLastSummary(mode, "${entry.symbol} entry canceled: ${antiChase.reason}")
                    }

                    else -> {
                        val nextAttempts = incrementPendingEntryCancelAttempt(mode, entry.orderId)
                        val statusLabel = finalStatus?.normalizedStatus ?: "UNKNOWN"
                        val errSuffix = cancelRes.exceptionOrNull()?.message?.let { " (cancel error: $it)" }.orEmpty()
                        val severity = if (cancelRes.isFailure || finalStatus?.hasAnyFill == true || nextAttempts >= 2) {
                            "CRITICAL"
                        } else {
                            "WARNING"
                        }
                        val msg = "Anti-chase cancel unconfirmed for ${entry.orderId} (attempt $nextAttempts, status=$statusLabel, filled=${finalStatus?.filledQuantity ?: 0.0})$errSuffix — retaining pending entry."
                        recordAuditBestEffort(
                            category = "SENTINEL_SHORT_DTE_ANTI_CHASE_UNCONFIRMED",
                            severity = severity,
                            symbol = entry.symbol,
                            mode = mode,
                            message = msg
                        )
                        if (severity == "CRITICAL") {
                            platformAdapter.postShortDteAlertNotification(
                                title = "Short-DTE Cancel Unconfirmed (${entry.symbol})",
                                body = msg,
                                isCritical = true
                            )
                        }
                        updateLastSummary(mode, "${entry.symbol} anti-chase cancel unconfirmed ($statusLabel, attempt $nextAttempts)")
                    }
                }
            }
        }
    }

    private suspend fun manageOpenPositionsForSymbol(
        cleanSym: String,
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        asOfEpochSeconds: Long,
        spotPrice: Double,
        isClosed5mBar: Boolean,
        chain: ParsedOptionChain,
        calendarGate: CalendarGateState,
        resolvedRiskEquity: Double?,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val positions = _daemonState.value.openPositionsByMode[mode].orEmpty()
            .filter { it.position.symbol.equals(cleanSym, ignoreCase = true) }
        for (item in positions) {
            val posCopy = item.position.copy()
            val (markMid, markBid) = resolveTrackedPositionMark(posCopy, chain)
            val stopDecision = lifecycleEngine.evaluateThreeLayerStops(
                position = posCopy,
                asOfEpochSeconds = asOfEpochSeconds,
                currentMarkMid = markMid,
                currentBid = markBid,
                spot5mClose = spotPrice,
                is5mBarClose = isClosed5mBar,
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
            if (!stopDecision.triggered && isClosed5mBar) {
                lifecycleEngine.armProfitRatchetIfEligible(posCopy, config.risk)
            }
            if (!stopDecision.triggered && scaleAction != null && scaleAction.contractsToClose == 0) {
                lifecycleEngine.applyScaleOutFill(posCopy, scaleAction, filledContracts = 0)
            }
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
            val runnerLockDraft = runnerLock?.let {
                runCatching { orderDraftBuilder.buildRunnerLockOrderDraft(it) }.getOrNull()
            }

            // Update non-destructive evaluation snapshot immediately
            upsertPositionSnapshot(
                mode = mode,
                snapshot = ShortDtePositionEvalSnapshot(
                    position = posCopy,
                    latestMarkMid = markMid,
                    latestBid = markBid,
                    stopDecision = stopDecision,
                    scaleAction = scaleAction,
                    runnerLockOrder = runnerLock,
                    flattenDraft = flattenDraft,
                    scaleOutDraft = scaleOutDraft,
                    runnerLockDraft = runnerLockDraft
                ),
                persist = posCopy != item.position
            )

            // Lock automation whenever a pending lifecycle order or unresolved escalation exists for this tradeId.
            val isAutomationLocked = synchronized(stateLock) {
                _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
                    .any { it.tradeId == posCopy.tradeId } ||
                    _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
                        .any { it.tradeId == posCopy.tradeId }
            }
            if (isAutomationLocked) continue

            when {
                stopDecision.triggered && flattenDraft != null -> {
                    executeExitOrder(
                        mode = mode,
                        profile = profile,
                        config = config,
                        etDate = etDate,
                        position = posCopy,
                        draft = flattenDraft,
                        isFullStop = stopDecision.isFullStop,
                        title = "URGENT: Short-DTE ${stopDecision.layer.name} (${posCopy.symbol})",
                        reason = stopDecision.reason,
                        resolvedRiskEquity = resolvedRiskEquity,
                        platformAdapter = platformAdapter
                    )
                }

                scaleAction != null && scaleAction.contractsToClose > 0 && scaleOutDraft != null -> {
                    executeScaleOutOrder(
                        mode = mode,
                        profile = profile,
                        config = config,
                        etDate = etDate,
                        position = posCopy,
                        scaleAction = scaleAction,
                        draft = scaleOutDraft,
                        resolvedRiskEquity = resolvedRiskEquity,
                        platformAdapter = platformAdapter
                    )
                }

                runnerLock != null && runnerLockDraft != null -> {
                    executeRunnerLockOrder(
                        mode = mode,
                        profile = profile,
                        position = posCopy,
                        runnerLock = runnerLock,
                        draft = runnerLockDraft,
                        platformAdapter = platformAdapter
                    )
                }
            }
        }
    }

    private suspend fun submitEntryOrder(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        cleanSym: String,
        entryDraft: OrderDraft,
        plan: SelectedOptionPlan,
        ladder: TargetLadder,
        signal: SetupSignal,
        contracts: Int,
        asOfEpochSeconds: Long,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val accountHash = if (mode == ExecutionMode.LIVE) {
            if (!isLiveModeActive()) {
                updateLastError(mode, "Aborted LIVE entry: execution mode changed.")
                return
            }
            val leaseRes = liveLeaseManager.verifyActiveLease(
                expectedAccountHash = credentialVault.getPrimaryAccountHash(),
                currentProfile = profile,
                nowEpochMs = nowEpochMsProvider()
            )
            val lease = leaseRes.getOrElse { err ->
                syncLeaseIntoState()
                updateLastError(mode, err.message)
                return
            }
            lease.accountHash
        } else {
            if (isLiveModeActive()) {
                updateLastError(mode, "Aborted SHADOW entry: execution mode flipped to LIVE.")
                return
            }
            ExecutionDomainFirewall.SHADOW_ACCOUNT_HASH
        }

        val ticket = entryDraft.toOrderTicket(accountHash = accountHash, executionMode = mode)
        val submitRes = orderRepository.submitOrder(
            ticket = ticket,
            risksAcknowledged = true,
            simulateImmediateMidFill = (mode == ExecutionMode.SHADOW)
        )
        val submitted = submitRes.getOrElse { err ->
            updateLastError(mode, "Entry submit failed for $cleanSym: ${err.message}")
            return
        }

        if (isUntrackedOrBlankOrder(submitted)) {
            val msg = "Entry order for $cleanSym returned ${submitted.status} with blank/untracked orderId — blocking automation on $cleanSym."
            recordAuditBestEffort(
                category = "SENTINEL_SHORT_DTE_UNTRACKED_ORDER",
                severity = "CRITICAL",
                symbol = cleanSym,
                mode = mode,
                message = msg
            )
            emitEscalation(
                mode = mode,
                tradeId = "entry_$cleanSym",
                symbol = cleanSym,
                title = "CRITICAL: Untracked Entry Order ($cleanSym)",
                reason = msg,
                draft = entryDraft,
                priorWorkingOrderId = null,
                platformAdapter = platformAdapter
            )
            return
        }

        if (submitted.status.equals("FILLED", ignoreCase = true)) {
            val fillPx = submitted.fillPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                ?: plan.entryLimitPrice
            val pos = buildOpenPositionFromPlan(
                symbol = cleanSym,
                plan = plan,
                ladder = ladder,
                signal = signal,
                contracts = contracts,
                fillPrice = fillPx,
                asOfEpochSeconds = asOfEpochSeconds
            )
            trackManualOpenPosition(mode, pos)
            updateLastSummary(mode, "$cleanSym ENTRY FILLED ${contracts}x @ \$${fmt2(fillPx)}")
            platformAdapter.postShortDteAlertNotification(
                title = "Short-DTE Entry Filled ($cleanSym)",
                body = "${mode.name}: ${contracts}x ${pos.longOptionSymbol.trim()} @ \$${fmt2(fillPx)}",
                isCritical = false
            )
        } else {
            val pending = PendingShortDteEntry(
                orderId = submitted.orderId,
                mode = mode,
                symbol = cleanSym,
                executionSymbol = plan.executionSymbol,
                signalClose = signal.signalClose,
                submittedAtEpochMs = nowEpochMsProvider(),
                minObservedSpot = signal.signalClose,
                maxObservedSpot = signal.signalClose,
                plan = plan,
                ladder = ladder,
                signal = signal,
                contracts = contracts,
                asOfEpochSeconds = asOfEpochSeconds
            )
            synchronized(stateLock) {
                _daemonState.update { current ->
                    val next = current.pendingEntriesByMode[mode].orEmpty() + pending
                    current.copy(pendingEntriesByMode = current.pendingEntriesByMode + (mode to next))
                }
            }
            updateLastSummary(mode, "$cleanSym working entry ${submitted.orderId} (anti-chase armed)")
        }
    }

    private suspend fun executeExitOrder(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        position: OpenShortDtePosition,
        draft: OrderDraft,
        isFullStop: Boolean,
        title: String,
        reason: String,
        resolvedRiskEquity: Double?,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val accountHash = preflightAuthorizeAction(
            mode = mode,
            profile = profile,
            tradeId = position.tradeId,
            symbol = position.symbol,
            draft = draft,
            title = title,
            reason = reason,
            platformAdapter = platformAdapter
        ) ?: return

        val ticket = draft.toOrderTicket(accountHash = accountHash, executionMode = mode)
        val conflictError = cancelConflictingOptionOrders(accountHash, mode, ticket)
        if (conflictError != null) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = conflictError,
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        if (!reverifyToctouAuthorization(mode, profile, position.tradeId, position.symbol, draft, title, platformAdapter)) {
            return
        }

        val submitRes = orderRepository.submitOrder(
            ticket = ticket,
            risksAcknowledged = true,
            simulateImmediateMidFill = (mode == ExecutionMode.SHADOW)
        )
        val submitted = submitRes.getOrElse { err ->
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "Exit submit failed: ${err.message ?: "unknown error"}",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        val fillPx = submitted.fillPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: draft.limitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: defaultExitFallbackPrice(position)

        if (submitted.status.equals("FILLED", ignoreCase = true)) {
            applyImmediateExitFill(
                mode = mode,
                config = config,
                etDate = etDate,
                position = position,
                confirmedFillQty = position.remainingContracts,
                fillPx = fillPx,
                isFullStop = isFullStop,
                reason = reason,
                resolvedRiskEquity = resolvedRiskEquity,
                platformAdapter = platformAdapter
            )
            return
        }

        if (isUntrackedOrBlankOrder(submitted)) {
            val msg = "$reason — exit order returned ${submitted.status} with blank/untracked orderId; manual review required."
            recordAuditBestEffort(
                category = "SENTINEL_SHORT_DTE_UNTRACKED_ORDER",
                severity = "CRITICAL",
                symbol = position.symbol,
                mode = mode,
                message = msg
            )
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = msg,
                draft = draft,
                priorWorkingOrderId = null,
                platformAdapter = platformAdapter
            )
            return
        }

        val cleanOrderId = submitted.orderId.trim()
        val pendingOrder = PersistedShortDteLifecycleOrder(
            orderId = cleanOrderId,
            tradeId = position.tradeId,
            symbol = position.symbol,
            kind = ShortDteLifecycleOrderKind.EXIT,
            expectedContracts = position.remainingContracts,
            limitPrice = fillPx,
            submittedAtEpochMs = nowEpochMsProvider(),
            isFullStop = isFullStop
        )
        registerPendingLifecycleOrder(mode, pendingOrder)
        persistRuntimeStateNow()

        val status = awaitOrderFillStatus(accountHash, cleanOrderId)
        if (!isTerminalOrderSnapshot(status)) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "$reason — order $cleanOrderId still ${status?.normalizedStatus ?: "UNCONFIRMED"} (filled=${status?.filledQuantity ?: 0.0}) within timeout; automation locked pending reconciliation.",
                draft = draft,
                priorWorkingOrderId = cleanOrderId,
                platformAdapter = platformAdapter
            )
            return
        }

        applyTerminalExitOutcome(
            mode = mode,
            config = config,
            etDate = etDate,
            pending = pendingOrder,
            position = position,
            status = status!!,
            submittedFillPrice = submitted.fillPrice?.toDouble(),
            reason = reason,
            draftOverride = draft,
            resolvedRiskEquity = resolvedRiskEquity,
            platformAdapter = platformAdapter
        )
    }

    private suspend fun executeScaleOutOrder(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        position: OpenShortDtePosition,
        scaleAction: ScaleAction,
        draft: OrderDraft,
        resolvedRiskEquity: Double?,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val title = "Short-DTE ${scaleAction.tranche} Scale-Out (${position.symbol})"
        val accountHash = preflightAuthorizeAction(
            mode = mode,
            profile = profile,
            tradeId = position.tradeId,
            symbol = position.symbol,
            draft = draft,
            title = title,
            reason = scaleAction.reason,
            platformAdapter = platformAdapter
        ) ?: return

        val ticket = draft.toOrderTicket(accountHash = accountHash, executionMode = mode)
        val conflictError = cancelConflictingOptionOrders(accountHash, mode, ticket)
        if (conflictError != null) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = conflictError,
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        if (!reverifyToctouAuthorization(mode, profile, position.tradeId, position.symbol, draft, title, platformAdapter)) {
            return
        }

        val submitRes = orderRepository.submitOrder(
            ticket = ticket,
            risksAcknowledged = true,
            simulateImmediateMidFill = (mode == ExecutionMode.SHADOW)
        )
        val submitted = submitRes.getOrElse { err ->
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "Scale-out submit failed: ${err.message ?: "unknown error"}",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        val fillPx = submitted.fillPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: draft.limitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: defaultExitFallbackPrice(position)

        if (submitted.status.equals("FILLED", ignoreCase = true)) {
            applyImmediateScaleOutFill(
                mode = mode,
                config = config,
                etDate = etDate,
                position = position,
                scaleAction = scaleAction,
                filledQty = scaleAction.contractsToClose,
                fillPx = fillPx,
                resolvedRiskEquity = resolvedRiskEquity,
                platformAdapter = platformAdapter
            )
            return
        }

        if (isUntrackedOrBlankOrder(submitted)) {
            val msg = "Scale-out order returned ${submitted.status} with blank/untracked orderId; manual review required."
            recordAuditBestEffort(
                category = "SENTINEL_SHORT_DTE_UNTRACKED_ORDER",
                severity = "CRITICAL",
                symbol = position.symbol,
                mode = mode,
                message = msg
            )
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = msg,
                draft = draft,
                priorWorkingOrderId = null,
                platformAdapter = platformAdapter
            )
            return
        }

        val cleanOrderId = submitted.orderId.trim()
        val pendingOrder = PersistedShortDteLifecycleOrder(
            orderId = cleanOrderId,
            tradeId = position.tradeId,
            symbol = position.symbol,
            kind = ShortDteLifecycleOrderKind.SCALE_OUT,
            expectedContracts = scaleAction.contractsToClose,
            limitPrice = fillPx,
            submittedAtEpochMs = nowEpochMsProvider(),
            scaleTranche = scaleAction.tranche,
            moveStopToBreakeven = scaleAction.moveStopToBreakeven
        )
        registerPendingLifecycleOrder(mode, pendingOrder)
        persistRuntimeStateNow()

        val status = awaitOrderFillStatus(accountHash, cleanOrderId)
        if (!isTerminalOrderSnapshot(status)) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "Scale-out order $cleanOrderId still ${status?.normalizedStatus ?: "UNCONFIRMED"} (filled=${status?.filledQuantity ?: 0.0}) within timeout; automation locked pending reconciliation.",
                draft = draft,
                priorWorkingOrderId = cleanOrderId,
                platformAdapter = platformAdapter
            )
            return
        }

        applyTerminalScaleOutOutcome(
            mode = mode,
            config = config,
            etDate = etDate,
            pending = pendingOrder,
            position = position,
            status = status!!,
            submittedFillPrice = submitted.fillPrice?.toDouble(),
            draftOverride = draft,
            resolvedRiskEquity = resolvedRiskEquity,
            platformAdapter = platformAdapter
        )
    }

    private suspend fun executeRunnerLockOrder(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        position: OpenShortDtePosition,
        runnerLock: RunnerLockOrder,
        draft: OrderDraft,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val title = "Short-DTE Runner Lock (${position.symbol})"
        val accountHash = preflightAuthorizeAction(
            mode = mode,
            profile = profile,
            tradeId = position.tradeId,
            symbol = position.symbol,
            draft = draft,
            title = title,
            reason = "SELL_TO_OPEN ${runnerLock.shortOptionSymbol.trim()} free-spread runner lock",
            platformAdapter = platformAdapter
        ) ?: return

        val ticket = draft.toOrderTicket(accountHash = accountHash, executionMode = mode)
        val conflictError = cancelConflictingOptionOrders(accountHash, mode, ticket)
        if (conflictError != null) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = conflictError,
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        if (!reverifyToctouAuthorization(mode, profile, position.tradeId, position.symbol, draft, title, platformAdapter)) {
            return
        }

        val submitRes = orderRepository.submitOrder(
            ticket = ticket,
            risksAcknowledged = true,
            simulateImmediateMidFill = (mode == ExecutionMode.SHADOW)
        )
        val submitted = submitRes.getOrElse { err ->
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "Runner lock submit failed: ${err.message ?: "unknown error"}",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return
        }

        val fillPx = submitted.fillPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: draft.limitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
            ?: runnerLock.shortLegBid

        if (submitted.status.equals("FILLED", ignoreCase = true)) {
            applyImmediateRunnerLockFill(
                mode = mode,
                position = position,
                runnerLock = runnerLock,
                fillPx = fillPx,
                platformAdapter = platformAdapter
            )
            return
        }

        if (isUntrackedOrBlankOrder(submitted)) {
            val msg = "Runner lock order returned ${submitted.status} with blank/untracked orderId; manual review required."
            recordAuditBestEffort(
                category = "SENTINEL_SHORT_DTE_UNTRACKED_ORDER",
                severity = "CRITICAL",
                symbol = position.symbol,
                mode = mode,
                message = msg
            )
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = msg,
                draft = draft,
                priorWorkingOrderId = null,
                platformAdapter = platformAdapter
            )
            return
        }

        val cleanOrderId = submitted.orderId.trim()
        val pendingOrder = PersistedShortDteLifecycleOrder(
            orderId = cleanOrderId,
            tradeId = position.tradeId,
            symbol = position.symbol,
            kind = ShortDteLifecycleOrderKind.RUNNER_LOCK,
            expectedContracts = runnerLock.contracts,
            limitPrice = fillPx,
            submittedAtEpochMs = nowEpochMsProvider(),
            runnerLockShortStrike = runnerLock.shortStrike,
            runnerLockShortOptionSymbol = runnerLock.shortOptionSymbol.trim(),
            runnerLockShortLegBid = runnerLock.shortLegBid
        )
        registerPendingLifecycleOrder(mode, pendingOrder)
        persistRuntimeStateNow()

        val status = awaitOrderFillStatus(accountHash, cleanOrderId)
        if (!isTerminalOrderSnapshot(status)) {
            emitEscalation(
                mode = mode,
                tradeId = position.tradeId,
                symbol = position.symbol,
                title = title,
                reason = "Runner lock order $cleanOrderId still ${status?.normalizedStatus ?: "UNCONFIRMED"} (filled=${status?.filledQuantity ?: 0.0}) within timeout; automation locked pending reconciliation.",
                draft = draft,
                priorWorkingOrderId = cleanOrderId,
                platformAdapter = platformAdapter
            )
            return
        }

        applyTerminalRunnerLockOutcome(
            mode = mode,
            pending = pendingOrder,
            position = position,
            status = status!!,
            submittedFillPrice = submitted.fillPrice?.toDouble(),
            draftOverride = draft,
            platformAdapter = platformAdapter
        )
    }

    private suspend fun reconcilePendingLifecycleOrdersForSymbol(
        cleanSym: String,
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        resolvedRiskEquity: Double?,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val pendingList = _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
            .filter { it.symbol.equals(cleanSym, ignoreCase = true) }
        if (pendingList.isEmpty()) return

        val accountHash = resolveAccountHashForMode(mode) ?: return
        for (pending in pendingList) {
            val snap = orderRepository.getOrderStatus(accountHash, pending.orderId).getOrNull() ?: continue
            if (!isTerminalOrderSnapshot(snap)) continue

            val position = _daemonState.value.openPositionsByMode[mode].orEmpty()
                .firstOrNull { it.position.tradeId == pending.tradeId }
                ?.position
            if (position == null) {
                removePendingLifecycleAndMatchingEscalation(mode, pending.tradeId, pending.orderId)
                persistRuntimeStateNow()
                continue
            }

            when (pending.kind) {
                ShortDteLifecycleOrderKind.EXIT -> applyTerminalExitOutcome(
                    mode = mode,
                    config = config,
                    etDate = etDate,
                    pending = pending,
                    position = position,
                    status = snap,
                    submittedFillPrice = null,
                    reason = "Reconciled pending exit ${pending.orderId}",
                    draftOverride = null,
                    resolvedRiskEquity = resolvedRiskEquity,
                    platformAdapter = platformAdapter
                )

                ShortDteLifecycleOrderKind.SCALE_OUT -> applyTerminalScaleOutOutcome(
                    mode = mode,
                    config = config,
                    etDate = etDate,
                    pending = pending,
                    position = position,
                    status = snap,
                    submittedFillPrice = null,
                    draftOverride = null,
                    resolvedRiskEquity = resolvedRiskEquity,
                    platformAdapter = platformAdapter
                )

                ShortDteLifecycleOrderKind.RUNNER_LOCK -> applyTerminalRunnerLockOutcome(
                    mode = mode,
                    pending = pending,
                    position = position,
                    status = snap,
                    submittedFillPrice = null,
                    draftOverride = null,
                    platformAdapter = platformAdapter
                )
            }
        }
    }

    private suspend fun applyImmediateExitFill(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        position: OpenShortDtePosition,
        confirmedFillQty: Int,
        fillPx: Double,
        isFullStop: Boolean,
        reason: String,
        resolvedRiskEquity: Double? = null,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val effectiveRiskEquity = resolvedRiskEquity ?: resolveRiskStartEquityForMode(mode, config)
        var applied = false
        var shouldRevokeLive = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == position.tradeId }
            if (existingItem != null) {
                applied = true
                val livePos = existingItem.position
                val realized = computeRealizedPnlUsd(
                    exitPx = fillPx,
                    lockedShortCreditPerShare = livePos.lockedShortCreditPerShare,
                    entryFillPrice = livePos.entryFillPrice,
                    contracts = confirmedFillQty,
                    contractMultiplier = config.risk.contractMultiplier,
                    commissionPerContract = config.risk.commissionPerContract,
                    legsCount = legsCountForPosition(livePos)
                )
                val tracker = getOrCreateRiskTrackerLocked(mode, etDate, effectiveRiskEquity, config)
                tracker.recordTradeClose(livePos.direction, realized, isFullStop = isFullStop)
                storeRiskTrackerLocked(mode, etDate, tracker)
                if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                    shouldRevokeLive = true
                }
                val nextList = if (confirmedFillQty >= livePos.remainingContracts) {
                    currentList.filterNot { it.position.tradeId == position.tradeId }
                } else {
                    currentList.map { item ->
                        if (item.position.tradeId == position.tradeId) {
                            item.copy(
                                position = item.position.copy(
                                    remainingContracts = (item.position.remainingContracts - confirmedFillQty).coerceAtLeast(1)
                                )
                            )
                        } else {
                            item
                        }
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(openPositionsByMode = current.openPositionsByMode + (mode to nextList))
                }
            }
        }
        if (!applied) return
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        persistRuntimeStateNow()
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE Exit Filled (${position.symbol})",
            body = "${mode.name}: closed ${confirmedFillQty}x @ \$${fmt2(fillPx)} ($reason)",
            isCritical = false
        )
    }

    private suspend fun applyTerminalExitOutcome(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        pending: PersistedShortDteLifecycleOrder,
        position: OpenShortDtePosition,
        status: OrderStatusSnapshot,
        submittedFillPrice: Double?,
        reason: String,
        draftOverride: OrderDraft?,
        resolvedRiskEquity: Double? = null,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val confirmedFillQty = if (status.isConfirmedFullyFilled || status.isFullyFilled) {
            status.filledQuantity.takeIf { it >= 1.0 }?.roundToInt()?.coerceAtMost(position.remainingContracts)
                ?: pending.expectedContracts.coerceAtMost(position.remainingContracts)
        } else {
            status.filledQuantity.roundToInt().coerceIn(0, position.remainingContracts)
        }

        if (confirmedFillQty <= 0) {
            removePendingLifecycleAndMatchingEscalation(mode, pending.tradeId, pending.orderId)
            persistRuntimeStateNow()
            val fallbackDraft = draftOverride ?: buildFallbackExitDraft(position, pending.limitPrice, pending.isFullStop, pending.orderId)
            if (fallbackDraft != null) {
                emitEscalation(
                    mode = mode,
                    tradeId = pending.tradeId,
                    symbol = pending.symbol,
                    title = "URGENT: Short-DTE Exit ${status.normalizedStatus} (${pending.symbol})",
                    reason = "$reason — order ${pending.orderId} ended ${status.normalizedStatus} (0 filled); manual review required.",
                    draft = fallbackDraft,
                    priorWorkingOrderId = null,
                    platformAdapter = platformAdapter
                )
            }
            return
        }

        val fillPx = submittedFillPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: pending.limitPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: defaultExitFallbackPrice(position)

        val effectiveRiskEquity = resolvedRiskEquity ?: resolveRiskStartEquityForMode(mode, config)
        var applied = false
        var remainingAfter = 0
        var shouldRevokeLive = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == pending.tradeId }
            val nextPending = _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
                .filterNot { it.orderId == pending.orderId && it.tradeId == pending.tradeId }
            val nextEscalations = _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
                .filterNot { it.tradeId == pending.tradeId && it.priorWorkingOrderId == pending.orderId }
            dirtyLifecycleOrderModes.add(mode)
            if (existingItem != null) {
                applied = true
                val livePos = existingItem.position
                val realized = computeRealizedPnlUsd(
                    exitPx = fillPx,
                    lockedShortCreditPerShare = livePos.lockedShortCreditPerShare,
                    entryFillPrice = livePos.entryFillPrice,
                    contracts = confirmedFillQty,
                    contractMultiplier = config.risk.contractMultiplier,
                    commissionPerContract = config.risk.commissionPerContract,
                    legsCount = legsCountForPosition(livePos)
                )
                val tracker = getOrCreateRiskTrackerLocked(mode, etDate, effectiveRiskEquity, config)
                tracker.recordTradeClose(livePos.direction, realized, isFullStop = pending.isFullStop)
                storeRiskTrackerLocked(mode, etDate, tracker)
                if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                    shouldRevokeLive = true
                }
                val nextList = if (confirmedFillQty >= livePos.remainingContracts) {
                    remainingAfter = 0
                    currentList.filterNot { it.position.tradeId == pending.tradeId }
                } else {
                    remainingAfter = (livePos.remainingContracts - confirmedFillQty).coerceAtLeast(1)
                    currentList.map { item ->
                        if (item.position.tradeId == pending.tradeId) {
                            item.copy(position = item.position.copy(remainingContracts = remainingAfter))
                        } else {
                            item
                        }
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to nextList),
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            } else {
                _daemonState.update { current ->
                    current.copy(
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            }
        }
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        persistRuntimeStateNow()
        if (!applied) return

        if (remainingAfter > 0) {
            val remainingPos = position.copy(remainingContracts = remainingAfter)
            val remainderDraft = buildFallbackExitDraft(remainingPos, fillPx, pending.isFullStop, pending.orderId)
            if (remainderDraft != null) {
                emitEscalation(
                    mode = mode,
                    tradeId = pending.tradeId,
                    symbol = pending.symbol,
                    title = "URGENT: Partial Exit ${status.normalizedStatus} (${pending.symbol})",
                    reason = "Exit order ${pending.orderId} filled ${confirmedFillQty}x and ended ${status.normalizedStatus}; ${remainingAfter}x remain open for manual review.",
                    draft = remainderDraft,
                    priorWorkingOrderId = null,
                    platformAdapter = platformAdapter
                )
            }
        }
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE Exit Filled (${pending.symbol})",
            body = "${mode.name}: closed ${confirmedFillQty}x @ \$${fmt2(fillPx)} ($reason)",
            isCritical = false
        )
    }

    private suspend fun applyImmediateScaleOutFill(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        position: OpenShortDtePosition,
        scaleAction: ScaleAction,
        filledQty: Int,
        fillPx: Double,
        resolvedRiskEquity: Double? = null,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val effectiveRiskEquity = resolvedRiskEquity ?: resolveRiskStartEquityForMode(mode, config)
        var applied = false
        var shouldRevokeLive = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == position.tradeId }
            if (existingItem != null) {
                applied = true
                val posCopy = existingItem.position.copy()
                lifecycleEngine.applyScaleOutFill(posCopy, scaleAction, filledQty)
                val realized = computeRealizedPnlUsd(
                    exitPx = fillPx,
                    lockedShortCreditPerShare = posCopy.lockedShortCreditPerShare,
                    entryFillPrice = posCopy.entryFillPrice,
                    contracts = filledQty,
                    contractMultiplier = config.risk.contractMultiplier,
                    commissionPerContract = config.risk.commissionPerContract,
                    legsCount = legsCountForPosition(posCopy)
                )
                val tracker = getOrCreateRiskTrackerLocked(mode, etDate, effectiveRiskEquity, config)
                tracker.recordTradeClose(posCopy.direction, realized, isFullStop = false)
                storeRiskTrackerLocked(mode, etDate, tracker)
                if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                    shouldRevokeLive = true
                }
                val nextList = if (posCopy.remainingContracts <= 0) {
                    currentList.filterNot { it.position.tradeId == position.tradeId }
                } else {
                    currentList.map { item ->
                        if (item.position.tradeId == position.tradeId) {
                            item.copy(position = posCopy, scaleAction = null, scaleOutDraft = null)
                        } else {
                            item
                        }
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(openPositionsByMode = current.openPositionsByMode + (mode to nextList))
                }
            }
        }
        if (!applied) return
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        persistRuntimeStateNow()
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE ${scaleAction.tranche} Filled (${position.symbol})",
            body = "${mode.name}: scaled out ${filledQty}x @ \$${fmt2(fillPx)}",
            isCritical = false
        )
    }

    private suspend fun applyTerminalScaleOutOutcome(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        etDate: LocalDate,
        pending: PersistedShortDteLifecycleOrder,
        position: OpenShortDtePosition,
        status: OrderStatusSnapshot,
        submittedFillPrice: Double?,
        draftOverride: OrderDraft?,
        resolvedRiskEquity: Double? = null,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val tranche = pending.scaleTranche ?: return
        val filledQty = if (status.isConfirmedFullyFilled || status.isFullyFilled) {
            status.filledQuantity.takeIf { it >= 1.0 }?.roundToInt()?.coerceAtMost(pending.expectedContracts)
                ?: pending.expectedContracts
        } else {
            status.filledQuantity.roundToInt().coerceIn(0, pending.expectedContracts)
        }

        val scaleAction = ScaleAction(
            tranche = tranche,
            contractsToClose = pending.expectedContracts,
            moveStopToBreakeven = pending.moveStopToBreakeven,
            reason = "Scale-out ${pending.orderId}"
        )

        if (filledQty <= 0) {
            removePendingLifecycleAndMatchingEscalation(mode, pending.tradeId, pending.orderId)
            persistRuntimeStateNow()
            val fallbackDraft = draftOverride ?: runCatching {
                orderDraftBuilder.buildScaleOutOrderDraft(position, scaleAction, max(0.01, pending.limitPrice))
            }.getOrNull()
            if (fallbackDraft != null) {
                emitEscalation(
                    mode = mode,
                    tradeId = pending.tradeId,
                    symbol = pending.symbol,
                    title = "Short-DTE $tranche Scale-Out ${status.normalizedStatus} (${pending.symbol})",
                    reason = "Scale-out order ${pending.orderId} ended ${status.normalizedStatus} (0 filled); manual review required.",
                    draft = fallbackDraft,
                    priorWorkingOrderId = null,
                    platformAdapter = platformAdapter
                )
            }
            return
        }

        val fillPx = submittedFillPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: pending.limitPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: defaultExitFallbackPrice(position)

        val effectiveRiskEquity = resolvedRiskEquity ?: resolveRiskStartEquityForMode(mode, config)
        var applied = false
        var shouldRevokeLive = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == pending.tradeId }
            val nextPending = _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
                .filterNot { it.orderId == pending.orderId && it.tradeId == pending.tradeId }
            val nextEscalations = _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
                .filterNot { it.tradeId == pending.tradeId && it.priorWorkingOrderId == pending.orderId }
            dirtyLifecycleOrderModes.add(mode)
            if (existingItem != null) {
                applied = true
                val posCopy = existingItem.position.copy()
                lifecycleEngine.applyScaleOutFill(posCopy, scaleAction, filledQty)
                val realized = computeRealizedPnlUsd(
                    exitPx = fillPx,
                    lockedShortCreditPerShare = posCopy.lockedShortCreditPerShare,
                    entryFillPrice = posCopy.entryFillPrice,
                    contracts = filledQty,
                    contractMultiplier = config.risk.contractMultiplier,
                    commissionPerContract = config.risk.commissionPerContract,
                    legsCount = legsCountForPosition(posCopy)
                )
                val tracker = getOrCreateRiskTrackerLocked(mode, etDate, effectiveRiskEquity, config)
                tracker.recordTradeClose(posCopy.direction, realized, isFullStop = false)
                storeRiskTrackerLocked(mode, etDate, tracker)
                if (mode == ExecutionMode.LIVE && isGlobalLockout(tracker)) {
                    shouldRevokeLive = true
                }
                val nextList = if (posCopy.remainingContracts <= 0) {
                    currentList.filterNot { it.position.tradeId == pending.tradeId }
                } else {
                    currentList.map { item ->
                        if (item.position.tradeId == pending.tradeId) {
                            item.copy(position = posCopy, scaleAction = null, scaleOutDraft = null)
                        } else {
                            item
                        }
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to nextList),
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            } else {
                _daemonState.update { current ->
                    current.copy(
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            }
        }
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        persistRuntimeStateNow()
        if (!applied) return

        if (filledQty < pending.expectedContracts) {
            val remainingToScale = (pending.expectedContracts - filledQty).coerceAtLeast(1)
            val updatedPos = _daemonState.value.openPositionsByMode[mode].orEmpty()
                .firstOrNull { it.position.tradeId == pending.tradeId }?.position
            val remainderDraft = updatedPos?.let { pos ->
                runCatching {
                    orderDraftBuilder.buildScaleOutOrderDraft(
                        pos,
                        scaleAction.copy(contractsToClose = remainingToScale.coerceAtMost(pos.remainingContracts)),
                        max(0.01, fillPx)
                    )
                }.getOrNull()
            }
            if (remainderDraft != null) {
                emitEscalation(
                    mode = mode,
                    tradeId = pending.tradeId,
                    symbol = pending.symbol,
                    title = "Short-DTE Partial $tranche Scale-Out (${pending.symbol})",
                    reason = "Scale-out order ${pending.orderId} filled ${filledQty}x/${pending.expectedContracts}x and ended ${status.normalizedStatus}; manual review required.",
                    draft = remainderDraft,
                    priorWorkingOrderId = null,
                    platformAdapter = platformAdapter
                )
            }
        }
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE $tranche Filled (${pending.symbol})",
            body = "${mode.name}: scaled out ${filledQty}x @ \$${fmt2(fillPx)}",
            isCritical = false
        )
    }

    private suspend fun applyImmediateRunnerLockFill(
        mode: ExecutionMode,
        position: OpenShortDtePosition,
        runnerLock: RunnerLockOrder,
        fillPx: Double,
        platformAdapter: SentinelPlatformAdapter
    ) {
        var applied = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == position.tradeId }
            if (existingItem != null) {
                applied = true
                val posCopy = existingItem.position.copy()
                lifecycleEngine.applyRunnerLockFill(posCopy, runnerLock, fillPx)
                val nextList = currentList.map { item ->
                    if (item.position.tradeId == position.tradeId) {
                        item.copy(position = posCopy, runnerLockOrder = null, runnerLockDraft = null)
                    } else {
                        item
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(openPositionsByMode = current.openPositionsByMode + (mode to nextList))
                }
            }
        }
        if (!applied) return
        persistRuntimeStateNow()
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE Runner Locked (${position.symbol})",
            body = "${mode.name}: STO ${runnerLock.contracts}x ${runnerLock.shortOptionSymbol.trim()} @ \$${fmt2(fillPx)}",
            isCritical = false
        )
    }

    private suspend fun applyTerminalRunnerLockOutcome(
        mode: ExecutionMode,
        pending: PersistedShortDteLifecycleOrder,
        position: OpenShortDtePosition,
        status: OrderStatusSnapshot,
        submittedFillPrice: Double?,
        draftOverride: OrderDraft?,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val shortStrike = pending.runnerLockShortStrike ?: return
        val shortOcc = pending.runnerLockShortOptionSymbol?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val shortBid = pending.runnerLockShortLegBid ?: return
        val runnerLock = RunnerLockOrder(
            underlying = position.vehicle.ifBlank { position.symbol },
            expiration = position.expiration,
            isCall = position.isCall,
            longStrike = position.longStrike,
            shortStrike = shortStrike,
            shortOptionSymbol = shortOcc,
            contracts = pending.expectedContracts,
            shortLegBid = shortBid,
            originalEntryFillPrice = position.entryFillPrice,
            netLockedCostBasis = max(0.0, position.entryFillPrice - shortBid)
        )
        val filledQty = if (status.isConfirmedFullyFilled || status.isFullyFilled) {
            status.filledQuantity.takeIf { it >= 1.0 }?.roundToInt() ?: pending.expectedContracts
        } else {
            status.filledQuantity.roundToInt().coerceAtLeast(0)
        }

        if (filledQty < pending.expectedContracts) {
            removePendingLifecycleAndMatchingEscalation(mode, pending.tradeId, pending.orderId)
            persistRuntimeStateNow()
            val fallbackDraft = draftOverride ?: runCatching {
                orderDraftBuilder.buildRunnerLockOrderDraft(runnerLock)
            }.getOrNull()
            if (fallbackDraft != null) {
                val desc = if (filledQty > 0) {
                    "Runner lock order ${pending.orderId} partially filled (${filledQty}x/${pending.expectedContracts}x) and ended ${status.normalizedStatus}; manual review required to avoid naked shorting."
                } else {
                    "Runner lock order ${pending.orderId} ended ${status.normalizedStatus} (0 filled); manual review required."
                }
                emitEscalation(
                    mode = mode,
                    tradeId = pending.tradeId,
                    symbol = pending.symbol,
                    title = "Short-DTE Runner Lock ${status.normalizedStatus} (${pending.symbol})",
                    reason = desc,
                    draft = fallbackDraft,
                    priorWorkingOrderId = null,
                    platformAdapter = platformAdapter
                )
            }
            return
        }

        val fillPx = submittedFillPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: pending.limitPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: shortBid

        var applied = false
        synchronized(stateLock) {
            val currentList = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val existingItem = currentList.firstOrNull { it.position.tradeId == pending.tradeId }
            val nextPending = _daemonState.value.pendingLifecycleOrdersByMode[mode].orEmpty()
                .filterNot { it.orderId == pending.orderId && it.tradeId == pending.tradeId }
            val nextEscalations = _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
                .filterNot { it.tradeId == pending.tradeId && it.priorWorkingOrderId == pending.orderId }
            dirtyLifecycleOrderModes.add(mode)
            if (existingItem != null) {
                applied = true
                val posCopy = existingItem.position.copy()
                lifecycleEngine.applyRunnerLockFill(posCopy, runnerLock, fillPx)
                val nextList = currentList.map { item ->
                    if (item.position.tradeId == pending.tradeId) {
                        item.copy(position = posCopy, runnerLockOrder = null, runnerLockDraft = null)
                    } else {
                        item
                    }
                }
                dirtyPositionModes.add(mode)
                _daemonState.update { current ->
                    current.copy(
                        openPositionsByMode = current.openPositionsByMode + (mode to nextList),
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            } else {
                _daemonState.update { current ->
                    current.copy(
                        pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                    )
                }
            }
        }
        persistRuntimeStateNow()
        if (!applied) return
        platformAdapter.postShortDteAlertNotification(
            title = "Short-DTE Runner Locked (${pending.symbol})",
            body = "${mode.name}: STO ${runnerLock.contracts}x ${runnerLock.shortOptionSymbol.trim()} @ \$${fmt2(fillPx)}",
            isCritical = false
        )
    }

    private fun buildFallbackExitDraft(
        position: OpenShortDtePosition,
        limitPrice: Double,
        isFullStop: Boolean,
        orderId: String
    ): OrderDraft? = runCatching {
        orderDraftBuilder.buildFlattenOrderDraft(
            position = position,
            stopDecision = StopDecision(
                triggered = true,
                layer = StopLayer.HARD_PREMIUM_STOP,
                exitLimitPrice = max(0.01, limitPrice),
                isFullStop = isFullStop,
                reason = "Manual follow-up for exit order $orderId"
            )
        )
    }.getOrNull()

    private suspend fun preflightAuthorizeAction(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        tradeId: String,
        symbol: String,
        draft: OrderDraft,
        title: String,
        reason: String,
        platformAdapter: SentinelPlatformAdapter
    ): String? {
        if (mode == ExecutionMode.SHADOW) {
            if (!_daemonState.value.shadowArmed) {
                emitEscalation(
                    mode = mode,
                    tradeId = tradeId,
                    symbol = symbol,
                    title = title,
                    reason = "$reason — SHADOW auto-execution is disarmed; manual staging required.",
                    draft = draft,
                    platformAdapter = platformAdapter
                )
                return null
            }
            return ExecutionDomainFirewall.SHADOW_ACCOUNT_HASH
        }
        if (!isLiveModeActive()) {
            emitEscalation(
                mode = mode,
                tradeId = tradeId,
                symbol = symbol,
                title = title,
                reason = "Execution mode is no longer LIVE; manual review required.",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return null
        }
        val leaseRes = liveLeaseManager.verifyActiveLease(
            expectedAccountHash = credentialVault.getPrimaryAccountHash(),
            currentProfile = profile,
            nowEpochMs = nowEpochMsProvider()
        )
        return leaseRes.getOrElse { err ->
            syncLeaseIntoState()
            emitEscalation(
                mode = mode,
                tradeId = tradeId,
                symbol = symbol,
                title = title,
                reason = "$reason — ${err.message ?: "No active RAM live lease."}",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return null
        }.accountHash
    }

    private suspend fun reverifyToctouAuthorization(
        mode: ExecutionMode,
        profile: ShortDteStrategyProfile,
        tradeId: String,
        symbol: String,
        draft: OrderDraft,
        title: String,
        platformAdapter: SentinelPlatformAdapter
    ): Boolean {
        val liveNow = isLiveModeActive()
        if (mode == ExecutionMode.SHADOW) {
            if (liveNow) {
                updateLastError(mode, "Aborted SHADOW order: mode flipped to LIVE before submit.")
                return false
            }
            return true
        }
        if (!liveNow) {
            emitEscalation(
                mode = mode,
                tradeId = tradeId,
                symbol = symbol,
                title = title,
                reason = "Mode flipped away from LIVE immediately before submit.",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return false
        }
        val leaseRes = liveLeaseManager.verifyActiveLease(
            expectedAccountHash = credentialVault.getPrimaryAccountHash(),
            currentProfile = profile,
            nowEpochMs = nowEpochMsProvider()
        )
        if (leaseRes.isFailure) {
            syncLeaseIntoState()
            emitEscalation(
                mode = mode,
                tradeId = tradeId,
                symbol = symbol,
                title = title,
                reason = leaseRes.exceptionOrNull()?.message ?: "LIVE lease revoked before submit.",
                draft = draft,
                platformAdapter = platformAdapter
            )
            return false
        }
        return true
    }

    /**
     * Refreshes working orders and cancels any overlapping option orders via
     * `WorkingOrderConflictDetector.findConflictsForTicket`. Returns an error string on
     * fail-closed failure (never silently submits over conflicting orders in LIVE).
     */
    private suspend fun cancelConflictingOptionOrders(
        accountHash: String,
        mode: ExecutionMode,
        ticket: OrderTicket
    ): String? {
        val workingRes = orderRepository.getWorkingOrders(forceRefresh = true)
        val workingOrders = workingRes.getOrElse { err ->
            return if (mode == ExecutionMode.LIVE) {
                "Fail-closed working-order refresh failed: ${err.message ?: "unknown error"}"
            } else {
                null
            }
        }
        val conflicts = WorkingOrderConflictDetector.findConflictsForTicket(workingOrders, ticket)
        if (conflicts.isEmpty()) return null

        for (conflict in conflicts) {
            val cancelRes = orderRepository.cancelOrder(accountHash, conflict.orderId, mode)
            if (cancelRes.isFailure && mode == ExecutionMode.LIVE) {
                return "Failed to cancel conflicting option order ${conflict.orderId}: ${cancelRes.exceptionOrNull()?.message}"
            }
            val finalStatus = awaitCancelOrFillStatus(accountHash, conflict.orderId, stopOnPartialFill = true)
            if (finalStatus == null) {
                if (mode == ExecutionMode.LIVE) {
                    return "Unable to confirm cancel status for conflicting option order ${conflict.orderId}."
                }
                continue
            }
            if (finalStatus.hasAnyFill && mode == ExecutionMode.LIVE) {
                return "Conflicting option order ${conflict.orderId} already filled or partially filled (${finalStatus.filledQuantity})."
            }
            if (!finalStatus.isCanceledWithZeroFill &&
                finalStatus.normalizedStatus !in TERMINAL_NON_FILL_STATUSES &&
                mode == ExecutionMode.LIVE
            ) {
                return "Conflicting option order ${conflict.orderId} remained ${finalStatus.normalizedStatus} after cancel."
            }
        }
        return null
    }

    private suspend fun awaitCancelOrFillStatus(
        accountHash: String,
        orderId: String,
        stopOnPartialFill: Boolean = true
    ): OrderStatusSnapshot? {
        val intervalMs = cancelPollIntervalMs.coerceAtLeast(1L)
        val timeoutMs = cancelConfirmTimeoutMs.coerceAtLeast(0L)
        val deadline = nowEpochMsProvider() + timeoutMs
        var elapsedMs = 0L
        var lastSnapshot: OrderStatusSnapshot? = null
        while (true) {
            val snap = orderRepository.getOrderStatus(accountHash, orderId).getOrNull()
            if (snap != null) {
                lastSnapshot = snap
                val done = if (stopOnPartialFill) {
                    snap.isCanceledWithZeroFill ||
                        snap.hasAnyFill ||
                        snap.normalizedStatus in TERMINAL_NON_FILL_STATUSES
                } else {
                    snap.isCanceledWithZeroFill ||
                        snap.isConfirmedFullyFilled ||
                        snap.isFullyFilled ||
                        snap.normalizedStatus in TERMINAL_NON_FILL_STATUSES
                }
                if (done) return snap
            }
            if (nowEpochMsProvider() >= deadline || elapsedMs >= timeoutMs) return lastSnapshot
            delay(intervalMs)
            elapsedMs += intervalMs
        }
    }

    private fun isTerminalOrderSnapshot(snap: OrderStatusSnapshot?): Boolean =
        snap != null && (
            snap.isConfirmedFullyFilled ||
                snap.isFullyFilled ||
                snap.normalizedStatus in TERMINAL_NON_FILL_STATUSES
            )

    private fun isUntrackedOrBlankOrder(submitted: OrderSubmissionResult): Boolean =
        !submitted.status.equals("FILLED", ignoreCase = true) &&
            (submitted.orderId.isBlank() || submitted.status.equals("UNTRACKED", ignoreCase = true))

    private suspend fun awaitOrderFillStatus(
        accountHash: String,
        orderId: String
    ): OrderStatusSnapshot? {
        val intervalMs = exitFillPollIntervalMs.coerceAtLeast(1L)
        val timeoutMs = exitFillTimeoutMs.coerceAtLeast(0L)
        val deadline = nowEpochMsProvider() + timeoutMs
        var elapsedMs = 0L
        var lastSnapshot: OrderStatusSnapshot? = null
        while (true) {
            val snap = orderRepository.getOrderStatus(accountHash, orderId).getOrNull()
            if (snap != null) {
                lastSnapshot = snap
                if (snap.isConfirmedFullyFilled ||
                    snap.isFullyFilled ||
                    snap.normalizedStatus in TERMINAL_NON_FILL_STATUSES
                ) {
                    return snap
                }
            }
            if (nowEpochMsProvider() >= deadline || elapsedMs >= timeoutMs) return lastSnapshot
            delay(intervalMs)
            elapsedMs += intervalMs
        }
    }

    private fun emitEscalation(
        mode: ExecutionMode,
        tradeId: String,
        symbol: String,
        title: String,
        reason: String,
        draft: OrderDraft,
        priorWorkingOrderId: String? = null,
        platformAdapter: SentinelPlatformAdapter
    ) {
        val cleanPriorId = priorWorkingOrderId?.trim()?.takeIf { id ->
            id.isNotEmpty() && when (mode) {
                ExecutionMode.LIVE -> !ExecutionDomainFirewall.isShadowOrderId(id)
                ExecutionMode.SHADOW -> ExecutionDomainFirewall.isShadowOrderId(id)
            }
        }
        val cleanDraftPriorId = draft.replacePriorOrderId?.trim()?.takeIf { id ->
            id.isNotEmpty() && when (mode) {
                ExecutionMode.LIVE -> !ExecutionDomainFirewall.isShadowOrderId(id)
                ExecutionMode.SHADOW -> ExecutionDomainFirewall.isShadowOrderId(id)
            }
        }
        val escalatedDraft = draft.copy(
            replacePriorOrderId = cleanPriorId ?: cleanDraftPriorId,
            isEscalatedReprice = true
        )
        val isDuplicate = synchronized(stateLock) {
            val existing = _daemonState.value.pendingEscalationsByMode[mode].orEmpty()
            val alreadyExists = existing.any {
                it.tradeId == tradeId &&
                    it.title == title &&
                    it.priorWorkingOrderId == cleanPriorId
            }
            if (!alreadyExists) {
                val escalation = PendingShortDteEscalation(
                    escalationId = "esc_${UUID.randomUUID().toString().take(8)}",
                    mode = mode,
                    tradeId = tradeId,
                    symbol = symbol,
                    title = title,
                    reason = reason,
                    orderDraft = escalatedDraft,
                    createdAtEpochMs = nowEpochMsProvider(),
                    priorWorkingOrderId = cleanPriorId
                )
                _daemonState.update { current ->
                    current.copy(
                        pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to (existing + escalation))
                    )
                }
            }
            alreadyExists
        }
        if (!isDuplicate) {
            platformAdapter.postShortDteAlertNotification(
                title = title,
                body = reason,
                isCritical = true
            )
        }
    }

    private fun enforceSessionCutoffIfNeeded(nowMs: Long) {
        val lease = liveLeaseManager.activeLease.value ?: return
        val nowEt = Instant.ofEpochMilli(nowMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
        val grantedEt = Instant.ofEpochMilli(lease.grantedAtEpochMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
        if (!ShortDteTradingCalendar.isTradingDay(nowEt.toLocalDate()) ||
            nowEt.toLocalDate() != grantedEt.toLocalDate() ||
            nowMs >= lease.expiresAtEpochMs
        ) {
            revokeLiveLease("Live execution lease expired at 16:15:00 ET session cutoff.")
        }
    }

    private suspend fun isLiveModeActive(): Boolean = try {
        preferences.isLiveMode.first()
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        false
    }

    private fun resolveAccountHashForMode(mode: ExecutionMode): String? = when (mode) {
        ExecutionMode.SHADOW -> ExecutionDomainFirewall.SHADOW_ACCOUNT_HASH
        ExecutionMode.LIVE -> ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(
            credentialVault.getPrimaryAccountHash()
        )
    }

    private data class ResolvedSizingContext(
        val sizingEquityUsd: Double,
        val availableOptionBuyingPowerUsd: Double?,
        val brokerageNlvUsd: Double?
    )

    private fun defaultSizingEquityForMode(config: InstitutionalShortDteConfig): Double =
        when (config.risk.sizingMode) {
            ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
            ShortDteSizingMode.LIVE_BROKERAGE_NLV -> config.accountEquity
        }

    private suspend fun readAccountSummaryOrNull(mode: ExecutionMode): com.schwabquant.app.domain.model.AccountSummary? =
        runCatching {
            portfolioRepository.observeAccountSummary(mode).first()
        }.getOrNull()?.takeIf { it.executionMode == mode }

    private fun resolveRiskStartEquityFromSummary(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        summary: com.schwabquant.app.domain.model.AccountSummary?
    ): Double? {
        if (config.risk.sizingMode == ShortDteSizingMode.MAX_TRADE_DOLLARS) {
            return config.risk.impliedStrategyEquity(config.accountEquity)
        }
        val nlv = summary?.netLiquidationValue?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
        return if (mode == ExecutionMode.LIVE) {
            nlv
        } else {
            nlv ?: config.accountEquity
        }
    }

    private suspend fun resolveRiskStartEquityForMode(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig
    ): Double? {
        if (config.risk.sizingMode == ShortDteSizingMode.MAX_TRADE_DOLLARS) {
            return config.risk.impliedStrategyEquity(config.accountEquity)
        }
        return resolveRiskStartEquityFromSummary(mode, config, readAccountSummaryOrNull(mode))
    }

    private suspend fun reconcileProvisionalLiveRiskIfNeeded(
        mode: ExecutionMode,
        etDate: LocalDate,
        confirmedLiveNlv: Double,
        config: InstitutionalShortDteConfig
    ) {
        if (!confirmedLiveNlv.isFinite() || confirmedLiveNlv <= 0.0) return
        var reconciled = false
        var shouldRevokeLive = false
        synchronized(stateLock) {
            val existing = _daemonState.value.sessionRiskByMode[mode]
            if (existing != null &&
                existing.sessionDate == etDate &&
                (provisionalLiveRiskDateByMode[mode] == etDate || existing.startOfDayEquity <= PROVISIONAL_UNKNOWN_LIVE_NLV_USD)
            ) {
                provisionalLiveRiskDateByMode.remove(mode)
                val updatedTracker = ShortDteSessionRiskTracker(
                    startOfDayEquity = confirmedLiveNlv,
                    config = config.risk,
                    consecutiveFullStops = existing.consecutiveFullStops,
                    callFullStopsToday = existing.callFullStopsToday,
                    dailyRealizedPnlUsd = existing.dailyRealizedPnlUsd
                )
                storeRiskTrackerLocked(mode, etDate, updatedTracker)
                reconciled = true
                if (mode == ExecutionMode.LIVE && isGlobalLockout(updatedTracker)) {
                    shouldRevokeLive = true
                }
            }
        }
        if (shouldRevokeLive) {
            revokeLiveLease("Global daily stop/drawdown circuit breaker triggered.")
        }
        if (reconciled) {
            persistRuntimeStateAsync()
        }
    }

    private fun resolveSizingContextFromSummary(
        mode: ExecutionMode,
        config: InstitutionalShortDteConfig,
        summary: com.schwabquant.app.domain.model.AccountSummary?
    ): Result<ResolvedSizingContext> {
        val nlv = summary?.netLiquidationValue?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
        val optionBp = summary?.optionBuyingPower?.toDouble()?.takeIf { it.isFinite() }

        return if (mode == ExecutionMode.LIVE) {
            if (summary == null || optionBp == null || optionBp <= 0.0) {
                Result.failure(
                    IllegalStateException("LIVE sizing blocked: optionBuyingPower unavailable or <= 0.")
                )
            } else if (config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV) {
                if (nlv == null || nlv <= 0.0) {
                    Result.failure(
                        IllegalStateException("LIVE sizing blocked: LIVE_BROKERAGE_NLV requires positive brokerage NLV.")
                    )
                } else {
                    Result.success(
                        ResolvedSizingContext(
                            sizingEquityUsd = nlv,
                            availableOptionBuyingPowerUsd = optionBp,
                            brokerageNlvUsd = nlv
                        )
                    )
                }
            } else {
                Result.success(
                    ResolvedSizingContext(
                        sizingEquityUsd = config.risk.impliedStrategyEquity(config.accountEquity),
                        availableOptionBuyingPowerUsd = optionBp,
                        brokerageNlvUsd = nlv
                    )
                )
            }
        } else {
            val sizingEquity = when (config.risk.sizingMode) {
                ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
                ShortDteSizingMode.LIVE_BROKERAGE_NLV -> nlv ?: config.accountEquity
            }
            Result.success(
                ResolvedSizingContext(
                    sizingEquityUsd = sizingEquity,
                    availableOptionBuyingPowerUsd = optionBp?.takeIf { it > 0.0 },
                    brokerageNlvUsd = nlv
                )
            )
        }
    }

    private suspend fun fetchAuxiliaryCandles(
        symbol: String,
        mode: ExecutionMode
    ): ChartCandlesResult? {
        val res = marketDataRepository.getChartCandles(
            symbol = symbol,
            timeframe = ChartTimeframe.M5,
            executionMode = mode,
            forceRefresh = true
        ).getOrNull() ?: return null
        if (res.candles.isEmpty()) return null
        return res
    }

    private suspend fun fetchAuxiliaryDailyCandles(
        symbol: String,
        mode: ExecutionMode
    ): ChartCandlesResult? {
        val res = marketDataRepository.getChartCandles(
            symbol = symbol,
            timeframe = ChartTimeframe.D1,
            executionMode = mode,
            forceRefresh = false
        ).getOrNull() ?: return null
        if (res.candles.isEmpty()) return null
        if (mode == ExecutionMode.LIVE && res.origin != MarketDataOrigin.LIVE) return null
        return res
    }

    private fun scheduleQuoteEval(
        key: String,
        scope: CoroutineScope,
        block: suspend () -> Unit
    ) {
        synchronized(quoteEvalLock) {
            if (quoteTriggerJobs[key]?.isActive == true) {
                quotePendingRerun[key] = true
                return
            }
            quotePendingRerun.remove(key)
            val job = scope.launch {
                try {
                    while (isActive) {
                        block()
                        val shouldRerun = synchronized(quoteEvalLock) {
                            quotePendingRerun.remove(key) == true
                        }
                        if (!shouldRerun) break
                    }
                } finally {
                    synchronized(quoteEvalLock) {
                        if (quoteTriggerJobs[key] === coroutineContext[Job]) {
                            quoteTriggerJobs.remove(key)
                        }
                    }
                }
            }
            quoteTriggerJobs[key] = job
        }
    }

    private fun incrementPendingEntryCancelAttempt(mode: ExecutionMode, orderId: String): Int =
        synchronized(stateLock) {
            var nextAttempts = 1
            _daemonState.update { current ->
                val next = current.pendingEntriesByMode[mode].orEmpty().map { entry ->
                    if (entry.orderId == orderId) {
                        nextAttempts = entry.antiChaseCancelAttempts + 1
                        entry.copy(antiChaseCancelAttempts = nextAttempts)
                    } else {
                        entry
                    }
                }
                current.copy(pendingEntriesByMode = current.pendingEntriesByMode + (mode to next))
            }
            nextAttempts
        }

    private fun registerPendingLifecycleOrder(
        mode: ExecutionMode,
        order: PersistedShortDteLifecycleOrder
    ) {
        synchronized(stateLock) {
            dirtyLifecycleOrderModes.add(mode)
            _daemonState.update { current ->
                val existing = current.pendingLifecycleOrdersByMode[mode].orEmpty()
                    .filterNot { it.orderId == order.orderId && it.tradeId == order.tradeId }
                current.copy(
                    pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to (existing + order))
                )
            }
        }
    }

    private fun removePendingLifecycleAndMatchingEscalation(
        mode: ExecutionMode,
        tradeId: String,
        orderId: String
    ) {
        synchronized(stateLock) {
            dirtyLifecycleOrderModes.add(mode)
            _daemonState.update { current ->
                val nextPending = current.pendingLifecycleOrdersByMode[mode].orEmpty()
                    .filterNot { it.tradeId == tradeId && it.orderId == orderId }
                val nextEscalations = current.pendingEscalationsByMode[mode].orEmpty()
                    .filterNot { it.tradeId == tradeId && it.priorWorkingOrderId == orderId }
                current.copy(
                    pendingLifecycleOrdersByMode = current.pendingLifecycleOrdersByMode + (mode to nextPending),
                    pendingEscalationsByMode = current.pendingEscalationsByMode + (mode to nextEscalations)
                )
            }
        }
    }

    private fun removePendingEntry(mode: ExecutionMode, orderId: String) {
        synchronized(stateLock) {
            _daemonState.update { current ->
                val next = current.pendingEntriesByMode[mode].orEmpty()
                    .filterNot { it.orderId == orderId }
                current.copy(pendingEntriesByMode = current.pendingEntriesByMode + (mode to next))
            }
        }
    }

    private fun upsertPositionSnapshot(
        mode: ExecutionMode,
        snapshot: ShortDtePositionEvalSnapshot,
        persist: Boolean
    ) {
        synchronized(stateLock) {
            val existing = _daemonState.value.openPositionsByMode[mode].orEmpty()
            val updated = existing.map { item ->
                if (item.position.tradeId == snapshot.position.tradeId) snapshot else item
            }
            dirtyPositionModes.add(mode)
            _daemonState.update { current ->
                current.copy(openPositionsByMode = current.openPositionsByMode + (mode to updated))
            }
        }
        if (persist) {
            persistRuntimeStateAsync()
        }
    }

    private fun buildOpenPositionFromPlan(
        symbol: String,
        plan: SelectedOptionPlan,
        ladder: TargetLadder,
        signal: SetupSignal,
        contracts: Int,
        fillPrice: Double,
        asOfEpochSeconds: Long
    ): OpenShortDtePosition {
        val spec = plan.positionSpec
        val longLeg = spec.legs.first()
        val shortLeg = spec.legs.getOrNull(1)
        return OpenShortDtePosition(
            tradeId = "sdte_${UUID.randomUUID().toString().take(8)}",
            symbol = symbol,
            vehicle = plan.executionSymbol,
            direction = spec.direction,
            entryTimestampEpochSeconds = asOfEpochSeconds,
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
    }

    private fun getOrCreateRiskTrackerLocked(
        mode: ExecutionMode,
        etDate: LocalDate,
        resolvedEquity: Double?,
        config: InstitutionalShortDteConfig
    ): ShortDteSessionRiskTracker {
        val cleanResolved = resolvedEquity?.takeIf { it.isFinite() && it > 0.0 }
        val existing = _daemonState.value.sessionRiskByMode[mode]
        val isLiveNlvMode = mode == ExecutionMode.LIVE &&
            config.risk.sizingMode == ShortDteSizingMode.LIVE_BROKERAGE_NLV
        if (existing != null && existing.sessionDate == etDate) {
            val effectiveEquity = if (isLiveNlvMode &&
                cleanResolved != null &&
                (provisionalLiveRiskDateByMode[mode] == etDate || existing.startOfDayEquity <= PROVISIONAL_UNKNOWN_LIVE_NLV_USD)
            ) {
                provisionalLiveRiskDateByMode.remove(mode)
                cleanResolved
            } else {
                existing.startOfDayEquity
            }
            return ShortDteSessionRiskTracker(
                startOfDayEquity = effectiveEquity,
                config = config.risk,
                consecutiveFullStops = existing.consecutiveFullStops,
                callFullStopsToday = existing.callFullStopsToday,
                dailyRealizedPnlUsd = existing.dailyRealizedPnlUsd
            )
        }
        val startEquity = when {
            cleanResolved != null -> {
                provisionalLiveRiskDateByMode.remove(mode)
                cleanResolved
            }
            isLiveNlvMode -> {
                provisionalLiveRiskDateByMode[mode] = etDate
                existing?.startOfDayEquity?.takeIf { it.isFinite() && it > 0.0 }
                    ?: PROVISIONAL_UNKNOWN_LIVE_NLV_USD
            }
            else -> defaultSizingEquityForMode(config)
        }
        return ShortDteSessionRiskTracker(
            startOfDayEquity = startEquity,
            config = config.risk
        )
    }

    private fun storeRiskTrackerLocked(
        mode: ExecutionMode,
        etDate: LocalDate,
        tracker: ShortDteSessionRiskTracker
    ) {
        dirtyRiskModes.add(mode)
        val snap = ShortDteSessionRiskSnapshot(
            sessionDate = etDate,
            startOfDayEquity = tracker.startOfDayEquity,
            consecutiveFullStops = tracker.consecutiveFullStops,
            callFullStopsToday = tracker.callFullStopsToday,
            dailyRealizedPnlUsd = tracker.dailyRealizedPnlUsd
        )
        _daemonState.update { current ->
            current.copy(sessionRiskByMode = current.sessionRiskByMode + (mode to snap))
        }
    }

    private fun syncLeaseIntoState() {
        _daemonState.update {
            it.copy(
                liveLease = liveLeaseManager.activeLease.value,
                lastLeaseRevokeReason = liveLeaseManager.lastRevokeReason.value
            )
        }
    }

    private fun updateLastSummary(mode: ExecutionMode, summary: String) {
        _daemonState.update { current ->
            current.copy(lastCycleSummaryByMode = current.lastCycleSummaryByMode + (mode to summary))
        }
    }

    private fun updateLastError(mode: ExecutionMode, error: String?) {
        _daemonState.update { current ->
            current.copy(lastErrorByMode = current.lastErrorByMode + (mode to error))
        }
    }

    private fun buildPayloadSnapshot(): ShortDteRuntimeStorePayload = synchronized(stateLock) {
        val state = _daemonState.value
        ShortDteRuntimeStorePayload(
            schemaVersion = 1,
            shadowArmed = state.shadowArmed,
            shadowOpenPositions = state.openPositionsByMode[ExecutionMode.SHADOW].orEmpty()
                .map { PersistedShortDtePosition.fromDomain(it.position) },
            liveOpenPositions = state.openPositionsByMode[ExecutionMode.LIVE].orEmpty()
                .map { PersistedShortDtePosition.fromDomain(it.position) },
            shadowRisk = state.sessionRiskByMode[ExecutionMode.SHADOW]?.let {
                PersistedShortDteSessionRisk(
                    sessionDateIso = it.sessionDate.toString(),
                    startOfDayEquity = it.startOfDayEquity,
                    consecutiveFullStops = it.consecutiveFullStops,
                    callFullStopsToday = it.callFullStopsToday,
                    dailyRealizedPnlUsd = it.dailyRealizedPnlUsd
                )
            },
            liveRisk = state.sessionRiskByMode[ExecutionMode.LIVE]?.let {
                PersistedShortDteSessionRisk(
                    sessionDateIso = it.sessionDate.toString(),
                    startOfDayEquity = it.startOfDayEquity,
                    consecutiveFullStops = it.consecutiveFullStops,
                    callFullStopsToday = it.callFullStopsToday,
                    dailyRealizedPnlUsd = it.dailyRealizedPnlUsd
                )
            },
            shadowPendingLifecycleOrders = state.pendingLifecycleOrdersByMode[ExecutionMode.SHADOW].orEmpty(),
            livePendingLifecycleOrders = state.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty(),
            dailyAtmIvBySymbol = ShortDteDailyAtmIvHistorySanitizer.sanitize(dailyAtmIvBySymbol)
        )
    }

    private suspend fun persistRuntimeStateNow() {
        persistMutex.withLock {
            runtimeStore.save(buildPayloadSnapshot())
        }
    }

    private fun persistRuntimeStateAsync() {
        persistScope.launch {
            runCatching { persistRuntimeStateNow() }
                .onFailure { if (it is CancellationException) throw it }
        }
    }

    private suspend fun recordAuditBestEffort(
        category: String,
        severity: String,
        symbol: String?,
        mode: ExecutionMode,
        message: String
    ) {
        try {
            sentinelRepository.recordAuditEvent(
                category = category,
                severity = severity,
                symbol = symbol,
                executionMode = mode.name,
                message = message
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort audit logging
        }
    }

    internal fun computeNextPollDelayMs(
        nowEpochMs: Long,
        hasActivePositionOrPending: Boolean
    ): Long {
        val nowEt = Instant.ofEpochMilli(nowEpochMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
        val today = nowEt.toLocalDate()
        if (!ShortDteTradingCalendar.isTradingDay(today)) {
            return MAX_IDLE_POLL_DELAY_MS
        }
        val tNow = nowEt.toLocalTime()
        val rthOpenBuffer = LocalTime.of(9, 30, 2)
        val rthCloseBuffer = LocalTime.of(16, 0, 5)
        val boundary1530 = LocalTime.of(15, 30, 2)
        val boundary1545 = LocalTime.of(15, 45, 2)
        val cutoff1615 = ShortDteLiveLeaseManager.LEASE_EXPIRY_TIME_ET

        val candidates = mutableListOf<Long>()

        if (tNow.isBefore(rthOpenBuffer)) {
            candidates.add(ZonedDateTime.of(today, rthOpenBuffer, ShortDteTradingCalendar.NEW_YORK_ZONE).toInstant().toEpochMilli())
        } else if (tNow.isBefore(rthCloseBuffer)) {
            val nowSec = nowEpochMs / 1_000L
            val nextBarSec = ((floor(nowSec.toDouble() / BAR_5M_SECONDS).toLong()) + 1L) * BAR_5M_SECONDS + 2L
            candidates.add(nextBarSec * 1_000L)
            if (hasActivePositionOrPending) {
                candidates.add(nowEpochMs + ACTIVE_RUNNER_POLL_INTERVAL_MS)
            }
        } else if (hasActivePositionOrPending && tNow.isBefore(cutoff1615)) {
            candidates.add(nowEpochMs + ACTIVE_RUNNER_POLL_INTERVAL_MS)
        }

        if (tNow.isBefore(boundary1530)) {
            candidates.add(ZonedDateTime.of(today, boundary1530, ShortDteTradingCalendar.NEW_YORK_ZONE).toInstant().toEpochMilli())
        }
        if (tNow.isBefore(boundary1545)) {
            candidates.add(ZonedDateTime.of(today, boundary1545, ShortDteTradingCalendar.NEW_YORK_ZONE).toInstant().toEpochMilli())
        }
        if (tNow.isBefore(cutoff1615)) {
            candidates.add(ZonedDateTime.of(today, cutoff1615, ShortDteTradingCalendar.NEW_YORK_ZONE).toInstant().toEpochMilli())
        }

        val earliest = candidates.filter { it > nowEpochMs }.minOrNull()
            ?: return MAX_IDLE_POLL_DELAY_MS
        return (earliest - nowEpochMs).coerceIn(MIN_POLL_DELAY_MS, MAX_IDLE_POLL_DELAY_MS)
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

    private fun normalizedSymbols(profile: ShortDteStrategyProfile): Set<String> =
        profile.config.primarySymbols
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .toSet()

    private fun isGlobalLockout(tracker: ShortDteSessionRiskTracker): Boolean =
        tracker.canOpenTrade(TradeDirection.PUT).reason.startsWith("GLOBAL_LOCKOUT") ||
            tracker.canOpenTrade(TradeDirection.CALL).reason.startsWith("GLOBAL_LOCKOUT")

    private fun constantTimeEqualsUtf8(left: String, right: String): Boolean =
        MessageDigest.isEqual(
            left.toByteArray(StandardCharsets.UTF_8),
            right.toByteArray(StandardCharsets.UTF_8)
        )

    companion object {
        internal const val PROVISIONAL_UNKNOWN_LIVE_NLV_USD = 0.01
        private const val BAR_5M_SECONDS = 300L
        private const val VIX_SYMBOL = "\$VIX"
        private const val VXN_SYMBOL = "\$VXN"
        private const val TICK_SYMBOL = "\$TICK"
        private const val MIN_POLL_DELAY_MS = 1_000L
        private const val ACTIVE_RUNNER_POLL_INTERVAL_MS = 15_000L
        private const val MAX_IDLE_POLL_DELAY_MS = 15L * 60L * 1_000L
        private const val DEFAULT_CANCEL_CONFIRM_TIMEOUT_MS = 4_000L
        private const val DEFAULT_CANCEL_POLL_INTERVAL_MS = 400L
        private const val DEFAULT_EXIT_FILL_TIMEOUT_MS = 12_000L
        private const val DEFAULT_EXIT_FILL_POLL_INTERVAL_MS = 500L
        private const val DEFAULT_QUOTE_EVAL_DEBOUNCE_MS = 2_000L

        private val TERMINAL_NON_FILL_STATUSES = setOf("CANCELED", "CANCELLED", "REJECTED", "EXPIRED")

        fun defaultExitFallbackPrice(position: OpenShortDtePosition): Double =
            if (position.runnerLockActive) {
                max(0.01, position.entryFillPrice - position.lockedShortCreditPerShare)
            } else {
                position.entryFillPrice
            }

        fun legsCountForPosition(position: OpenShortDtePosition): Int =
            if (position.shortStrike != null || position.runnerLockActive) 2 else 1

        fun computeRealizedPnlUsd(
            exitPx: Double,
            lockedShortCreditPerShare: Double,
            entryFillPrice: Double,
            contracts: Int,
            contractMultiplier: Int,
            commissionPerContract: Double = 0.0,
            legsCount: Int = 1
        ): Double {
            val gross = (exitPx + lockedShortCreditPerShare - entryFillPrice) *
                contracts * contractMultiplier.toDouble()
            val commission = max(0.0, commissionPerContract) *
                legsCount.coerceAtLeast(1) * contracts.coerceAtLeast(0)
            return gross - commission
        }

        /**
         * Root-guarded vertical/runner-locked net mark resolver (Milestone 2 H-1 parity).
         * Never falls back to gross long-leg mark when a short leg exists but is missing from the chain.
         */
        fun resolveTrackedPositionMark(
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

        private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
    }
}
