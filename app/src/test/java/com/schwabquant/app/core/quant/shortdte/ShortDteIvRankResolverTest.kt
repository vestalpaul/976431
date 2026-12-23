package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime

class ShortDteIvRankResolverTest {

    private fun dailyVolBars(startDate: LocalDate, closes: List<Double>): List<ChartCandle> =
        closes.mapIndexed { idx, close ->
            val d = startDate.plusDays(idx.toLong())
            ChartCandle(
                epochSeconds = ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(16, 0)),
                open = close,
                high = close + 0.5,
                low = close - 0.5,
                close = close,
                volume = 0L
            )
        }

    @Test
    fun `cold start QQQ prefers VXN D1 apples-to-apples and falls back to VIX D1 without mixing option skew`() {
        val asOf = LocalDate.of(2026, 6, 30)
        val start = asOf.minusDays(25)
        // 25 prior VXN closes spanning 18.0..30.0
        val vxnCloses = (0 until 25).map { 18.0 + it * 0.5 }
        val vixCloses = (0 until 25).map { 12.0 + it * 0.4 }
        val vxnBars = dailyVolBars(start, vxnCloses)
        val vixBars = dailyVolBars(start, vixCloses)

        val qqqVxn = ShortDteIvRankResolver.resolve(
            symbol = "QQQ",
            asOfDate = asOf,
            liveChainAtmIv = 0.29, // MUST NOT be compared against VXN or VIX during bootstrap
            storedDailyAtmIvBySymbol = emptyMap(),
            vxnDailyCandles = vxnBars,
            vixDailyCandles = vixBars,
            liveVxnClose = 24.0,
            liveVixClose = 18.0,
            lookbackSessions = 60,
            minPeriods = 20
        )
        assertEquals(ShortDteIvRankResolver.SOURCE_BOOTSTRAP_VXN_D1, qqqVxn.source)
        assertEquals(25, qqqVxn.priorSessionIvs.size)
        assertEquals(0.24, qqqVxn.comparisonAtmIv!!, 1e-9)

        // Independent IV-Rank check: (0.24 - 0.18) / (0.30 - 0.18) * 100 = 50.0
        val rankVxn = ShortDteLayer1RegimeEngine().computeIvRank(
            currentAtmIv = qqqVxn.comparisonAtmIv!!,
            priorSessionAtmIvs = qqqVxn.priorSessionIvs,
            lookback = 60,
            minPeriods = 20
        )
        assertEquals(50.0, rankVxn!!, 1e-9)

        // Missing $VXN -> falls back to $VIX D1 with today's $VIX close (0.18), NEVER liveChainAtmIv (0.29)!
        val qqqFallback = ShortDteIvRankResolver.resolve(
            symbol = "QQQ",
            asOfDate = asOf,
            liveChainAtmIv = 0.29,
            storedDailyAtmIvBySymbol = emptyMap(),
            vxnDailyCandles = emptyList(),
            vixDailyCandles = vixBars,
            liveVixClose = 18.0,
            lookbackSessions = 60,
            minPeriods = 20
        )
        assertEquals(ShortDteIvRankResolver.SOURCE_BOOTSTRAP_VIX_D1, qqqFallback.source)
        assertEquals(0.18, qqqFallback.comparisonAtmIv!!, 1e-9)

        // Missing today's vol close -> UNAVAILABLE (never falls back to option ATM IV)
        val unavailable = ShortDteIvRankResolver.resolve(
            symbol = "SPY",
            asOfDate = asOf,
            liveChainAtmIv = 0.22,
            storedDailyAtmIvBySymbol = emptyMap(),
            vixDailyCandles = vixBars,
            liveVixClose = null
        )
        assertEquals(ShortDteIvRankResolver.SOURCE_UNAVAILABLE, unavailable.source)
        assertNull(unavailable.comparisonAtmIv)
        assertTrue(unavailable.priorSessionIvs.isEmpty())
    }

    @Test
    fun `cuts over to CHAIN_ATM_IV once 20 prior sessions exist strictly before asOfDate`() {
        val asOf = LocalDate.of(2026, 6, 30)
        // 20 prior dates + 1 same-day entry (same-day excluded from priorSessionIvs)
        val storedPoints = (20 downTo 0).map { offset ->
            PersistedDailyAtmIvPoint(
                dateIso = asOf.minusDays(offset.toLong()).toString(),
                atmIv = 0.15 + (20 - offset) * 0.005
            )
        }
        val resolved = ShortDteIvRankResolver.resolve(
            symbol = "QQQ",
            asOfDate = asOf,
            liveChainAtmIv = 0.21,
            storedDailyAtmIvBySymbol = mapOf("QQQ" to storedPoints),
            lookbackSessions = 60,
            minPeriods = 20
        )
        assertEquals(ShortDteIvRankResolver.SOURCE_CHAIN_ATM_IV, resolved.source)
        assertEquals(20, resolved.priorSessionIvs.size)
        assertEquals(0.21, resolved.comparisonAtmIv!!, 1e-9)
    }
}
