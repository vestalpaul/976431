package com.schwabquant.app.presentation.shortdte

import com.schwabquant.app.core.quant.shortdte.ShortDteLayer1RegimeEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer3ExecutionEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteOrderDraftBuilder
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyEvaluator
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalSessionShardLoader
import com.schwabquant.app.core.quant.shortdte.backtest.PersistedBacktestCandle
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestChainMode
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestDataset
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestRunner
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.core.security.ShortDteLiveLeaseManager
import com.schwabquant.app.core.security.StoredAuthSnapshot
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.repository.ShortDteConfigRepositoryImpl
import com.schwabquant.app.data.repository.ShortDteRuntimeStore
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.repository.ShortDteBacktestDataRepository
import com.schwabquant.app.service.ShortDteSentinelCoordinator
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDteDeskViewModelBacktestTest {

    @TempDir
    lateinit var tempDir: Path

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var executionModeFlow: MutableStateFlow<ExecutionMode>
    private lateinit var backtestDataRepository: ShortDteBacktestDataRepository
    private lateinit var shortDteCoordinator: ShortDteSentinelCoordinator
    private lateinit var viewModel: ShortDteDeskViewModel

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val clockMs = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 10), LocalTime.of(10, 0)) * 1_000L
        executionModeFlow = MutableStateFlow(ExecutionMode.SHADOW)
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { executionMode } returns executionModeFlow
            every { isLiveMode } returns MutableStateFlow(false)
        }
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            every { authSnapshotFlow } returns MutableStateFlow(
                StoredAuthSnapshot(
                    hasAppCredentials = false,
                    hasAccessToken = false,
                    hasRefreshToken = false,
                    accessTokenExpiresAtEpochMs = 0L,
                    refreshTokenIssuedAtEpochMs = 0L,
                    primaryAccountHash = null,
                    maskedAccountNumber = null,
                    callbackUrl = CredentialVault.DEFAULT_CALLBACK_URL
                )
            )
            every { getPrimaryAccountHash() } returns null
        }
        val configRepository = ShortDteConfigRepositoryImpl(
            storageFile = File(tempDir.toFile(), "profiles.json"),
            ioDispatcher = testDispatcher,
            nowEpochMsProvider = { clockMs }
        )
        val runtimeStore = ShortDteRuntimeStore(
            storageFile = File(tempDir.toFile(), "runtime.json"),
            ioDispatcher = testDispatcher
        )
        val liveLeaseManager = ShortDteLiveLeaseManager(nowEpochMsProvider = { clockMs })
        shortDteCoordinator = ShortDteSentinelCoordinator(
            preferences = preferences,
            shortDteConfigRepository = configRepository,
            marketDataRepository = mockk<MarketDataRepository>(relaxed = true),
            portfolioRepository = mockk<PortfolioRepository>(relaxed = true) {
                every { observeAccountSummary(any()) } returns flowOf(null)
            },
            orderRepository = mockk<OrderRepository>(relaxed = true) {
                coEvery { getWorkingOrders(any()) } returns Result.success(emptyList())
            },
            sentinelRepository = mockk<SentinelRepository>(relaxed = true),
            credentialVault = credentialVault,
            liveLeaseManager = liveLeaseManager,
            runtimeStore = runtimeStore,
            evaluator = ShortDteStrategyEvaluator(),
            layer1Engine = ShortDteLayer1RegimeEngine(),
            layer3Engine = ShortDteLayer3ExecutionEngine(),
            lifecycleEngine = ShortDtePositionLifecycleEngine(),
            orderDraftBuilder = ShortDteOrderDraftBuilder(),
            ioDispatcher = testDispatcher,
            computeDispatcher = testDispatcher,
            nowEpochMsProvider = { clockMs },
            autoStartWatchers = false
        )
        backtestDataRepository = mockk(relaxed = true) {
            every { importedCoverage } returns MutableStateFlow(emptyList())
            every { createShardLoader() } returns HistoricalSessionShardLoader { _, _ -> null }
        }
        viewModel = ShortDteDeskViewModel(
            preferences = preferences,
            shortDteConfigRepository = configRepository,
            marketDataRepository = mockk(relaxed = true),
            portfolioRepository = mockk(relaxed = true) {
                every { observeAccountSummary(any()) } returns flowOf(null)
            },
            evaluator = ShortDteStrategyEvaluator(),
            stagedOrderHolder = StagedOrderHolder(),
            credentialVault = credentialVault,
            shortDteCoordinator = shortDteCoordinator,
            liveLeaseManager = liveLeaseManager,
            biometricGate = mockk<BiometricGate>(relaxed = true),
            backtestDataRepository = backtestDataRepository,
            backtestRunner = ShortDteBacktestRunner()
        ).apply {
            nowEpochMsProvider = { clockMs }
            computeDispatcher = testDispatcher
        }
    }

    @AfterEach
    fun tearDown() {
        shortDteCoordinator.stopWatchers()
        Dispatchers.resetMain()
    }

    @Test
    fun `runs A-B backtest with unsaved guided form edits and clears DEMO_SYNTHETIC result on LIVE mode switch`() = runTest(testDispatcher) {
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        val day = LocalDate.of(2026, 6, 10)
        val openEp = ShortDteTradingCalendar.toEpochSeconds(day, ShortDteTradingCalendar.RTH_OPEN)
        val demoBars = (0 until 20).map { i ->
            PersistedBacktestCandle(openEp + i * 300L, 580.0, 580.5, 579.5, 580.1, 100_000L)
        }
        val demoDataset = ShortDteBacktestDataset(
            barsBySymbol = mapOf("SPY" to demoBars, "QQQ" to demoBars),
            vixBars = emptyList(),
            vxnBars = emptyList(),
            tickBars = emptyList(),
            originLabel = "DEMO_SYNTHETIC",
            sessionDatesIso = listOf(day.toString()),
            evaluationStartDateIso = day.toString(),
            evaluationEndDateIso = day.toString(),
            fetchedAtEpochMs = openEp * 1_000L
        )
        coEvery {
            backtestDataRepository.loadBacktestDataset(any(), any(), ExecutionMode.SHADOW, any(), any(), any())
        } returns Result.success(demoDataset)

        viewModel.selectTab(ShortDteDeskTab.BACKTEST)
        viewModel.updateBacktestOptions(
            window = ShortDteBacktestWindow.SESSIONS_20,
            chainMode = ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY,
            compareVsConfig9 = true,
            forceRefreshBars = false
        )
        viewModel.updateGuidedForm { it.copy(alwaysUseDebitSpread = true) }
        viewModel.runBacktest()
        advanceUntilIdle()

        val afterRun = viewModel.uiState.value.backtest
        assertFalse(afterRun.isRunning)
        assertTrue(afterRun.evaluatedUsingUnsavedGuidedForm)
        assertNotNull(afterRun.result)
        assertNotNull(afterRun.result!!.baselineConfig9)
        assertNotNull(afterRun.result!!.diffVsConfig9)
        assertEquals("DEMO_SYNTHETIC", afterRun.result!!.candidate.datasetOrigin)

        // Switching to LIVE must clear DEMO_SYNTHETIC backtest results (firewall invariant)
        executionModeFlow.value = ExecutionMode.LIVE
        advanceUntilIdle()
        assertNull(viewModel.uiState.value.backtest.result)
        collectJob.cancel()
    }

    @Test
    fun `cancelBacktest resets running state and progress cleanly`() = runTest(testDispatcher) {
        val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }
        viewModel.cancelBacktest()
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.backtest.isRunning)
        assertNull(viewModel.uiState.value.backtest.progress)
        collectJob.cancel()
    }
}
