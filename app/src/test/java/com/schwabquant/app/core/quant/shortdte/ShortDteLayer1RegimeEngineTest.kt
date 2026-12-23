package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.sqrt
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortDteLayer1RegimeEngineTest {

    private val bs = BlackScholesEngine()
    private val occ = OccSymbolFormatter()
    private val engine = ShortDteLayer1RegimeEngine(bs)

    private fun contract(
        symbol: String = "SPY",
        isCall: Boolean,
        strike: Double,
        exp: LocalDate,
        dte: Int,
        oi: Int,
        gamma: Double,
        iv: Double = 0.20,
        mid: Double = 2.0
    ): ParsedOptionContract = ParsedOptionContract(
        symbol = occ.format(symbol, exp, isCall, BigDecimal.valueOf(strike)),
        isCall = isCall,
        strike = strike,
        expirationDate = exp,
        dte = dte,
        bid = (mid - 0.02).coerceAtLeast(0.01),
        ask = mid + 0.02,
        mid = mid,
        last = mid,
        openInterest = oi,
        volume = oi / 2,
        iv = iv,
        delta = if (isCall) 0.50 else -0.50,
        gamma = gamma,
        thetaPerDay = -0.15,
        vegaPer1Pct = 0.12,
        rhoPer1Pct = 0.01,
        intrinsicValue = 0.0,
        extrinsicValue = mid,
        spreadWidthPct = 0.02,
        greeksFromBlackScholesFallback = false
    )

    @Test
    fun `computes exact per-strike GEX, Put Call walls, intraday Max Pain, and zero-gamma flip`() {
        val asOfDate = LocalDate.of(2026, 6, 3) // Wednesday
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(asOfDate, LocalTime.of(10, 0, 0))
        val exp1Dte = LocalDate.of(2026, 6, 4) // Thursday (1 trading DTE)
        val spot = 500.0

        // Scale = 100 * 500^2 * 0.01 = 250_000.0
        // Strike 495: Put OI=4000, gamma=0.04 => putGex = -4000 * 0.04 * 250_000 = -40_000_000
        // Strike 500: Call OI=1000, Put OI=1000, gamma=0.05 => netGex = 0
        // Strike 505: Call OI=4000, gamma=0.04 => callGex = +40_000_000
        // Max Pain check (at K=495: puts at 500 lose 5*1000=5000; at K=500: calls at 495=0, puts at 505=0 => pain=0; at K=505: calls at 500 lose 5*1000=5000) -> 500.0!
        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = spot,
            chainVolatility = 0.20,
            riskFreeRate = 0.045,
            contracts = listOf(
                contract(isCall = false, strike = 495.0, exp = exp1Dte, dte = 1, oi = 4000, gamma = 0.04),
                contract(isCall = true, strike = 500.0, exp = exp1Dte, dte = 1, oi = 1000, gamma = 0.05),
                contract(isCall = false, strike = 500.0, exp = exp1Dte, dte = 1, oi = 1000, gamma = 0.05),
                contract(isCall = true, strike = 505.0, exp = exp1Dte, dte = 1, oi = 4000, gamma = 0.04)
            ),
            atm30DayIv = 0.20,
            fetchedAtEpochMs = asOfSec * 1000L
        )

        val gex = engine.computeGexProfile(chain, asOfEpochSeconds = asOfSec)
        assertFalse(gex.usedVixProxy)
        assertEquals(0.0, gex.totalGex, 1e-6)
        assertEquals(495.0, gex.putWall)
        assertEquals(505.0, gex.callWall)
        assertEquals(495.0, gex.intradayPutWall)
        assertEquals(505.0, gex.intradayCallWall)
        assertEquals(500.0, gex.intradayMaxPain)
        assertNotNull(gex.gammaFlip)
        assertTrue(gex.gammaFlip!! in 499.0..501.0, "Expected symmetric gamma flip near 500, got ${gex.gammaFlip}")

        // Spot below flip -> NEGATIVE_GEX (1.0x sizing); spot above flip -> POSITIVE_GEX (0.65x sizing)
        val belowFlip = engine.computeGexProfile(chain.copy(underlyingPrice = 497.0), asOfEpochSeconds = asOfSec)
        assertEquals(GexRegimeLabel.NEGATIVE_GEX, belowFlip.regime)
        assertEquals(1.0, belowFlip.sizingMultiplier, 1e-9)

        val aboveFlip = engine.computeGexProfile(chain.copy(underlyingPrice = 503.0), asOfEpochSeconds = asOfSec)
        assertEquals(GexRegimeLabel.POSITIVE_GEX, aboveFlip.regime)
        assertEquals(0.65, aboveFlip.sizingMultiplier, 1e-9)
    }

    @Test
    fun `falls back to VIX proxy cleanly when option chain has no active gamma or OI`() {
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 3), LocalTime.of(10, 0, 0))
        val emptyChain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 500.0,
            chainVolatility = 0.20,
            riskFreeRate = 0.045,
            contracts = emptyList(),
            atm30DayIv = 0.20,
            fetchedAtEpochMs = asOfSec * 1000L
        )

        val highVix = engine.computeGexProfile(emptyChain, asOfEpochSeconds = asOfSec, vixValue = 23.0)
        assertTrue(highVix.usedVixProxy)
        assertEquals(GexRegimeLabel.NEGATIVE_GEX_PROXY, highVix.regime)
        assertEquals(1.0, highVix.sizingMultiplier, 1e-9)

        val lowVix = engine.computeGexProfile(emptyChain, asOfEpochSeconds = asOfSec, vixValue = 14.0)
        assertTrue(lowVix.usedVixProxy)
        assertEquals(GexRegimeLabel.POSITIVE_GEX_PROXY, lowVix.regime)
        assertEquals(0.65, lowVix.sizingMultiplier, 1e-9)

        val midVix = engine.computeGexProfile(emptyChain, asOfEpochSeconds = asOfSec, vixValue = 18.0)
        assertEquals(GexRegimeLabel.NEUTRAL_GEX_PROXY, midVix.regime)
    }

    @Test
    fun `computes straddle and parametric expected move cones and reachability tiers`() {
        // Independent ground truth:
        // Straddle 1D: 0.85 * 10.0 = 8.50
        // Parametric 2D: 600.0 * 0.20 * sqrt(2.0 / 252.0) = 120.0 * 0.0890870806374748 = 10.6904496765
        val envs = engine.computeExpectedMoveEnvelopes(
            priorClose = 600.0,
            ivAtm = 0.20,
            horizons = listOf(1.0, 2.0),
            atmStraddleMidByHorizon = mapOf(1.0 to 10.0)
        )
        val env1 = envs.getValue(1.0)
        assertEquals(ExpectedMoveMethod.STRADDLE, env1.method)
        assertEquals(8.50, env1.em1Sigma, 1e-9)
        assertEquals(604.25, env1.band(0.5).upper, 1e-9)
        assertEquals(591.50, env1.band(1.0).lower, 1e-9)

        val env2 = envs.getValue(2.0)
        assertEquals(ExpectedMoveMethod.PARAMETRIC_IV, env2.method)
        assertEquals(120.0 * sqrt(2.0 / 252.0), env2.em1Sigma, 1e-9)

        // Reachability tiers for EM = 10.0
        assertEquals(ReachabilityTier.HIGH_PROBABILITY, engine.evaluateTargetReachability(500.0, 496.0, 10.0, isT1 = true).tier)
        assertTrue(engine.evaluateTargetReachability(500.0, 491.0, 10.0, isT1 = true).passed)
        val stretchT1 = engine.evaluateTargetReachability(500.0, 487.0, 10.0, isT1 = true)
        assertEquals(ReachabilityTier.STRETCH_MOVE, stretchT1.tier)
        assertFalse(stretchT1.passed)
        val stretchT2 = engine.evaluateTargetReachability(500.0, 487.0, 10.0, isT1 = false)
        assertTrue(stretchT2.passed)
        val tailTrap = engine.evaluateTargetReachability(500.0, 480.0, 10.0, isT1 = false)
        assertEquals(ReachabilityTier.TAIL_TRAP, tailTrap.tier)
        assertFalse(tailTrap.passed)
    }

    @Test
    fun `enforces macro catalyst observe-only, pre-catalyst overnight block, OpEx pin gate, and VIX pin alignment`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13

        // 2026-12-15 15:46 ET -> day before 2026-12-16 08:30 ET Retail Sales catalyst
        val preCat = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 12, 15), LocalTime.of(15, 46, 0))
        val preGate = engine.evaluateCalendarGates(preCat, cfg)
        assertTrue(preGate.prohibitOvernight0To2Dte)
        assertFalse(preGate.postCatalystObserveOnly)

        // 2026-12-16 09:40 ET -> post-08:30 catalyst settlement window
        val postCat = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 12, 16), LocalTime.of(9, 40, 0))
        val postGate = engine.evaluateCalendarGates(postCat, cfg)
        assertTrue(postGate.postCatalystObserveOnly)

        // OpEx Thursday 2026-12-17 12:05 ET -> OpEx Friday 2026-12-18 rolls to Monday 2026-12-21
        val opexThu = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 12, 17), LocalTime.of(12, 5, 0))
        val opexGate = engine.evaluateCalendarGates(opexThu, cfg)
        assertTrue(opexGate.opexPinGateActive)
        assertEquals(LocalDate.of(2026, 12, 21), opexGate.minAllowedExpiration)

        // Config 9 VIX bounds: min_vix_entry=16.0, min_vix_entry_call=13.5, max_vix_entry=25.0
        val negGex = GexRegimeState(
            asOfEpochSeconds = preCat,
            underlying = "SPY",
            spotPrice = 600.0,
            perStrike = emptyList(),
            totalGex = -10_000_000.0,
            intradayTotalGex = -5_000_000.0,
            putWall = 595.0,
            callWall = 605.0,
            gammaFlip = 602.0,
            regime = GexRegimeLabel.NEGATIVE_GEX,
            sizingMultiplier = 1.0,
            usedVixProxy = false,
            intradayMaxPain = 600.0
        )
        // VIX 14.5: blocks PUT (<16.0) but allows CALL (>=13.5)
        val putLowVix = engine.evaluateEntryRegimeGates(TradeDirection.PUT, 600.0, negGex, 14.5, cfg.layer1)
        assertFalse(putLowVix.passed)
        assertEquals("VIX_BELOW_MIN", putLowVix.rejectReason)

        val callLowVix = engine.evaluateEntryRegimeGates(TradeDirection.CALL, 600.0, negGex, 14.5, cfg.layer1)
        assertTrue(callLowVix.passed)
        assertNull(callLowVix.rejectReason)

        // Positive GEX pin alignment: pin_center = intradayMaxPain = 600.0, deadband = 0.25
        val posGex = negGex.copy(regime = GexRegimeLabel.POSITIVE_GEX, sizingMultiplier = 0.65)
        // PUT at spot 599.50 (< 600.0 - 0.25) moves away from pin -> rejected!
        val putAgainstPin = engine.evaluateEntryRegimeGates(TradeDirection.PUT, 599.50, posGex, 18.0, cfg.layer1)
        assertFalse(putAgainstPin.passed)
        assertEquals("POSITIVE_GEX_AGAINST_PIN", putAgainstPin.rejectReason)
        // PUT at spot 601.00 (above pin) moves TOWARD pin -> allowed!
        val putTowardPin = engine.evaluateEntryRegimeGates(TradeDirection.PUT, 601.00, posGex, 18.0, cfg.layer1)
        assertTrue(putTowardPin.passed)
    }

    @Test
    fun `D-5 extractChainEmInputs skips 0DTE straddles in favor of 1-DTE straddles`() {
        val wed = LocalDate.of(2026, 6, 10)
        val thu = LocalDate.of(2026, 6, 11)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(wed, LocalTime.of(10, 0, 0))
        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 600.0,
            chainVolatility = 0.20,
            riskFreeRate = 0.045,
            contracts = listOf(
                contract(isCall = true, strike = 600.0, exp = wed, dte = 0, oi = 5000, gamma = 0.10, iv = 0.48, mid = 0.90),
                contract(isCall = false, strike = 600.0, exp = wed, dte = 0, oi = 5000, gamma = 0.10, iv = 0.50, mid = 0.90),
                contract(isCall = true, strike = 600.0, exp = thu, dte = 1, oi = 4000, gamma = 0.05, iv = 0.21, mid = 3.20),
                contract(isCall = false, strike = 600.0, exp = thu, dte = 1, oi = 4000, gamma = 0.05, iv = 0.23, mid = 3.40)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )
        val (atmIv, straddles) = engine.extractChainEmInputs(chain, spot = 600.0, asOfDate = wed)
        assertEquals(0.22, atmIv, 1e-9)
        assertEquals(6.60, straddles.getValue(1.0), 1e-9)
    }

    @Test
    fun `D-4 dynamic holiday-shifted OpEx, 2027 catalysts, and 14-day staleness flag work`() {
        val cfg = InstitutionalShortDteConfig(opexDates = emptyList())
        // Juneteenth 2026-06-19 is Friday -> dynamic OpEx shifts to Thursday 2026-06-18
        val opexDay = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 18), LocalTime.of(10, 0, 0))
        val opexGate = engine.evaluateCalendarGates(opexDay, cfg)
        assertTrue(opexGate.opexPinGateActive)
        assertEquals(LocalDate.of(2026, 6, 22), opexGate.minAllowedExpiration)

        // 2027 pre-open CPI catalyst seeded (2027-01-13 08:30 ET) -> overnight hold blocked on 2027-01-12 15:50 ET
        val preCpi = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2027, 1, 12), LocalTime.of(15, 50, 0))
        val preCpiGate = engine.evaluateCalendarGates(preCpi, cfg)
        assertTrue(preCpiGate.prohibitOvernight0To2Dte)
        assertTrue(preCpiGate.activeReasons.any { it.contains("CPI") })

        val postCpi = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2027, 1, 13), LocalTime.of(9, 40, 0))
        val postCpiGate = engine.evaluateCalendarGates(postCpi, cfg)
        assertTrue(postCpiGate.postCatalystObserveOnly)

        // 2027 FOMC catalyst seeded at 14:00:00 ET
        assertTrue(cfg.macroCatalystsEt.any { it.timestampEt == "2027-01-27T14:00:00-05:00" && it.name.contains("FOMC") })
        val preFomc = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2027, 1, 26), LocalTime.of(15, 50, 0))

        // Latest default catalyst is 2027-12-10 -> 14d prior (2027-11-26) NOT stale; 13d prior (2027-11-27) STALE
        val at14d = engine.evaluateCalendarGates(
            ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2027, 11, 26), LocalTime.of(10, 0, 0)),
            cfg
        )
        assertEquals(14L, at14d.daysUntilLatestCatalyst)
        assertFalse(at14d.isCatalystCalendarStale)

        val at13d = engine.evaluateCalendarGates(
            ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2027, 11, 27), LocalTime.of(10, 0, 0)),
            cfg
        )
        assertEquals(13L, at13d.daysUntilLatestCatalyst)
        assertTrue(at13d.isCatalystCalendarStale)

        val emptyCat = engine.evaluateCalendarGates(preFomc, cfg.copy(macroCatalystsEt = emptyList()))
        assertNull(emptyCat.daysUntilLatestCatalyst)
        assertTrue(emptyCat.isCatalystCalendarStale)
    }
}
