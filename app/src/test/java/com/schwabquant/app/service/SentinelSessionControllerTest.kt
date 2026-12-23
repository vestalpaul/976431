package com.schwabquant.app.service

import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierState
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.api.SchwabTraderApi
import com.schwabquant.app.data.remote.dto.StreamerInfoDto
import com.schwabquant.app.data.remote.dto.UserPreferenceDto
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.SchwabStreamerClient
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.usecase.AntiStopHuntEvaluator
import com.schwabquant.app.domain.usecase.DisconnectWatchdogEvaluator
import com.schwabquant.app.domain.usecase.MarketSessionResolver
import com.schwabquant.app.domain.usecase.MarketSessionWindow
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import com.schwabquant.app.domain.usecase.SentinelExecutionOutcome
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.IOException
import java.math.BigDecimal
import java.time.Clock
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

@OptIn(ExperimentalCoroutinesApi::class)
class SentinelSessionControllerTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    @Test
    fun `Path A enterForeground failure triggers fast-stop, releases locks, calls stopSelf(startId), and disconnects Streamer with captured epochs`() = runBlocking {
        val adapter = InMemorySentinelPlatformAdapter().apply { enterForegroundResult = false }
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.AUTHENTICATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { currentConnectionGeneration() } returns 11L
            every { currentOwnerEpoch() } returns 5L
            coEvery { disconnectGracefully(any(), any()) } returns Unit
        }
        val controller = createController(
            streamerClient = mockStreamer,
            platformAdapter = adapter
        )
        try {
            val res = controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 42)
            assertEquals(SentinelStartResult.START_NOT_STICKY, res)
            assertEquals(listOf(42), adapter.stopSelfStartIds)
            assertFalse(adapter.wakeLockHeld)
            assertFalse(adapter.wifiLockHeld)
            awaitCondition { adapter.stopSelfStartIds.isNotEmpty() }
            coVerify(timeout = 2_000, exactly = 1) {
                mockStreamer.disconnectGracefully(expectedGeneration = 11L, expectedOwnerEpoch = 5L)
            }
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `START_EXPLICIT clears Error 12 halt on both fresh start and running resume whereas START_STICKY_RESTART preserves halt`() = runBlocking {
        val okHttp = OkHttpClient()
        val connectAttempts = AtomicInteger(0)
        val traderApi = mockk<SchwabTraderApi> {
            coEvery { getUserPreference() } coAnswers {
                connectAttempts.incrementAndGet()
                throw IOException("Offline test endpoint")
            }
        }
        val vault = FakeCredentialVault(
            accessToken = "live-tok",
            initialSnapshot = defaultAuthSnapshot(hasAccessToken = true, hasRefreshToken = true)
        )
        val client = SchwabStreamerClient(
            okHttpClient = okHttp,
            json = json,
            traderApi = traderApi,
            tokenRefreshCoordinator = null,
            credentialVault = vault,
            nowProvider = { 100_000L }
        )
        val rule = sampleRule(id = 1L, symbol = "GOOG", executionMode = ExecutionMode.SHADOW)
        val repo = InMemorySentinelRepository(listOf(rule))
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = client,
            sentinelRepository = repo,
            credentialVault = vault,
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            },
            platformAdapter = adapter,
            watchdogIntervalMs = 50L
        )
        try {
            // 1. OS START_STICKY_RESTART on fresh start MUST preserve Error 12 halt and NOT connect
            client.processIncomingMessage("""{"notify":[{"code":12,"msg":"CLOSE_CONNECTION"}]}""", 1_000L)
            assertTrue(client.isError12Halted())

            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_STICKY_RESTART, 1))
            val sessionAfterSticky = controller.currentSessionId()
            assertEquals(1L, sessionAfterSticky)
            delay(120L)
            assertTrue(client.isError12Halted(), "OS START_STICKY_RESTART must preserve Error 12 halt")
            assertEquals(0, connectAttempts.get())

            // 2. OS START_STICKY_RESTART while already running MUST preserve sessionId AND Error 12 halt
            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_STICKY_RESTART, 2))
            assertEquals(sessionAfterSticky, controller.currentSessionId())
            assertEquals(2, controller.latestStartId())
            delay(80L)
            assertTrue(client.isError12Halted())
            assertEquals(0, connectAttempts.get())

            // 3. Explicit START_EXPLICIT while already running in Error 12 keeps sessionId, clears halt, and reconnects
            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_EXPLICIT, 3))
            assertEquals(sessionAfterSticky, controller.currentSessionId())
            awaitCondition { connectAttempts.get() >= 1 }
            assertFalse(client.isError12Halted())

            // 4. Stop and simulate another Error 12 before fresh START_EXPLICIT
            controller.onStartCommand(SentinelCommand.STOP, 4)
            awaitCondition { adapter.stopSelfStartIds.contains(4) }
            client.processIncomingMessage("""{"notify":[{"code":12,"msg":"CLOSE_CONNECTION"}]}""", 2_000L)
            assertTrue(client.isError12Halted())
            val attemptsBeforeFresh = connectAttempts.get()
            val ownerBeforeFresh = client.currentOwnerEpoch()

            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_EXPLICIT, 5))
            assertEquals(sessionAfterSticky + 1L, controller.currentSessionId())
            assertEquals(ownerBeforeFresh + 1L, client.currentOwnerEpoch())
            assertFalse(client.isError12Halted())
            awaitCondition { connectAttempts.get() > attemptsBeforeFresh }
        } finally {
            controller.onDestroy()
            client.disconnect()
            okHttp.connectionPool.evictAll()
            okHttp.dispatcher.executorService.shutdown()
        }
    }

    @Test
    fun `overlapping START_EXPLICIT while startupJob or monitoringJob is active preserves serviceSessionId`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val recoverGate = CompletableDeferred<Unit>()
        val repo = mockk<SentinelRepository>(relaxed = true) {
            coEvery { getRulesByStatus(SentinelRuleStatus.EXECUTING) } coAnswers {
                recoverGate.await()
                emptyList()
            }
            every { observeActiveRules() } returns MutableStateFlow(emptyList())
        }
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            sentinelRepository = repo,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 10)
            runCurrent()
            val initialSession = controller.currentSessionId()
            assertEquals(1L, initialSession)

            // Overlapping start while startupJob is awaiting orphan recovery -> NO session bump
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 11)
            runCurrent()
            assertEquals(initialSession, controller.currentSessionId())
            assertEquals(11, controller.latestStartId())

            // Release startup recovery so monitoringJob runs, then send another overlapping start
            recoverGate.complete(Unit)
            runCurrent()
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 12)
            runCurrent()
            assertEquals(initialSession, controller.currentSessionId())
            assertEquals(12, controller.latestStartId())
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `orphan EXECUTING recovery runs sequentially before monitoring and eager eventsJob acks disconnect alarm`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val orphanedRule = sampleRule(
            id = 88L,
            symbol = "NVDA",
            status = SentinelRuleStatus.EXECUTING,
            executionMode = ExecutionMode.LIVE
        )
        val repo = InMemorySentinelRepository(listOf(orphanedRule))
        val adapter = InMemorySentinelPlatformAdapter()
        val observeSubscribed = CompletableDeferred<Unit>()
        val wrappedRepo = object : SentinelRepository by repo {
            override fun observeActiveRules(): Flow<List<SentinelRule>> {
                observeSubscribed.complete(Unit)
                return repo.observeActiveRules()
            }
        }
        val controller = createController(
            sentinelRepository = wrappedRepo,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()

            assertTrue(observeSubscribed.isCompleted)
            assertEquals(SentinelRuleStatus.UNFILLED_ESCALATED, repo.getRuleById(88L)?.status)
            assertTrue(adapter.disconnectAlarms.any { it.contains("NVDA") })
            assertTrue(repo.auditEvents.any { it.category == "SENTINEL_ORPHANED_EXECUTING_RECOVERED" })
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `shutdown awaits 20s drain and TrackedRuntimeEvent ack before disconnectGracefully and stopSelf, and restart supersedes stale shutdown`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val armedRule = sampleRule(
            id = 42L,
            symbol = "GOOG",
            triggerPrice = BigDecimal("270.00"),
            holdSeconds = 0,
            minConsecutiveTicks = 1,
            executionMode = ExecutionMode.SHADOW
        )
        val repo = InMemorySentinelRepository(listOf(armedRule))
        val execGate = CompletableDeferred<Unit>()
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true) {
            every { getActiveRuleIds() } returns emptySet()
            coEvery {
                executeTriggeredRule(rule = armedRule, quote = any(), session = any(), any(), any())
            } coAnswers {
                execGate.await()
                SentinelExecutionOutcome.Filled(
                    ruleId = armedRule.id,
                    orderId = "SHADOW-42",
                    fillPrice = BigDecimal("269.00"),
                    executionMode = ExecutionMode.SHADOW,
                    message = "Filled GOOG"
                )
            }
        }
        val quotesFlow = MutableSharedFlow<LiveEquityQuote>(extraBufferCapacity = 8)
        val genCounter = AtomicLong(7L)
        val ownerCounter = AtomicLong(0L)
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns quotesFlow
            every { currentConnectionGeneration() } answers { genCounter.get() }
            every { currentOwnerEpoch() } answers { ownerCounter.get() }
            every { advanceOwnerEpoch() } answers { ownerCounter.incrementAndGet() }
            coEvery { disconnectGracefully(any(), any()) } returns Unit
        }
        val runtimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = repo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.parse("2026-02-05T15:00:00Z"), MarketSessionResolver.NY_ZONE)),
            executionStateMachine = executionStateMachine,
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            }
        )
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = repo,
            runtimeCoordinator = runtimeCoordinator,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.parse("2026-02-05T15:00:00Z"), MarketSessionResolver.NY_ZONE)),
            platformAdapter = adapter,
            ioDispatcher = dispatcher,
            inFlightDrainTimeoutMs = 20_000L
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 10)
            runCurrent()

            // Trigger in-flight execution via Streamer quote
            quotesFlow.emit(LiveEquityQuote("GOOG", bidPrice = 269.00, askPrice = 269.10, securityStatus = "Normal", receivedAtEpochMs = 1_000L))
            runCurrent()
            assertEquals(1, runtimeCoordinator.activeExecutionCount.value)

            // Request STOP while execution is active -> must NOT disconnect or stopSelf yet
            controller.onStartCommand(SentinelCommand.STOP, startId = 11)
            runCurrent()
            assertTrue(adapter.stopSelfStartIds.isEmpty())
            assertEquals(0, adapter.stopForegroundCount.get())
            coVerify(exactly = 0) { mockStreamer.disconnectGracefully(7L, 1L) }

            // Case 1: Superseding START_EXPLICIT mid-drain bumps sessionId & ownerEpoch -> old STOP becomes stale and MUST NOT disconnect or stopSelf
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 12)
            runCurrent()
            assertEquals(2L, controller.currentSessionId())
            assertEquals(2L, ownerCounter.get())

            execGate.complete(Unit)
            runCurrent()
            assertTrue(adapter.fillNotifications.any { it.first == 42L && it.second == "GOOG" })
            assertTrue(adapter.stopSelfStartIds.isEmpty(), "Stale shutdown must NEVER stopSelf after restart")
            coVerify(exactly = 0) { mockStreamer.disconnectGracefully(7L, 1L) }

            // Case 2: Fresh STOP when activeExecutionCount == 0 completes cleanly with exact epochs and stopSelf(13)
            controller.onStartCommand(SentinelCommand.STOP, startId = 13)
            runCurrent()
            coVerify(exactly = 1) { mockStreamer.disconnectGracefully(7L, 2L) }
            assertEquals(listOf(13), adapter.stopSelfStartIds)
            assertEquals(1, adapter.stopForegroundCount.get())
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `bounded drain timeout unblocks shutdown when execution stalls`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val armedRule = sampleRule(
            id = 43L,
            symbol = "SPY",
            triggerPrice = BigDecimal("550.00"),
            holdSeconds = 0,
            minConsecutiveTicks = 1,
            executionMode = ExecutionMode.SHADOW
        )
        val repo = InMemorySentinelRepository(listOf(armedRule))
        val stuckGate = CompletableDeferred<Unit>()
        val executionStateMachine = mockk<SentinelExecutionStateMachine>(relaxed = true) {
            every { getActiveRuleIds() } returns emptySet()
            coEvery { executeTriggeredRule(any(), any(), any(), any(), any()) } coAnswers {
                stuckGate.await()
                SentinelExecutionOutcome.AlreadyInProgress(43L)
            }
        }
        val quotesFlow = MutableSharedFlow<LiveEquityQuote>(extraBufferCapacity = 8)
        val ownerCounter = AtomicLong(0L)
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns quotesFlow
            every { currentConnectionGeneration() } returns 9L
            every { currentOwnerEpoch() } answers { ownerCounter.get() }
            every { advanceOwnerEpoch() } answers { ownerCounter.incrementAndGet() }
            coEvery { disconnectGracefully(any(), any()) } returns Unit
        }
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = repo,
            executionStateMachine = executionStateMachine,
            marketSessionResolver = MarketSessionResolver(Clock.fixed(Instant.parse("2026-02-05T15:00:00Z"), MarketSessionResolver.NY_ZONE)),
            platformAdapter = adapter,
            ioDispatcher = dispatcher,
            inFlightDrainTimeoutMs = 500L
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            quotesFlow.emit(LiveEquityQuote("SPY", bidPrice = 549.00, askPrice = 549.10, securityStatus = "Normal", receivedAtEpochMs = 1_000L))
            runCurrent()

            controller.onStartCommand(SentinelCommand.STOP, startId = 2)
            advanceTimeBy(400L)
            runCurrent()
            assertTrue(adapter.stopSelfStartIds.isEmpty())

            advanceTimeBy(200L)
            runCurrent()
            assertEquals(listOf(2), adapter.stopSelfStartIds)
            coVerify(exactly = 1) { mockStreamer.disconnectGracefully(9L, 1L) }
        } finally {
            stuckGate.cancel()
            controller.onDestroy()
        }
    }

    @Test
    fun `WakeLock and WifiLock balance across armed rule transitions, 6h renewal, mode switch, and async shutdown`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val shadowRule = sampleRule(id = 10L, symbol = "GOOG", executionMode = ExecutionMode.SHADOW)
        val repo = InMemorySentinelRepository(listOf(shadowRule))
        val modeFlow = MutableStateFlow(ExecutionMode.SHADOW)
        val isLiveFlow = MutableStateFlow(false)
        val nowMs = AtomicLong(1_000_000L)
        val adapter = InMemorySentinelPlatformAdapter()

        val controller = createController(
            sentinelRepository = repo,
            preferences = mockk(relaxed = true) {
                every { executionMode } returns modeFlow
                every { isLiveMode } returns isLiveFlow
            },
            platformAdapter = adapter,
            ioDispatcher = dispatcher,
            nowProvider = { nowMs.get() },
            watchdogIntervalMs = 5_000L
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            assertTrue(adapter.wakeLockHeld)
            assertTrue(adapter.wifiLockHeld)
            assertEquals(1, adapter.wakeLockAcquireCount)
            assertEquals(1, adapter.wifiLockAcquireCount)

            // Advance 6h -> watchdog renews WakeLock
            nowMs.set(1_000_000L + SentinelSessionController.WAKELOCK_RENEWAL_INTERVAL_MS)
            advanceTimeBy(5_000L)
            runCurrent()
            assertEquals(2, adapter.wakeLockAcquireCount)
            assertEquals(1, adapter.wakeLockReleaseCount)

            // Switch to LIVE mode where 0 LIVE rules are armed -> locks must release cleanly
            modeFlow.value = ExecutionMode.LIVE
            isLiveFlow.value = true
            runCurrent()
            assertFalse(adapter.wakeLockHeld)
            assertFalse(adapter.wifiLockHeld)
            assertEquals(2, adapter.wakeLockReleaseCount)
            assertEquals(1, adapter.wifiLockReleaseCount)

            // Explicit STOP after lock release keeps locks released
            controller.onStartCommand(SentinelCommand.STOP, startId = 2)
            runCurrent()
            assertFalse(adapter.wakeLockHeld)
            assertFalse(adapter.wifiLockHeld)
            assertEquals(listOf(2), adapter.stopSelfStartIds)
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `MockWebServer and real Streamer transient Keystore fault syncs subscriptions, watchdog probes Keystore recovery and self-heals disconnect`() = runBlocking {
        val outboundFrames = CopyOnWriteArrayList<String>()
        val sockets = CopyOnWriteArrayList<WebSocket>()
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        sockets.add(webSocket)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        outboundFrames.add(text)
                        if (text.contains("\"LOGIN\"")) {
                            webSocket.send(
                                """{"response":[{"service":"ADMIN","command":"LOGIN","content":{"code":0,"msg":"server=s1;status=PN"}}]}"""
                            )
                        }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(code, reason)
                    }
                })
        }
        server.start()

        val okHttp = OkHttpClient()
        val traderApi = mockk<SchwabTraderApi> {
            coEvery { getUserPreference() } returns UserPreferenceDto(
                streamerInfo = listOf(
                    StreamerInfoDto(
                        streamerSocketUrl = "ws://${server.hostName}:${server.port}/ws",
                        schwabClientCustomerId = "cust-1",
                        schwabClientCorrelId = "corr-1",
                        schwabClientChannel = "IO",
                        schwabClientFunctionId = "APIAPP"
                    )
                )
            )
        }
        val probeCalls = AtomicInteger(0)
        val allowRecovery = AtomicBoolean(false)
        val initialSnap = defaultAuthSnapshot(
            hasAccessToken = false,
            hasRefreshToken = true,
            vaultUnavailableTransient = true
        )
        lateinit var vault: FakeCredentialVault
        vault = FakeCredentialVault(
            accessToken = null,
            initialSnapshot = initialSnap,
            onProbeRecovery = {
                probeCalls.incrementAndGet()
                if (allowRecovery.get()) {
                    vault.currentAccessToken = "live-tok"
                    true
                } else {
                    false
                }
            }
        )
        val client = SchwabStreamerClient(
            okHttpClient = okHttp,
            json = json,
            traderApi = traderApi,
            tokenRefreshCoordinator = null,
            credentialVault = vault,
            nowProvider = { 100_000L }
        )
        val repo = InMemorySentinelRepository(
            listOf(sampleRule(id = 1L, symbol = "GOOG", executionMode = ExecutionMode.LIVE))
        )
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = client,
            sentinelRepository = repo,
            credentialVault = vault,
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.LIVE)
                every { isLiveMode } returns MutableStateFlow(true)
            },
            platformAdapter = adapter,
            watchdogIntervalMs = 40L
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            // Exercise syncMustRemainLiveState while accessToken == null & vaultUnavailableTransient == true
            awaitCondition { probeCalls.get() >= 1 }
            delay(80L)
            assertFalse(
                client.connectionState.value == StreamerConnectionState.SIMULATED,
                "Transient Keystore fault with LIVE rule must never downgrade Streamer to SIMULATED"
            )

            allowRecovery.set(true)
            awaitCondition { client.connectionState.value == StreamerConnectionState.AUTHENTICATED }
            awaitCondition { probeCalls.get() >= 2 && !vault.authSnapshotFlow.value.vaultUnavailableTransient }

            // Adding a second armed symbol while authenticated syncs SPY subscription
            repo.upsertRule(sampleRule(id = 2L, symbol = "SPY", executionMode = ExecutionMode.LIVE))
            awaitCondition { outboundFrames.any { it.contains("SPY") } }

            // Force unexpected disconnect -> watchdog self-heals reconnect automatically
            outboundFrames.clear()
            client.disconnectGracefully()
            awaitCondition { client.connectionState.value == StreamerConnectionState.DISCONNECTED }
            awaitCondition { client.connectionState.value == StreamerConnectionState.AUTHENTICATED }
        } finally {
            controller.onDestroy()
            client.disconnect()
            sockets.forEach { runCatching { it.close(1000, "done") } }
            okHttp.connectionPool.evictAll()
            okHttp.dispatcher.executorService.shutdown()
            runCatching { server.shutdown() }
        }
    }

    @Test
    fun `watchdog posts disconnect alarm and logs CRITICAL audit when live Streamer heartbeat is silent`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val armedRule = sampleRule(id = 1L, symbol = "GOOG", executionMode = ExecutionMode.LIVE)
        val repo = InMemorySentinelRepository(listOf(armedRule))
        val nowMs = AtomicLong(100_000L)
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.AUTHENTICATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(50_000L) // 50s silent > 30s default
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            coEvery { syncEquitySubscriptions(any()) } just Runs
        }
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = repo,
            credentialVault = FakeCredentialVault("live-tok", defaultAuthSnapshot(hasAccessToken = true, hasRefreshToken = true)),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.LIVE)
                every { isLiveMode } returns MutableStateFlow(true)
            },
            platformAdapter = adapter,
            ioDispatcher = dispatcher,
            nowProvider = { nowMs.get() },
            watchdogIntervalMs = 5_000L
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            advanceTimeBy(5_000L)
            runCurrent()

            assertEquals(1, adapter.disconnectAlarms.size)
            assertTrue(adapter.disconnectAlarms.single().contains("silent", ignoreCase = true))
            assertTrue(repo.auditEvents.any { it.category == "SENTINEL_DISCONNECT_ALARM" && it.severity == "CRITICAL" })
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `DISARM_ALL disarms only active mode rules, clears trackers, logs audit, drains active execution, and stops`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val shadowRule = sampleRule(id = 10L, symbol = "SPY", executionMode = ExecutionMode.SHADOW)
        val liveRule = sampleRule(id = 11L, symbol = "GOOG", executionMode = ExecutionMode.LIVE)
        val repo = InMemorySentinelRepository(listOf(shadowRule, liveRule))
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            sentinelRepository = repo,
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            },
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()

            val res = controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 9)
            assertEquals(SentinelStartResult.START_NOT_STICKY, res)
            runCurrent()

            assertEquals(SentinelRuleStatus.PAUSED, repo.getRuleById(10L)?.status)
            assertEquals(SentinelRuleStatus.ARMED, repo.getRuleById(11L)?.status)
            assertTrue(repo.auditEvents.any { it.category == "SENTINEL_DISARM_ALL" && it.executionMode == ExecutionMode.SHADOW.name })
            assertEquals(listOf(9), adapter.stopSelfStartIds)
            assertEquals(1, adapter.stopForegroundCount.get())
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `auto-shutdown triggers when all active rules clear after being armed, and onDestroy resets status`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val shadowRule = sampleRule(id = 20L, symbol = "AAPL", executionMode = ExecutionMode.SHADOW)
        val repo = InMemorySentinelRepository(listOf(shadowRule))
        val adapter = InMemorySentinelPlatformAdapter()
        val runtimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = repo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(),
            executionStateMachine = mockk(relaxed = true),
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            }
        )
        val controller = createController(
            sentinelRepository = repo,
            runtimeCoordinator = runtimeCoordinator,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 5)
            runCurrent()
            assertTrue(runtimeCoordinator.serviceStatus.value.isServiceRunning)

            // Deleting the last armed rule causes hadArmedRulesInSession auto-shutdown with latestStartId = 5
            repo.deleteRule(20L)
            runCurrent()
            assertEquals(listOf(5), adapter.stopSelfStartIds)
        } finally {
            controller.onDestroy()
        }
        assertFalse(runtimeCoordinator.serviceStatus.value.isServiceRunning)
        assertEquals(StreamerConnectionState.DISCONNECTED, runtimeCoordinator.serviceStatus.value.connectionState)
        assertEquals(0, runtimeCoordinator.serviceStatus.value.armedRuleCount)
    }

    @Test
    fun `onDestroy during suspended disconnectGracefully keeps isServiceRunning false and emits zero post-destroy notifications`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val disconnectEntered = CompletableDeferred<Unit>()
        val disconnectGate = CompletableDeferred<Unit>()
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            every { currentConnectionGeneration() } returns 3L
            every { currentOwnerEpoch() } returns 1L
            coEvery { disconnectGracefully(any(), any()) } coAnswers {
                disconnectEntered.complete(Unit)
                withContext(NonCancellable) {
                    disconnectGate.await()
                }
            }
        }
        val repo = InMemorySentinelRepository(listOf(sampleRule(id = 1L, symbol = "GOOG")))
        val runtimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = repo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(),
            executionStateMachine = mockk(relaxed = true) {
                every { getActiveRuleIds() } returns emptySet()
            },
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            }
        )
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = repo,
            runtimeCoordinator = runtimeCoordinator,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            assertTrue(runtimeCoordinator.serviceStatus.value.isServiceRunning)

            controller.onStartCommand(SentinelCommand.STOP, startId = 2)
            runCurrent()
            assertTrue(disconnectEntered.isCompleted)

            adapter.ongoingNotifications.clear()
            controller.onDestroy()
            disconnectGate.complete(Unit)
            runCurrent()

            assertFalse(runtimeCoordinator.serviceStatus.value.isServiceRunning)
            assertTrue(adapter.ongoingNotifications.isEmpty())
            assertTrue(adapter.stopSelfStartIds.isEmpty())
            assertEquals(0, adapter.stopForegroundCount.get())
        } finally {
            disconnectGate.complete(Unit)
            controller.onDestroy()
        }
    }

    @Test
    fun `stale session N cancelled during disconnectGracefully does not tear down superseding session N plus 1`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val disconnectEntered = CompletableDeferred<Unit>()
        val disconnectGate = CompletableDeferred<Unit>()
        val ownerCounter = AtomicLong(0L)
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            every { currentConnectionGeneration() } returns 5L
            every { currentOwnerEpoch() } answers { ownerCounter.get() }
            every { advanceOwnerEpoch() } answers { ownerCounter.incrementAndGet() }
            coEvery { disconnectGracefully(any(), any()) } coAnswers {
                val ownerEpoch = secondArg<Long?>()
                if (ownerEpoch == 1L) {
                    disconnectEntered.complete(Unit)
                    withContext(NonCancellable) {
                        disconnectGate.await()
                    }
                }
            }
        }
        val repo = InMemorySentinelRepository(listOf(sampleRule(id = 2L, symbol = "SPY")))
        val runtimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = repo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(),
            executionStateMachine = mockk(relaxed = true) {
                every { getActiveRuleIds() } returns emptySet()
            },
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            }
        )
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = repo,
            runtimeCoordinator = runtimeCoordinator,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            val sessionN = controller.currentSessionId()
            assertEquals(1L, sessionN)

            controller.onStartCommand(SentinelCommand.STOP, startId = 2)
            runCurrent()
            assertTrue(disconnectEntered.isCompleted)

            // Superseding start launches session N + 1 while session N is suspended in disconnectGracefully
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 3)
            runCurrent()
            assertEquals(sessionN + 1L, controller.currentSessionId())

            disconnectGate.complete(Unit)
            runCurrent()

            assertEquals(sessionN + 1L, controller.currentSessionId())
            assertTrue(runtimeCoordinator.serviceStatus.value.isServiceRunning)
            assertTrue(adapter.stopSelfStartIds.isEmpty())
            assertEquals(0, adapter.stopForegroundCount.get())
        } finally {
            disconnectGate.complete(Unit)
            controller.onDestroy()
        }
    }

    @Test
    fun `STOP followed by DISARM_ALL while suspended in disconnectGracefully does not prematurely cancel eventsJob or teardown`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val stopDisconnectEntered = CompletableDeferred<Unit>()
        val stopDisconnectGate = CompletableDeferred<Unit>()
        val disconnectCalls = AtomicInteger(0)
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            every { currentConnectionGeneration() } returns 8L
            every { currentOwnerEpoch() } returns 1L
            coEvery { disconnectGracefully(any(), any()) } coAnswers {
                if (disconnectCalls.incrementAndGet() == 1) {
                    stopDisconnectEntered.complete(Unit)
                    withContext(NonCancellable) {
                        stopDisconnectGate.await()
                    }
                }
            }
        }
        val baseRepo = InMemorySentinelRepository(listOf(sampleRule(id = 10L, symbol = "AAPL")))
        val disarmEntered = CompletableDeferred<Unit>()
        val disarmGate = CompletableDeferred<Unit>()
        val gatedRepo = object : SentinelRepository by baseRepo {
            override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) {
                disarmEntered.complete(Unit)
                disarmGate.await()
                baseRepo.disarmAllRules(executionMode, note)
            }
        }
        val runtimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = gatedRepo,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = MarketSessionResolver(),
            executionStateMachine = mockk(relaxed = true) {
                every { getActiveRuleIds() } returns emptySet()
            },
            alertBuilder = OvernightAlertBuilder(),
            preferences = mockk(relaxed = true) {
                every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
                every { isLiveMode } returns MutableStateFlow(false)
            }
        )
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = gatedRepo,
            runtimeCoordinator = runtimeCoordinator,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()

            controller.onStartCommand(SentinelCommand.STOP, startId = 2)
            runCurrent()
            assertTrue(stopDisconnectEntered.isCompleted)

            controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 3)
            runCurrent()
            assertTrue(disarmEntered.isCompleted)

            // Unblock cancelled STOP's disconnectGracefully while DISARM_ALL is still disarming
            stopDisconnectGate.complete(Unit)
            runCurrent()
            assertEquals(0, adapter.stopForegroundCount.get())
            assertTrue(adapter.stopSelfStartIds.isEmpty())

            // Prove eventsJob was NOT prematurely cancelled by the stale STOP job
            baseRepo.upsertRule(sampleRule(id = 99L, symbol = "NVDA", status = SentinelRuleStatus.EXECUTING))
            runtimeCoordinator.recoverOrphanedExecutingRules()
            runCurrent()
            assertTrue(adapter.disconnectAlarms.any { it.contains("NVDA") })

            // Now allow DISARM_ALL to finish and verify clean final teardown
            disarmGate.complete(Unit)
            runCurrent()
            assertEquals(SentinelRuleStatus.PAUSED, baseRepo.getRuleById(10L)?.status)
            assertEquals(1, adapter.stopForegroundCount.get())
            assertEquals(listOf(3), adapter.stopSelfStartIds)
        } finally {
            stopDisconnectGate.complete(Unit)
            disarmGate.complete(Unit)
            controller.onDestroy()
        }
    }

    @Test
    fun `DISARM_ALL completes shutdown cleanly when preferences executionMode throws IOException`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val failExecutionModeRead = AtomicBoolean(false)
        val modeState = MutableStateFlow(ExecutionMode.SHADOW)
        val executionModeFlow = flow {
            if (failExecutionModeRead.get()) {
                throw IOException("DataStore read failure")
            }
            modeState.collect(this)
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns executionModeFlow
            every { isLiveMode } returns MutableStateFlow(false)
        }
        val shadowRule = sampleRule(id = 30L, symbol = "MSFT", executionMode = ExecutionMode.SHADOW)
        val repo = InMemorySentinelRepository(listOf(shadowRule))
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            sentinelRepository = repo,
            preferences = prefs,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            assertTrue(adapter.wakeLockHeld)
            assertTrue(adapter.wifiLockHeld)

            failExecutionModeRead.set(true)
            val res = controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 9)
            assertEquals(SentinelStartResult.START_NOT_STICKY, res)
            runCurrent()

            assertEquals(SentinelRuleStatus.PAUSED, repo.getRuleById(30L)?.status)
            assertFalse(adapter.wakeLockHeld)
            assertFalse(adapter.wifiLockHeld)
            assertEquals(1, adapter.stopForegroundCount.get())
            assertEquals(listOf(9), adapter.stopSelfStartIds)
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `DISARM_ALL completes shutdown cleanly when disarmAllActiveModeRules throws IOException`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val mockCoordinator = mockk<SentinelRuntimeCoordinator>(relaxed = true) {
            every { activeExecutionCount } returns MutableStateFlow(0)
            every { trackedRuntimeEvents } returns MutableSharedFlow()
            coEvery { recoverOrphanedExecutingRules() } returns emptyList()
            coEvery { disarmAllActiveModeRules(any(), any(), any()) } throws IOException("Disarm failure")
        }
        val repo = InMemorySentinelRepository(listOf(sampleRule(id = 31L, symbol = "QQQ")))
        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            sentinelRepository = repo,
            runtimeCoordinator = mockCoordinator,
            platformAdapter = adapter,
            ioDispatcher = dispatcher
        )
        try {
            controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1)
            runCurrent()
            assertTrue(adapter.wakeLockHeld)
            assertTrue(adapter.wifiLockHeld)

            val res = controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 10)
            assertEquals(SentinelStartResult.START_NOT_STICKY, res)
            runCurrent()

            assertFalse(adapter.wakeLockHeld)
            assertFalse(adapter.wifiLockHeld)
            assertEquals(1, adapter.stopForegroundCount.get())
            assertEquals(listOf(10), adapter.stopSelfStartIds)

            // Scope remained healthy and can accept a subsequent start
            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 11))
            runCurrent()
            assertEquals(2L, controller.currentSessionId())
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `armed Short-DTE work keeps service alive, counts in ongoing notification, and DISARM_ALL revokes lease and drains`() = runBlocking {
        val adapter = InMemorySentinelPlatformAdapter()
        val shortDteState = MutableStateFlow(
            ShortDteDaemonState(
                shadowArmed = true,
                activeProfileSymbols = setOf("SPY", "QQQ")
            )
        )
        val shortDteExecCount = MutableStateFlow(0)
        val shortDteCoordinator = mockk<ShortDteSentinelCoordinator>(relaxed = true) {
            every { daemonState } returns shortDteState
            every { activeExecutionCount } returns shortDteExecCount
        }
        val mockStreamer = mockk<SchwabStreamerClient>(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            every { currentConnectionGeneration() } returns 1L
            every { currentOwnerEpoch() } returns 1L
            coEvery { disconnectGracefully(any(), any()) } returns Unit
        }
        val controller = createController(
            streamerClient = mockStreamer,
            sentinelRepository = InMemorySentinelRepository(emptyList()),
            platformAdapter = adapter,
            shortDteCoordinator = shortDteCoordinator
        )
        try {
            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1))
            awaitCondition { adapter.wakeLockHeld && adapter.ongoingNotifications.any { it.armedCount >= 1 } }
            assertTrue(adapter.ongoingNotifications.any { it.armedCount == 1 })
            verify(atLeast = 1) {
                shortDteCoordinator.syncPollingLoop(any(), ExecutionMode.SHADOW, adapter, any())
            }

            // DISARM_ALL must stop polling, revoke live lease, and stop cleanly
            shortDteExecCount.value = 1
            val disarmRes = controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 2)
            assertEquals(SentinelStartResult.START_NOT_STICKY, disarmRes)
            verify(atLeast = 1) { shortDteCoordinator.stopPolling() }
            verify(atLeast = 1) { shortDteCoordinator.revokeLiveLease(any()) }
            assertEquals(0, adapter.stopForegroundCount.get())

            // Drain completes when Short-DTE activeExecutionCount reaches 0
            shortDteExecCount.value = 0
            awaitCondition { adapter.stopForegroundCount.get() == 1 }
            assertEquals(listOf(2), adapter.stopSelfStartIds)
        } finally {
            controller.onDestroy()
        }
    }

    @Test
    fun `H-3 real ShortDteSentinelCoordinator drains in-flight execution cleanly on STOP and DISARM_ALL without cancellation`() = runBlocking {
        val tempDir = java.nio.file.Files.createTempDirectory("shortdte-h3-drain").toFile()
        val occ = com.schwabquant.app.core.quant.OccSymbolFormatter()
        val dCur = java.time.LocalDate.of(2026, 6, 10)
        val expThu = java.time.LocalDate.of(2026, 6, 11)
        val asOfSec = com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar.toEpochSeconds(dCur, java.time.LocalTime.of(10, 0))
        val clockMs = asOfSec * 1_000L
        val longOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))

        val marketDataRepo = mockk<com.schwabquant.app.domain.repository.MarketDataRepository>(relaxed = true)
        val orderRepo = mockk<com.schwabquant.app.domain.repository.OrderRepository>(relaxed = true)
        val portfolioRepo = mockk<com.schwabquant.app.domain.repository.PortfolioRepository>(relaxed = true) {
            every { observeAccountSummary(any()) } returns flowOf(null)
        }
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { isLiveMode } returns MutableStateFlow(false)
        }
        val spyBars = listOf(
            com.schwabquant.app.core.quant.ChartCandle(asOfSec - 300L, 600.0, 600.5, 599.0, 599.4, 1500L)
        )
        val crashedChain = com.schwabquant.app.core.quant.ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 599.4,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                com.schwabquant.app.core.quant.ParsedOptionContract(
                    symbol = longOcc,
                    isCall = false,
                    strike = 599.0,
                    expirationDate = expThu,
                    dte = 1,
                    bid = 1.00,
                    ask = 1.04,
                    mid = 1.02,
                    last = 1.02,
                    openInterest = 4000,
                    volume = 2000,
                    iv = 0.22,
                    delta = -0.52,
                    gamma = 0.05,
                    thetaPerDay = -0.18,
                    vegaPer1Pct = 0.10,
                    rhoPer1Pct = 0.01,
                    intrinsicValue = 0.0,
                    extrinsicValue = 1.02,
                    spreadWidthPct = 0.04,
                    greeksFromBlackScholesFallback = false
                )
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = clockMs
        )
        coEvery { marketDataRepo.getChartCandles(any(), any(), any(), any(), any(), any(), any()) } returns Result.failure(
            NoSuchElementException("Optional auxiliary feed omitted")
        )
        coEvery { marketDataRepo.getChartCandles("SPY", any(), any(), any(), any(), any(), any()) } returns Result.success(
            com.schwabquant.app.domain.model.ChartCandlesResult("SPY", com.schwabquant.app.core.quant.ChartTimeframe.M5, spyBars, com.schwabquant.app.domain.model.MarketDataOrigin.DEMO)
        )
        coEvery { marketDataRepo.getSingleTickerOptionChain("SPY", any(), any(), any(), any()) } returns Result.success(
            com.schwabquant.app.domain.model.OptionChainResult("SPY", crashedChain, com.schwabquant.app.domain.model.MarketDataOrigin.DEMO)
        )
        coEvery { orderRepo.getWorkingOrders(any()) } returns Result.success(emptyList())

        val submitEntered = CompletableDeferred<Unit>()
        val submitGate = CompletableDeferred<Unit>()
        val cancellations = java.util.concurrent.atomic.AtomicInteger(0)
        val completed = java.util.concurrent.atomic.AtomicInteger(0)
        coEvery { orderRepo.submitOrder(any(), true, any(), any()) } coAnswers {
            submitEntered.complete(Unit)
            try {
                submitGate.await()
                completed.incrementAndGet()
                Result.success(
                    com.schwabquant.app.domain.model.OrderSubmissionResult(
                        orderId = "SHADOW-DRAIN-1",
                        executionMode = ExecutionMode.SHADOW,
                        status = "FILLED",
                        message = "Filled",
                        submittedAtEpochMs = clockMs,
                        fillPrice = BigDecimal("1.00")
                    )
                )
            } catch (ce: kotlinx.coroutines.CancellationException) {
                cancellations.incrementAndGet()
                throw ce
            }
        }

        val configRepo = com.schwabquant.app.data.repository.ShortDteConfigRepositoryImpl(
            storageFile = java.io.File(tempDir, "profiles.json"),
            ioDispatcher = Dispatchers.IO,
            nowEpochMsProvider = { clockMs }
        )
        val runtimeStore = com.schwabquant.app.data.repository.ShortDteRuntimeStore(
            storageFile = java.io.File(tempDir, "runtime_state.json"),
            ioDispatcher = Dispatchers.IO
        )
        val realShortDte = ShortDteSentinelCoordinator(
            preferences = prefs,
            shortDteConfigRepository = configRepo,
            marketDataRepository = marketDataRepo,
            portfolioRepository = portfolioRepo,
            orderRepository = orderRepo,
            sentinelRepository = InMemorySentinelRepository(emptyList()),
            credentialVault = FakeCredentialVault(null, defaultAuthSnapshot()),
            liveLeaseManager = com.schwabquant.app.core.security.ShortDteLiveLeaseManager { clockMs },
            runtimeStore = runtimeStore,
            evaluator = com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator(),
            layer1Engine = com.schwabquant.app.core.quant.shortdte.ShortDteLayer1RegimeEngine(),
            layer3Engine = com.schwabquant.app.core.quant.shortdte.ShortDteLayer3ExecutionEngine(),
            lifecycleEngine = com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine(),
            orderDraftBuilder = com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder(),
            ioDispatcher = Dispatchers.IO,
            computeDispatcher = Dispatchers.Default,
            nowEpochMsProvider = { clockMs },
            cancelConfirmTimeoutMs = 50L,
            cancelPollIntervalMs = 5L,
            exitFillTimeoutMs = 50L,
            exitFillPollIntervalMs = 5L,
            quoteEvalDebounceMs = 0L,
            autoStartWatchers = false
        )
        realShortDte.armShadow().getOrThrow()
        realShortDte.trackManualOpenPosition(
            ExecutionMode.SHADOW,
            com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition(
                tradeId = "DRAIN_POS_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = com.schwabquant.app.core.quant.shortdte.TradeDirection.PUT,
                entryTimestampEpochSeconds = asOfSec - 600L,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = longOcc,
                expiration = expThu,
                entryFillPrice = 4.00,
                initialContracts = 1,
                remainingContracts = 1,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0
            )
        )

        val adapter = InMemorySentinelPlatformAdapter()
        val controller = createController(
            sentinelRepository = InMemorySentinelRepository(emptyList()),
            preferences = prefs,
            platformAdapter = adapter,
            shortDteCoordinator = realShortDte
        )
        try {
            assertEquals(SentinelStartResult.START_STICKY, controller.onStartCommand(SentinelCommand.START_EXPLICIT, startId = 1))
            withTimeout(5_000L) { submitEntered.await() }
            assertEquals(1, realShortDte.activeExecutionCount.value)

            // Send STOP and DISARM_ALL while submitOrder is suspended mid-flight
            assertEquals(SentinelStartResult.START_NOT_STICKY, controller.onStartCommand(SentinelCommand.STOP, startId = 2))
            delay(100L)
            assertEquals(0, cancellations.get())
            assertEquals(0, adapter.stopForegroundCount.get())
            assertTrue(adapter.stopSelfStartIds.isEmpty())

            assertEquals(SentinelStartResult.START_NOT_STICKY, controller.onStartCommand(SentinelCommand.DISARM_ALL, startId = 3))
            delay(100L)
            assertEquals(0, cancellations.get())
            assertEquals(0, adapter.stopForegroundCount.get())
            assertTrue(adapter.stopSelfStartIds.isEmpty())

            // Allow suspended exit to finish -> drains cleanly to activeExecutionCount == 0, THEN stops foreground/self
            submitGate.complete(Unit)
            awaitCondition(timeoutMs = 5_000L) {
                realShortDte.activeExecutionCount.value == 0 && adapter.stopForegroundCount.get() == 1
            }
            assertEquals(0, cancellations.get())
            assertEquals(1, completed.get())
            assertTrue(realShortDte.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
            assertEquals(listOf(3), adapter.stopSelfStartIds)
        } finally {
            submitGate.complete(Unit)
            realShortDte.stopWatchers()
            controller.onDestroy()
            tempDir.deleteRecursively()
        }
    }

    private fun createController(
        streamerClient: SchwabStreamerClient = mockk(relaxed = true) {
            every { connectionState } returns MutableStateFlow(StreamerConnectionState.SIMULATED)
            every { lastHeartbeatEpochMs } returns MutableStateFlow(0L)
            every { lastErrorMessage } returns MutableStateFlow(null)
            every { equityQuotes } returns MutableSharedFlow()
            every { isError12Halted() } returns false
            every { currentConnectionGeneration() } returns 1L
            every { currentOwnerEpoch() } returns 1L
            coEvery { disconnectGracefully(any(), any()) } returns Unit
        },
        sentinelRepository: SentinelRepository = InMemorySentinelRepository(emptyList()),
        executionStateMachine: SentinelExecutionStateMachine = mockk(relaxed = true) {
            every { getActiveRuleIds() } returns emptySet()
        },
        marketSessionResolver: MarketSessionResolver = MarketSessionResolver(),
        preferences: AppPreferencesDataStore = mockk(relaxed = true) {
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { isLiveMode } returns MutableStateFlow(false)
        },
        runtimeCoordinator: SentinelRuntimeCoordinator = SentinelRuntimeCoordinator(
            sentinelRepository = sentinelRepository,
            antiStopHuntEvaluator = AntiStopHuntEvaluator(),
            marketSessionResolver = marketSessionResolver,
            executionStateMachine = executionStateMachine,
            alertBuilder = OvernightAlertBuilder(),
            preferences = preferences
        ),
        chandelierCoordinator: SentinelChandelierCoordinator = mockk(relaxed = true),
        disconnectWatchdog: DisconnectWatchdogEvaluator = DisconnectWatchdogEvaluator(),
        credentialVault: CredentialVault = FakeCredentialVault(null, defaultAuthSnapshot()),
        platformAdapter: SentinelPlatformAdapter = InMemorySentinelPlatformAdapter(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        nowProvider: () -> Long = { System.currentTimeMillis() },
        watchdogIntervalMs: Long = 5_000L,
        inFlightDrainTimeoutMs: Long = SentinelSessionController.IN_FLIGHT_DRAIN_TIMEOUT_MS,
        shortDteCoordinator: ShortDteSentinelCoordinator? = null
    ): SentinelSessionController = SentinelSessionController(
        streamerClient = streamerClient,
        sentinelRepository = sentinelRepository,
        runtimeCoordinator = runtimeCoordinator,
        chandelierCoordinator = chandelierCoordinator,
        marketSessionResolver = marketSessionResolver,
        disconnectWatchdog = disconnectWatchdog,
        credentialVault = credentialVault,
        preferences = preferences,
        platformAdapter = platformAdapter,
        ioDispatcher = ioDispatcher,
        nowProvider = nowProvider,
        watchdogIntervalMs = watchdogIntervalMs,
        inFlightDrainTimeoutMs = inFlightDrainTimeoutMs,
        shortDteCoordinator = shortDteCoordinator
    )

    private suspend fun awaitCondition(timeoutMs: Long = 3_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(15L)
            }
        }
    }

    private fun sampleRule(
        id: Long,
        symbol: String,
        status: SentinelRuleStatus = SentinelRuleStatus.ARMED,
        executionMode: ExecutionMode = ExecutionMode.SHADOW,
        triggerPrice: BigDecimal = BigDecimal("250.00"),
        holdSeconds: Int = 15,
        minConsecutiveTicks: Int = 3
    ) = SentinelRule(
        id = id,
        symbol = symbol,
        ruleType = SentinelRuleType.LONG_STOP_LOSS,
        triggerPrice = triggerPrice,
        quantity = 10,
        holdSeconds = holdSeconds,
        minConsecutiveTicks = minConsecutiveTicks,
        status = status,
        executionMode = executionMode
    )

    private fun defaultAuthSnapshot(
        hasAccessToken: Boolean = false,
        hasRefreshToken: Boolean = false,
        vaultUnavailableTransient: Boolean = false
    ) = StoredAuthSnapshot(
        hasAppCredentials = true,
        hasAccessToken = hasAccessToken,
        hasRefreshToken = hasRefreshToken,
        accessTokenExpiresAtEpochMs = if (hasAccessToken) Long.MAX_VALUE else 0L,
        refreshTokenIssuedAtEpochMs = if (hasRefreshToken) 1L else 0L,
        primaryAccountHash = "HASH-1",
        maskedAccountNumber = "••••1234",
        callbackUrl = CredentialVault.DEFAULT_CALLBACK_URL,
        vaultCorruptionDetected = false,
        vaultUnavailableTransient = vaultUnavailableTransient
    )

    private data class ActionableNotificationRecord(
        val category: SentinelActionableNotificationCategory,
        val ruleId: Long,
        val title: String,
        val executionMode: ExecutionMode
    )

    private class InMemorySentinelPlatformAdapter : SentinelPlatformAdapter {
        private val lock = Any()
        var enterForegroundResult: Boolean = true
        val ongoingNotifications = CopyOnWriteArrayList<SentinelOngoingNotificationState>()
        val disconnectAlarms = CopyOnWriteArrayList<String>()
        val fillNotifications = CopyOnWriteArrayList<Triple<Long, String, String>>()
        val actionableNotifications = CopyOnWriteArrayList<ActionableNotificationRecord>()
        var wakeLockHeld: Boolean = false
        var wifiLockHeld: Boolean = false
        var wakeLockAcquireCount: Int = 0
        var wakeLockReleaseCount: Int = 0
        var wifiLockAcquireCount: Int = 0
        var wifiLockReleaseCount: Int = 0
        var wakeLockAcquiredAtEpochMs: Long = 0L
        val stopForegroundCount = AtomicInteger(0)
        val stopSelfStartIds = CopyOnWriteArrayList<Int>()

        override fun enterForeground(state: SentinelOngoingNotificationState): Boolean {
            if (!enterForegroundResult) return false
            ongoingNotifications.add(state)
            return true
        }

        override fun updateOngoingNotification(state: SentinelOngoingNotificationState) {
            ongoingNotifications.add(state)
        }

        override fun postDisconnectAlarm(reason: String) {
            disconnectAlarms.add(reason)
        }

        override fun postExecutionFillNotification(ruleId: Long, symbol: String, body: String) {
            fillNotifications.add(Triple(ruleId, symbol, body))
        }

        override fun postActionableOrderNotification(
            category: SentinelActionableNotificationCategory,
            ruleId: Long,
            title: String,
            body: String,
            actionLabel: String,
            draft: OrderDraft,
            executionMode: ExecutionMode
        ) {
            actionableNotifications.add(ActionableNotificationRecord(category, ruleId, title, executionMode))
        }

        override fun acquireOrRenewLocks(
            nowEpochMs: Long,
            wakeLockTimeoutMs: Long,
            wakeLockRenewalIntervalMs: Long
        ) = synchronized(lock) {
            if (!wakeLockHeld || (nowEpochMs - wakeLockAcquiredAtEpochMs) >= wakeLockRenewalIntervalMs) {
                if (wakeLockHeld) wakeLockReleaseCount++
                wakeLockHeld = true
                wakeLockAcquireCount++
                wakeLockAcquiredAtEpochMs = nowEpochMs
            }
            if (!wifiLockHeld) {
                wifiLockHeld = true
                wifiLockAcquireCount++
            }
        }

        override fun releaseLocks() = synchronized(lock) {
            if (wakeLockHeld) {
                wakeLockHeld = false
                wakeLockReleaseCount++
            }
            if (wifiLockHeld) {
                wifiLockHeld = false
                wifiLockReleaseCount++
            }
            wakeLockAcquiredAtEpochMs = 0L
        }

        override fun stopForegroundAndRemoveNotification() {
            stopForegroundCount.incrementAndGet()
        }

        override fun stopSelfWithStartId(startId: Int) {
            stopSelfStartIds.add(startId)
        }
    }

    private data class RecordedAudit(
        val category: String,
        val severity: String,
        val symbol: String?,
        val executionMode: String,
        val message: String
    )

    private class InMemorySentinelRepository(initialRules: List<SentinelRule>) : SentinelRepository {
        private val store = linkedMapOf<Long, SentinelRule>().apply {
            initialRules.forEach { put(it.id, it) }
        }
        private val rulesFlow = MutableStateFlow(store.values.toList())
        private val activeFlow = MutableStateFlow(store.values.filter { it.status == SentinelRuleStatus.ARMED })
        val auditEvents = CopyOnWriteArrayList<RecordedAudit>()

        private fun publish() {
            rulesFlow.value = store.values.toList()
            activeFlow.value = store.values.filter { it.status == SentinelRuleStatus.ARMED }
        }

        override fun observeRules(): Flow<List<SentinelRule>> = rulesFlow
        override fun observeArmedRules(): Flow<List<SentinelRule>> = activeFlow
        override suspend fun getRuleById(ruleId: Long): SentinelRule? = store[ruleId]
        override suspend fun getArmedRulesOnce(): List<SentinelRule> =
            store.values.filter { it.status == SentinelRuleStatus.ARMED }
        override suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule> =
            store.values.filter { it.status == status }
        override suspend fun upsertRule(rule: SentinelRule): Long {
            val id = if (rule.id > 0L) rule.id else (store.keys.maxOrNull() ?: 0L) + 1L
            store[id] = rule.copy(id = id)
            publish()
            return id
        }
        override suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus) {
            store[ruleId]?.let { store[ruleId] = it.copy(status = status) }
            publish()
        }
        override suspend fun updateRuleStatusWithNote(
            ruleId: Long,
            status: SentinelRuleStatus,
            note: String?,
            lastSubmittedOrderId: String?
        ) {
            store[ruleId]?.let {
                store[ruleId] = it.copy(
                    status = status,
                    lastTriggerNote = note,
                    lastSubmittedOrderId = lastSubmittedOrderId ?: it.lastSubmittedOrderId
                )
            }
            publish()
        }
        override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) {
            store.replaceAll { _, rule ->
                if (rule.status == SentinelRuleStatus.ARMED && rule.executionMode == executionMode) {
                    rule.copy(status = SentinelRuleStatus.PAUSED, lastTriggerNote = note)
                } else {
                    rule
                }
            }
            publish()
        }
        override suspend fun deleteRule(ruleId: Long) {
            store.remove(ruleId)
            publish()
        }
        override suspend fun recordAuditEvent(
            category: String,
            severity: String,
            symbol: String?,
            executionMode: String,
            message: String,
            metadataJson: String?
        ) {
            auditEvents.add(RecordedAudit(category, severity, symbol, executionMode, message))
        }
    }

    private class FakeCredentialVault(
        accessToken: String?,
        initialSnapshot: StoredAuthSnapshot,
        private val onProbeRecovery: () -> Boolean = { false }
    ) : CredentialVault {
        @Volatile
        var currentAccessToken: String? = accessToken
        private val snapshotFlow = MutableStateFlow(initialSnapshot)
        override val authSnapshotFlow: StateFlow<StoredAuthSnapshot> = snapshotFlow
        override fun saveAppCredentials(appKey: String, appSecret: String, callbackUrl: String) {}
        override fun getAppKey(): String = "k"
        override fun getAppSecret(): String = "s"
        override fun getCallbackUrl(): String = CredentialVault.DEFAULT_CALLBACK_URL
        override fun saveInitialOAuthGrant(accessToken: String, refreshToken: String, accessExpiresInSeconds: Long, nowEpochMs: Long) {}
        override fun saveRefreshedAccessToken(accessToken: String, rotatedRefreshToken: String?, accessExpiresInSeconds: Long, nowEpochMs: Long) {}
        override fun getAccessToken(): String? = currentAccessToken
        override fun getRefreshToken(): String? = if (snapshotFlow.value.hasRefreshToken) "live-ref" else null
        override fun getAccessTokenExpiresAtEpochMs(): Long = snapshotFlow.value.accessTokenExpiresAtEpochMs
        override fun getRefreshTokenIssuedAtEpochMs(): Long = snapshotFlow.value.refreshTokenIssuedAtEpochMs
        override fun savePrimaryAccount(accountHash: String, maskedAccountNumber: String?) {}
        override fun getPrimaryAccountHash(): String? = snapshotFlow.value.primaryAccountHash
        override fun getMaskedAccountNumber(): String? = snapshotFlow.value.maskedAccountNumber
        override fun isVaultCorrupted(): Boolean = false
        override fun probeKeystoreRecovery(): Boolean {
            val recovered = onProbeRecovery()
            if (recovered) {
                snapshotFlow.value = snapshotFlow.value.copy(
                    vaultUnavailableTransient = false,
                    hasAccessToken = !currentAccessToken.isNullOrBlank()
                )
            }
            return recovered
        }
        override fun clearTokensOnly() {}
        override fun wipeAllCredentials() {}
    }
}
