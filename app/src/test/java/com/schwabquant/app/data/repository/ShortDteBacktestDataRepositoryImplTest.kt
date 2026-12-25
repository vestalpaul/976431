package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.TokenBucketRateLimiter
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainCsvParser
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.data.remote.api.SchwabMarketDataApi
import com.schwabquant.app.data.remote.dto.CandleDto
import com.schwabquant.app.data.remote.dto.PriceHistoryResponseDto
import com.schwabquant.app.domain.model.ExecutionMode
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime

class ShortDteBacktestDataRepositoryImplTest {

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `paginates 30-day chunks behind rate limiter, preserves negative TICK bars on disk, and uses LIVE origin`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nowMs = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 19), LocalTime.of(16, 0)) * 1_000L
        val api = mockk<SchwabMarketDataApi>()
        val rateLimiter = mockk<TokenBucketRateLimiter>(relaxed = true)
        val barEpoch = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 19), LocalTime.of(10, 0)) * 1_000L

        val chunkCalls = mutableListOf<Triple<String, Long?, Long?>>()
        coEvery {
            api.getPriceHistory(
                symbol = any(),
                periodType = "day",
                period = null,
                frequencyType = "minute",
                frequency = 5,
                startDate = any(),
                endDate = any(),
                needExtendedHoursData = true
            )
        } answers {
            val sym = firstArg<String>()
            val s = arg<Long?>(5)
            val e = arg<Long?>(6)
            chunkCalls.add(Triple(sym, s, e))
            val candles = if (sym == "\$TICK") {
                listOf(
                    CandleDto(open = -120.0, high = 80.0, low = -450.0, close = -310.0, volume = 0.0, datetime = barEpoch),
                    CandleDto(open = 0.0, high = 100.0, low = -50.0, close = 0.0, volume = 0.0, datetime = barEpoch + 300_000L)
                )
            } else {
                listOf(
                    CandleDto(open = 580.0, high = 581.0, low = 579.0, close = 580.5, volume = 100_000.0, datetime = barEpoch)
                )
            }
            PriceHistoryResponseDto(symbol = sym, empty = false, candles = candles)
        }

        val barsDir = File(tempDir.toFile(), "bars")
        val chainsDir = File(tempDir.toFile(), "chains")
        val repo = ShortDteBacktestDataRepositoryImpl(
            barsDir = barsDir,
            chainsDir = chainsDir,
            marketDataApi = api,
            rateLimiter = rateLimiter,
            historicalChainCsvParser = HistoricalChainCsvParser(),
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { nowMs },
            autoRefreshCoverageOnInit = false
        )

        val result = repo.loadBacktestDataset(
            symbols = listOf("SPY"),
            window = ShortDteBacktestWindow.SESSIONS_20,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = true
        )

        assertTrue(result.isSuccess)
        val ds = result.getOrThrow()
        assertEquals("SCHWAB_LIVE", ds.originLabel)
        // Verify chunk span <= 30 days + 1ms
        assertTrue(chunkCalls.isNotEmpty())
        chunkCalls.forEach { (_, s, e) ->
            assertTrue(s != null && e != null && (e - s) <= 30L * 86_400_000L)
        }
        // Rate limiter acquired once per API call
        coVerify(exactly = chunkCalls.size) { rateLimiter.acquire() }
        // Negative and zero $TICK bars preserved both in memory and cached on disk
        assertTrue(ds.tickBars.any { it.close < 0.0 })
        assertTrue(ds.tickBars.any { it.close == 0.0 })
        val tickCacheFile = File(barsDir, "TICK_5m.json")
        assertTrue(tickCacheFile.exists())
        assertTrue(tickCacheFile.readText().contains("-310.0"))
    }

    @Test
    fun `LIVE fails closed on network error while SHADOW returns DEMO_SYNTHETIC without writing cache`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val nowMs = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 19), LocalTime.of(16, 0)) * 1_000L
        val api = mockk<SchwabMarketDataApi>()
        coEvery { api.getPriceHistory(any(), any(), any(), any(), any(), any(), any(), any()) } throws
            IllegalStateException("Network offline")

        val barsDir = File(tempDir.toFile(), "bars_offline")
        val chainsDir = File(tempDir.toFile(), "chains_offline")
        val repo = ShortDteBacktestDataRepositoryImpl(
            barsDir = barsDir,
            chainsDir = chainsDir,
            marketDataApi = api,
            rateLimiter = mockk(relaxed = true),
            historicalChainCsvParser = HistoricalChainCsvParser(),
            ioDispatcher = dispatcher,
            nowEpochMsProvider = { nowMs },
            autoRefreshCoverageOnInit = false
        )

        val liveRes = repo.loadBacktestDataset(
            symbols = listOf("SPY"),
            window = ShortDteBacktestWindow.SESSIONS_20,
            executionMode = ExecutionMode.LIVE
        )
        assertTrue(liveRes.isFailure, "LIVE must fail closed on offline error")
        assertFalse(File(barsDir, "SPY_5m.json").exists())

        val shadowRes = repo.loadBacktestDataset(
            symbols = listOf("SPY"),
            window = ShortDteBacktestWindow.SESSIONS_20,
            executionMode = ExecutionMode.SHADOW
        )
        assertTrue(shadowRes.isSuccess)
        assertEquals("DEMO_SYNTHETIC", shadowRes.getOrThrow().originLabel)
        assertFalse(File(barsDir, "SPY_5m.json").exists(), "DEMO_SYNTHETIC must NEVER be written to disk cache")
    }

    @Test
    fun `imports historical chain shards, updates coverage, and evicts oldest shards when directory cap exceeded`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val csv = buildString {
            appendLine("as_of_et,underlying,spot_price,option_symbol,expiration,right,strike,bid,ask,mid,iv,delta,gamma,theta,vega,open_interest,volume")
            appendLine("2026-06-08 09:40:00,SPY,575.0,,2026-06-09,P,575.0,1.20,1.24,1.22,0.20,-0.49,0.05,-0.20,0.12,2000,200")
            appendLine("2026-06-09 09:40:00,SPY,578.0,,2026-06-10,P,578.0,1.30,1.34,1.32,0.20,-0.49,0.05,-0.20,0.12,2000,200")
            appendLine("2026-06-10 09:40:00,SPY,580.0,,2026-06-11,P,580.0,1.40,1.44,1.42,0.20,-0.49,0.05,-0.20,0.12,2000,200")
        }

        val repo = ShortDteBacktestDataRepositoryImpl(
            barsDir = File(tempDir.toFile(), "b"),
            chainsDir = File(tempDir.toFile(), "c"),
            marketDataApi = mockk(relaxed = true),
            rateLimiter = mockk(relaxed = true),
            historicalChainCsvParser = HistoricalChainCsvParser(),
            ioDispatcher = dispatcher,
            maxChainDirBytes = 750L,
            autoRefreshCoverageOnInit = false
        )

        val importRes = repo.importHistoricalChainStream(
            inputStream = ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)),
            sourceName = "SPY_chains.csv"
        )
        assertTrue(importRes.isSuccess)
        val report = importRes.getOrThrow()
        assertEquals(3, report.sessionsWritten)
        assertTrue(report.evictedShards >= 1, "Oldest shard should be evicted under small cap")

        val cov = repo.importedCoverage.value
        assertEquals(1, cov.size)
        assertEquals("SPY", cov.first().symbol)
        assertTrue(cov.first().sessionDatesIso.contains("2026-06-10"))
    }

    @Test
    fun `blocks path traversal outside chainsDir on import and shardFileFor leaving sentinel intact`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val rootDir = tempDir.toFile()
        val sentinelFile = File(rootDir, "short_dte_runtime.json")
        sentinelFile.writeText("SENTINEL_INTACT", StandardCharsets.UTF_8)

        val barsDir = File(rootDir, "bars_trav")
        val chainsDir = File(rootDir, "chains")
        val repo = ShortDteBacktestDataRepositoryImpl(
            barsDir = barsDir,
            chainsDir = chainsDir,
            marketDataApi = mockk(relaxed = true),
            rateLimiter = mockk(relaxed = true),
            historicalChainCsvParser = HistoricalChainCsvParser(),
            ioDispatcher = dispatcher,
            autoRefreshCoverageOnInit = false
        )

        val maliciousJson = """{"schemaVersion":1,"symbol":"SPY","sessionDateIso":"../../short_dte_runtime","sourceFileName":"evil.json","snapshots":[{"asOfEpochSeconds":${ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 10), LocalTime.of(10, 0))},"spotPrice":580.0,"contracts":[{"symbol":"SPY   260611P00580000","expirationIso":"2026-06-11","isCall":false,"strike":580.0,"bid":1.50,"ask":1.54,"mid":1.52,"iv":0.21,"delta":-0.49,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":4000,"volume":500}]}]}"""

        val importRes = repo.importHistoricalChainStream(
            inputStream = ByteArrayInputStream(maliciousJson.toByteArray(StandardCharsets.UTF_8)),
            sourceName = "evil.json"
        )
        assertTrue(importRes.isFailure, "Traversal import must fail closed")
        assertTrue(importRes.exceptionOrNull() is IllegalArgumentException)

        assertThrows(IllegalArgumentException::class.java) {
            repo.shardFileFor("SPY", "../../short_dte_runtime")
        }
        assertNull(repo.createShardLoader().loadSessionShard("SPY", "../../short_dte_runtime"))
        assertEquals("SENTINEL_INTACT", sentinelFile.readText(StandardCharsets.UTF_8))
    }
}
