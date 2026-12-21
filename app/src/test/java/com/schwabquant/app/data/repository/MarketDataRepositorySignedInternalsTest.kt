package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.TokenBucketRateLimiter
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.data.local.dao.WatchlistDao
import com.schwabquant.app.data.remote.api.SchwabMarketDataApi
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.spyk
import io.mockk.unmockkObject
import io.mockk.verify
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
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class MarketDataRepositorySignedInternalsTest {

    private lateinit var server: MockWebServer
    private lateinit var marketDataApi: SchwabMarketDataApi

    private val nyZone: ZoneId = ChartTimeframeMapper.NEW_YORK_ZONE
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
        demoOptionChains: DemoOptionChainProvider = spyk(DemoOptionChainProvider()),
        demoCandles: DemoChartCandleProvider = spyk(DemoChartCandleProvider(demoOptionChains))
    ): Triple<MarketDataRepositoryImpl, DemoChartCandleProvider, DemoOptionChainProvider> {
        val repo = MarketDataRepositoryImpl(
            marketDataApi = marketDataApi,
            watchlistDao = mockk<WatchlistDao>(relaxed = true),
            demoChartCandleProvider = demoCandles,
            rateLimiter = TokenBucketRateLimiter(),
            nowProvider = { fixedNowMs },
            demoOptionChainProvider = demoOptionChains,
            optionChainParser = OptionChainParser()
        )
        return Triple(repo, demoCandles, demoOptionChains)
    }

    @Test
    fun `LIVE getChartCandles preserves signed negative zero and positive TICK candles and bypasses IntradayCandleSanitizer`() = runTest {
        val (repo, _, _) = buildRepo()
        val base = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone)
        val expectedSeries = listOf(
            Triple(-520.0, -410.0, -545.0) to -440.0,
            Triple(-440.0, -180.0, -460.0) to -210.0,
            Triple(-210.0, 95.0, -240.0) to 0.0,
            Triple(0.0, 460.0, -40.0) to 430.0,
            Triple(430.0, 615.0, 385.0) to 590.0,
            Triple(590.0, 610.0, -320.0) to -290.0
        )
        val barsJson = expectedSeries.mapIndexed { idx, (ohl, close) ->
            val dtMs = base.plusMinutes(idx * 5L).toInstant().toEpochMilli()
            """{"open":${ohl.first},"high":${ohl.second},"low":${ohl.third},"close":$close,"volume":0,"datetime":$dtMs}"""
        }.joinToString(",")

        val requestedSymbols = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestedSymbols += request.requestUrl?.queryParameter("symbol")
                return MockResponse().setResponseCode(200).setBody(
                    """{"symbol":"${'$'}TICK","empty":false,"candles":[$barsJson]}"""
                )
            }
        }

        mockkObject(IntradayCandleSanitizer)
        try {
            val result = repo.getChartCandles(
                symbol = "\$TICK",
                timeframe = ChartTimeframe.M5,
                executionMode = ExecutionMode.LIVE,
                forceRefresh = true,
                allowLiveNetwork = true
            ).getOrThrow()

            assertEquals(MarketDataOrigin.LIVE, result.origin)
            assertEquals("\$TICK", result.symbol)
            assertEquals(listOf("\$TICK"), requestedSymbols)
            assertEquals(expectedSeries.size, result.candles.size)
            assertEquals(-520.0, result.candles[0].open, 1e-6)
            assertEquals(-545.0, result.candles[0].low, 1e-6)
            assertEquals(0.0, result.candles[2].close, 1e-6)
            assertEquals(590.0, result.candles[4].close, 1e-6)
            assertEquals(-290.0, result.candles[5].close, 1e-6)
            verify(exactly = 0) { IntradayCandleSanitizer.sanitizeChartCandles(any()) }
        } finally {
            unmockkObject(IntradayCandleSanitizer)
        }
    }

    @Test
    fun `LIVE getChartCandles remains strictly fail-closed for signed internals and VIX with zero demo fallback`() = runTest {
        val (repo, demoCandles, demoChains) = buildRepo()

        val disabledTick = repo.getChartCandles(
            symbol = "\$TICK",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = false,
            allowLiveNetwork = false
        )
        assertTrue(disabledTick.isFailure)
        assertEquals(0, server.requestCount)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(503).setBody("""{"error":"unavailable"}""")
        }

        val failedTick = repo.getChartCandles(
            symbol = "\$TICK",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true,
            allowLiveNetwork = true
        )
        val failedVix = repo.getChartCandles(
            symbol = "\$VIX",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true,
            allowLiveNetwork = true
        )

        assertTrue(failedTick.isFailure)
        assertTrue(failedVix.isFailure)
        verify(exactly = 0) { demoCandles.buildDemoCandles(any(), any(), any()) }
        verify(exactly = 0) { demoCandles.buildAlignedDemoCandles(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { demoChains.buildDemoData(any(), any(), any()) }
    }

    @Test
    fun `SHADOW demo fallback returns RTH weekday signed TICK candles and zero-volume VIX candles without invoking option chain provider`() = runTest {
        val (repo, _, demoChains) = buildRepo()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(500)
        }

        val anchorEnd = ZonedDateTime.of(2026, 11, 19, 14, 30, 0, 0, nyZone).toEpochSecond()

        mockkObject(IntradayCandleSanitizer)
        try {
            val tickFallback = repo.getChartCandles(
                symbol = "\$TICK",
                timeframe = ChartTimeframe.M5,
                executionMode = ExecutionMode.SHADOW,
                forceRefresh = true,
                allowLiveNetwork = true,
                anchorEndEpochSeconds = anchorEnd,
                minDemoBars = 260
            ).getOrThrow()

            assertEquals(MarketDataOrigin.DEMO_FALLBACK, tickFallback.origin)
            assertTrue(tickFallback.candles.size >= 260)
            assertTrue(tickFallback.candles.last().epochSeconds <= anchorEnd)
            assertTrue(tickFallback.candles.zipWithNext().all { (a, b) -> a.epochSeconds < b.epochSeconds })
            assertTrue(tickFallback.candles.any { it.close < 0.0 }, "Expected negative \$TICK closes")
            assertTrue(tickFallback.candles.any { it.low < 0.0 && it.high > 0.0 }, "Expected zero-crossing \$TICK bars")
            assertTrue(tickFallback.candles.any { it.close >= 400.0 || it.high >= 400.0 }, "Expected \$TICK bars >= +400")
            tickFallback.candles.forEach { bar ->
                assertTrue(bar.low >= -550.0 && bar.high <= 620.0, "Out of signed range: $bar")
                assertTrue(bar.high >= maxOf(bar.open, bar.close), "Invalid high: $bar")
                assertTrue(bar.low <= minOf(bar.open, bar.close), "Invalid low: $bar")
                val zdt = Instant.ofEpochSecond(bar.epochSeconds).atZone(nyZone)
                assertTrue(zdt.dayOfWeek != DayOfWeek.SATURDAY && zdt.dayOfWeek != DayOfWeek.SUNDAY)
                val time = zdt.toLocalTime()
                assertTrue(!time.isBefore(LocalTime.of(9, 30)) && time.isBefore(LocalTime.of(16, 0)))
            }
            verify(exactly = 0) { IntradayCandleSanitizer.sanitizeChartCandles(any()) }
        } finally {
            unmockkObject(IntradayCandleSanitizer)
        }

        // Verify H1 aggregation works cleanly for signed internals
        val tickH1 = repo.getChartCandles(
            symbol = "\$TICK",
            timeframe = ChartTimeframe.H1,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = true,
            allowLiveNetwork = false,
            anchorEndEpochSeconds = anchorEnd,
            minDemoBars = 60
        ).getOrThrow()
        assertEquals(MarketDataOrigin.DEMO, tickH1.origin)
        assertTrue(tickH1.candles.size >= 60)
        assertTrue(tickH1.candles.any { it.low < 0.0 })
        assertTrue(tickH1.candles.any { it.high >= 400.0 })
        assertTrue(tickH1.candles.all { it.low >= -550.0 && it.high <= 620.0 })

        // Verify $VIX zero-volume RTH weekday candles in 15.5..22.0
        val vixFallback = repo.getChartCandles(
            symbol = "\$VIX",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = true,
            allowLiveNetwork = true,
            anchorEndEpochSeconds = anchorEnd,
            minDemoBars = 250
        ).getOrThrow()
        assertEquals(MarketDataOrigin.DEMO_FALLBACK, vixFallback.origin)
        assertTrue(vixFallback.candles.size >= 250)
        assertTrue(vixFallback.candles.zipWithNext().all { (a, b) -> a.epochSeconds < b.epochSeconds })
        vixFallback.candles.forEach { bar ->
            assertEquals(0L, bar.volume, "Expected zero volume on \$VIX candle")
            assertTrue(bar.low >= 15.5 && bar.high <= 22.0, "Out of VIX range 15.5..22.0: $bar")
            assertTrue(bar.high >= maxOf(bar.open, bar.close))
            assertTrue(bar.low <= minOf(bar.open, bar.close))
            val zdt = Instant.ofEpochSecond(bar.epochSeconds).atZone(nyZone)
            assertTrue(zdt.dayOfWeek != DayOfWeek.SATURDAY && zdt.dayOfWeek != DayOfWeek.SUNDAY)
            val time = zdt.toLocalTime()
            assertTrue(!time.isBefore(LocalTime.of(9, 30)) && time.isBefore(LocalTime.of(16, 0)))
        }

        // Verify $VIX H1 also preserves volume == 0L and 15.5..22.0
        val vixH1 = repo.getChartCandles(
            symbol = "\$VIX",
            timeframe = ChartTimeframe.H1,
            executionMode = ExecutionMode.SHADOW,
            forceRefresh = true,
            allowLiveNetwork = false
        ).getOrThrow()
        assertTrue(vixH1.candles.isNotEmpty())
        assertTrue(vixH1.candles.all { it.volume == 0L && it.low >= 15.5 && it.high <= 22.0 })

        verify(exactly = 0) { demoChains.buildDemoData(any(), any(), any()) }
    }

    @Test
    fun `equity symbol SPY still drops non-positive candles and runs IntradayCandleSanitizer`() = runTest {
        val (repo, _, _) = buildRepo()
        val base = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone)
        val dt = { idx: Int -> base.plusMinutes(idx * 5L).toInstant().toEpochMilli() }
        val barsJson = listOf(
            """{"open":-10.0,"high":5.0,"low":-15.0,"close":-2.0,"volume":1000,"datetime":${dt(0)}}""",
            """{"open":0.0,"high":1.0,"low":0.0,"close":0.0,"volume":1000,"datetime":${dt(1)}}""",
            """{"open":580.0,"high":581.0,"low":579.5,"close":580.5,"volume":50000,"datetime":${dt(2)}}""",
            """{"open":580.5,"high":581.2,"low":580.0,"close":580.8,"volume":50000,"datetime":${dt(3)}}""",
            """{"open":580.8,"high":805.0,"low":580.2,"close":800.0,"volume":50000,"datetime":${dt(4)}}""",
            """{"open":580.9,"high":581.5,"low":580.3,"close":581.0,"volume":50000,"datetime":${dt(5)}}""",
            """{"open":581.0,"high":581.6,"low":580.5,"close":581.2,"volume":50000,"datetime":${dt(6)}}""",
            """{"open":581.2,"high":582.0,"low":580.8,"close":581.5,"volume":50000,"datetime":${dt(7)}}"""
        ).joinToString(",")

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(200).setBody("""{"symbol":"SPY","empty":false,"candles":[$barsJson]}""")
        }

        val result = repo.getChartCandles(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true,
            allowLiveNetwork = true
        ).getOrThrow()

        assertEquals(MarketDataOrigin.LIVE, result.origin)
        assertEquals(6, result.candles.size, "Expected negative and zero SPY bars dropped")
        assertTrue(result.candles.all { it.open > 0.0 && it.close > 0.0 && it.low > 0.0 })
        assertTrue(result.candles[2].close < 600.0, "Expected Form-T spike clamped by IntradayCandleSanitizer")
    }
}
