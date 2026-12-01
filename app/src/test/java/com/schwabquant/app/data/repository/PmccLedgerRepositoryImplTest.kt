package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.PmccRollAttributionEngine
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.dao.PmccLedgerDao
import com.schwabquant.app.data.local.entity.PmccBrokerExecutionEntity
import com.schwabquant.app.data.local.entity.PmccLeapsLotEntity
import com.schwabquant.app.data.local.entity.PmccLedgerSyncStateEntity
import com.schwabquant.app.data.local.entity.PmccRollLinkEntity
import com.schwabquant.app.data.local.entity.PmccShortCycleEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.api.SchwabTraderApi
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.AttributionMethod
import com.schwabquant.app.domain.model.Position
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.math.BigDecimal
import java.time.Instant

class PmccLedgerRepositoryImplTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun createApi(): SchwabTraderApi {
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            explicitNulls = false
        }
        return Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SchwabTraderApi::class.java)
    }

    private fun fakeOptionPosition(symbol: String = "IWM   261218C00235000"): Position =
        Position(
            symbol = symbol,
            underlyingSymbol = "IWM",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("-1"),
            averageCost = BigDecimal("3.10"),
            markPrice = BigDecimal("2.50"),
            marketValue = BigDecimal("-250.0"),
            unrealizedPnl = BigDecimal("60.0"),
            unrealizedPnlPercent = 19.35,
            isCall = true,
            strike = 235.0,
            expirationDate = "2026-12-18",
            daysToExpiration = 30
        )

    @Test
    fun `shadow mode strictly blocks Schwab network calls and returns clean empty summary`() = runTest {
        val traderApi = mockk<SchwabTraderApi>(relaxed = true)
        val dao = FakePmccLedgerDao()
        val vault = mockk<CredentialVault>(relaxed = true)
        every { vault.getAccessToken() } returns "token-123"
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true)
        every { prefs.isLiveMode } returns flowOf(false)

        val repo = PmccLedgerRepositoryImpl(
            traderApi = traderApi,
            pmccLedgerDao = dao,
            rollAttributionEngine = PmccRollAttributionEngine(OccSymbolFormatter()),
            credentialVault = vault,
            preferences = prefs
        )

        val result = repo.syncFromSchwab("HASH_LIVE_123", listOf(fakeOptionPosition())).getOrThrow()
        assertTrue(result.leapsLots.isEmpty())
        assertTrue(result.shortCycles.isEmpty())
        coVerify(exactly = 0) { traderApi.getTransactions(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `initial backfill issues separate TRADE and RECEIVE_AND_DELIVER calls across 59-day chunks`() = runTest {
        val recordedTypes = mutableListOf<String>()
        val recordedUrls = mutableListOf<String>()
        val nowMs = Instant.parse("2026-11-24T12:00:00Z").toEpochMilli()

        val leapsTradeJson = """
            [
              {
                "activityId": 9001,
                "time": "2026-10-01T14:30:00.000Z",
                "type": "TRADE",
                "status": "VALID",
                "orderId": 5001,
                "netAmount": -4600.67,
                "transferItems": [
                  { "instrument": { "assetType": "CURRENCY" }, "cost": -0.67, "feeType": "COMMISSION" },
                  {
                    "instrument": {
                      "assetType": "OPTION",
                      "symbol": "IWM   280121C00190000",
                      "underlyingSymbol": "IWM",
                      "putCall": "CALL",
                      "strikePrice": 190.0,
                      "expirationDate": "2028-01-21T00:00:00.000Z"
                    },
                    "amount": 1.0,
                    "price": 46.00,
                    "positionEffect": "OPENING"
                  }
                ]
              }
            ]
        """.trimIndent()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                recordedUrls += request.path.orEmpty()
                val typeParam = url.queryParameter("types").orEmpty()
                recordedTypes += typeParam
                val startParam = url.queryParameter("startDate").orEmpty()
                // Return LEAPS trade on the chunk containing October 2026
                return if (typeParam == "TRADE" && startParam.startsWith("2026-09") || typeParam == "TRADE" && startParam.startsWith("2026-10")) {
                    MockResponse().setResponseCode(200).setBody(leapsTradeJson)
                } else {
                    MockResponse().setResponseCode(200).setBody("[]")
                }
            }
        }

        val dao = FakePmccLedgerDao()
        val vault = mockk<CredentialVault>(relaxed = true)
        every { vault.getAccessToken() } returns "token-live"
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true)
        every { prefs.isLiveMode } returns flowOf(true)

        val repo = PmccLedgerRepositoryImpl(
            traderApi = createApi(),
            pmccLedgerDao = dao,
            rollAttributionEngine = PmccRollAttributionEngine(OccSymbolFormatter()),
            credentialVault = vault,
            preferences = prefs,
            nowProvider = { nowMs }
        )

        val summary = repo.syncFromSchwab("ACC_HASH_1", listOf(fakeOptionPosition("IWM   280121C00190000"))).getOrThrow()

        assertEquals(PmccLedgerRepositoryImpl.STATUS_OK, summary.lastStatus)
        assertTrue(recordedTypes.contains("TRADE"))
        assertTrue(recordedTypes.contains("RECEIVE_AND_DELIVER"))
        assertTrue(recordedTypes.none { it.contains(",") }, "Never combine TRADE,RECEIVE_AND_DELIVER in one query")
        // 360 / 59 = 7 chunks * 2 types = 14 requests
        assertEquals(14, recordedUrls.size)
        assertEquals(1, summary.leapsLots.size)
    }

    @Test
    fun `EMPTY_ANOMALY guard preserves existing ledger rows when API returns empty while holding options`() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("[]")
        }

        val dao = FakePmccLedgerDao()
        dao.seedPreExisting(
            accountHash = "ACC_EMPTY",
            lots = listOf(
                PmccLeapsLotEntity(
                    lotId = "LOT_1",
                    accountHash = "ACC_EMPTY",
                    underlyingSymbol = "IWM",
                    optionSymbol = "IWM   280121C00190000",
                    strike = 190.0,
                    expirationIsoDate = "2028-01-21",
                    openTimeMs = 1_000L,
                    openPrice = 46.0,
                    openFeePerShare = 0.0,
                    effectiveEntryDebit = 46.0,
                    isOpen = true
                )
            )
        )

        val vault = mockk<CredentialVault>(relaxed = true)
        every { vault.getAccessToken() } returns "token-live"
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true)
        every { prefs.isLiveMode } returns flowOf(true)

        val repo = PmccLedgerRepositoryImpl(
            traderApi = createApi(),
            pmccLedgerDao = dao,
            rollAttributionEngine = PmccRollAttributionEngine(OccSymbolFormatter()),
            credentialVault = vault,
            preferences = prefs,
            nowProvider = { Instant.parse("2026-11-24T12:00:00Z").toEpochMilli() }
        )

        val summary = repo.syncFromSchwab("ACC_EMPTY", listOf(fakeOptionPosition())).getOrThrow()
        assertEquals(PmccLedgerRepositoryImpl.STATUS_EMPTY_ANOMALY, summary.lastStatus)
        assertEquals(1, summary.leapsLots.size, "Existing ledger rows must NOT be wiped on EMPTY_ANOMALY")
    }

    @Test
    fun `incremental sync uses 5-day overlap and assignManualRollLink preserves MANUAL_OVERRIDE`() = runTest {
        val lastSuccessMs = Instant.parse("2026-11-20T12:00:00Z").toEpochMilli()
        val nowMs = Instant.parse("2026-11-24T12:00:00Z").toEpochMilli()
        val capturedStartDates = mutableListOf<String>()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                capturedStartDates += request.requestUrl!!.queryParameter("startDate").orEmpty()
                return MockResponse().setResponseCode(200).setBody("[]")
            }
        }

        val dao = FakePmccLedgerDao()
        dao.upsertSyncStateSync(
            PmccLedgerSyncStateEntity(
                accountHash = "ACC_INC",
                lastSyncEpochMs = lastSuccessMs,
                lastSuccessEpochMs = lastSuccessMs,
                lastStatus = PmccLedgerRepositoryImpl.STATUS_OK
            )
        )
        dao.seedExecutions(
            listOf(
                PmccBrokerExecutionEntity(
                    id = 1,
                    accountHash = "ACC_INC",
                    activityId = 100L,
                    itemIdx = 0,
                    tradeTimeMs = 1_700_000_000_000L,
                    txType = "TRADE",
                    classification = "TRADE_OPEN",
                    orderId = 1L,
                    underlyingSymbol = "IWM",
                    symbol = "IWM   280121C00190000",
                    assetType = "OPTION",
                    putCall = "CALL",
                    strike = 190.0,
                    expirationIsoDate = "2028-01-21",
                    quantity = 1.0,
                    price = 46.0,
                    allocatedFeeDollars = 0.0,
                    allocatedFeePerShare = 0.0,
                    positionEffect = "OPENING"
                ),
                PmccBrokerExecutionEntity(
                    id = 2,
                    accountHash = "ACC_INC",
                    activityId = 101L,
                    itemIdx = 0,
                    tradeTimeMs = 1_700_000_100_000L,
                    txType = "TRADE",
                    classification = "TRADE_OPEN",
                    orderId = 2L,
                    underlyingSymbol = "IWM",
                    symbol = "IWM   290119C00195000",
                    assetType = "OPTION",
                    putCall = "CALL",
                    strike = 195.0,
                    expirationIsoDate = "2029-01-19",
                    quantity = 1.0,
                    price = 44.0,
                    allocatedFeeDollars = 0.0,
                    allocatedFeePerShare = 0.0,
                    positionEffect = "OPENING"
                ),
                PmccBrokerExecutionEntity(
                    id = 3,
                    accountHash = "ACC_INC",
                    activityId = 102L,
                    itemIdx = 0,
                    tradeTimeMs = 1_700_100_000_000L,
                    txType = "TRADE",
                    classification = "TRADE_OPEN",
                    orderId = 3L,
                    underlyingSymbol = "IWM",
                    symbol = "IWM   261218C00235000",
                    assetType = "OPTION",
                    putCall = "CALL",
                    strike = 235.0,
                    expirationIsoDate = "2026-12-18",
                    quantity = -1.0,
                    price = 3.10,
                    allocatedFeeDollars = 0.0,
                    allocatedFeePerShare = 0.0,
                    positionEffect = "OPENING"
                )
            )
        )

        val vault = mockk<CredentialVault>(relaxed = true)
        every { vault.getAccessToken() } returns "token-live"
        val prefs = mockk<AppPreferencesDataStore>(relaxed = true)
        every { prefs.isLiveMode } returns flowOf(true)

        val repo = PmccLedgerRepositoryImpl(
            traderApi = createApi(),
            pmccLedgerDao = dao,
            rollAttributionEngine = PmccRollAttributionEngine(OccSymbolFormatter()),
            credentialVault = vault,
            preferences = prefs,
            nowProvider = { nowMs }
        )

        // 5-day overlap: 2026-11-20T12:00:00Z - 5d = 2026-11-15T12:00:00.000Z
        val synced = repo.syncFromSchwab("ACC_INC", emptyList()).getOrThrow()
        assertEquals(2, capturedStartDates.size)
        assertTrue(capturedStartDates.all { it == "2026-11-15T12:00:00.000Z" })

        val targetCycleId = synced.shortCycles.first().cycleId
        val secondLotId = synced.leapsLots.first { it.strike == 195.0 }.lotId
        val updated = repo.assignManualRollLink("ACC_INC", targetCycleId, secondLotId).getOrThrow()
        val link = updated.rollLinks.first { it.shortCycleId == targetCycleId }
        assertEquals(secondLotId, link.leapsLotId)
        assertEquals(AttributionMethod.MANUAL_OVERRIDE, link.method)

        // Rebuild must preserve MANUAL_OVERRIDE
        val rebuilt = repo.rebuildLedgerFromRaw("ACC_INC").getOrThrow()
        val rebuiltLink = rebuilt.rollLinks.first { it.shortCycleId == targetCycleId }
        assertEquals(secondLotId, rebuiltLink.leapsLotId)
        assertEquals(AttributionMethod.MANUAL_OVERRIDE, rebuiltLink.method)
    }

    private class FakePmccLedgerDao : PmccLedgerDao {
        private val executions = mutableListOf<PmccBrokerExecutionEntity>()
        private val lotsFlow = MutableStateFlow<List<PmccLeapsLotEntity>>(emptyList())
        private val cyclesFlow = MutableStateFlow<List<PmccShortCycleEntity>>(emptyList())
        private val linksFlow = MutableStateFlow<List<PmccRollLinkEntity>>(emptyList())
        private val syncStates = MutableStateFlow<Map<String, PmccLedgerSyncStateEntity>>(emptyMap())

        fun seedPreExisting(accountHash: String, lots: List<PmccLeapsLotEntity>) {
            lotsFlow.value = lotsFlow.value.filterNot { it.accountHash == accountHash } + lots
        }

        fun seedExecutions(items: List<PmccBrokerExecutionEntity>) {
            executions.addAll(items)
        }

        fun upsertSyncStateSync(state: PmccLedgerSyncStateEntity) {
            syncStates.value = syncStates.value + (state.accountHash to state)
        }

        override suspend fun insertExecutionsIgnore(items: List<PmccBrokerExecutionEntity>): List<Long> {
            return items.map { item ->
                val exists = executions.any {
                    it.accountHash == item.accountHash &&
                        it.activityId == item.activityId &&
                        it.itemIdx == item.itemIdx
                }
                if (exists) {
                    -1L
                } else {
                    executions += item
                    executions.size.toLong()
                }
            }
        }

        override suspend fun getExecutionsForAccount(accountHash: String): List<PmccBrokerExecutionEntity> =
            executions.filter { it.accountHash == accountHash }
                .sortedWith(compareBy({ it.tradeTimeMs }, { it.activityId }, { it.itemIdx }))

        override fun observeLeapsLots(accountHash: String): Flow<List<PmccLeapsLotEntity>> =
            lotsFlow.map { list -> list.filter { it.accountHash == accountHash } }

        override suspend fun getLeapsLotsSnapshot(accountHash: String): List<PmccLeapsLotEntity> =
            lotsFlow.value.filter { it.accountHash == accountHash }

        override fun observeShortCycles(accountHash: String): Flow<List<PmccShortCycleEntity>> =
            cyclesFlow.map { list -> list.filter { it.accountHash == accountHash } }

        override suspend fun getShortCyclesSnapshot(accountHash: String): List<PmccShortCycleEntity> =
            cyclesFlow.value.filter { it.accountHash == accountHash }

        override fun observeRollLinks(accountHash: String): Flow<List<PmccRollLinkEntity>> =
            linksFlow.map { list -> list.filter { it.accountHash == accountHash } }

        override suspend fun getRollLinksSnapshot(accountHash: String): List<PmccRollLinkEntity> =
            linksFlow.value.filter { it.accountHash == accountHash }

        override suspend fun getManualOverrideLinks(accountHash: String): List<PmccRollLinkEntity> =
            linksFlow.value.filter { it.accountHash == accountHash && it.method == AttributionMethod.MANUAL_OVERRIDE.name }

        override suspend fun upsertRollLink(link: PmccRollLinkEntity) {
            linksFlow.value = linksFlow.value.filterNot { it.shortCycleId == link.shortCycleId } + link
        }

        override suspend fun deleteRollLink(shortCycleId: String) {
            linksFlow.value = linksFlow.value.filterNot { it.shortCycleId == shortCycleId }
        }

        override suspend fun deleteLeapsLotsForAccount(accountHash: String) {
            lotsFlow.value = lotsFlow.value.filterNot { it.accountHash == accountHash }
        }

        override suspend fun deleteShortCyclesForAccount(accountHash: String) {
            cyclesFlow.value = cyclesFlow.value.filterNot { it.accountHash == accountHash }
        }

        override suspend fun deleteAutoRollLinksForAccount(accountHash: String) {
            linksFlow.value = linksFlow.value.filterNot {
                it.accountHash == accountHash && it.method != AttributionMethod.MANUAL_OVERRIDE.name
            }
        }

        override suspend fun deleteAllRollLinksForAccount(accountHash: String) {
            linksFlow.value = linksFlow.value.filterNot { it.accountHash == accountHash }
        }

        override suspend fun upsertLeapsLots(lots: List<PmccLeapsLotEntity>) {
            val ids = lots.mapTo(HashSet()) { it.lotId }
            lotsFlow.value = lotsFlow.value.filterNot { it.lotId in ids } + lots
        }

        override suspend fun upsertShortCycles(cycles: List<PmccShortCycleEntity>) {
            val ids = cycles.mapTo(HashSet()) { it.cycleId }
            cyclesFlow.value = cyclesFlow.value.filterNot { it.cycleId in ids } + cycles
        }

        override suspend fun upsertRollLinks(links: List<PmccRollLinkEntity>) {
            val ids = links.mapTo(HashSet()) { it.shortCycleId }
            linksFlow.value = linksFlow.value.filterNot { it.shortCycleId in ids } + links
        }

        override suspend fun replaceDerivedLedgerPreservingOverrides(
            accountHash: String,
            leapsLots: List<PmccLeapsLotEntity>,
            shortCycles: List<PmccShortCycleEntity>,
            rollLinks: List<PmccRollLinkEntity>
        ) {
            deleteLeapsLotsForAccount(accountHash)
            deleteShortCyclesForAccount(accountHash)
            deleteAutoRollLinksForAccount(accountHash)
            upsertLeapsLots(leapsLots)
            upsertShortCycles(shortCycles)
            upsertRollLinks(rollLinks)
        }

        override fun observeSyncState(accountHash: String): Flow<PmccLedgerSyncStateEntity?> =
            syncStates.map { it[accountHash] }

        override suspend fun getSyncState(accountHash: String): PmccLedgerSyncStateEntity? =
            syncStates.value[accountHash]

        override suspend fun upsertSyncState(state: PmccLedgerSyncStateEntity) {
            syncStates.value = syncStates.value + (state.accountHash to state)
        }
    }
}
