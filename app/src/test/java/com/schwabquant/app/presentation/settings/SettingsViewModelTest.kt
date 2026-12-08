package com.schwabquant.app.presentation.settings

import app.cash.turbine.test
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.SchwabOrderPayloadBuilder
import com.schwabquant.app.core.security.BiometricGate
import com.schwabquant.app.core.security.BiometricHardwareStatus
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.dao.AuditLogDao
import com.schwabquant.app.data.local.dao.ShadowLedgerDao
import com.schwabquant.app.data.local.dao.WashSaleDao
import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.data.local.entity.ShadowOrderEntity
import com.schwabquant.app.data.local.entity.ShadowPositionEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.api.SchwabTraderApi
import com.schwabquant.app.data.repository.OrderRepositoryImpl
import com.schwabquant.app.data.repository.ShadowExecutionEngine
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.AuthSessionState
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.usecase.MidPriceWalkUpController
import com.schwabquant.app.presentation.theme.AppThemeType
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.math.BigDecimal
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
class SettingsViewModelTest {

    private val mainDispatcher = UnconfinedTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `chartTimezone defaults to Device Local and updates reactively when selected or reset`() = runTest {
        val chartTimezoneFlow = MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { selectedTheme } returns MutableStateFlow(AppThemeType.OLED_NIGHT)
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { antiStopHuntDelaySeconds } returns MutableStateFlow(15)
            every { chartTimezoneId } returns chartTimezoneFlow
            coEvery { setChartTimezoneId(any()) } coAnswers {
                chartTimezoneFlow.value = firstArg<String>().trim()
            }
        }
        val authRepository = mockk<AuthRepository>(relaxed = true) {
            every { observeAuthState() } returns MutableStateFlow(AuthSessionState())
        }
        val biometricGate = mockk<BiometricGate>(relaxed = true) {
            every { getHardwareStatus() } returns BiometricHardwareStatus.READY
        }
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            coEvery { getFinnhubMaskedSuffix() } returns null
        }

        val viewModel = SettingsViewModel(
            preferences = preferences,
            authRepository = authRepository,
            biometricGate = biometricGate,
            credentialVault = credentialVault,
            walkUpController = mockk(relaxed = true)
        )

        viewModel.uiState.test {
            val initial = awaitItem()
            assertTrue(initial.chartTimezone.isSystemDefault)
            assertEquals(ExecutionMode.SHADOW, initial.executionMode)

            viewModel.selectChartTimezone("America/New_York")
            val updatedEt = expectMostRecentItem()
            assertFalse(updatedEt.chartTimezone.isSystemDefault)
            assertEquals("America/New_York", updatedEt.chartTimezone.ianaId)
            assertTrue(updatedEt.statusMessage.orEmpty().contains("Market Time"))

            viewModel.selectChartTimezone("")
            val restoredLocal = expectMostRecentItem()
            assertTrue(restoredLocal.chartTimezone.isSystemDefault)

            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) { preferences.setChartTimezoneId("America/New_York") }
        coVerify(exactly = 1) { preferences.setChartTimezoneId("") }
    }

    @Test
    fun `finnhub API key save and clear encrypt via CredentialVault without leaking plaintext into state`() = runTest {
        val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
            every { selectedTheme } returns MutableStateFlow(AppThemeType.OLED_NIGHT)
            every { executionMode } returns MutableStateFlow(ExecutionMode.SHADOW)
            every { antiStopHuntDelaySeconds } returns MutableStateFlow(15)
            every { chartTimezoneId } returns MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
        }
        val authRepository = mockk<AuthRepository>(relaxed = true) {
            every { observeAuthState() } returns MutableStateFlow(AuthSessionState())
        }
        val biometricGate = mockk<BiometricGate>(relaxed = true) {
            every { getHardwareStatus() } returns BiometricHardwareStatus.READY
        }
        var storedKey: String? = null
        val credentialVault = mockk<CredentialVault>(relaxed = true) {
            coEvery { saveFinnhubApiKey(any()) } coAnswers {
                storedKey = firstArg<String>().trim()
            }
            coEvery { clearFinnhubApiKey() } coAnswers {
                storedKey = null
            }
            coEvery { getFinnhubMaskedSuffix() } coAnswers {
                storedKey?.let { CredentialVault.maskFinnhubKey(it) }
            }
        }

        val viewModel = SettingsViewModel(
            preferences = preferences,
            authRepository = authRepository,
            biometricGate = biometricGate,
            credentialVault = credentialVault,
            walkUpController = mockk(relaxed = true)
        )

        val secretKey = "finnhub_super_secret_9876"
        viewModel.uiState.test {
            val initial = awaitItem()
            assertFalse(initial.hasFinnhubApiKey)
            assertNull(initial.finnhubMaskedKey)

            viewModel.saveFinnhubApiKey("  $secretKey  ")
            val saved = expectMostRecentItem()
            assertTrue(saved.hasFinnhubApiKey)
            assertEquals("••••9876", saved.finnhubMaskedKey)
            assertFalse(saved.toString().contains(secretKey))

            viewModel.clearFinnhubApiKey()
            val cleared = expectMostRecentItem()
            assertFalse(cleared.hasFinnhubApiKey)
            assertNull(cleared.finnhubMaskedKey)

            cancelAndIgnoreRemainingEvents()
        }

        coVerify(exactly = 1) { credentialVault.saveFinnhubApiKey(secretKey) }
        coVerify(exactly = 1) { credentialVault.clearFinnhubApiKey() }
    }

    @Test
    fun `HIGH-2 LIVE to SHADOW toggle awaits LIVE Walk-Up cancel before flipping mode and aborts flip if Schwab cancel fails`() = runTest(mainDispatcher) {
        val server = MockWebServer()
        val callEvents = CopyOnWriteArrayList<String>()
        var failDelete = false
        var orderStatusAfterCancel = "CANCELED"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "POST" && path == "/accounts/hash-123/orders" -> {
                        callEvents += "POST_ORDER"
                        MockResponse().setResponseCode(201).addHeader("Location", "/accounts/hash-123/orders/ORD-LIVE-1")
                    }
                    request.method == "DELETE" && path == "/accounts/hash-123/orders/ORD-LIVE-1" -> {
                        callEvents += "DELETE_ORD-LIVE-1"
                        if (failDelete) {
                            MockResponse().setResponseCode(500)
                        } else {
                            orderStatusAfterCancel = "CANCELED"
                            MockResponse().setResponseCode(200)
                        }
                    }
                    request.method == "GET" && path == "/accounts/hash-123/orders/ORD-LIVE-1" ->
                        MockResponse().setResponseCode(200).setBody(
                            """{"orderId":1,"status":"$orderStatusAfterCancel","quantity":1.0,"filledQuantity":0.0,"remainingQuantity":1.0}"""
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        try {
            val json = Json { ignoreUnknownKeys = true; isLenient = true; explicitNulls = false }
            val api = Retrofit.Builder()
                .baseUrl(server.url("/"))
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(SchwabTraderApi::class.java)

            val isLiveFlow = MutableStateFlow(true)
            val modeFlow = MutableStateFlow(ExecutionMode.LIVE)
            val preferences = mockk<AppPreferencesDataStore>(relaxed = true) {
                every { selectedTheme } returns MutableStateFlow(AppThemeType.OLED_NIGHT)
                every { executionMode } returns modeFlow
                every { isLiveMode } returns isLiveFlow
                every { antiStopHuntDelaySeconds } returns MutableStateFlow(15)
                every { chartTimezoneId } returns MutableStateFlow(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID)
                coEvery { setLiveMode(any()) } coAnswers {
                    val live = firstArg<Boolean>()
                    callEvents += "SET_LIVE_$live"
                    isLiveFlow.value = live
                    modeFlow.value = if (live) ExecutionMode.LIVE else ExecutionMode.SHADOW
                }
            }
            val vault = mockk<CredentialVault>(relaxed = true) {
                every { getPrimaryAccountHash() } returns "hash-123"
                coEvery { getFinnhubMaskedSuffix() } returns null
            }
            val shadowDao = object : ShadowLedgerDao {
                override fun observePositions(): Flow<List<ShadowPositionEntity>> = MutableStateFlow(emptyList())
                override suspend fun getPositionsSnapshot(): List<ShadowPositionEntity> = emptyList()
                override suspend fun getPositionBySymbol(symbol: String): ShadowPositionEntity? = null
                override suspend fun upsertPosition(position: ShadowPositionEntity) {}
                override suspend fun upsertPositions(positions: List<ShadowPositionEntity>) {}
                override suspend fun deletePosition(symbol: String) {}
                override suspend fun clearPositions() {}
                override fun observeOrders(): Flow<List<ShadowOrderEntity>> = MutableStateFlow(emptyList())
                override suspend fun getOrdersSnapshot(): List<ShadowOrderEntity> = emptyList()
                override suspend fun getOrderById(orderId: String): ShadowOrderEntity? = null
                override suspend fun upsertOrder(order: ShadowOrderEntity) {}
                override suspend fun cancelOrder(orderId: String) {}
            }
            val auditDao = object : AuditLogDao {
                override fun observeRecent(limit: Int): Flow<List<AuditLogEntity>> = MutableStateFlow(emptyList())
                override suspend fun insert(entity: AuditLogEntity): Long = 1L
            }
            val washDao = mockk<WashSaleDao>(relaxed = true)
            val marketRepo = mockk<MarketDataRepository>(relaxed = true)
            val engine = ShadowExecutionEngine(
                shadowLedgerDao = shadowDao,
                washSaleDao = washDao,
                auditLogDao = auditDao,
                preferences = preferences,
                marketDataRepository = marketRepo,
                occSymbolFormatter = OccSymbolFormatter(),
                json = json
            )
            val orderRepo = OrderRepositoryImpl(
                traderApi = api,
                shadowExecutionEngine = engine,
                shadowLedgerDao = shadowDao,
                auditLogDao = auditDao,
                preferences = preferences,
                credentialVault = vault,
                payloadBuilder = SchwabOrderPayloadBuilder()
            )
            val walkUpController = MidPriceWalkUpController(orderRepo, restartCancelSettlementDelayMs = 0L)
            val authRepo = mockk<AuthRepository>(relaxed = true) {
                every { observeAuthState() } returns MutableStateFlow(AuthSessionState())
            }
            val biometricGate = mockk<BiometricGate>(relaxed = true) {
                every { getHardwareStatus() } returns BiometricHardwareStatus.READY
            }
            val viewModel = SettingsViewModel(
                preferences = preferences,
                authRepository = authRepo,
                biometricGate = biometricGate,
                credentialVault = vault,
                walkUpController = walkUpController
            )
            val collectJob = backgroundScope.launch { viewModel.uiState.collect {} }

            val liveTicket = OrderTicket(
                accountHash = "hash-123",
                executionMode = ExecutionMode.LIVE,
                orderType = OrderType.LIMIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = BigDecimal("2.00"),
                legs = listOf(OrderLeg("IWM   261218C00235000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1))
            )

            suspend fun awaitCondition(condition: () -> Boolean) {
                withContext(Dispatchers.Default) {
                    val deadline = System.currentTimeMillis() + 3_000L
                    while (!condition() && System.currentTimeMillis() < deadline) {
                        delay(15L)
                    }
                }
            }

            // Case 1: Schwab DELETE fails (HTTP 500) -> mode flip aborted, isLiveMode stays true
            failDelete = true
            orderStatusAfterCancel = "WORKING"
            walkUpController.startWalkUp(
                scope = backgroundScope,
                initialTicket = liveTicket,
                hardMaxCeiling = BigDecimal("2.30"),
                intervalSeconds = 60
            )
            awaitCondition { walkUpController.state.value.orderId == "ORD-LIVE-1" }
            assertTrue(walkUpController.hasActiveOrTrackedOrder(ExecutionMode.LIVE))

            viewModel.onExecutionModeToggleRequested(false)
            awaitCondition { !viewModel.uiState.value.isBusy && !viewModel.uiState.value.errorMessage.isNullOrBlank() }
            assertTrue(isLiveFlow.value, "LIVE mode must remain active when Schwab DELETE fails")
            assertFalse(viewModel.uiState.value.errorMessage.isNullOrBlank())

            // Case 2: Schwab DELETE succeeds -> DELETE runs strictly BEFORE setLiveMode(false)
            failDelete = false
            orderStatusAfterCancel = "WORKING"
            callEvents.clear()
            viewModel.onExecutionModeToggleRequested(false)
            awaitCondition { !isLiveFlow.value && !viewModel.uiState.value.isBusy }

            assertFalse(isLiveFlow.value)
            val delIdx = callEvents.indexOf("DELETE_ORD-LIVE-1")
            val flipIdx = callEvents.indexOf("SET_LIVE_false")
            assertTrue(delIdx >= 0 && flipIdx > delIdx, "Expected DELETE before SET_LIVE_false, got $callEvents")
            collectJob.cancel()
        } finally {
            server.shutdown()
        }
    }
}
