package com.schwabquant.app.service

import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.DisconnectWatchdogEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM session lifecycle controller for the 24/5 Sentinel monitor.
 * Owns `serviceSessionId` epochs, orphan `EXECUTING` recovery, Streamer/watchdog/self-heal/Tink-probe
 * loops, bounded 20s in-flight drain, Chandelier polling coordination, and unified `DISARM_ALL`.
 */
class SentinelSessionController(
    private val streamerClient: SchwabStreamerClient,
    private val sentinelRepository: SentinelRepository,
    private val runtimeCoordinator: SentinelRuntimeCoordinator,
    private val chandelierCoordinator: SentinelChandelierCoordinator,
    private val marketSessionResolver: MarketSessionResolver,
    private val disconnectWatchdog: DisconnectWatchdogEvaluator,
    private val credentialVault: CredentialVault,
    private val preferences: AppPreferencesDataStore,
    private val platformAdapter: SentinelPlatformAdapter,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val watchdogIntervalMs: Long = WATCHDOG_INTERVAL_MS,
    private val inFlightDrainTimeoutMs: Long = IN_FLIGHT_DRAIN_TIMEOUT_MS,
    private val shortDteCoordinator: ShortDteSentinelCoordinator? = null
) {

    private val sessionScope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val sessionLock = Any()
    private val lockSync = Any()
    private val serviceSessionId = AtomicLong(0L)
    private val latestStartId = AtomicInteger(-1)

    private var monitoringJob: Job? = null
    private var quotesJob: Job? = null
    private var eventsJob: Job? = null
    private var watchdogJob: Job? = null
    private var startupJob: Job? = null
    private var shutdownJob: Job? = null
    private var error12ReconnectJob: Job? = null

    private var hasActiveModeArmedRules: Boolean = false

    @Volatile
    private var isShuttingDown: Boolean = false

    @Volatile
    private var pendingShutdown: Boolean = false

    @Volatile
    private var hadArmedRulesInSession: Boolean = false

    @Volatile
    private var currentActiveRules: List<SentinelRule> = emptyList()

    @Volatile
    private var currentExecutionMode: ExecutionMode = ExecutionMode.SHADOW

    @Volatile
    private var isLiveStreamingActive: Boolean = false

    @Volatile
    private var currentMustRemainLive: Boolean = false

    @Volatile
    private var currentActiveLiveSymbols: Set<String> = emptySet()

    internal fun currentSessionId(): Long = serviceSessionId.get()

    internal fun latestStartId(): Int = latestStartId.get()

    fun onStartCommand(command: SentinelCommand, startId: Int): SentinelStartResult {
        latestStartId.set(startId)

        // Always satisfy Android 14+ startForeground() contract immediately on entry
        val shortDteArmedInitial = shortDteCoordinator?.daemonState?.value?.armedCountForMode(currentExecutionMode) ?: 0
        val initialState = SentinelOngoingNotificationState(
            connectionState = streamerClient.connectionState.value,
            armedCount = currentActiveRules.count { it.status == SentinelRuleStatus.ARMED } + shortDteArmedInitial,
            sessionLabel = marketSessionResolver.resolve().shortLabel,
            executionMode = currentExecutionMode
        )
        if (!platformAdapter.enterForeground(initialState)) {
            // H-1 + H-4 Safeguard (Path A): Capture BOTH connectionGeneration AND ownerEpoch BEFORE detached disconnect
            val (capturedGen, capturedOwnerEpoch) = synchronized(sessionLock) {
                val gen = streamerClient.currentConnectionGeneration()
                val owner = streamerClient.currentOwnerEpoch()
                serviceSessionId.incrementAndGet()
                isShuttingDown = true
                pendingShutdown = false
                currentMustRemainLive = false
                currentActiveLiveSymbols = emptySet()
                cancelAllJobsLocked(includeEventsAndShutdown = true)
                chandelierCoordinator.stopPolling()
                shortDteCoordinator?.stopPolling()
                shortDteCoordinator?.revokeLiveLease("Sentinel failed to enter foreground")
                synchronized(lockSync) {
                    hasActiveModeArmedRules = false
                    platformAdapter.releaseLocks()
                }
                platformAdapter.stopSelfWithStartId(startId)
                gen to owner
            }
            CoroutineScope(SupervisorJob() + ioDispatcher).launch {
                disconnectGracefullyBestEffort(
                    expectedGeneration = capturedGen,
                    expectedOwnerEpoch = capturedOwnerEpoch
                )
            }
            return SentinelStartResult.START_NOT_STICKY
        }

        when (command) {
            SentinelCommand.STOP -> {
                val expectedSession = synchronized(sessionLock) { serviceSessionId.get() }
                shutdownAndStop(expectedSessionId = expectedSession, stopStartId = startId)
                return SentinelStartResult.START_NOT_STICKY
            }

            SentinelCommand.DISARM_ALL -> {
                synchronized(sessionLock) {
                    val expectedSession = serviceSessionId.get()
                    pendingShutdown = true
                    isShuttingDown = true
                    currentMustRemainLive = false
                    currentActiveLiveSymbols = emptySet()
                    cancelAllJobsLocked(includeEventsAndShutdown = false)
                    chandelierCoordinator.stopPolling()
                    shortDteCoordinator?.stopPolling()
                    shortDteCoordinator?.revokeLiveLease("Disarmed from notification / user action")
                    synchronized(lockSync) { hasActiveModeArmedRules = false }
                    shutdownJob?.cancel()
                    shutdownJob = sessionScope.launch {
                        try {
                            runtimeCoordinator.disarmAllActiveModeRules(
                                note = "Disarmed from notification / user action",
                                auditMessage = { activeMode ->
                                    "Armed ${activeMode.name} Sentinel rules disarmed from notification / user action."
                                },
                                fallbackMode = currentExecutionMode
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            // Best-effort disarm; always proceed to performShutdownStop
                        }
                        performShutdownStop(expectedSessionId = expectedSession, stopStartId = startId)
                    }
                }
                return SentinelStartResult.START_NOT_STICKY
            }

            SentinelCommand.START_EXPLICIT,
            SentinelCommand.START_STICKY_RESTART -> Unit
        }

        // C-1 + H-1 + H-4 Safeguard: Overlapping start preserves serviceSessionId & startupJob;
        // explicit ACTION_START clears Error 12 halt whereas OS null-intent START_STICKY restarts preserve it.
        val isExplicitStart = command == SentinelCommand.START_EXPLICIT
        var newSessionId: Long? = null
        var overlappingSessionId: Long? = null
        synchronized(sessionLock) {
            latestStartId.set(startId)
            val alreadyRunning = !isShuttingDown &&
                (monitoringJob?.isActive == true || startupJob?.isActive == true)
            if (!alreadyRunning) {
                val nextSession = serviceSessionId.incrementAndGet()
                // Advance ownerEpoch synchronously under sessionLock; clear Error 12 ONLY on explicit ACTION_START
                streamerClient.advanceOwnerEpoch()
                if (isExplicitStart) {
                    streamerClient.clearError12Halt()
                }
                newSessionId = nextSession
            } else {
                val reconnectSessionId = serviceSessionId.get()
                overlappingSessionId = reconnectSessionId
                val shouldTriggerExplicitError12Reconnect = isExplicitStart &&
                    streamerClient.isError12Halted() &&
                    streamerClient.clearError12Halt()
                if (shouldTriggerExplicitError12Reconnect) {
                    error12ReconnectJob?.cancel()
                    error12ReconnectJob = sessionScope.launch {
                        selfHealDisconnectedStreamerIfNeeded()
                        publishStatusAndOngoingNotification(reconnectSessionId)
                    }
                }
            }

            runtimeCoordinator.updateServiceStatus { status ->
                status.copy(
                    isServiceRunning = true,
                    activeSession = marketSessionResolver.resolve()
                )
            }
            val startedSession = newSessionId
            if (startedSession != null) {
                shutdownJob?.cancel()
                shutdownJob = null
                error12ReconnectJob?.cancel()
                error12ReconnectJob = null
                pendingShutdown = false
                isShuttingDown = false
                hadArmedRulesInSession = false
                startMonitoringLoopsLocked(startedSession)
            }
        }
        overlappingSessionId?.let { activeSessionId ->
            publishStatusAndOngoingNotification(activeSessionId)
        }
        return SentinelStartResult.START_STICKY
    }

    fun onDestroy() {
        synchronized(sessionLock) {
            serviceSessionId.incrementAndGet()
            isShuttingDown = true
            pendingShutdown = false
            currentMustRemainLive = false
            currentActiveLiveSymbols = emptySet()
            cancelAllJobsLocked(includeEventsAndShutdown = true)
            chandelierCoordinator.stopPolling()
            shortDteCoordinator?.stopPolling()
            shortDteCoordinator?.revokeLiveLease("Sentinel Foreground Service destroyed")
        }
        streamerClient.disconnect()
        synchronized(lockSync) {
            hasActiveModeArmedRules = false
            platformAdapter.releaseLocks()
        }
        disconnectWatchdog.reset()
        runtimeCoordinator.updateServiceStatus { status ->
            status.copy(
                isServiceRunning = false,
                connectionState = StreamerConnectionState.DISCONNECTED,
                armedRuleCount = 0
            )
        }
        sessionScope.cancel()
    }

    private fun cancelAllJobsLocked(includeEventsAndShutdown: Boolean) {
        startupJob?.cancel()
        startupJob = null
        monitoringJob?.cancel()
        monitoringJob = null
        quotesJob?.cancel()
        quotesJob = null
        watchdogJob?.cancel()
        watchdogJob = null
        error12ReconnectJob?.cancel()
        error12ReconnectJob = null
        if (includeEventsAndShutdown) {
            shutdownJob?.cancel()
            shutdownJob = null
            eventsJob?.cancel()
            eventsJob = null
        }
    }

    private data class MonitoringSnapshot(
        val allActive: List<SentinelRule>,
        val mode: ExecutionMode,
        val execCount: Int,
        val authSnapshot: StoredAuthSnapshot,
        val shortDteState: ShortDteDaemonState
    )

    private fun startMonitoringLoopsLocked(expectedSessionId: Long) {
        if (monitoringJob?.isActive == true || startupJob?.isActive == true) return

        // M-4 Safeguard: Subscribe eventsJob eagerly (UNDISPATCHED) BEFORE startup orphan recovery emits
        if (eventsJob?.isActive != true) {
            eventsJob = sessionScope.launch(start = CoroutineStart.UNDISPATCHED) {
                runtimeCoordinator.trackedRuntimeEvents.collect { tracked ->
                    try {
                        when (val event = tracked.event) {
                            is SentinelRuntimeEvent.OrderFilled ->
                                platformAdapter.postExecutionFillNotification(
                                    ruleId = event.ruleId,
                                    symbol = event.symbol,
                                    body = event.message
                                )

                            is SentinelRuntimeEvent.UnfilledEscalated ->
                                platformAdapter.postActionableOrderNotification(
                                    category = SentinelActionableNotificationCategory.UNFILLED_ESCALATED,
                                    ruleId = event.ruleId,
                                    title = "URGENT: Unfilled Exit (${event.symbol})",
                                    body = event.message,
                                    actionLabel = "Re-Price Exit",
                                    draft = event.repriceDraft,
                                    executionMode = event.executionMode
                                )

                            is SentinelRuntimeEvent.OvernightAlert ->
                                platformAdapter.postActionableOrderNotification(
                                    category = SentinelActionableNotificationCategory.OVERNIGHT_ALERT,
                                    ruleId = event.payload.ruleId,
                                    title = event.payload.title,
                                    body = event.payload.body,
                                    actionLabel = event.payload.actionLabel,
                                    draft = event.payload.stagedOrderDraft,
                                    executionMode = event.payload.executionMode
                                )

                            is SentinelRuntimeEvent.DipBuyAlert ->
                                platformAdapter.postActionableOrderNotification(
                                    category = SentinelActionableNotificationCategory.DIP_BUY_ALERT,
                                    ruleId = event.payload.ruleId,
                                    title = event.payload.title,
                                    body = event.payload.body,
                                    actionLabel = event.payload.actionLabel,
                                    draft = event.payload.stagedOrderDraft,
                                    executionMode = event.payload.executionMode
                                )

                            is SentinelRuntimeEvent.OrphanedRulesRecovered -> {
                                val syms = event.rules.joinToString(", ") { it.symbol }
                                platformAdapter.postDisconnectAlarm(
                                    "Sentinel restarted mid-exit on $syms — escalated to UNFILLED_ESCALATED. Verify positions/orders."
                                )
                            }

                            is SentinelRuntimeEvent.InfoMessage -> Unit
                        }
                    } finally {
                        tracked.ack?.complete(Unit)
                    }
                }
            }
        }

        // M-5 Safeguard: Run startup orphan recovery sequentially BEFORE starting monitoringJob & quotesJob
        startupJob = sessionScope.launch {
            try {
                runtimeCoordinator.recoverOrphanedExecutingRules()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Continue into monitoring loops even if orphan recovery check fails transiently
            }
            synchronized(sessionLock) {
                if (isShuttingDown || serviceSessionId.get() != expectedSessionId) return@launch
                launchPostRecoveryLoopsLocked(expectedSessionId)
            }
        }
    }

    private fun launchPostRecoveryLoopsLocked(expectedSessionId: Long) {
        if (monitoringJob?.isActive == true) return

        // 1. C-1 + H-5 Safeguard: Observe active rules, mode, total activeExecutionCount, Keystore auth state, & Short-DTE daemon state
        val totalExecCountFlow = if (shortDteCoordinator != null) {
            combine(
                runtimeCoordinator.activeExecutionCount,
                shortDteCoordinator.activeExecutionCount
            ) { legacyCount, shortDteCount ->
                legacyCount + shortDteCount
            }
        } else {
            runtimeCoordinator.activeExecutionCount
        }
        val shortDteStateFlow = shortDteCoordinator?.daemonState ?: flowOf(ShortDteDaemonState())
        monitoringJob = sessionScope.launch {
            combine(
                sentinelRepository.observeActiveRules(),
                preferences.executionMode,
                totalExecCountFlow,
                credentialVault.authSnapshotFlow,
                shortDteStateFlow
            ) { allActive, mode, execCount, authSnapshot, shortDteState ->
                MonitoringSnapshot(allActive, mode, execCount, authSnapshot, shortDteState)
            }.collect { (allActive, mode, execCount, authSnapshot, shortDteState) ->
                if (isShuttingDown || serviceSessionId.get() != expectedSessionId) return@collect
                val activeInMode = allActive.filter { it.executionMode == mode }
                val hasActiveWork = activeInMode.isNotEmpty() ||
                    shortDteState.hasMonitoringWorkForMode(mode) ||
                    execCount > 0
                currentActiveRules = activeInMode
                currentExecutionMode = mode
                synchronized(lockSync) {
                    hasActiveModeArmedRules = hasActiveWork
                }

                if (hasActiveWork) {
                    hadArmedRulesInSession = true
                    acquireLocksIfNeeded()

                    val symbols = activeInMode.map { it.symbol }.toSet() +
                        shortDteState.monitoredSymbolsForMode(mode)
                    val hasOAuthToken = !credentialVault.getAccessToken().isNullOrBlank()
                    val mustRemainLive = mode == ExecutionMode.LIVE ||
                        authSnapshot.hasRefreshToken ||
                        authSnapshot.vaultUnavailableTransient
                    currentMustRemainLive = mustRemainLive

                    if (hasOAuthToken) {
                        isLiveStreamingActive = true
                        currentActiveLiveSymbols = symbols
                        val conn = streamerClient.connectionState.value
                        if (!streamerClient.isError12Halted() &&
                            (conn == StreamerConnectionState.DISCONNECTED ||
                                conn == StreamerConnectionState.SIMULATED ||
                                conn == StreamerConnectionState.ERROR)
                        ) {
                            streamerClient.connectLive(sessionScope, symbols)
                        } else if (symbols.isNotEmpty()) {
                            streamerClient.syncEquitySubscriptions(symbols)
                        }
                    } else if (mustRemainLive) {
                        // H-5 + M-1 + M-3 Safeguard: Never downgrade LIVE mode or transient Keystore faults to SIMULATED,
                        // and keep syncing subscriptions across AUTHENTICATED / CONNECTING / RECONNECTING.
                        isLiveStreamingActive = true
                        currentActiveLiveSymbols = symbols
                        syncMustRemainLiveState(
                            authSnapshot = authSnapshot,
                            activeSymbols = symbols
                        )
                    } else {
                        isLiveStreamingActive = false
                        currentActiveLiveSymbols = emptySet()
                        if (streamerClient.connectionState.value != StreamerConnectionState.SIMULATED) {
                            streamerClient.enterSimulatedMode()
                        }
                    }
                    if (!isShuttingDown && !pendingShutdown) {
                        chandelierCoordinator.syncPollingLoop(
                            scope = sessionScope,
                            activeRules = activeInMode,
                            executionMode = mode,
                            isShuttingDown = { isShuttingDown || pendingShutdown }
                        )
                        shortDteCoordinator?.syncPollingLoop(
                            scope = sessionScope,
                            activeMode = mode,
                            platformAdapter = platformAdapter,
                            isShuttingDown = { isShuttingDown || pendingShutdown }
                        )
                    }
                } else {
                    chandelierCoordinator.stopPolling()
                    shortDteCoordinator?.stopPolling()
                    currentMustRemainLive = false
                    currentActiveLiveSymbols = emptySet()
                    releaseLocks()
                    isLiveStreamingActive = false
                    disconnectGracefullyBestEffort()
                    if (isShuttingDown || serviceSessionId.get() != expectedSessionId) return@collect
                    if (hadArmedRulesInSession &&
                        allActive.isEmpty() &&
                        !shortDteState.hasAnyMonitoringWork() &&
                        execCount == 0
                    ) {
                        shutdownAndStop(
                            expectedSessionId = expectedSessionId,
                            stopStartId = latestStartId.get()
                        )
                        return@collect
                    }
                }

                publishStatusAndOngoingNotification(expectedSessionId)
            }
        }

        // 2. Process incoming quotes through AntiStopHuntEvaluator & State Machine
        if (quotesJob?.isActive != true) {
            quotesJob = sessionScope.launch {
                streamerClient.equityQuotes.collect { quote ->
                    if (isShuttingDown || pendingShutdown) return@collect
                    runtimeCoordinator.evaluateIncomingQuote(
                        quote = quote,
                        scope = sessionScope
                    )
                    shortDteCoordinator?.onIncomingEquityQuote(
                        quote = quote,
                        scope = sessionScope,
                        platformAdapter = platformAdapter
                    )
                }
            }
        }

        // 3. 5-second Watchdog, WakeLock Renewal & Persistent Notification Refresh loop
        if (watchdogJob?.isActive != true) {
            watchdogJob = sessionScope.launch {
                while (isActive && !isShuttingDown && serviceSessionId.get() == expectedSessionId) {
                    val now = nowProvider()
                    acquireLocksIfNeeded(now)
                    probeKeystoreRecoveryIfNeeded()
                    selfHealDisconnectedStreamerIfNeeded()
                    publishStatusAndOngoingNotification(expectedSessionId)

                    val automatedRules = currentActiveRules.filter {
                        it.status == SentinelRuleStatus.ARMED && it.isAutomatedExitRule
                    }
                    val shortDteArmed = shortDteCoordinator?.daemonState?.value?.armedCountForMode(currentExecutionMode) ?: 0
                    val totalAutomatedCount = automatedRules.size + shortDteArmed
                    val alarm = disconnectWatchdog.evaluate(
                        hasArmedAutomatedRules = totalAutomatedCount > 0,
                        isLiveStreamingActive = isLiveStreamingActive,
                        connectionState = streamerClient.connectionState.value,
                        lastHeartbeatEpochMs = streamerClient.lastHeartbeatEpochMs.value,
                        nowEpochMs = now,
                        armedAutomatedRuleCount = totalAutomatedCount
                    )
                    if (alarm != null) {
                        platformAdapter.postDisconnectAlarm(alarm.reason)
                        sentinelRepository.recordAuditEvent(
                            category = "SENTINEL_DISCONNECT_ALARM",
                            severity = "CRITICAL",
                            symbol = null,
                            executionMode = currentExecutionMode.name,
                            message = alarm.reason
                        )
                    }

                    delay(watchdogIntervalMs)
                }
            }
        }
    }

    private suspend fun syncMustRemainLiveState(
        authSnapshot: StoredAuthSnapshot,
        activeSymbols: Set<String>
    ) {
        val conn = streamerClient.connectionState.value
        if (conn == StreamerConnectionState.SIMULATED) {
            disconnectGracefullyBestEffort()
        }
        if ((conn == StreamerConnectionState.AUTHENTICATED ||
                conn == StreamerConnectionState.CONNECTING ||
                conn == StreamerConnectionState.RECONNECTING) &&
            activeSymbols.isNotEmpty()
        ) {
            streamerClient.syncEquitySubscriptions(activeSymbols)
        } else if (!streamerClient.isError12Halted() &&
            authSnapshot.hasRefreshToken &&
            !authSnapshot.vaultUnavailableTransient &&
            (conn == StreamerConnectionState.DISCONNECTED ||
                conn == StreamerConnectionState.SIMULATED ||
                conn == StreamerConnectionState.ERROR)
        ) {
            streamerClient.connectLive(sessionScope, activeSymbols)
        }
    }

    private suspend fun selfHealDisconnectedStreamerIfNeeded(): Boolean {
        val activeSymbols = currentActiveLiveSymbols
        if (isShuttingDown || activeSymbols.isEmpty() || streamerClient.isError12Halted()) {
            return false
        }
        if (streamerClient.connectionState.value != StreamerConnectionState.DISCONNECTED) {
            return false
        }
        val authSnap = runCatching { credentialVault.authSnapshotFlow.value }.getOrNull()
        val hasOAuthCreds = !credentialVault.getAccessToken().isNullOrBlank() ||
            (authSnap != null && authSnap.hasRefreshToken && !authSnap.vaultUnavailableTransient)
        if (!hasOAuthCreds) {
            return false
        }
        streamerClient.connectLive(sessionScope, activeSymbols)
        return true
    }

    private fun probeKeystoreRecoveryIfNeeded(): Boolean {
        if (!currentMustRemainLive || !credentialVault.authSnapshotFlow.value.vaultUnavailableTransient) {
            return false
        }
        return runCatching { credentialVault.probeKeystoreRecovery() }.getOrDefault(false)
    }

    private fun shutdownAndStop(
        expectedSessionId: Long,
        stopStartId: Int
    ) {
        synchronized(sessionLock) {
            // H-4 Stale Teardown Guard: Check BEFORE canceling any jobs or disconnecting Streamer
            if (serviceSessionId.get() != expectedSessionId) return
            pendingShutdown = true
            isShuttingDown = true
            cancelAllJobsLocked(includeEventsAndShutdown = false)
            chandelierCoordinator.stopPolling()
            shortDteCoordinator?.stopPolling()
            shortDteCoordinator?.revokeLiveLease("Sentinel Foreground Service stopped")
            synchronized(lockSync) { hasActiveModeArmedRules = false }

            shutdownJob?.cancel()
            shutdownJob = sessionScope.launch {
                performShutdownStop(expectedSessionId = expectedSessionId, stopStartId = stopStartId)
            }
        }
    }

    private suspend fun performShutdownStop(
        expectedSessionId: Long,
        stopStartId: Int
    ) {
        val myJob = currentCoroutineContext()[Job]
        awaitActiveExecutionsDrain()
        val (capturedGen, capturedOwnerEpoch) = synchronized(sessionLock) {
            if (serviceSessionId.get() != expectedSessionId || shutdownJob !== myJob) return
            streamerClient.currentConnectionGeneration() to streamerClient.currentOwnerEpoch()
        }
        currentCoroutineContext().ensureActive()
        if (synchronized(sessionLock) { serviceSessionId.get() != expectedSessionId || shutdownJob !== myJob }) return
        disconnectGracefullyBestEffort(
            expectedGeneration = capturedGen,
            expectedOwnerEpoch = capturedOwnerEpoch
        )
        currentCoroutineContext().ensureActive()
        synchronized(sessionLock) {
            // H-1 + H-4 + M-1 Atomic Teardown Guard: Lock/foreground teardown must hold sessionLock with session check
            if (serviceSessionId.get() != expectedSessionId || shutdownJob !== myJob) return
            eventsJob?.cancel()
            eventsJob = null
            currentMustRemainLive = false
            currentActiveLiveSymbols = emptySet()
            pendingShutdown = false
            synchronized(lockSync) {
                hasActiveModeArmedRules = false
                platformAdapter.releaseLocks()
            }
            platformAdapter.stopForegroundAndRemoveNotification()
            platformAdapter.stopSelfWithStartId(stopStartId)
            shutdownJob = null
        }
    }

    private suspend fun disconnectGracefullyBestEffort(
        expectedGeneration: Long? = null,
        expectedOwnerEpoch: Long? = null
    ) {
        try {
            streamerClient.disconnectGracefully(
                expectedGeneration = expectedGeneration,
                expectedOwnerEpoch = expectedOwnerEpoch
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort disconnect; CancellationException is always propagated
        }
    }

    private suspend fun awaitActiveExecutionsDrain(): Boolean {
        val totalExecutions = if (shortDteCoordinator != null) {
            combine(
                runtimeCoordinator.activeExecutionCount,
                shortDteCoordinator.activeExecutionCount
            ) { legacyCount, shortDteCount ->
                legacyCount + shortDteCount
            }
        } else {
            runtimeCoordinator.activeExecutionCount
        }
        val currentTotal = runtimeCoordinator.activeExecutionCount.value +
            (shortDteCoordinator?.activeExecutionCount?.value ?: 0)
        if (currentTotal <= 0) return true
        val drained = withTimeoutOrNull(inFlightDrainTimeoutMs.coerceAtLeast(0L)) {
            totalExecutions.first { it <= 0 }
            true
        }
        return drained == true
    }

    private fun publishStatusAndOngoingNotification(expectedSessionId: Long? = null) {
        synchronized(sessionLock) {
            if (isShuttingDown || pendingShutdown ||
                (expectedSessionId != null && serviceSessionId.get() != expectedSessionId)
            ) {
                return
            }
            val conn = streamerClient.connectionState.value
            val session = marketSessionResolver.resolve()
            val heartbeat = streamerClient.lastHeartbeatEpochMs.value.takeIf { it > 0L }
            val activeRulesSnapshot = currentActiveRules
            val shortDteArmed = shortDteCoordinator?.daemonState?.value?.armedCountForMode(currentExecutionMode) ?: 0
            val armedCount = activeRulesSnapshot.count { it.status == SentinelRuleStatus.ARMED } + shortDteArmed

            runtimeCoordinator.updateServiceStatus {
                it.copy(
                    isServiceRunning = true,
                    connectionState = conn,
                    armedRuleCount = armedCount,
                    lastHeartbeatEpochMs = heartbeat,
                    activeSession = session,
                    disconnectReason = streamerClient.lastErrorMessage.value
                )
            }

            platformAdapter.updateOngoingNotification(
                SentinelOngoingNotificationState(
                    connectionState = conn,
                    armedCount = armedCount,
                    sessionLabel = session.shortLabel,
                    executionMode = currentExecutionMode
                )
            )
        }
    }

    private fun acquireLocksIfNeeded(nowEpochMs: Long = nowProvider()) {
        synchronized(lockSync) {
            if (isShuttingDown || !hasActiveModeArmedRules) return
            platformAdapter.acquireOrRenewLocks(
                nowEpochMs = nowEpochMs,
                wakeLockTimeoutMs = WAKELOCK_TIMEOUT_MS,
                wakeLockRenewalIntervalMs = WAKELOCK_RENEWAL_INTERVAL_MS
            )
        }
    }

    private fun releaseLocks() {
        synchronized(lockSync) {
            platformAdapter.releaseLocks()
        }
    }

    companion object {
        const val WAKELOCK_TIMEOUT_MS = 12L * 60L * 60L * 1_000L
        const val WAKELOCK_RENEWAL_INTERVAL_MS = 6L * 60L * 60L * 1_000L
        const val WATCHDOG_INTERVAL_MS = 5_000L
        const val IN_FLIGHT_DRAIN_TIMEOUT_MS = 20_000L
    }
}
