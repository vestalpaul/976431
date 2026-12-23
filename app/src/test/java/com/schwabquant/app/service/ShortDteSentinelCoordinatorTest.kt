package com.schwabquant.app.service

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.PersistedShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer1RegimeEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer3ExecutionEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteRuntimeStorePayload
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.ShortDteLiveLeaseManager
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.data.remote.streamer.StreamerConnectionState
import com.schwabquant.app.data.repository.ShortDteConfigRepositoryImpl
import com.schwabquant.app.data.repository.ShortDteRuntimeStore
import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderStatusSnapshot
import com.schwabquant.app.domain.model.OrderSubmissionResult
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.WorkingOrder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.math.BigDecimal
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDteSentinelCoordinatorTest {

    @TempDir
    lateinit var tempDir: Path

    private val occ = OccSymbolFormatter()
    private val dPrev = LocalDate.of(2026, 6, 9)
    private val dCur = LocalDate.of(2026, 6, 10)
    private val expThu = LocalDate.of(2026, 6, 11)
    private val asOfSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 0))

    private var clockMs: Long = asOfSec * 1_000L
    private lateinit var executionModeFlow: MutableStateFlow<ExecutionMode>
    private lateinit var isLiveModeFlow: MutableStateFlow<Boolean>
    private lateinit var authSnapshotFlow: MutableStateFlow<StoredAuthSnapshot>
    private lateinit var preferences: AppPreferencesDataStore
    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var portfolioRepository: PortfolioRepository
    private lateinit var orderRepository: OrderRepository
    private lateinit var sentinelRepository: SentinelRepository
    private lateinit var credentialVault: CredentialVault
    private lateinit var configRepository: ShortDteConfigRepositoryImpl
    private lateinit var runtimeStore: ShortDteRuntimeStore
    private lateinit var liveLeaseManager: ShortDteLiveLeaseManager
    private lateinit var adapter: RecordingPlatformAdapter

    @BeforeEach
    fun setUp() {
        clockMs = asOfSec * 1_000L
        executionModeFlow = MutableStateFlow(ExecutionMode.SHADOW)
        isLiveModeFlow = MutableStateFlow(false)
        authSnapshotFlow = MutableStateFlow(
            StoredAuthSnapshot(
                hasAppCredentials = true,
                hasAccessToken = true,
                hasRefreshToken = true,
                accessTokenExpiresAtEpochMs = clockMs + 3_600_000L,
                refreshTokenIssuedAtEpochMs = clockMs,
                primaryAccountHash = "LIVE_HASH_999",
                maskedAccountNumber = "****999",
                callbackUrl = CredentialVault.DEFAULT_CALLBACK_URL
            )
        )
        preferences = mockk(relaxed = true) {
            every { executionMode } returns executionModeFlow
            every { isLiveMode } returns isLiveModeFlow
        }
        marketDataRepository = mockk(relaxed = true) {
            coEvery {
                getChartCandles(any(), ChartTimeframe.D1, any(), any(), any(), any(), any())
            } returns Result.failure(IllegalStateException("D1 candles not stubbed"))
        }
        portfolioRepository = mockk(relaxed = true) {
            every { observeAccountSummary(any()) } returns flowOf(null)
        }
        orderRepository = mockk(relaxed = true) {
            coEvery { getWorkingOrders(any()) } returns Result.success(emptyList())
        }
        sentinelRepository = mockk(relaxed = true)
        credentialVault = mockk(relaxed = true) {
            every { authSnapshotFlow } returns this@ShortDteSentinelCoordinatorTest.authSnapshotFlow
            every { getPrimaryAccountHash() } answers {
                this@ShortDteSentinelCoordinatorTest.authSnapshotFlow.value.primaryAccountHash
            }
        }
        adapter = RecordingPlatformAdapter()
    }

    private fun createCoordinator(
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        autoStartWatchers: Boolean = false
    ): ShortDteSentinelCoordinator {
        configRepository = ShortDteConfigRepositoryImpl(
            storageFile = File(tempDir.toFile(), "profiles.json"),
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { clockMs }
        )
        runtimeStore = ShortDteRuntimeStore(
            storageFile = File(tempDir.toFile(), "runtime_state.json"),
            ioDispatcher = dispatcher
        )
        liveLeaseManager = ShortDteLiveLeaseManager(nowEpochMsProvider = { clockMs })
        return ShortDteSentinelCoordinator(
            preferences = preferences,
            shortDteConfigRepository = configRepository,
            marketDataRepository = marketDataRepository,
            portfolioRepository = portfolioRepository,
            orderRepository = orderRepository,
            sentinelRepository = sentinelRepository,
            credentialVault = credentialVault,
            liveLeaseManager = liveLeaseManager,
            runtimeStore = runtimeStore,
            evaluator = ShortDteStrategyEvaluator(),
            layer1Engine = ShortDteLayer1RegimeEngine(),
            layer3Engine = ShortDteLayer3ExecutionEngine(),
            lifecycleEngine = ShortDtePositionLifecycleEngine(),
            orderDraftBuilder = ShortDteOrderDraftBuilder(),
            ioDispatcher = dispatcher,
            computeDispatcher = dispatcher,
            nowEpochMsProvider = { clockMs },
            cancelConfirmTimeoutMs = 50L,
            cancelPollIntervalMs = 5L,
            exitFillTimeoutMs = 50L,
            exitFillPollIntervalMs = 5L,
            quoteEvalDebounceMs = 0L,
            autoStartWatchers = autoStartWatchers
        )
    }

    @Test
    fun `SHADOW full lifecycle auto-enters on closed 5m bar, persists, scales out T1, and flattens on stop`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val submittedTickets = mutableListOf<OrderTicket>()
            coEvery { orderRepository.submitOrder(any(), true, any(), any()) } coAnswers {
                val ticket = firstArg<OrderTicket>()
                submittedTickets.add(ticket)
                Result.success(
                    OrderSubmissionResult(
                        orderId = "SHADOW-${submittedTickets.size}",
                        executionMode = ExecutionMode.SHADOW,
                        status = "FILLED",
                        message = "Paper filled",
                        submittedAtEpochMs = clockMs,
                        fillPrice = ticket.limitPrice
                    )
                )
            }

            // Use only SPY to make lifecycle assertions deterministic
            val spyOnlyProfile = ShortDteStrategyProfile(
                id = "custom_spy_only",
                name = "SPY Only",
                isBuiltIn = false,
                updatedAtEpochMillis = clockMs,
                config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(primarySymbols = listOf("SPY"))
            )
            configRepository.upsertCustomProfile(spyOnlyProfile).getOrThrow()
            configRepository.setActiveProfile(spyOnlyProfile.id).getOrThrow()
            coordinator.armShadow().getOrThrow()
            assertEquals(ShortDteArmingStatus.SHADOW_AUTO, coordinator.daemonState.value.armingStatusForMode(ExecutionMode.SHADOW))

            stubMarketFeeds(origin = MarketDataOrigin.DEMO)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = true)
            advanceUntilIdle()

            assertEquals(1, submittedTickets.size)
            assertEquals("SHADOW_PAPER", submittedTickets[0].accountHash)
            val openAfterEntry = coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty()
            assertEquals(1, openAfterEntry.size)
            val pos = openAfterEntry.single().position

            // Verify persisted on disk
            val persisted = runtimeStore.load()
            assertTrue(persisted.shadowArmed)
            assertEquals(1, persisted.shadowOpenPositions.size)

            // Move option price up to hit T1 gain -> scale-out
            if (pos.initialContracts >= 2) {
                stubMarketFeeds(
                    origin = MarketDataOrigin.DEMO,
                    chainOverride = buildChain(put599Bid = 6.50, put599Ask = 6.54)
                )
                clockMs += 300_000L
                coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = false)
                advanceUntilIdle()
                val afterT1 = coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty()
                assertTrue(afterT1.isEmpty() || afterT1.single().position.t1Done)
            }

            // Crash option bid: post-T1 runner hits BREAKEVEN_STOP (isFullStop = false) and flattens cleanly
            stubMarketFeeds(
                origin = MarketDataOrigin.DEMO,
                chainOverride = buildChain(put599Bid = 0.50, put599Ask = 0.54)
            )
            clockMs += 300_000L
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
            val riskAfterPostT1Stop = coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.SHADOW]
            assertNotNull(riskAfterPostT1Stop)
            assertEquals(if (pos.initialContracts >= 2) 0 else 1, riskAfterPostT1Stop!!.consecutiveFullStops)

            // Fresh position with no T1 hits HARD_PREMIUM_STOP (isFullStop = true) and records full stop + loss
            val directStopPos = sampleOpenPos("SHAD_HARD_STOP_1")
            coordinator.trackManualOpenPosition(ExecutionMode.SHADOW, directStopPos)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
            val riskAfterHardStop = coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.SHADOW]
            assertNotNull(riskAfterHardStop)
            assertTrue(riskAfterHardStop!!.consecutiveFullStops >= 1)
            assertTrue(riskAfterHardStop.dailyRealizedPnlUsd < 0.0)
        }

    @Test
    fun `LIVE blocks unleased entry, and with valid RAM lease cleans conflicting option order before exit`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true

            // 1. Unleased LIVE entry must submit 0 orders
            stubMarketFeeds(origin = MarketDataOrigin.LIVE)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = true)
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }

            // 2. Grant valid RAM lease and seed open LIVE position
            val lease = liveLeaseManager.grantLiveLease(
                rawAccountHash = "LIVE_HASH_999",
                profile = configRepository.activeProfile.value,
                nowEpochMs = clockMs
            ).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            val longOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))
            val openPos = OpenShortDtePosition(
                tradeId = "LIVE_POS_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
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
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, openPos)

            val conflictingOrder = WorkingOrder(
                orderId = "CONFLICT_77",
                executionMode = ExecutionMode.LIVE,
                symbol = longOcc,
                underlyingSymbol = "SPY",
                strategyType = "SINGLE",
                orderType = "LIMIT",
                session = "NORMAL",
                duration = "DAY",
                status = "WORKING",
                limitPrice = "4.50",
                stopPrice = null,
                fillPrice = null,
                quantity = 1,
                legsSummary = "STC 1x $longOcc",
                submittedAtEpochMs = clockMs - 60_000L,
                filledAtEpochMs = null,
                assetType = "OPTION",
                legSymbols = setOf(longOcc),
                hasOptionLegs = true,
                hasEquityLegs = false
            )
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(listOf(conflictingOrder))
            coEvery { orderRepository.cancelOrder("LIVE_HASH_999", "CONFLICT_77", ExecutionMode.LIVE) } returns Result.success(Unit)
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "CONFLICT_77") } returns Result.success(
                OrderStatusSnapshot(orderId = "CONFLICT_77", status = "CANCELED", filledQuantity = 0.0, remainingQuantity = 0.0)
            )
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult(
                    orderId = "EXIT_88",
                    executionMode = ExecutionMode.LIVE,
                    status = "WORKING",
                    message = "Submitted",
                    submittedAtEpochMs = clockMs,
                    fillPrice = null
                )
            )
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "EXIT_88") } returns Result.success(
                OrderStatusSnapshot(orderId = "EXIT_88", status = "FILLED", filledQuantity = 1.0, remainingQuantity = 0.0)
            )

            // Trigger HARD_PREMIUM_STOP
            stubMarketFeeds(
                origin = MarketDataOrigin.LIVE,
                chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { orderRepository.cancelOrder("LIVE_HASH_999", "CONFLICT_77", ExecutionMode.LIVE) }
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }
            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
            val risk = coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE]
            assertNotNull(risk)
            assertEquals(1, risk!!.consecutiveFullStops)
            assertTrue(risk.dailyRealizedPnlUsd < 0.0)
        }

    @Test
    fun `simulated OS process restart reloads LIVE position with empty lease and escalates stop without submitting order`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val preRestartStore = ShortDteRuntimeStore(
                storageFile = File(tempDir.toFile(), "runtime_state.json"),
                ioDispatcher = dispatcher
            )
            val longOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))
            val persistedPos = OpenShortDtePosition(
                tradeId = "RESTART_LIVE_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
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
            preRestartStore.save(
                ShortDteRuntimeStorePayload(
                    schemaVersion = 1,
                    shadowArmed = false,
                    liveOpenPositions = listOf(PersistedShortDtePosition.fromDomain(persistedPos))
                )
            )

            // Fresh coordinator & fresh empty RAM lease manager simulate OS restart
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true
            stubMarketFeeds(
                origin = MarketDataOrigin.LIVE,
                chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04)
            )

            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            // Must submit 0 orders, preserve open position, emit escalation & critical alert
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
            assertEquals(1, coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().size)
            val escalations = coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty()
            assertEquals(1, escalations.size)
            assertEquals("RESTART_LIVE_1", escalations.single().tradeId)
            assertTrue(adapter.shortDteAlerts.any { it.isCritical && it.title.contains("HARD_PREMIUM_STOP") })
        }

    @Test
    fun `anti-chase cancel on quote spike and automatic lease revocation on lockout, profile edit, mode flip, and OAuth clear`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher, autoStartWatchers = true)
            try {
                // 1. Arm LIVE lease
                executionModeFlow.value = ExecutionMode.LIVE
                isLiveModeFlow.value = true
                advanceUntilIdle()
                val lease1 = liveLeaseManager.grantLiveLease(
                    "LIVE_HASH_999",
                    configRepository.activeProfile.value,
                    clockMs
                ).getOrThrow()
                assertTrue(coordinator.armLiveWithLease(lease1.leaseId).isSuccess)
                advanceUntilIdle()
                assertNotNull(coordinator.daemonState.value.liveLease)

                // Profile edit revokes lease
                val editedProfile = ShortDteStrategyProfile(
                    id = "custom_edited",
                    name = "Edited",
                    isBuiltIn = false,
                    updatedAtEpochMillis = clockMs,
                    config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
                        risk = ShortDtePresetCatalog.CONFIG9_TIER13.risk.copy(putAllocPct = 0.012)
                    )
                )
                configRepository.upsertCustomProfile(editedProfile).getOrThrow()
                configRepository.setActiveProfile(editedProfile.id).getOrThrow()
                advanceUntilIdle()
                assertNull(liveLeaseManager.activeLease.value)

                // 2. Mode flip revokes lease
                val lease2 = liveLeaseManager.grantLiveLease(
                    "LIVE_HASH_999",
                    configRepository.activeProfile.value,
                    clockMs
                ).getOrThrow()
                assertTrue(coordinator.armLiveWithLease(lease2.leaseId).isSuccess)
                executionModeFlow.value = ExecutionMode.SHADOW
                isLiveModeFlow.value = false
                advanceUntilIdle()
                assertNull(liveLeaseManager.activeLease.value)

                // 3. OAuth invalidation revokes lease
                executionModeFlow.value = ExecutionMode.LIVE
                isLiveModeFlow.value = true
                advanceUntilIdle()
                val lease3 = liveLeaseManager.grantLiveLease(
                    "LIVE_HASH_999",
                    configRepository.activeProfile.value,
                    clockMs
                ).getOrThrow()
                assertTrue(coordinator.armLiveWithLease(lease3.leaseId).isSuccess)
                authSnapshotFlow.value = authSnapshotFlow.value.copy(
                    hasAccessToken = false,
                    hasRefreshToken = false,
                    vaultUnavailableTransient = false
                )
                advanceUntilIdle()
                assertNull(liveLeaseManager.activeLease.value)

                // 4. 2nd consecutive full stop (GLOBAL_LOCKOUT) revokes lease
                authSnapshotFlow.value = authSnapshotFlow.value.copy(hasAccessToken = true, hasRefreshToken = true)
                advanceUntilIdle()
                val lease4 = liveLeaseManager.grantLiveLease(
                    "LIVE_HASH_999",
                    configRepository.activeProfile.value,
                    clockMs
                ).getOrThrow()
                assertTrue(coordinator.armLiveWithLease(lease4.leaseId).isSuccess)
                val p1 = sampleOpenPos("STOP_1")
                val p2 = sampleOpenPos("STOP_2")
                coordinator.trackManualOpenPosition(ExecutionMode.LIVE, p1)
                coordinator.trackManualOpenPosition(ExecutionMode.LIVE, p2)
                coordinator.closeManualPosition(ExecutionMode.LIVE, "STOP_1", 1.0, true, editedProfile.config, dCur)
                assertNotNull(liveLeaseManager.activeLease.value)
                coordinator.closeManualPosition(ExecutionMode.LIVE, "STOP_2", 1.0, true, editedProfile.config, dCur)
                assertNull(liveLeaseManager.activeLease.value)

                // 5. Anti-chase quote spike (> 0.15%) cancels working SHADOW entry
                executionModeFlow.value = ExecutionMode.SHADOW
                isLiveModeFlow.value = false
                advanceUntilIdle()
                coordinator.armShadow().getOrThrow()
                coEvery { orderRepository.submitOrder(any(), true, any(), any()) } returns Result.success(
                    OrderSubmissionResult(
                        orderId = "SHADOW-WORK-1",
                        executionMode = ExecutionMode.SHADOW,
                        status = "WORKING",
                        message = "Working",
                        submittedAtEpochMs = clockMs,
                        fillPrice = null
                    )
                )
                coEvery { orderRepository.getOrderStatus("SHADOW_PAPER", "SHADOW-WORK-1") } returnsMany listOf(
                    Result.success(OrderStatusSnapshot("SHADOW-WORK-1", "WORKING", 0.0, 1.0)),
                    Result.success(OrderStatusSnapshot("SHADOW-WORK-1", "CANCELED", 0.0, 0.0))
                )
                coEvery { orderRepository.cancelOrder("SHADOW_PAPER", "SHADOW-WORK-1", ExecutionMode.SHADOW) } returns Result.success(Unit)
                stubMarketFeeds(origin = MarketDataOrigin.DEMO)
                coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = true)
                advanceUntilIdle()
                assertEquals(1, coordinator.daemonState.value.pendingEntriesByMode[ExecutionMode.SHADOW].orEmpty().size)

                // Quote moves > 0.15% away from ~599.40 -> 601.50 (~0.35%)
                coordinator.onIncomingEquityQuote(
                    quote = LiveEquityQuote(
                        symbol = "SPY",
                        bidPrice = 601.48,
                        askPrice = 601.52,
                        lastPrice = 601.50,
                        receivedAtEpochMs = clockMs + 5_000L
                    ),
                    scope = this,
                    platformAdapter = adapter
                )
                advanceUntilIdle()
                coVerify(exactly = 1) {
                    orderRepository.cancelOrder("SHADOW_PAPER", "SHADOW-WORK-1", ExecutionMode.SHADOW)
                }
                assertTrue(coordinator.daemonState.value.pendingEntriesByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
            } finally {
                coordinator.stopWatchers()
            }
        }

    @Test
    fun `C-1 timed-out LIVE runner lock, exit, and scale-out lock automation against duplicate orders and reconcile late fills`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true

            val lease = liveLeaseManager.grantLiveLease(
                rawAccountHash = "LIVE_HASH_999",
                profile = configRepository.activeProfile.value,
                nowEpochMs = clockMs
            ).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            // 1. Timed-out LIVE runner lock (SELL_TO_OPEN)
            val longOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))
            val runnerPos = OpenShortDtePosition(
                tradeId = "LIVE_LOCK_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = asOfSec - 600L,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = longOcc,
                expiration = expThu,
                entryFillPrice = 1.50,
                initialContracts = 2,
                remainingContracts = 1,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0,
                t1Done = true,
                t2Done = true,
                breakevenStopActive = true
            )
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, runnerPos)
            val lockChain = ParsedOptionChain(
                symbol = "SPY",
                underlyingPrice = 594.0,
                chainVolatility = 0.22,
                riskFreeRate = 0.045,
                contracts = listOf(
                    opt(false, 595.0, 2.10, 2.12, -0.45, 6000, 0.05),
                    opt(false, 599.0, 6.00, 6.04, -0.78, 4000, 0.05)
                ),
                atm30DayIv = 0.22,
                fetchedAtEpochMs = clockMs
            )
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = lockChain)
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(emptyList())
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult("LOCK-ORD-1", ExecutionMode.LIVE, "SUBMITTED", "Submitted", clockMs, null)
            )
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "LOCK-ORD-1") } returns Result.success(
                OrderStatusSnapshot("LOCK-ORD-1", "WORKING", 0.0, 1.0)
            )

            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }
            val lockEsc = coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().single()
            assertEquals("LOCK-ORD-1", lockEsc.priorWorkingOrderId)
            assertEquals("LOCK-ORD-1", lockEsc.orderDraft.replacePriorOrderId)
            assertTrue(lockEsc.orderDraft.isEscalatedReprice)
            assertEquals(1, coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().size)

            // 2nd poll: getWorkingOrders is empty AND LOCK-ORD-1 still WORKING -> 0 duplicate submits!
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }
            assertFalse(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().single().position.runnerLockActive)

            // Dismiss UI banner -> pending lifecycle order still locks automation!
            coordinator.dismissEscalation(ExecutionMode.LIVE, lockEsc.escalationId)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }

            // Late FILLED arrives -> reconciled once, runnerLockActive == true, pending cleared
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "LOCK-ORD-1") } returns Result.success(
                OrderStatusSnapshot("LOCK-ORD-1", "FILLED", 1.0, 0.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }
            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().single().position.runnerLockActive)
            assertTrue(coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().isEmpty())

            // Clean up runner position before EXIT test
            coordinator.closeManualPosition(ExecutionMode.LIVE, "LIVE_LOCK_1", 2.0, false, configRepository.activeProfile.value.config, dCur)

            // 2. Timed-out LIVE EXIT (SELL_TO_CLOSE)
            val exitPos = sampleOpenPos("LIVE_EXIT_1")
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, exitPos)
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04))
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult("EXIT-ORD-1", ExecutionMode.LIVE, "SUBMITTED", "Submitted", clockMs, null)
            )
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "EXIT-ORD-1") } returns Result.success(
                OrderStatusSnapshot("EXIT-ORD-1", "WORKING", 0.0, 1.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 2) { orderRepository.submitOrder(any(), true, any(), false) }
            val exitEsc = coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().single()
            assertEquals("EXIT-ORD-1", exitEsc.orderDraft.replacePriorOrderId)
            assertTrue(exitEsc.orderDraft.isEscalatedReprice)

            // 2nd poll with empty getWorkingOrders -> still 0 duplicate exit submits
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 2) { orderRepository.submitOrder(any(), true, any(), false) }

            // Reconcile late FILLED
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "EXIT-ORD-1") } returns Result.success(
                OrderStatusSnapshot("EXIT-ORD-1", "FILLED", 1.0, 0.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
            assertTrue(coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
            assertTrue(coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().isEmpty())

            // 3. Timed-out LIVE SCALE_OUT
            coordinator.resetSessionRisk(ExecutionMode.LIVE, configRepository.activeProfile.value.config, dCur)
            val scalePos = sampleOpenPos("LIVE_SCALE_1").copy(initialContracts = 2, remainingContracts = 2)
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, scalePos)
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = buildChain(put599Bid = 6.50, put599Ask = 6.54))
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult("SCALE-ORD-1", ExecutionMode.LIVE, "SUBMITTED", "Submitted", clockMs, null)
            )
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "SCALE-ORD-1") } returns Result.success(
                OrderStatusSnapshot("SCALE-ORD-1", "WORKING", 0.0, 1.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 3) { orderRepository.submitOrder(any(), true, any(), false) }
            val scaleEsc = coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().single()
            assertEquals("SCALE-ORD-1", scaleEsc.orderDraft.replacePriorOrderId)
            assertTrue(scaleEsc.orderDraft.isEscalatedReprice)

            // 2nd poll with empty getWorkingOrders -> 0 duplicate scale-out submits
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 3) { orderRepository.submitOrder(any(), true, any(), false) }

            // Late FILLED reconciles T1 scale-out once
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "SCALE-ORD-1") } returns Result.success(
                OrderStatusSnapshot("SCALE-ORD-1", "FILLED", 1.0, 0.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            val afterScale = coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().single().position
            assertTrue(afterScale.t1Done)
            assertEquals(1, afterScale.remainingContracts)
            assertTrue(coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
        }

    @Test
    fun `C-1 non-terminal PARTIALLY_FILLED on exit timeout does not mutate remainingContracts or risk tracker until terminal fill`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true
            val lease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", configRepository.activeProfile.value, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            val exitPos = sampleOpenPos("LIVE_PART_1").copy(initialContracts = 2, remainingContracts = 2)
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, exitPos)
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04))
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(emptyList())
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult("PART-EXIT-1", ExecutionMode.LIVE, "SUBMITTED", "Submitted", clockMs, null)
            )
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "PART-EXIT-1") } returns Result.success(
                OrderStatusSnapshot("PART-EXIT-1", "PARTIALLY_FILLED", filledQuantity = 1.0, remainingQuantity = 1.0)
            )

            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            // Must NOT prematurely mutate remainingContracts or consecutiveFullStops while non-terminal
            assertEquals(2, coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().single().position.remainingContracts)
            assertEquals(0, coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE]?.consecutiveFullStops ?: 0)
            assertEquals(1, coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().size)

            // 2nd poll while still PARTIALLY_FILLED -> 0 over-sell orders
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }

            // Transition to terminal FILLED (2/2) -> closes once with exact full-stop count == 1
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "PART-EXIT-1") } returns Result.success(
                OrderStatusSnapshot("PART-EXIT-1", "FILLED", filledQuantity = 2.0, remainingQuantity = 0.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
            assertTrue(coordinator.daemonState.value.pendingLifecycleOrdersByMode[ExecutionMode.LIVE].orEmpty().isEmpty())
            assertEquals(1, coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE]!!.consecutiveFullStops)
        }

    @Test
    fun `C-1 blank UNTRACKED orderId fails closed with zero empty getOrderStatus or cancelOrder calls`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true
            val lease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", configRepository.activeProfile.value, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            // Untracked exit
            val exitPos = sampleOpenPos("LIVE_UNTRACKED_1")
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, exitPos)
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04))
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(emptyList())
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult("", ExecutionMode.LIVE, "UNTRACKED", "Missing Location header", clockMs, null)
            )

            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            coVerify(exactly = 0) { orderRepository.getOrderStatus(any(), "") }
            coVerify(exactly = 0) { orderRepository.cancelOrder(any(), "", any()) }
            val esc = coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().single()
            assertNull(esc.priorWorkingOrderId)
            assertTrue(esc.orderDraft.isEscalatedReprice)

            // 2nd poll -> locked by unresolved escalation, 0 duplicate orders
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 1) { orderRepository.submitOrder(any(), true, any(), false) }
        }

    @Test
    fun `C-1 cancelConflictingOptionOrders fails closed in LIVE on working fetch error, cancel error, and hasAnyFill`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true
            val lease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", configRepository.activeProfile.value, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            val longOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))
            val conflictOrder = WorkingOrder(
                orderId = "CONF-1",
                executionMode = ExecutionMode.LIVE,
                symbol = longOcc,
                underlyingSymbol = "SPY",
                strategyType = "SINGLE",
                orderType = "LIMIT",
                session = "NORMAL",
                duration = "DAY",
                status = "WORKING",
                limitPrice = "3.00",
                stopPrice = null,
                fillPrice = null,
                quantity = 1,
                legsSummary = "STC 1x $longOcc",
                submittedAtEpochMs = clockMs - 30_000L,
                filledAtEpochMs = null,
                assetType = "OPTION",
                legSymbols = setOf(longOcc),
                hasOptionLegs = true,
                hasEquityLegs = false
            )
            stubMarketFeeds(origin = MarketDataOrigin.LIVE, chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04))

            // (a) getWorkingOrders failure
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, sampleOpenPos("CONF_A"))
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.failure(IllegalStateException("Network down"))
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
            assertTrue(coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().any { it.tradeId == "CONF_A" })
            coordinator.closeManualPosition(ExecutionMode.LIVE, "CONF_A", 1.0, false, configRepository.activeProfile.value.config, dCur)

            // (b) cancelOrder failure
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, sampleOpenPos("CONF_B"))
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(listOf(conflictOrder))
            coEvery { orderRepository.cancelOrder("LIVE_HASH_999", "CONF-1", ExecutionMode.LIVE) } returns Result.failure(IllegalStateException("HTTP 500"))
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
            assertTrue(coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().any { it.tradeId == "CONF_B" })
            coordinator.closeManualPosition(ExecutionMode.LIVE, "CONF_B", 1.0, false, configRepository.activeProfile.value.config, dCur)

            // (c) conflicting order hasAnyFill == true
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, sampleOpenPos("CONF_C"))
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(listOf(conflictOrder))
            coEvery { orderRepository.cancelOrder("LIVE_HASH_999", "CONF-1", ExecutionMode.LIVE) } returns Result.success(Unit)
            coEvery { orderRepository.getOrderStatus("LIVE_HASH_999", "CONF-1") } returns Result.success(
                OrderStatusSnapshot("CONF-1", "PARTIALLY_FILLED", filledQuantity = 1.0, remainingQuantity = 0.0)
            )
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
            assertTrue(coordinator.daemonState.value.pendingEscalationsByMode[ExecutionMode.LIVE].orEmpty().any { it.tradeId == "CONF_C" })
        }

    @Test
    fun `H-1 rapid streaming quotes do not cancel in-flight stop exit execution`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            coordinator.armShadow().getOrThrow()
            coordinator.trackManualOpenPosition(ExecutionMode.SHADOW, sampleOpenPos("QUOTE_STORM_1"))
            stubMarketFeeds(origin = MarketDataOrigin.DEMO, chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04))

            val submitEntered = CompletableDeferred<Unit>()
            val submitGate = CompletableDeferred<Unit>()
            var cancellations = 0
            var completions = 0
            coEvery { orderRepository.submitOrder(any(), true, any(), true) } coAnswers {
                submitEntered.complete(Unit)
                try {
                    submitGate.await()
                    completions++
                    Result.success(OrderSubmissionResult("SHADOW-STORM-1", ExecutionMode.SHADOW, "FILLED", "Filled", clockMs, BigDecimal("1.00")))
                } catch (ce: CancellationException) {
                    cancellations++
                    throw ce
                }
            }

            // Trigger first stop exit from quote
            coordinator.onIncomingEquityQuote(
                LiveEquityQuote("SPY", 606.0, 606.02, 606.01, receivedAtEpochMs = clockMs + 1_000L),
                scope = this,
                platformAdapter = adapter
            )
            advanceUntilIdle()
            assertTrue(submitEntered.isCompleted)

            // Fire 10 rapid quote ticks while submitOrder is suspended
            repeat(10) { i ->
                coordinator.onIncomingEquityQuote(
                    LiveEquityQuote("SPY", 606.1 + i * 0.05, 606.12 + i * 0.05, 606.11 + i * 0.05, receivedAtEpochMs = clockMs + 1_100L + i * 50L),
                    scope = this,
                    platformAdapter = adapter
                )
            }
            advanceUntilIdle()

            // Unblock suspended order and confirm 0 CancellationExceptions and 1 completion
            submitGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(0, cancellations)
            assertEquals(1, completions)
            assertTrue(coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
        }

    @Test
    fun `H-2 anti-chase cancel failure and WORKING timeout retain PendingShortDteEntry until terminal CANCELED`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val spyOnlyProfile = ShortDteStrategyProfile(
                id = "custom_spy_h2",
                name = "SPY H2",
                isBuiltIn = false,
                updatedAtEpochMillis = clockMs,
                config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(primarySymbols = listOf("SPY"))
            )
            configRepository.upsertCustomProfile(spyOnlyProfile).getOrThrow()
            configRepository.setActiveProfile(spyOnlyProfile.id).getOrThrow()
            coordinator.armShadow().getOrThrow()

            coEvery { orderRepository.submitOrder(any(), true, any(), any()) } returns Result.success(
                OrderSubmissionResult("SHADOW-H2-1", ExecutionMode.SHADOW, "WORKING", "Working", clockMs, null)
            )
            stubMarketFeeds(origin = MarketDataOrigin.DEMO)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = true)
            advanceUntilIdle()
            assertEquals(1, coordinator.daemonState.value.pendingEntriesByMode[ExecutionMode.SHADOW].orEmpty().size)

            // 1. Cancel fails & order stays WORKING -> MUST retain entry and increment attempts
            coEvery { orderRepository.cancelOrder("SHADOW_PAPER", "SHADOW-H2-1", ExecutionMode.SHADOW) } returns Result.failure(IllegalStateException("Timeout"))
            coEvery { orderRepository.getOrderStatus("SHADOW_PAPER", "SHADOW-H2-1") } returns Result.success(
                OrderStatusSnapshot("SHADOW-H2-1", "WORKING", 0.0, 1.0)
            )
            coordinator.onIncomingEquityQuote(
                LiveEquityQuote("SPY", 601.5, 601.54, 601.52, receivedAtEpochMs = clockMs + 5_000L),
                scope = this,
                platformAdapter = adapter
            )
            advanceUntilIdle()

            val retained = coordinator.daemonState.value.pendingEntriesByMode[ExecutionMode.SHADOW].orEmpty()
            assertEquals(1, retained.size)
            assertEquals(1, retained.single().antiChaseCancelAttempts)
            assertTrue(adapter.shortDteAlerts.any { it.isCritical && it.title.contains("Cancel Unconfirmed") })

            // 2. Retry succeeds with terminal CANCELED -> entry removed cleanly
            coEvery { orderRepository.cancelOrder("SHADOW_PAPER", "SHADOW-H2-1", ExecutionMode.SHADOW) } returns Result.success(Unit)
            coEvery { orderRepository.getOrderStatus("SHADOW_PAPER", "SHADOW-H2-1") } returnsMany listOf(
                Result.success(OrderStatusSnapshot("SHADOW-H2-1", "WORKING", 0.0, 1.0)),
                Result.success(OrderStatusSnapshot("SHADOW-H2-1", "CANCELED", 0.0, 0.0))
            )
            clockMs += 5_000L
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.SHADOW, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            assertTrue(coordinator.daemonState.value.pendingEntriesByMode[ExecutionMode.SHADOW].orEmpty().isEmpty())
        }

    @Test
    fun `M-1 serialized persistMutex prevents stale async snapshot from resurrecting closed position`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            val pos = sampleOpenPos("M1_CLOSE_1")

            // Simulate rapid pre-close upsert (triggers persistRuntimeStateAsync) followed immediately by close
            coordinator.trackManualOpenPosition(ExecutionMode.SHADOW, pos)
            val job = launch {
                coordinator.closeManualPosition(
                    mode = ExecutionMode.SHADOW,
                    tradeId = "M1_CLOSE_1",
                    exitPricePerShare = 1.50,
                    isFullStop = true,
                    config = configRepository.activeProfile.value.config,
                    etDate = dCur
                )
            }
            job.join()
            advanceUntilIdle()

            // Verify persisted disk state has 0 open positions (never resurrected by earlier async snapshot)
            val persisted = runtimeStore.load()
            assertTrue(persisted.shadowOpenPositions.isEmpty())
            assertEquals(1, persisted.shadowRisk?.consecutiveFullStops)
        }

    @Test
    fun `Milestone 4 commission deduction, mid-bar ratchet guard, and LIVE sizing and optionBP fail-closed`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)

            // 1. Commission deduction: 1-leg vs 2-leg
            assertEquals(
                198.70,
                ShortDteSentinelCoordinator.computeRealizedPnlUsd(
                    exitPx = 5.00,
                    lockedShortCreditPerShare = 0.0,
                    entryFillPrice = 4.00,
                    contracts = 2,
                    contractMultiplier = 100,
                    commissionPerContract = 0.65,
                    legsCount = 1
                ),
                1e-9
            )
            assertEquals(
                485.40,
                ShortDteSentinelCoordinator.computeRealizedPnlUsd(
                    exitPx = 2.34,
                    lockedShortCreditPerShare = 2.10,
                    entryFillPrice = 2.00,
                    contracts = 2,
                    contractMultiplier = 100,
                    commissionPerContract = 0.65,
                    legsCount = 2
                ),
                1e-9
            )

            // 2. updateEvaluatedPositionsForMode runs mid-bar preview (is5mBarClose = false) and must NOT arm ratchet
            val ratchetPos = sampleOpenPos("MIDBAR_RATCHET_1")
            coordinator.trackManualOpenPosition(ExecutionMode.SHADOW, ratchetPos)
            coordinator.updateEvaluatedPositionsForMode(
                mode = ExecutionMode.SHADOW,
                symbol = "SPY",
                executionSymbol = "SPY",
                spotPrice = 596.0,
                asOfEpochSeconds = asOfSec,
                chain = buildChain(put599Bid = 5.80, put599Ask = 5.84), // +45% > +40% arm threshold
                calendarGate = ShortDteLayer1RegimeEngine().evaluateCalendarGates(asOfSec, configRepository.activeProfile.value.config),
                config = configRepository.activeProfile.value.config
            )
            val afterPreview = coordinator.daemonState.value.openPositionsByMode[ExecutionMode.SHADOW].orEmpty()
                .single { it.position.tradeId == "MIDBAR_RATCHET_1" }.position
            assertFalse(afterPreview.profitRatchetActive)

            // 3. LIVE_BROKERAGE_NLV fails closed on arming when AccountSummary is null
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true
            val nlvProfile = ShortDteStrategyProfile(
                id = "custom_nlv_test",
                name = "Live NLV Test",
                isBuiltIn = false,
                updatedAtEpochMillis = clockMs,
                config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
                    primarySymbols = listOf("SPY"),
                    risk = ShortDtePresetCatalog.CONFIG9_TIER13.risk.copy(
                        sizingMode = ShortDteSizingMode.LIVE_BROKERAGE_NLV
                    )
                )
            )
            configRepository.upsertCustomProfile(nlvProfile).getOrThrow()
            configRepository.setActiveProfile(nlvProfile.id).getOrThrow()

            val nlvLease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", nlvProfile, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(nlvLease.leaseId).isFailure)
            assertNull(liveLeaseManager.activeLease.value)

            // 4. LIVE entry fails closed when optionBuyingPower <= 0 even with valid NLV
            every { portfolioRepository.observeAccountSummary(ExecutionMode.LIVE) } returns flowOf(
                AccountSummary(
                    accountHash = "LIVE_HASH_999",
                    maskedAccountNumber = "****999",
                    executionMode = ExecutionMode.LIVE,
                    netLiquidationValue = BigDecimal("100000.00"),
                    cashBalance = BigDecimal("50000.00"),
                    buyingPower = BigDecimal("100000.00"),
                    optionBuyingPower = BigDecimal.ZERO,
                    dayPnl = BigDecimal.ZERO,
                    dayPnlPercent = 0.0,
                    portfolioSpyBetaWeightedDelta = 0.0,
                    updatedAtEpochMs = clockMs
                )
            )
            val validNlvLease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", nlvProfile, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(validNlvLease.leaseId).isSuccess)
            stubMarketFeeds(origin = MarketDataOrigin.LIVE)
            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = true)
            advanceUntilIdle()
            coVerify(exactly = 0) { orderRepository.submitOrder(any(), any(), any(), any()) }
            assertTrue(
                coordinator.daemonState.value.lastErrorByMode[ExecutionMode.LIVE]
                    ?.contains("optionBuyingPower") == true
            )
        }

    @Test
    fun `M-1 LIVE_BROKERAGE_NLV Day-2 overnight runner exit uses live NLV even with zero optionBP and reset fails closed without NLV`() =
        runTest(StandardTestDispatcher()) {
            val dispatcher = StandardTestDispatcher(testScheduler)
            val coordinator = createCoordinator(dispatcher)
            executionModeFlow.value = ExecutionMode.LIVE
            isLiveModeFlow.value = true

            // Config 9 default accountEquity = $50,000, but actual live Schwab NLV = $15,000 (-1.5% DD = -$225)
            val nlvProfile = ShortDteStrategyProfile(
                id = "custom_nlv_day2_test",
                name = "Live NLV Day-2 Test",
                isBuiltIn = false,
                updatedAtEpochMillis = clockMs,
                config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
                    primarySymbols = listOf("SPY"),
                    accountEquity = 50_000.0,
                    risk = ShortDtePresetCatalog.CONFIG9_TIER13.risk.copy(
                        sizingMode = ShortDteSizingMode.LIVE_BROKERAGE_NLV
                    )
                )
            )
            configRepository.upsertCustomProfile(nlvProfile).getOrThrow()
            configRepository.setActiveProfile(nlvProfile.id).getOrThrow()

            // 1. resetSessionRisk in LIVE + LIVE_BROKERAGE_NLV fails closed when override is null
            assertTrue(
                coordinator.resetSessionRisk(
                    mode = ExecutionMode.LIVE,
                    config = nlvProfile.config,
                    etDate = dPrev,
                    startOfDayEquityOverride = null
                ).isFailure
            )
            assertNull(coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE])

            // 2. Seed Day-1 risk tracker with real live NLV ($16,000) and overnight LIVE position
            assertTrue(
                coordinator.resetSessionRisk(
                    mode = ExecutionMode.LIVE,
                    config = nlvProfile.config,
                    etDate = dPrev,
                    startOfDayEquityOverride = 16_000.0
                ).isSuccess
            )
            val overnightPos = sampleOpenPos("DAY2_LIVE_RUNNER_1").copy(
                entryTimestampEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(14, 30)),
                entryFillPrice = 4.00,
                initialContracts = 1,
                remainingContracts = 1
            )
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, overnightPos)

            // 3. Day-2 morning: NLV is $15,000, optionBuyingPower is $0 (fully deployed overnight)
            val day2Summary = AccountSummary(
                accountHash = "LIVE_HASH_999",
                maskedAccountNumber = "****999",
                executionMode = ExecutionMode.LIVE,
                netLiquidationValue = BigDecimal("15000.00"),
                cashBalance = BigDecimal("2000.00"),
                buyingPower = BigDecimal("15000.00"),
                optionBuyingPower = BigDecimal.ZERO,
                dayPnl = BigDecimal.ZERO,
                dayPnlPercent = 0.0,
                portfolioSpyBetaWeightedDelta = 0.0,
                updatedAtEpochMs = clockMs
            )
            every { portfolioRepository.observeAccountSummary(ExecutionMode.LIVE) } returns flowOf(day2Summary)

            val lease = liveLeaseManager.grantLiveLease("LIVE_HASH_999", nlvProfile, clockMs).getOrThrow()
            assertTrue(coordinator.armLiveWithLease(lease.leaseId).isSuccess)

            // Exit fills at $1.00 -> realized = (1.00 - 4.00)*100 - 0.65 = -$300.65
            // Under $15,000 NLV: -1.5% limit = -$225.00 -> MUST trip global drawdown lockout & revoke lease.
            // Under buggy $50,000 fallback: -1.5% limit = -$750.00 -> would NOT trip!
            coEvery { orderRepository.getWorkingOrders(true) } returns Result.success(emptyList())
            coEvery { orderRepository.submitOrder(any(), true, any(), false) } returns Result.success(
                OrderSubmissionResult(
                    orderId = "DAY2_EXIT_1",
                    executionMode = ExecutionMode.LIVE,
                    status = "FILLED",
                    message = "Filled",
                    submittedAtEpochMs = clockMs,
                    fillPrice = BigDecimal("1.00")
                )
            )
            stubMarketFeeds(
                origin = MarketDataOrigin.LIVE,
                chainOverride = buildChain(put599Bid = 1.00, put599Ask = 1.04)
            )

            coordinator.evaluateSymbolOnce("SPY", ExecutionMode.LIVE, adapter, triggerClosedBarEntry = false)
            advanceUntilIdle()

            val day2Risk = coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE]
            assertNotNull(day2Risk)
            assertEquals(dCur, day2Risk!!.sessionDate)
            assertEquals(15_000.0, day2Risk.startOfDayEquity, 1e-6)
            assertEquals(-300.65, day2Risk.dailyRealizedPnlUsd, 1e-6)
            assertNull(liveLeaseManager.activeLease.value)

            // 4. Day-3 rollover with transiently null NLV carries forward $15,000 (never $50,000)
            //    and reconciles to $14,500 once confirmed live NLV arrives.
            val dNext = dCur.plusDays(1)
            val day3Pos = sampleOpenPos("DAY3_TRANSIENT_NULL_1").copy(entryFillPrice = 4.00)
            coordinator.trackManualOpenPosition(ExecutionMode.LIVE, day3Pos)
            assertTrue(
                coordinator.closeManualPosition(
                    mode = ExecutionMode.LIVE,
                    tradeId = "DAY3_TRANSIENT_NULL_1",
                    exitPricePerShare = 3.50,
                    isFullStop = false,
                    config = nlvProfile.config,
                    etDate = dNext,
                    startOfDayEquityOverride = null
                ).isSuccess
            )
            val day3Provisional = coordinator.daemonState.value.sessionRiskByMode[ExecutionMode.LIVE]
            assertNotNull(day3Provisional)
            assertEquals(dNext, day3Provisional!!.sessionDate)
            assertEquals(15_000.0, day3Provisional.startOfDayEquity, 1e-6)
            assertEquals(-50.65, day3Provisional.dailyRealizedPnlUsd, 1e-6)

            val reconciled = coordinator.getOrCreateRiskSnapshot(
                mode = ExecutionMode.LIVE,
                etDate = dNext,
                equity = 14_500.0,
                config = nlvProfile.config
            )
            assertEquals(14_500.0, reconciled.startOfDayEquity, 1e-6)
            assertEquals(-50.65, reconciled.dailyRealizedPnlUsd, 1e-6)
        }

    private fun sampleOpenPos(tradeId: String): OpenShortDtePosition = OpenShortDtePosition(
        tradeId = tradeId,
        symbol = "SPY",
        vehicle = "SPY",
        direction = TradeDirection.PUT,
        entryTimestampEpochSeconds = asOfSec - 600L,
        dteAtEntry = 1,
        isCall = false,
        longStrike = 599.0,
        longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0)),
        expiration = expThu,
        entryFillPrice = 4.00,
        initialContracts = 1,
        remainingContracts = 1,
        chartInvalidationLevel = 605.0,
        t1Price = 595.0,
        t2Price = 590.0
    )

    private fun stubMarketFeeds(
        origin: MarketDataOrigin,
        chainOverride: ParsedOptionChain? = null
    ) {
        val spyBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 604.0, 605.0, 604.0, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(10, 0)), 604.5, 604.75, 604.25, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(11, 0)), 603.0, 603.5, 594.0, 601.0, 400L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 602.0, 603.0, 601.5, 602.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 35)), 598.5, 599.0, 597.5, 598.5, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 45)), 599.1, 600.3, 599.0, 600.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 600.0, 600.15, 599.20, 599.40, 1500L)
        )
        val qqqBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 520.0, 521.0, 519.0, 520.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 519.0, 519.5, 517.0, 517.5, 1200L)
        )
        val vixBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 18.2, 18.5, 18.0, 18.2, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), 18.5, 19.0, 18.4, 18.8, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 19.0, 19.8, 18.9, 19.5, 0L)
        )
        val tickBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), -150.0, -50.0, -250.0, -180.0, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), -180.0, -100.0, -350.0, -310.0, 0L)
        )
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M5, spyBars, origin))
        coEvery {
            marketDataRepository.getChartCandles("QQQ", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("QQQ", ChartTimeframe.M5, qqqBars, origin))
        coEvery {
            marketDataRepository.getChartCandles("\$VIX", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("\$VIX", ChartTimeframe.M5, vixBars, origin))
        coEvery {
            marketDataRepository.getChartCandles("\$TICK", ChartTimeframe.M5, any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("\$TICK", ChartTimeframe.M5, tickBars, origin))
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("SPY", any(), any(), any(), any())
        } returns Result.success(OptionChainResult("SPY", chainOverride ?: buildChain(), origin))
    }

    private fun buildChain(
        put599Bid: Double = 3.98,
        put599Ask: Double = 4.02
    ): ParsedOptionChain = ParsedOptionChain(
        symbol = "SPY",
        underlyingPrice = 599.4,
        chainVolatility = 0.22,
        riskFreeRate = 0.045,
        contracts = listOf(
            opt(false, 595.0, 1.80, 1.84, -0.32, 6000, 0.05),
            opt(false, 599.0, put599Bid, put599Ask, -0.52, 4000, 0.05),
            opt(true, 599.0, 3.98, 4.02, 0.48, 1500, 0.05),
            opt(true, 605.0, 1.20, 1.24, 0.25, 1000, 0.03)
        ),
        atm30DayIv = 0.22,
        fetchedAtEpochMs = clockMs
    )

    private fun opt(
        isCall: Boolean,
        strike: Double,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int,
        gamma: Double
    ): ParsedOptionContract {
        val mid = 0.5 * (bid + ask)
        return ParsedOptionContract(
            symbol = occ.format("SPY", expThu, isCall, BigDecimal.valueOf(strike)),
            isCall = isCall,
            strike = strike,
            expirationDate = expThu,
            dte = 1,
            bid = bid,
            ask = ask,
            mid = mid,
            last = mid,
            openInterest = oi,
            volume = oi / 2,
            iv = 0.22,
            delta = delta,
            gamma = gamma,
            thetaPerDay = -0.18,
            vegaPer1Pct = 0.10,
            rhoPer1Pct = 0.01,
            intrinsicValue = 0.0,
            extrinsicValue = mid,
            spreadWidthPct = if (mid > 0.0) (ask - bid) / mid else 1.0,
            greeksFromBlackScholesFallback = false
        )
    }

    private data class ShortDteAlertRecord(val title: String, val body: String, val isCritical: Boolean)

    private class RecordingPlatformAdapter : SentinelPlatformAdapter {
        val shortDteAlerts = CopyOnWriteArrayList<ShortDteAlertRecord>()
        override fun enterForeground(state: SentinelOngoingNotificationState): Boolean = true
        override fun updateOngoingNotification(state: SentinelOngoingNotificationState) {}
        override fun postDisconnectAlarm(reason: String) {}
        override fun postExecutionFillNotification(ruleId: Long, symbol: String, body: String) {}
        override fun postActionableOrderNotification(
            category: SentinelActionableNotificationCategory,
            ruleId: Long,
            title: String,
            body: String,
            actionLabel: String,
            draft: OrderDraft,
            executionMode: ExecutionMode
        ) {}
        override fun acquireOrRenewLocks(nowEpochMs: Long, wakeLockTimeoutMs: Long, wakeLockRenewalIntervalMs: Long) {}
        override fun releaseLocks() {}
        override fun stopForegroundAndRemoveNotification() {}
        override fun stopSelfWithStartId(startId: Int) {}
        override fun postShortDteAlertNotification(title: String, body: String, isCritical: Boolean) {
            shortDteAlerts.add(ShortDteAlertRecord(title, body, isCritical))
        }
    }
}
