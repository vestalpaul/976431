package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

class CausalSyntheticChainGeneratorTest {

    private val bs = BlackScholesEngine()
    private val occ = OccSymbolFormatter()
    private val generator = CausalSyntheticChainGenerator(bs, occ)

    @Test
    fun `matches independent Black-Scholes pricing, Greeks, spreads, OI, and 21-char OCC across 0 to 7 DTE`() {
        val sessionDate = LocalDate.of(2026, 6, 10)
        val asOfEpoch = ShortDteTradingCalendar.toEpochSeconds(sessionDate, LocalTime.of(10, 30))
        val spot = 580.0
        val vix = 20.0
        val iv = vix / 100.0
        val rate = 0.045
        val divYield = 0.013

        val chain = generator.generateChain(
            symbol = "SPY",
            executionSymbol = "SPY",
            asOfEpochSeconds = asOfEpoch,
            spot = spot,
            vixClose = vix,
            riskFreeRate = rate,
            divYield = divYield
        )

        assertEquals("SPY", chain.symbol)
        val distinctExps = chain.contracts.map { it.expirationDate }.distinct().sorted()
        assertEquals(6, distinctExps.size, "Expected 0,1,2,3,5,7 trading DTE expirations")
        assertEquals(sessionDate, distinctExps.first())

        for (c in chain.contracts) {
            assertEquals(21, c.symbol.length)
            val parsed = occ.parse(c.symbol)
            assertNotNull(parsed)
            assertEquals("SPY", parsed!!.root)
            assertEquals(c.isCall, parsed.isCall)
            assertEquals(c.expirationDate, parsed.expiration)
            assertEquals(c.strike, parsed.strike.toDouble(), 1e-6)

            // Tight spread compliance (<= $0.05 or <= 2% of mid)
            val spread = c.ask - c.bid
            assertTrue(c.bid >= 0.01 && c.ask >= c.bid)
            assertTrue(
                spread <= 0.05 + 1e-9 || (c.mid > 0.0 && spread / c.mid <= 0.02 + 1e-9),
                "Spread too wide: bid=${c.bid}, ask=${c.ask}, mid=${c.mid}"
            )

            // Moneyness-weighted OI formula check
            val expectedOi = max(100, round(5_000.0 * exp(-3.0 * abs(c.strike - spot) / spot)).toInt())
            assertEquals(expectedOi, c.openInterest)
        }

        // Verify ATM 1-DTE Call price & delta match independent BS calculation
        val oneDteExp = ShortDteTradingCalendar.addTradingDays(sessionDate, 1)
        val atmCall = chain.contracts.first { it.expirationDate == oneDteExp && it.isCall && it.strike == 580.0 }
        val tradingDays = ShortDteTradingCalendar.tradingDaysToExpiry(asOfEpoch, oneDteExp)
        val expected = bs.greeks(
            isCall = true,
            spot = spot,
            strike = 580.0,
            timeYears = tradingDays / 252.0,
            rate = rate,
            divYield = divYield,
            iv = iv
        )
        assertEquals(expected.price, atmCall.mid, 0.02)
        assertEquals(expected.delta, atmCall.delta, 1e-6)
        assertEquals(expected.gamma, atmCall.gamma, 1e-6)
    }

    @Test
    fun `0DTE 15-59 ET uses floor time-to-expiry and produces finite non-zero Greeks`() {
        val sessionDate = LocalDate.of(2026, 6, 10)
        val asOfEpoch = ShortDteTradingCalendar.toEpochSeconds(sessionDate, LocalTime.of(15, 59))
        val chain = generator.generateChain(
            symbol = "QQQ",
            executionSymbol = "QQQ",
            asOfEpochSeconds = asOfEpoch,
            spot = 500.0,
            vxnClose = 24.0,
            vixClose = 18.0
        )

        val zeroDteAtmPut = chain.contracts.first { it.expirationDate == sessionDate && !it.isCall && it.strike == 500.0 }
        assertTrue(zeroDteAtmPut.iv == 0.24, "QQQ must prefer VXN over VIX")
        assertTrue(zeroDteAtmPut.mid.isFinite() && zeroDteAtmPut.mid > 0.0)
        assertTrue(zeroDteAtmPut.delta.isFinite() && zeroDteAtmPut.delta in -1.0..0.0)
        assertTrue(zeroDteAtmPut.gamma.isFinite() && zeroDteAtmPut.gamma > 0.0)
    }

    @Test
    fun `realized vol fallback applies 1_10 multiplier when VIX and VXN are absent`() {
        val closes = (0..20).map { i -> if (i % 2 == 0) 100.0 else 101.0 }
        val logRets = (1 until closes.size).map { ln(closes[it] / closes[it - 1]) }
        val mean = logRets.average()
        val sampleVar = logRets.sumOf { (it - mean) * (it - mean) } / (logRets.size - 1)
        val expectedIv = (sqrt(sampleVar) * sqrt(252.0) * 1.10).coerceIn(0.05, 3.00)

        val actualIv = generator.resolveCausalIv(
            symbol = "SPY",
            vixClose = null,
            vxnClose = null,
            priorDailyCloses = closes
        )
        assertEquals(expectedIv, actualIv, 1e-6)
        assertEquals(0.25 * 1.10, generator.resolveCausalIv("SPY", null, null, emptyList()), 1e-6)
    }

    @Test
    fun `repricePositionAtSpot handles vertical debit spread conservatively`() {
        val date = LocalDate.of(2026, 6, 10)
        val exp = ShortDteTradingCalendar.addTradingDays(date, 2)
        val epoch = ShortDteTradingCalendar.toEpochSeconds(date, LocalTime.of(11, 0))
        val pos = OpenShortDtePosition(
            tradeId = "t1",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = epoch,
            dteAtEntry = 2,
            isCall = false,
            longStrike = 580.0,
            longOptionSymbol = "SPY   260612P00580000",
            expiration = exp,
            entryFillPrice = 1.50,
            initialContracts = 2,
            remainingContracts = 2,
            chartInvalidationLevel = 585.0,
            t1Price = 576.0,
            t2Price = 572.0,
            shortStrike = 575.0,
            shortOptionSymbol = "SPY   260612P00575000"
        )
        val markAtDrop = generator.repricePositionAtSpot(pos, spot = 573.0, asOfEpochSeconds = epoch, iv = 0.22)
        val markAtRally = generator.repricePositionAtSpot(pos, spot = 588.0, asOfEpochSeconds = epoch, iv = 0.22)
        assertTrue(markAtDrop.markMid > markAtRally.markMid)
        assertTrue(markAtDrop.bid <= markAtDrop.ask)
    }
}
