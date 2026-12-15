package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.TokenBucketRateLimiter
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.data.local.dao.WatchlistDao
import com.schwabquant.app.data.remote.api.SchwabMarketDataApi
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.time.ZoneId
import java.time.ZonedDateTime

class MarketDataRepositoryImplTest {

    private lateinit var server: MockWebServer
    private lateinit var marketDataApi: SchwabMarketDataApi

    private val fixedNowMs = 1_795_120_000_000L

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }
        marketDataApi = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(SchwabMarketDataApi::class.java)
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    private fun buildRepo(
        api: SchwabMarketDataApi = marketDataApi,
        demoCandles: DemoChartCandleProvider = spyk(DemoChartCandleProvider()),
        demoChains: DemoOptionChainProvider = spyk(DemoOptionChainProvider()),
        rateLimiter: TokenBucketRateLimiter = TokenBucketRateLimiter(),
        nowMs: () -> Long = { fixedNowMs }
    ): Triple<MarketDataRepositoryImpl, DemoChartCandleProvider, DemoOptionChainProvider> {
        val repo = MarketDataRepositoryImpl(
            marketDataApi = api,
            watchlistDao = mockk<WatchlistDao>(relaxed = true),
            demoChartCandleProvider = demoCandles,
            rateLimiter = rateLimiter,
            nowProvider = nowMs,
            demoOptionChainProvider = demoChains,
            optionChainParser = OptionChainParser()
        )
        return Triple(repo, demoCandles, demoChains)
    }

    @Test
    fun `LIVE mode fails closed for getChartCandles on disabled network, HTTP error, and empty response with zero demo calls`() = runTest {
        val (repo, demoCandles, _) = buildRepo()

        // 1. allowLiveNetwork = false -> immediate failure, 0 HTTP requests, 0 demo calls
        val disabled = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(disabled.isFailure)
        assertEquals(0, server.requestCount)

        // 2. HTTP 500 -> Result.failure, 0 demo calls
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500).setBody("""{"error":"server"}""")
        }
        val httpError = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        )
        assertTrue(httpError.isFailure)

        // 3. Empty candles -> Result.failure, 0 demo calls
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"symbol":"SPY","empty":true,"candles":[]}""")
        }
        val emptyLive = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        )
        assertTrue(emptyLive.isFailure)

        verify(exactly = 0) { demoCandles.buildDemoCandles(any(), any(), any()) }
        verify(exactly = 0) { demoCandles.buildAlignedDemoCandles(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `LIVE mode fails closed for getOptionChain and getSingleTickerOptionChain with zero demo calls`() = runTest {
        val (repo, _, demoChains) = buildRepo()

        // 1. allowLiveNetwork = false -> failure
        val disabled = repo.getOptionChain(
            symbol = "IWM",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(disabled.isFailure)
        assertEquals(0, server.requestCount)

        // 2. HTTP 503 -> failure
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503)
        }
        val httpError = repo.getSingleTickerOptionChain(
            symbol = "IWM",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        )
        assertTrue(httpError.isFailure)

        // 3. Invalid / empty parsed chain (underlyingPrice=0, no contracts) -> failure
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(
                    """{"symbol":"IWM","underlyingPrice":0.0,"callExpDateMap":{},"putExpDateMap":{}}"""
                )
        }
        val emptyChain = repo.getOptionChain(
            symbol = "IWM",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        )
        assertTrue(emptyChain.isFailure)

        verify(exactly = 0) { demoChains.buildDemoData(any(), any(), any()) }
    }

    @Test
    fun `SHADOW mode returns DEMO when offline and DEMO_FALLBACK when live fails for candles and chains`() = runTest {
        val (repo, _, _) = buildRepo()

        // 1. SHADOW offline candles -> DEMO, zero HTTP requests
        val offlineCandles = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M30,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false,
            anchorEndEpochSeconds = 1_795_120_000L,
            minDemoBars = 240
        )
        assertTrue(offlineCandles.isSuccess)
        val offlineChart = offlineCandles.getOrThrow()
        assertEquals(MarketDataOrigin.DEMO, offlineChart.origin)
        assertTrue(offlineChart.origin.isDemo)
        assertFalse(offlineChart.origin.isLive)
        assertTrue(offlineChart.candles.size >= 240)
        assertEquals(0, server.requestCount)

        // 2. SHADOW offline option chain -> DEMO with volRank + sma50 populated, zero HTTP requests
        val offlineChain = repo.getOptionChain(
            symbol = "IWM",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(offlineChain.isSuccess)
        val offlineChainVal = offlineChain.getOrThrow()
        assertEquals(MarketDataOrigin.DEMO, offlineChainVal.origin)
        assertTrue(offlineChainVal.origin.isDemo)
        assertNotNull(offlineChainVal.volRank)
        assertNotNull(offlineChainVal.sma50)
        assertTrue(offlineChainVal.chain.contracts.isNotEmpty())
        assertEquals(0, server.requestCount)

        // 3. SHADOW with allowLiveNetwork = true when live fails -> DEMO_FALLBACK
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }
        val fallbackCandles = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M30,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(fallbackCandles.isSuccess)
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, fallbackCandles.getOrThrow().origin)
        assertTrue(fallbackCandles.getOrThrow().origin.isDemo)

        val fallbackChain = repo.getSingleTickerOptionChain(
            symbol = "IWM",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(fallbackChain.isSuccess)
        val fallbackChainVal = fallbackChain.getOrThrow()
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, fallbackChainVal.origin)
        assertTrue(fallbackChainVal.origin.isDemo)
        assertNotNull(fallbackChainVal.volRank)
        assertNotNull(fallbackChainVal.sma50)
    }

    @Test
    fun `mode-keyed cache prevents SHADOW demo candles or chains from leaking into LIVE reads`() = runTest {
        val (repo, _, _) = buildRepo()

        // Populate SHADOW caches first (offline DEMO)
        val shadowCandles = repo.getChartCandles(
            symbol = "QQQ",
            timeframe = ChartTimeframe.D1,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertEquals(MarketDataOrigin.DEMO, shadowCandles.getOrThrow().origin)

        val shadowChain = repo.getOptionChain(
            symbol = "QQQ",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertEquals(MarketDataOrigin.DEMO, shadowChain.getOrThrow().origin)

        // Even when live network fails, subsequent LIVE read must NOT hit SHADOW cache
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }
        val liveCandlesFail = repo.getChartCandles(
            symbol = "QQQ",
            timeframe = ChartTimeframe.D1,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(liveCandlesFail.isFailure)

        val liveChainFail = repo.getOptionChain(
            symbol = "QQQ",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(liveChainFail.isFailure)

        // Now serve valid live responses -> LIVE returns LIVE origin without SHADOW pollution
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/pricehistory") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "symbol": "QQQ",
                          "empty": false,
                          "candles": [
                            {"open": 500.0, "high": 505.0, "low": 499.0, "close": 504.0, "volume": 1000000.0, "datetime": 1795036800000}
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/chains") -> MockResponse().setResponseCode(200).setBody(validOptionChainJson("QQQ", 504.0))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val liveCandlesOk = repo.getChartCandles(
            symbol = "QQQ",
            timeframe = ChartTimeframe.D1,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false
        ).getOrThrow()
        assertEquals(MarketDataOrigin.LIVE, liveCandlesOk.origin)
        assertEquals(1, liveCandlesOk.candles.size)
        assertEquals(504.0, liveCandlesOk.candles.single().close, 1e-6)

        val liveChainOk = repo.getOptionChain(
            symbol = "QQQ",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false
        ).getOrThrow()
        assertEquals(MarketDataOrigin.LIVE, liveChainOk.origin)
        assertEquals(504.0, liveChainOk.chain.underlyingPrice, 1e-6)
    }

    @Test
    fun `intraday ChartCandles runs IntradayCandleSanitizer once and H1 queries frequency=30 and aggregates hourly`() = runTest {
        val (repo, _, _) = buildRepo()
        val nyZone = ZoneId.of("America/New_York")
        // 6 bars at 30m intervals: 09:30, 10:00, 10:30, 11:00, 11:30, 12:00
        // Bar index 2 (10:30) has an isolated single-bar off-exchange Form-T print spike at close=180.0
        // while neighbors are ~100.0 -> IntradayCandleSanitizer clamps it before H1 aggregation!
        val base = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone)
        val barsJson = (0 until 6).joinToString(",") { idx ->
            val dtMs = base.plusMinutes(idx * 30L).toInstant().toEpochMilli()
            val close = if (idx == 2) 180.0 else 100.0 + idx * 0.2
            val high = if (idx == 2) 181.0 else 100.5 + idx * 0.2
            val low = 99.5 + idx * 0.2
            val open = 100.0 + idx * 0.2
            """{"open":$open,"high":$high,"low":$low,"close":$close,"volume":10000,"datetime":$dtMs}"""
        }

        val recordedRequests = mutableListOf<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                recordedRequests.add(request)
                return MockResponse().setResponseCode(200).setBody(
                    """{"symbol":"SPY","empty":false,"candles":[$barsJson]}"""
                )
            }
        }

        val h1Result = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.H1,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        ).getOrThrow()

        assertEquals(MarketDataOrigin.LIVE, h1Result.origin)
        assertEquals(1, recordedRequests.size)
        val url = recordedRequests.single().requestUrl!!
        assertEquals("minute", url.queryParameter("frequencyType"))
        assertEquals("30", url.queryParameter("frequency"))

        // 09:30 -> 09:00 hour bucket (1 bar); 10:00 + 10:30 -> 10:00 hour bucket; 11:00 + 11:30 -> 11:00; 12:00 -> 12:00
        assertEquals(4, h1Result.candles.size)
        val tenAmHour = h1Result.candles[1]
        // Without sanitizer, 10:00 hour close & high would be 180/181! With sanitizer, interpolated around ~100.4
        assertTrue(tenAmHour.high < 105.0, "Expected Form-T spike clamped before H1 aggregation, got high=${tenAmHour.high}")
        assertTrue(tenAmHour.close < 105.0, "Expected Form-T spike clamped before H1 aggregation, got close=${tenAmHour.close}")
    }

    @Test
    fun `CancellationException is rethrown in both LIVE and SHADOW modes without fallback`() = runTest {
        val mockApi = mockk<SchwabMarketDataApi>()
        coEvery {
            mockApi.getPriceHistory(any(), any(), any(), any(), any(), any(), any(), any())
        } throws CancellationException("cancelled pricehistory")
        coEvery {
            mockApi.getOptionChain(any(), any(), any(), any(), any())
        } throws CancellationException("cancelled chains")

        val demoCandles = spyk(DemoChartCandleProvider())
        val demoChains = spyk(DemoOptionChainProvider())
        val (repo, _, _) = buildRepo(api = mockApi, demoCandles = demoCandles, demoChains = demoChains)

        assertThrows<CancellationException> {
            repo.getChartCandles("SPY", ChartTimeframe.D1, ExecutionMode.LIVE, forceRefresh = false)
        }
        assertThrows<CancellationException> {
            repo.getChartCandles("SPY", ChartTimeframe.D1, ExecutionMode.SHADOW, forceRefresh = false, allowLiveNetwork = true)
        }
        assertThrows<CancellationException> {
            repo.getOptionChain("SPY", ExecutionMode.LIVE, forceRefresh = false)
        }
        assertThrows<CancellationException> {
            repo.getOptionChain("SPY", ExecutionMode.SHADOW, forceRefresh = false, allowLiveNetwork = true)
        }

        verify(exactly = 0) { demoCandles.buildDemoCandles(any(), any(), any()) }
        verify(exactly = 0) { demoCandles.buildAlignedDemoCandles(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { demoChains.buildDemoData(any(), any(), any()) }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `deprecated 2 and 3 arg legacy overloads execute strictly as LIVE fail-closed`() = runTest {
        val (repo, demoCandles, demoChains) = buildRepo()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }

        assertTrue(repo.getChartCandles("SPY", ChartTimeframe.D1, forceRefresh = true).isFailure)
        assertTrue(repo.getOptionChain("SPY", forceRefresh = true).isFailure)
        assertTrue(repo.getSingleTickerOptionChain("SPY", forceRefresh = true).isFailure)

        verify(exactly = 0) { demoCandles.buildDemoCandles(any(), any(), any()) }
        verify(exactly = 0) { demoChains.buildDemoData(any(), any(), any()) }
    }

    @Test
    fun `getTwoYearDailyBars enforces LIVE fail-closed, SHADOW DEMO vs DEMO_FALLBACK, and mode-keyed cache isolation`() = runTest {
        val (repo, demoCandles, _) = buildRepo()

        // 1. LIVE with allowLiveNetwork = false -> immediate failure, 0 HTTP calls, 0 demo calls
        val liveDisabled = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(liveDisabled.isFailure)
        assertEquals(0, server.requestCount)

        // 2. SHADOW with allowLiveNetwork = false -> DEMO, 0 HTTP calls
        val shadowOffline = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(shadowOffline.isSuccess)
        val offlineRes = shadowOffline.getOrThrow()
        assertEquals(MarketDataOrigin.DEMO, offlineRes.origin)
        assertTrue(offlineRes.origin.isDemo)
        assertTrue(offlineRes.bars.isNotEmpty())
        assertEquals(0, server.requestCount)

        // 3. SHADOW with allowLiveNetwork = true and HTTP 500 -> DEMO_FALLBACK (distinct cache key from offline DEMO)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }
        val shadowFallback = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(shadowFallback.isSuccess)
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, shadowFallback.getOrThrow().origin)
        assertEquals(1, server.requestCount)

        // 4. LIVE must NOT read SHADOW cache on HTTP 500 or empty response -> fail closed
        val liveHttpFail = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(liveHttpFail.isFailure)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"symbol":"AAPL","empty":true,"candles":[]}""")
        }
        val liveEmptyFail = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = true
        )
        assertTrue(liveEmptyFail.isFailure)
        verify(exactly = 2) { demoCandles.buildTwoYearDailyDemoBars("AAPL", fixedNowMs) }

        // 5. LIVE succeeds with valid bars, then allowLiveNetwork = false still fails closed even after cache population
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "symbol": "AAPL",
                      "empty": false,
                      "candles": [
                        {"open": 210.0, "high": 215.0, "low": 209.0, "close": 214.0, "volume": 5000000.0, "datetime": 1795036800000}
                      ]
                    }
                    """.trimIndent()
                )
        }
        val liveOk = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = true
        ).getOrThrow()
        assertEquals(MarketDataOrigin.LIVE, liveOk.origin)
        assertEquals(214.0, liveOk.bars.single().close, 1e-6)

        val liveDisabledAfterCache = repo.getTwoYearDailyBars(
            symbol = "AAPL",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(liveDisabledAfterCache.isFailure)
        verify(exactly = 2) { demoCandles.buildTwoYearDailyDemoBars("AAPL", fixedNowMs) }
    }

    @Test
    fun `LIVE mode fails closed when allowLiveNetwork becomes false after LIVE cache population for candles and chains`() = runTest {
        val (repo, _, _) = buildRepo()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/pricehistory") -> MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "symbol": "MSFT",
                          "empty": false,
                          "candles": [
                            {"open": 420.0, "high": 425.0, "low": 419.0, "close": 424.0, "volume": 1200000.0, "datetime": 1795036800000}
                          ]
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/chains") -> MockResponse().setResponseCode(200).setBody(validOptionChainJson("MSFT", 424.0))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        assertEquals(
            MarketDataOrigin.LIVE,
            repo.getChartCandles("MSFT", ChartTimeframe.D1, ExecutionMode.LIVE, forceRefresh = false, allowLiveNetwork = true)
                .getOrThrow().origin
        )
        assertEquals(
            MarketDataOrigin.LIVE,
            repo.getOptionChain("MSFT", ExecutionMode.LIVE, forceRefresh = false, allowLiveNetwork = true)
                .getOrThrow().origin
        )

        val candlesBlocked = repo.getChartCandles(
            symbol = "MSFT",
            timeframe = ChartTimeframe.D1,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        val chainBlocked = repo.getOptionChain(
            symbol = "MSFT",
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(candlesBlocked.isFailure)
        assertTrue(chainBlocked.isFailure)
    }

    @Test
    fun `rateLimiter acquires for every live request within 120 req_min cap and never sends frequency=60`() = runTest {
        val rateLimiter = spyk(TokenBucketRateLimiter())
        assertEquals(120, TokenBucketRateLimiter.MAX_REQUESTS_PER_MINUTE)
        val (repo, _, _) = buildRepo(rateLimiter = rateLimiter)

        val recordedUrls = mutableListOf<String>()
        val frequencies = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                recordedUrls += url.encodedPath
                if (url.encodedPath.startsWith("/pricehistory")) {
                    frequencies += url.queryParameter("frequency")
                    return MockResponse().setResponseCode(200).setBody(
                        """
                        {
                          "symbol": "SPY",
                          "empty": false,
                          "candles": [
                            {"open": 580.0, "high": 582.0, "low": 579.0, "close": 581.0, "volume": 50000.0, "datetime": 1795096200000}
                          ]
                        }
                        """.trimIndent()
                    )
                }
                return MockResponse().setResponseCode(200).setBody(validOptionChainJson("SPY", 581.0))
            }
        }

        // Offline SHADOW call must acquire 0 rate-limiter tokens
        assertTrue(
            repo.getChartCandles("SPY", ChartTimeframe.M5, ExecutionMode.SHADOW, forceRefresh = false, allowLiveNetwork = false).isSuccess
        )
        coVerify(exactly = 0) { rateLimiter.acquire() }

        // Exercise every ChartTimeframe + OptionChain + TwoYearDailyBars in LIVE
        for (tf in ChartTimeframe.entries) {
            assertTrue(
                repo.getChartCandles("SPY", tf, ExecutionMode.LIVE, forceRefresh = true, allowLiveNetwork = true).isSuccess
            )
        }
        assertTrue(repo.getOptionChain("SPY", ExecutionMode.LIVE, forceRefresh = true, allowLiveNetwork = true).isSuccess)
        assertTrue(repo.getTwoYearDailyBars("SPY", ExecutionMode.LIVE, forceRefresh = true, allowLiveNetwork = true).isSuccess)

        val expectedHttpCount = ChartTimeframe.entries.size + 2
        assertEquals(expectedHttpCount, recordedUrls.size)
        assertTrue(frequencies.none { it == "60" }, "Forbidden frequency=60 requested: $frequencies")
        coVerify(exactly = expectedHttpCount) { rateLimiter.acquire() }
    }

    @Test
    fun `IntradayCandleSanitizer runs strictly once per intraday ChartCandles call and zero times for daily`() = runTest {
        val (repo, _, _) = buildRepo()
        val nyZone = ZoneId.of("America/New_York")
        val base = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone)
        val barsJson = (0 until 6).joinToString(",") { idx ->
            val dtMs = base.plusMinutes(idx * 5L).toInstant().toEpochMilli()
            """{"open":100.0,"high":100.5,"low":99.5,"close":100.2,"volume":5000,"datetime":$dtMs}"""
        }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"symbol":"NVDA","empty":false,"candles":[$barsJson]}""")
        }

        mockkObject(IntradayCandleSanitizer)
        try {
            assertTrue(repo.getChartCandles("NVDA", ChartTimeframe.M5, ExecutionMode.LIVE, forceRefresh = true).isSuccess)
            verify(exactly = 1) { IntradayCandleSanitizer.sanitizeChartCandles(any()) }

            assertTrue(repo.getChartCandles("NVDA", ChartTimeframe.D1, ExecutionMode.LIVE, forceRefresh = true).isSuccess)
            verify(exactly = 1) { IntradayCandleSanitizer.sanitizeChartCandles(any()) }

            assertTrue(
                repo.getChartCandles("NVDA", ChartTimeframe.M15, ExecutionMode.SHADOW, forceRefresh = true, allowLiveNetwork = false)
                    .isSuccess
            )
            verify(exactly = 2) { IntradayCandleSanitizer.sanitizeChartCandles(any()) }
        } finally {
            unmockkObject(IntradayCandleSanitizer)
        }
    }

    @Test
    fun `getSingleTickerOptionChain requests 100 strikes without reusing 60-strike standard cache and isolates SHADOW from LIVE`() = runTest {
        val (repo, _, _) = buildRepo()
        val requestedStrikeCounts = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedStrikeCounts += request.requestUrl?.queryParameter("strikeCount")
                return MockResponse().setResponseCode(200).setBody(validOptionChainJson("AAPL", 228.0))
            }
        }

        // Populate SHADOW first -> must not bleed into LIVE
        val shadowSingle = repo.getSingleTickerOptionChain(
            symbol = "AAPL",
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = false,
            allowLiveNetwork = false
        ).getOrThrow()
        assertEquals(MarketDataOrigin.DEMO, shadowSingle.origin)
        assertEquals(0, requestedStrikeCounts.size)

        // Standard AAPL chain in LIVE -> strikeCount=60
        val liveStd = repo.getOptionChain("AAPL", ExecutionMode.LIVE, forceRefresh = false).getOrThrow()
        assertEquals(MarketDataOrigin.LIVE, liveStd.origin)
        assertEquals(listOf("60"), requestedStrikeCounts)

        // Single-ticker AAPL chain in LIVE -> must NOT hit 60-strike cache, must request strikeCount=100
        val liveSingle = repo.getSingleTickerOptionChain("AAPL", ExecutionMode.LIVE, forceRefresh = false).getOrThrow()
        assertEquals(MarketDataOrigin.LIVE, liveSingle.origin)
        assertEquals(listOf("60", "100"), requestedStrikeCounts)
    }

    private fun validOptionChainJson(symbol: String, spot: Double): String = """
        {
          "symbol": "$symbol",
          "status": "SUCCESS",
          "underlyingPrice": $spot,
          "volatility": 22.0,
          "interestRate": 4.5,
          "callExpDateMap": {
            "2026-12-18:30": {
              "$spot": [
                {
                  "putCall": "CALL",
                  "symbol": "${symbol.padEnd(6, ' ')}261218C00504000",
                  "bid": 8.40,
                  "ask": 8.60,
                  "last": 8.50,
                  "mark": 8.50,
                  "openInterest": 1500.0,
                  "totalVolume": 250.0,
                  "volatility": 22.0,
                  "delta": 0.52,
                  "gamma": 0.03,
                  "theta": -0.12,
                  "vega": 0.35,
                  "strikePrice": $spot,
                  "daysToExpiration": 30.0
                }
              ]
            }
          },
          "putExpDateMap": {}
        }
    """.trimIndent()
}
