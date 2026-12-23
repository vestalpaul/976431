package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.TradingSession
import java.math.BigDecimal
import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortDteLayer3AndLifecycleTest {

    private val occ = OccSymbolFormatter()
    private val layer1 = ShortDteLayer1RegimeEngine()
    private val layer2 = ShortDteLayer2SignalEngine()
    private val layer3 = ShortDteLayer3ExecutionEngine(layer1)
    private val lifecycle = ShortDtePositionLifecycleEngine()
    private val draftBuilder = ShortDteOrderDraftBuilder(occ)
    private val evaluator = ShortDteStrategyEvaluator(layer1, layer2, layer3, lifecycle, draftBuilder)

    private fun opt(
        symbol: String = "SPY",
        isCall: Boolean,
        strike: Double,
        exp: LocalDate,
        dte: Int,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int = 2000,
        iv: Double = 0.22,
        gamma: Double = 0.04
    ): ParsedOptionContract {
        val mid = 0.5 * (bid + ask)
        return ParsedOptionContract(
            symbol = occ.format(symbol, exp, isCall, BigDecimal.valueOf(strike)),
            isCall = isCall,
            strike = strike,
            expirationDate = exp,
            dte = dte,
            bid = bid,
            ask = ask,
            mid = mid,
            last = mid,
            openInterest = oi,
            volume = oi / 2,
            iv = iv,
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

    @Test
    fun `IncrementalVolumeProfile matches batch computeVolumeProfile bit-for-bit and 80pct and Fib work`() {
        val d = LocalDate.of(2026, 6, 3)
        val bars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(9, 30)), 600.0, 601.0, 599.5, 600.5, 1200L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(9, 35)), 600.5, 601.25, 600.25, 601.0, 3600L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(9, 40)), 601.0, 602.5, 601.0, 602.25, 600L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(9, 45)), 602.25, 602.25, 602.25, 602.25, 400L) // doji
        )

        val batch = layer3.computeVolumeProfile(bars, bucketSize = 0.25)
        val inc = IncrementalVolumeProfile(bucketSize = 0.25)
        bars.forEach { inc.addBar(it.high, it.low, it.close, it.volume.toDouble()) }
        val snap = inc.snapshot()

        assertEquals(batch.buckets, snap.buckets)
        assertEquals(batch.volumes.size, snap.volumes.size)
        for (i in batch.volumes.indices) {
            assertEquals(batch.volumes[i], snap.volumes[i], 1e-9)
        }
        assertEquals(batch.poc, snap.poc, 1e-9)
        assertEquals(batch.vah, snap.vah, 1e-9)
        assertEquals(batch.valPrice, snap.valPrice, 1e-9)
        assertEquals(batch.hvns, snap.hvns)
        assertEquals(batch.lvns, snap.lvns)
        assertTrue(layer3.checkInsideHvn(batch.poc, batch.hvns).first)

        // 80% Rule: opened above VAH (602.0) and 2 consecutive 30m closes inside [598.0, 602.0] -> PUT to VAL
        val eighty = layer3.evaluate80PercentRule(598.0, 602.0, 603.5, listOf(602.5, 601.2, 600.4))
        assertTrue(eighty.active)
        assertEquals(TradeDirection.PUT, eighty.direction)
        assertEquals(598.0, eighty.targetBoundary)

        // Fib confluence gated by optional_fib_tiebreaker_enabled
        val anchors = SymbolAnchors(
            macroHighA = AnchorPivot("2026-06-01", 720.0),
            climaxLowB = AnchorPivot("2026-06-01", 700.0),
            lowerHighC = AnchorPivot("2026-06-01", 710.0)
        )
        // swing=20, 0.50 fib = 710 - 10 = 700.0
        assertFalse(layer3.computeFibConfluence(listOf(700.0), anchors, listOf(700.0), enabled = false))
        assertTrue(layer3.computeFibConfluence(listOf(700.0), anchors, listOf(700.0), enabled = true))
    }

    @Test
    fun `target ladder front-runs intraday walls, rejects tight wall room, and tags wall magnet`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13.layer3
        val emptyVp = VolumeProfile(emptyList(), emptyList(), 0.0, 0.0, 0.0, emptyList(), listOf(598.0), 0.0, 0.0, 0.0)
        val posGexNearWall = GexRegimeState(
            asOfEpochSeconds = 1_780_000_000L,
            underlying = "SPY",
            spotPrice = 600.0,
            perStrike = emptyList(),
            totalGex = 5_000_000.0,
            intradayTotalGex = 2_000_000.0,
            putWall = 595.0,
            callWall = 605.0,
            gammaFlip = 598.0,
            regime = GexRegimeLabel.POSITIVE_GEX,
            sizingMultiplier = 0.65,
            usedVixProxy = false,
            intradayPutWall = 599.2, // wall_t1 = 599.55 -> room = 0.45 < 0.15 * 6.0 (0.90) => rejected!
            intradayCallWall = 605.0
        )
        assertNull(
            layer3.buildTargetLadder(
                direction = TradeDirection.PUT,
                spot = 600.0,
                em1Sigma = 6.0,
                priorProfile = emptyVp,
                compositeProfile = emptyVp,
                gexState = posGexNearWall,
                eightyPctSignal = null,
                config = cfg
            )
        )

        // Negative GEX with intraday put wall at 599.0 (within $1.50 proximity) -> tags AVWAP_LIQ_LVN_WALL_MAGNET
        val negGexMagnet = posGexNearWall.copy(
            regime = GexRegimeLabel.NEGATIVE_GEX,
            sizingMultiplier = 1.0,
            intradayPutWall = 599.0
        )
        val ladder = layer3.buildTargetLadder(
            direction = TradeDirection.PUT,
            spot = 600.0,
            em1Sigma = 6.0,
            priorProfile = emptyVp,
            compositeProfile = emptyVp,
            gexState = negGexMagnet,
            eightyPctSignal = null,
            config = cfg
        )
        assertNotNull(ladder)
        assertTrue(ladder!!.hasGexWallMagnet)
        assertEquals(DriverTag.AVWAP_LIQ_LVN_WALL_MAGNET, ladder.driverTag)
    }

    @Test
    fun `selects 1-2 DTE option or High-IV debit spread, checks chart stop geometry, time gate, and asymmetric sizing`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13
        // Friday 2026-06-05 -> Monday 2026-06-08 = 1 trading DTE (matches 1_2_DTE even though calDte = 3!)
        val fri = LocalDate.of(2026, 6, 5)
        val mon = LocalDate.of(2026, 6, 8)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(fri, LocalTime.of(10, 5, 0))

        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 600.0,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(isCall = false, strike = 600.0, exp = mon, dte = 3, bid = 3.98, ask = 4.02, delta = -0.52),
                opt(isCall = false, strike = 602.0, exp = mon, dte = 3, bid = 5.18, ask = 5.22, delta = -0.60),
                opt(isCall = false, strike = 595.0, exp = mon, dte = 3, bid = 1.79, ask = 1.81, delta = -0.30)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )

        // Normal IV -> single leg PUT 600P; mid=4.00 -> limit = min(4.02, 4.01) = 4.01
        val normalSel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = chain,
            asOfEpochSeconds = asOfSec,
            config = cfg,
            vixValue = 19.0
        )
        assertNotNull(normalSel.plan)
        assertFalse(normalSel.plan!!.isSpreadSubstitution)
        assertEquals(600.0, normalSel.plan!!.positionSpec.longStrike)
        assertEquals(1, normalSel.plan!!.dteTradingSessions)
        assertEquals(4.01, normalSel.plan!!.entryLimitPrice, 1e-6)

        // Implied chart stop geometry rejection: chartDist=2.50, delta=0.52, limit=4.01 => 1.30/4.01 = 32.4% > 28%
        val tooWide = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = chain,
            asOfEpochSeconds = asOfSec,
            config = cfg,
            vixValue = 19.0,
            spotPrice = 600.0,
            chartInvalidationLevel = 602.50
        )
        assertNull(tooWide.plan)
        assertEquals("CHART_STOP_GEOMETRY_TOO_WIDE", tooWide.rejectReason)

        // High IV (VIX=27 >= 25) + allow_high_iv_put_debit_spread=true -> vertical debit spread 602/595
        val highIvSel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = chain,
            asOfEpochSeconds = asOfSec,
            config = cfg,
            vixValue = 27.0
        )
        assertNotNull(highIvSel.plan)
        assertTrue(highIvSel.plan!!.isSpreadSubstitution)
        assertEquals(OptionStructure.DEBIT_SPREAD, highIvSel.plan!!.positionSpec.structure)
        assertEquals(602.0, highIvSel.plan!!.positionSpec.longStrike)
        assertEquals(595.0, highIvSel.plan!!.positionSpec.shortStrike)

        // Liquidity filter enforces BOTH spread <= $0.05 AND spread/mid <= 2% (matches profile_and_execution.py:921-924)
        val widePctChain = chain.copy(
            contracts = listOf(
                opt(isCall = false, strike = 595.0, exp = mon, dte = 3, bid = 1.78, ask = 1.82, delta = -0.52)
            )
        )
        val widePctSel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = widePctChain,
            asOfEpochSeconds = asOfSec,
            config = cfg,
            vixValue = 19.0
        )
        assertNull(widePctSel.plan)
        assertEquals("OPTION_LIQUIDITY_FILTER", widePctSel.rejectReason)

        // Time gate under Config 9: allow_selective_trend_window=false, selective_trend_start_et="10:20:00"
        val t1025 = ShortDteTradingCalendar.toEpochSeconds(fri, LocalTime.of(10, 25, 0))
        val tgBlocked = layer3.evaluateTimeGate(t1025, isAPlusLvnAvwap = true, config = cfg.risk)
        assertEquals(TimeGateWindow.SELECTIVE_TREND, tgBlocked.window)
        assertFalse(tgBlocked.entriesAllowed)

        // Asymmetric sizing: PUT $50k * 2% = $1000 (with magnet) vs dead-zone 0.65x = $650 (without magnet)
        val sizeMagnet = layer3.computeAsymmetricPositionSize(
            accountEquity = 50_000.0,
            direction = TradeDirection.PUT,
            gexRegime = GexRegimeLabel.NEGATIVE_GEX,
            entryLimitPrice = 4.00,
            config = cfg,
            hasGexWallMagnet = true
        )
        assertTrue(sizeMagnet.accepted)
        assertEquals(2, sizeMagnet.contracts) // floor(1000 / 400) = 2

        val sizeDeadZone = layer3.computeAsymmetricPositionSize(
            accountEquity = 50_000.0,
            direction = TradeDirection.PUT,
            gexRegime = GexRegimeLabel.NEGATIVE_GEX,
            entryLimitPrice = 4.00,
            config = cfg,
            hasGexWallMagnet = false
        )
        assertTrue(sizeDeadZone.accepted)
        assertEquals(1, sizeDeadZone.contracts) // floor(650 / 400) = 1
    }

    @Test
    fun `enforces 3-layer stop precedence, 1-lot ratchet, intrabar BE, SELECTIVE EOD flatten, scaling, runner lock, and OrderDraft validation`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13.risk
        val wed = LocalDate.of(2026, 6, 3)
        val thu = LocalDate.of(2026, 6, 4)
        val entrySec = ShortDteTradingCalendar.toEpochSeconds(wed, LocalTime.of(10, 0, 0))
        val longOcc = occ.format("SPY", thu, false, BigDecimal.valueOf(600.0))
        val shortOcc = occ.format("SPY", thu, false, BigDecimal.valueOf(596.0))

        // 1. 1-lot T1 trail BE (closes 0 contracts, arms BE) + 1-lot profit ratchet (+40% arm, +20% floor)
        val pos1 = OpenShortDtePosition(
            tradeId = "T-001",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = entrySec,
            dteAtEntry = 1,
            isCall = false,
            longStrike = 600.0,
            longOptionSymbol = longOcc,
            expiration = thu,
            entryFillPrice = 4.00,
            initialContracts = 1,
            remainingContracts = 1,
            chartInvalidationLevel = 602.0,
            t1Price = 597.0,
            t2Price = 594.0,
            maxHoldMinutes = 360,
            dteTradingAtEntry = 1
        )
        val t1Scale = lifecycle.evaluateProfitScaling(pos1, currentMarkMid = 5.05, spotPrice = 597.5, config = cfg)
        assertNotNull(t1Scale)
        assertEquals(ScaleTranche.T1, t1Scale!!.tranche)
        assertEquals(0, t1Scale.contractsToClose)
        assertTrue(t1Scale.moveStopToBreakeven)
        pos1.t1Done = true
        pos1.breakevenStopActive = true

        // Excursion hits +45% (5.80) -> arm ratchet
        val noStopAtPeak = lifecycle.evaluateThreeLayerStops(
            pos1,
            asOfEpochSeconds = entrySec + 600L,
            currentMarkMid = 5.80,
            currentBid = 5.78,
            config = cfg
        )
        assertFalse(noStopAtPeak.triggered)
        assertTrue(lifecycle.armProfitRatchetIfEligible(pos1, cfg))

        // Retrace to +18% (4.72 <= 20% floor) -> PROFIT_RATCHET_STOP triggers before BE/chart/hard stop!
        val ratchetHit = lifecycle.evaluateThreeLayerStops(
            pos1,
            asOfEpochSeconds = entrySec + 900L,
            currentMarkMid = 4.72,
            currentBid = 4.70,
            config = cfg
        )
        assertTrue(ratchetHit.triggered)
        assertEquals(StopLayer.PROFIT_RATCHET_STOP, ratchetHit.layer)
        assertEquals(4.68, ratchetHit.exitLimitPrice, 1e-6) // 4.70 - 0.02

        // 2. Closed-5m chart stop ignores unclosed intrabar wick; fires strictly on is5mBarClose=true
        val pos2 = pos1.copy(t1Done = false, breakevenStopActive = false, profitRatchetActive = false, mfePct = 0.0)
        val unclosedWick = lifecycle.evaluateThreeLayerStops(
            pos2,
            asOfEpochSeconds = entrySec + 300L,
            currentMarkMid = 3.70,
            currentBid = 3.68,
            spot5mClose = 602.50,
            is5mBarClose = false,
            config = cfg
        )
        assertFalse(unclosedWick.triggered)

        val closedBreach = lifecycle.evaluateThreeLayerStops(
            pos2,
            asOfEpochSeconds = entrySec + 300L,
            currentMarkMid = 3.70,
            currentBid = 3.68,
            spot5mClose = 602.50,
            is5mBarClose = true,
            config = cfg
        )
        assertTrue(closedBreach.triggered)
        assertEquals(StopLayer.CHART_STOP, closedBreach.layer)
        assertTrue(closedBreach.isFullStop)

        // 3. SELECTIVE EOD unlocked flatten at 15:45 ET:
        //    - Fresh Wed afternoon entry (14:30 -> 15:45 = 75m < 180m, !t1Done) is NOT flattened
        //    - Morning Wed entry (10:00 -> 15:45 = 345m >= 180m) IS flattened
        val t1545Wed = ShortDteTradingCalendar.toEpochSeconds(wed, LocalTime.of(15, 45, 0))
        val afternoonPos = pos2.copy(
            entryTimestampEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(wed, LocalTime.of(14, 30, 0)),
            dteTradingAtEntry = 2,
            expiration = LocalDate.of(2026, 6, 5)
        )
        assertFalse(
            lifecycle.evaluateThreeLayerStops(
                afternoonPos,
                asOfEpochSeconds = t1545Wed,
                currentMarkMid = 4.20,
                currentBid = 4.18,
                config = cfg
            ).triggered
        )
        val morningFlatten = lifecycle.evaluateThreeLayerStops(
            pos2.copy(dteTradingAtEntry = 2, expiration = LocalDate.of(2026, 6, 5)),
            asOfEpochSeconds = t1545Wed,
            currentMarkMid = 4.20,
            currentBid = 4.18,
            config = cfg
        )
        assertTrue(morningFlatten.triggered)
        assertEquals(StopLayer.EOD_UNLOCKED_FLATTEN, morningFlatten.layer)

        // 4. Free-Spread Runner Lock when +60% gain and outer short bid >= entryFillPrice
        val lockChain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 593.0,
            chainVolatility = 0.24,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(isCall = false, strike = 596.0, exp = thu, dte = 1, bid = 4.15, ask = 4.20, delta = -0.60, oi = 1500)
            ),
            atm30DayIv = 0.24,
            fetchedAtEpochMs = entrySec * 1000L
        )
        val lockOrder = lifecycle.evaluateFreeSpreadRunnerLock(
            position = pos2.copy(mfePct = 0.65),
            currentLongMark = 6.80, // +70% >= 60%
            chain = lockChain,
            config = cfg
        )
        assertNotNull(lockOrder)
        assertEquals(596.0, lockOrder!!.shortStrike)
        assertEquals(shortOcc, lockOrder.shortOptionSymbol)
        assertTrue(lockOrder.netLockedCostBasis < 0.0) // 4.00 - 4.15 = -0.15 locked profit!

        // 5. OrderDraft validation (valid runner-lock + fail-closed invalid OCC rejection)
        val lockDraft = draftBuilder.buildRunnerLockOrderDraft(lockOrder)
        assertEquals(OrderStrategyCategory.SINGLE_OPTION, lockDraft.strategyCategory)
        assertEquals(OrderType.LIMIT, lockDraft.orderType)
        assertEquals(TradingSession.NORMAL, lockDraft.session)
        assertEquals(OrderDuration.DAY, lockDraft.duration)
        assertEquals(BigDecimal("4.15"), lockDraft.limitPrice)
        assertEquals(OrderSide.SELL_TO_OPEN, lockDraft.legs.single().side)

        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildRunnerLockOrderDraft(lockOrder.copy(shortOptionSymbol = "BAD_OCC"))
        }

        // 6. SessionRiskTracker circuit breakers + Hard No-Add Guard
        val tracker = ShortDteSessionRiskTracker(startOfDayEquity = 50_000.0, config = cfg)
        tracker.recordTradeClose(TradeDirection.PUT, realizedPnlUsd = -250.0, isFullStop = true)
        assertTrue(tracker.canOpenTrade(TradeDirection.PUT).allowed)
        tracker.recordTradeClose(TradeDirection.CALL, realizedPnlUsd = -250.0, isFullStop = true)
        assertFalse(tracker.canOpenTrade(TradeDirection.PUT).allowed) // 2 consecutive full stops lockout
        assertFalse(ShortDteSessionRiskTracker.canAddToPosition(-50.0).allowed)
        assertTrue(ShortDteSessionRiskTracker.canAddToPosition(25.0).allowed)
    }

    @Test
    fun `ShortDteStrategyEvaluator orchestrates end-to-end entry cycle into validated OrderDraft`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13
        val dPrev = LocalDate.of(2026, 6, 2)
        val dCur = LocalDate.of(2026, 6, 3)
        val expThu = LocalDate.of(2026, 6, 4)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 0, 0)) // PRIME_WINDOW_1

        val spyBars = listOf(
            // Prior day: heavy volume HVN clustered around 604.5, light volume LVN below 600
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 604.0, 605.0, 604.0, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(10, 0)), 604.5, 604.75, 604.25, 604.5, 9000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(11, 0)), 603.0, 603.5, 594.0, 601.0, 400L),
            // Today RTH: wider early range so intraday VWAP ~ 600.0 with wide ±2σ (~597.5..602.5)
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 602.0, 603.0, 601.5, 602.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 35)), 598.5, 599.0, 597.5, 598.5, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 45)), 599.1, 600.3, 599.0, 600.0, 1000L),
            // Closed bar at 10:00 (09:55..10:00): lower-high bearish rejection at Intraday_VWAP (~600.0)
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
        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 599.4,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                // Negative GEX dominance (heavy put OI at 595, spot below flip) + liquid 1-DTE 599P
                opt(isCall = false, strike = 595.0, exp = expThu, dte = 1, bid = 1.80, ask = 1.84, delta = -0.32, oi = 6000, gamma = 0.05),
                opt(isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = -0.52, oi = 4000, gamma = 0.05),
                opt(isCall = true, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = 0.48, oi = 1500, gamma = 0.05),
                opt(isCall = true, strike = 605.0, exp = expThu, dte = 1, bid = 1.20, ask = 1.24, delta = 0.25, oi = 1000, gamma = 0.03)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )

        val result = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = asOfSec,
                accountEquity = 50_000.0,
                candles5m = spyBars,
                pairedCandles5m = qqqBars,
                vixCandles5m = vixBars,
                optionChain = chain
            )
        )

        assertEquals(VixVwapMode.TWAP_FALLBACK, result.vixVwapMode)
        assertEquals(GexRegimeLabel.NEGATIVE_GEX, result.gexState.regime)
        assertNotNull(result.selectedSignal)
        assertEquals(SetupType.PUT_SETUP_A, result.selectedSignal!!.setupType)
        assertNotNull(result.optionPlan)
        assertNotNull(result.sizingDecision)
        assertTrue(result.sizingDecision!!.accepted)
        assertNotNull(result.orderDraft)
        assertEquals(OrderStrategyCategory.SINGLE_OPTION, result.orderDraft!!.strategyCategory)
        assertEquals(OrderType.LIMIT, result.orderDraft!!.orderType)
        assertEquals(BigDecimal("4.01"), result.orderDraft!!.limitPrice)
        assertNotNull(occ.parse(result.orderDraft!!.legs.single().symbol))
    }

    @Test
    fun `H1 vehicle firewall rejects mismatched chain and OCC roots while accepting weekly index aliases and L1 symmetry guard`() {
        val indexCfg = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
            executionVehicle = ExecutionVehicle.INDEX_CASH_SETTLED,
            accountEquity = 50_000.0
        )
        val dPrev = LocalDate.of(2026, 6, 2)
        val dCur = LocalDate.of(2026, 6, 3)
        val expThu = LocalDate.of(2026, 6, 4)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 0, 0))

        val spyContracts = listOf(
            opt(symbol = "SPY", isCall = false, strike = 595.0, exp = expThu, dte = 1, bid = 1.80, ask = 1.84, delta = -0.32, oi = 6000, gamma = 0.05),
            opt(symbol = "SPY", isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = -0.52, oi = 4000, gamma = 0.05),
            opt(symbol = "SPY", isCall = true, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = 0.48, oi = 1500, gamma = 0.05)
        )
        val spyChain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 599.4,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = spyContracts,
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )
        val spoofedXspChain = spyChain.copy(symbol = "XSP")
        val spx10xChain = ParsedOptionChain(
            symbol = "SPX",
            underlyingPrice = 6000.0,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(symbol = "SPXW", isCall = false, strike = 5990.0, exp = expThu, dte = 1, bid = 39.98, ask = 40.02, delta = -0.52, oi = 4000)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )

        // 1. SPY chain under INDEX_CASH_SETTLED fails closed
        val spySel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = spyChain,
            asOfEpochSeconds = asOfSec,
            config = indexCfg,
            vixValue = 19.0,
            spotPrice = 599.4,
            accountEquity = 50_000.0
        )
        assertNull(spySel.plan)
        assertEquals("OPTION_CHAIN_VEHICLE_MISMATCH", spySel.rejectReason)

        // 2. Spoofed chain.symbol = "XSP" carrying SPY OCC contracts fails closed
        val spoofedSel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = spoofedXspChain,
            asOfEpochSeconds = asOfSec,
            config = indexCfg,
            vixValue = 19.0,
            spotPrice = 599.4,
            accountEquity = 50_000.0
        )
        assertNull(spoofedSel.plan)
        assertEquals("OPTION_CHAIN_VEHICLE_MISMATCH", spoofedSel.rejectReason)

        // 3. 1x SPY spot (600) vs 10x SPX chain (6000) fails closed even with high equity
        val scaleMismatch = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = spx10xChain,
            asOfEpochSeconds = asOfSec,
            config = indexCfg.copy(accountEquity = 500_000.0),
            vixValue = 19.0,
            spotPrice = 600.0,
            accountEquity = 500_000.0
        )
        assertNull(scaleMismatch.plan)
        assertEquals("OPTION_CHAIN_VEHICLE_MISMATCH", scaleMismatch.rejectReason)

        // 4. Genuine XSP chain succeeds with executionSymbol = "XSP"
        val xspChain = ParsedOptionChain(
            symbol = "XSP",
            underlyingPrice = 599.4,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(symbol = "XSP", isCall = false, strike = 599.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = -0.52, oi = 4000)
            ),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )
        val xspSel = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = xspChain,
            asOfEpochSeconds = asOfSec,
            config = indexCfg,
            vixValue = 19.0,
            spotPrice = 599.4,
            accountEquity = 50_000.0
        )
        assertNotNull(xspSel.plan)
        assertEquals("XSP", xspSel.plan!!.executionSymbol)

        // 5. evaluateCycle propagates OPTION_CHAIN_VEHICLE_MISMATCH and emits no OrderDraft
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
        val cycleMismatch = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = indexCfg,
                symbol = "SPY",
                asOfEpochSeconds = asOfSec,
                accountEquity = 50_000.0,
                candles5m = spyBars,
                pairedCandles5m = qqqBars,
                vixCandles5m = vixBars,
                optionChain = spyChain
            )
        )
        assertNull(cycleMismatch.orderDraft)
        assertTrue("OPTION_CHAIN_VEHICLE_MISMATCH" in cycleMismatch.rejectReasons)

        // 6. ShortDteOrderDraftBuilder rejects OCC root mismatch and accepts weekly index root aliases
        val mismatchedPlan = xspSel.plan!!.copy(
            positionSpec = xspSel.plan!!.positionSpec.copy(
                legs = listOf(
                    SelectedOptionLeg(
                        contract = spyContracts[1],
                        side = OrderSide.BUY_TO_OPEN,
                        ratio = 1
                    )
                )
            )
        )
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildEntryOrderDraft(mismatchedPlan, contracts = 1)
        }
        val spyOcc = occ.format("SPY", expThu, false, BigDecimal.valueOf(599.0))
        val badLock = RunnerLockOrder(
            action = OrderSide.SELL_TO_OPEN,
            underlying = "SPX",
            expiration = expThu,
            isCall = false,
            longStrike = 5990.0,
            shortStrike = 5950.0,
            shortOptionSymbol = spyOcc,
            contracts = 1,
            shortLegBid = 4.10,
            originalEntryFillPrice = 4.00,
            netLockedCostBasis = -0.10
        )
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildRunnerLockOrderDraft(badLock)
        }
        val stopTriggered = StopDecision(true, StopLayer.HARD_PREMIUM_STOP, 2.00, true, "stop")
        val mismatchedPos = OpenShortDtePosition(
            tradeId = "T-MIS",
            symbol = "SPY",
            vehicle = "XSP",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = asOfSec,
            dteAtEntry = 1,
            isCall = false,
            longStrike = 599.0,
            longOptionSymbol = spyOcc,
            expiration = expThu,
            entryFillPrice = 4.00,
            initialContracts = 2,
            remainingContracts = 2,
            chartInvalidationLevel = 602.0,
            t1Price = 596.0,
            t2Price = 594.0
        )
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildFlattenOrderDraft(mismatchedPos, stopTriggered)
        }
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildScaleOutOrderDraft(
                mismatchedPos,
                ScaleAction(ScaleTranche.T1, 1, true, "T1"),
                exitLimitPrice = 5.00
            )
        }
        // Standard weekly index OCC root aliases accepted: SPXW->SPX, NDXP->NDX, RUTW->RUT, VIXW->VIX
        listOf(
            "SPXW" to "SPX",
            "NDXP" to "NDX",
            "RUTW" to "RUT",
            "VIXW" to "VIX"
        ).forEach { (weeklyRoot, canonUnderlying) ->
            val weeklyOcc = occ.format(weeklyRoot, expThu, false, BigDecimal.valueOf(500.0))
            val weeklyLock = badLock.copy(underlying = canonUnderlying, shortOptionSymbol = weeklyOcc)
            val draft = draftBuilder.buildRunnerLockOrderDraft(weeklyLock)
            assertEquals(canonUnderlying, draft.underlyingSymbol)
            assertEquals(weeklyOcc, draft.legs.single().symbol)
        }

        // 7. L-1 Vertical leg symmetry guard rejects half-populated vertical state
        val spyPos = mismatchedPos.copy(vehicle = "SPY", longOptionSymbol = spyOcc)
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildFlattenOrderDraft(
                spyPos.copy(shortStrike = 595.0, shortOptionSymbol = null),
                stopTriggered
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            draftBuilder.buildScaleOutOrderDraft(
                spyPos.copy(shortStrike = null, shortOptionSymbol = spyOcc),
                ScaleAction(ScaleTranche.T1, 1, true, "T1"),
                exitLimitPrice = 5.00
            )
        }
    }

    @Test
    fun `H1 0DTE physical ETF flatten triggers even under INDEX_CASH_SETTLED while genuine cash-settled index does not`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13.risk
        val thu = LocalDate.of(2026, 6, 4)
        val entrySec = ShortDteTradingCalendar.toEpochSeconds(thu, LocalTime.of(10, 0, 0))
        val t1530 = ShortDteTradingCalendar.toEpochSeconds(thu, LocalTime.of(15, 30, 0))

        val basePos = OpenShortDtePosition(
            tradeId = "T-0DTE",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = entrySec,
            dteAtEntry = 0,
            isCall = false,
            longStrike = 600.0,
            longOptionSymbol = occ.format("SPY", thu, false, BigDecimal.valueOf(600.0)),
            expiration = thu,
            entryFillPrice = 4.00,
            initialContracts = 1,
            remainingContracts = 1,
            chartInvalidationLevel = 602.0,
            t1Price = 597.0,
            t2Price = 594.0
        )

        // Physical SPY ETF under INDEX_CASH_SETTLED config -> MUST flatten
        val spyFlatten = lifecycle.evaluateThreeLayerStops(
            position = basePos,
            asOfEpochSeconds = t1530,
            currentMarkMid = 4.50,
            currentBid = 4.48,
            executionVehicle = ExecutionVehicle.INDEX_CASH_SETTLED,
            config = cfg
        )
        assertTrue(spyFlatten.triggered)
        assertEquals(StopLayer.EOD_0DTE_FLATTEN, spyFlatten.layer)

        // Spoofed vehicle = "XSP" carrying physical SPY OCC -> MUST flatten
        val spoofedFlatten = lifecycle.evaluateThreeLayerStops(
            position = basePos.copy(vehicle = "XSP"),
            asOfEpochSeconds = t1530,
            currentMarkMid = 4.50,
            currentBid = 4.48,
            executionVehicle = ExecutionVehicle.INDEX_CASH_SETTLED,
            config = cfg
        )
        assertTrue(spoofedFlatten.triggered)
        assertEquals(StopLayer.EOD_0DTE_FLATTEN, spoofedFlatten.layer)

        // Genuine cash-settled XSP & SPXW under INDEX_CASH_SETTLED -> MUST NOT flatten
        val xspStop = lifecycle.evaluateThreeLayerStops(
            position = basePos.copy(
                vehicle = "XSP",
                longOptionSymbol = occ.format("XSP", thu, false, BigDecimal.valueOf(600.0))
            ),
            asOfEpochSeconds = t1530,
            currentMarkMid = 4.50,
            currentBid = 4.48,
            executionVehicle = ExecutionVehicle.INDEX_CASH_SETTLED,
            config = cfg
        )
        assertFalse(xspStop.triggered)

        val spxwStop = lifecycle.evaluateThreeLayerStops(
            position = basePos.copy(
                symbol = "SPX",
                vehicle = "SPX",
                longStrike = 6000.0,
                longOptionSymbol = occ.format("SPXW", thu, false, BigDecimal.valueOf(6000.0))
            ),
            asOfEpochSeconds = t1530,
            currentMarkMid = 40.50,
            currentBid = 40.40,
            executionVehicle = ExecutionVehicle.INDEX_CASH_SETTLED,
            config = cfg
        )
        assertFalse(spxwStop.triggered)
    }

    @Test
    fun `M1 defers multi-contract scale-out mutation until fill confirmation and preserves full-stop lockout`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13
        val wed = LocalDate.of(2026, 6, 3)
        val thu = LocalDate.of(2026, 6, 4)
        val entrySec = ShortDteTradingCalendar.toEpochSeconds(wed, LocalTime.of(10, 0, 0))
        val evalSec = entrySec + 600L
        val longOcc = occ.format("SPY", thu, false, BigDecimal.valueOf(600.0))
        val shortOcc = occ.format("SPY", thu, false, BigDecimal.valueOf(596.0))
        val bars = listOf(
            ChartCandle(entrySec, 600.0, 600.5, 598.5, 598.8, 1000L),
            ChartCandle(entrySec + 300L, 598.8, 599.2, 598.0, 598.5, 1000L)
        )
        val lockChain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 593.0,
            chainVolatility = 0.24,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(symbol = "SPY", isCall = false, strike = 596.0, exp = thu, dte = 1, bid = 4.15, ask = 4.20, delta = -0.60, oi = 1500)
            ),
            atm30DayIv = 0.24,
            fetchedAtEpochMs = evalSec * 1000L
        )

        val openPos2 = OpenShortDtePosition(
            tradeId = "T-M1",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = entrySec,
            dteAtEntry = 1,
            isCall = false,
            longStrike = 600.0,
            longOptionSymbol = longOcc,
            expiration = thu,
            entryFillPrice = 4.00,
            initialContracts = 2,
            remainingContracts = 2,
            chartInvalidationLevel = 602.0,
            t1Price = 597.0,
            t2Price = 594.0,
            maxHoldMinutes = 360,
            dteTradingAtEntry = 1
        )

        // 1. At +25% (5.00), emit 1-ct SELL_TO_CLOSE scaleDraft WITHOUT mutating openPos2
        val t1Eval = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = evalSec,
                accountEquity = 50_000.0,
                candles5m = bars,
                optionChain = lockChain,
                openPosition = openPos2,
                currentPositionMarkMid = 5.05,
                currentPositionBid = 5.02
            )
        )
        assertNotNull(t1Eval.scaleAction)
        assertEquals(1, t1Eval.scaleAction!!.contractsToClose)
        assertNotNull(t1Eval.orderDraft)
        assertEquals(OrderSide.SELL_TO_CLOSE, t1Eval.orderDraft!!.legs.single().side)
        assertEquals(1, t1Eval.orderDraft!!.legs.single().quantity)
        assertNull(t1Eval.runnerLockOrder)
        assertFalse(openPos2.t1Done)
        assertFalse(openPos2.breakevenStopActive)
        assertEquals(2, openPos2.remainingContracts)

        // 2. Unfilled/dismissed recovery: re-running at +25% still emits T1
        val retryEval = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = evalSec + 60L,
                accountEquity = 50_000.0,
                candles5m = bars,
                optionChain = lockChain,
                openPosition = openPos2,
                currentPositionMarkMid = 5.05,
                currentPositionBid = 5.02
            )
        )
        assertNotNull(retryEval.scaleAction)
        assertEquals(ScaleTranche.T1, retryEval.scaleAction!!.tranche)

        // 3. Pullback to entry does NOT fire BREAKEVEN_STOP
        val pullbackStop = lifecycle.evaluateThreeLayerStops(
            position = openPos2,
            asOfEpochSeconds = evalSec + 120L,
            currentMarkMid = 4.00,
            currentBid = 3.98,
            config = cfg.risk
        )
        assertFalse(pullbackStop.triggered)

        // 4. Subsequent closed-5m CHART_STOP reports isFullStop == true and increments consecutiveFullStops -> lockout
        val chartStop = lifecycle.evaluateThreeLayerStops(
            position = openPos2,
            asOfEpochSeconds = evalSec + 300L,
            currentMarkMid = 3.70,
            currentBid = 3.68,
            spot5mClose = 602.50,
            is5mBarClose = true,
            config = cfg.risk
        )
        assertTrue(chartStop.triggered)
        assertEquals(StopLayer.CHART_STOP, chartStop.layer)
        assertTrue(chartStop.isFullStop)
        val tracker = ShortDteSessionRiskTracker(50_000.0, cfg.risk)
        tracker.recordTradeClose(TradeDirection.PUT, -100.0, chartStop.isFullStop)
        assertEquals(1, tracker.consecutiveFullStops)
        tracker.recordTradeClose(TradeDirection.CALL, -100.0, isFullStop = true)
        assertFalse(tracker.canOpenTrade(TradeDirection.PUT).allowed)

        // 5. Explicit post-fill applyScaleOutFill transitions remainingContracts/t1Done/breakevenStopActive
        lifecycle.applyScaleOutFill(openPos2, t1Eval.scaleAction!!, filledContracts = 1)
        assertEquals(1, openPos2.remainingContracts)
        assertTrue(openPos2.t1Done)
        assertTrue(openPos2.breakevenStopActive)

        // 6. 1-lot zero-order trail (contractsToClose == 0) still auto-arms in evaluateCycle
        val openPos1 = openPos2.copy(
            tradeId = "T-M1-1LOT",
            initialContracts = 1,
            remainingContracts = 1,
            t1Done = false,
            breakevenStopActive = false
        )
        val oneLotEval = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = evalSec,
                accountEquity = 50_000.0,
                candles5m = bars,
                optionChain = lockChain,
                openPosition = openPos1,
                currentPositionMarkMid = 5.05,
                currentPositionBid = 5.02
            )
        )
        assertNotNull(oneLotEval.scaleAction)
        assertEquals(0, oneLotEval.scaleAction!!.contractsToClose)
        assertTrue(openPos1.t1Done)
        assertTrue(openPos1.breakevenStopActive)
        assertEquals(1, openPos1.remainingContracts)

        // 7. applyRunnerLockFill arms vertical state and builds balanced 2-leg VERTICAL NET_CREDIT flatten draft
        val lockOrder = lifecycle.evaluateFreeSpreadRunnerLock(
            position = openPos2,
            currentLongMark = 6.80,
            chain = lockChain,
            config = cfg.risk
        )
        assertNotNull(lockOrder)
        lifecycle.applyRunnerLockFill(openPos2, lockOrder!!, fillPrice = 4.15)
        assertEquals(596.0, openPos2.shortStrike)
        assertEquals(shortOcc, openPos2.shortOptionSymbol)
        assertTrue(openPos2.runnerLockActive)
        assertEquals(4.15, openPos2.lockedShortCreditPerShare, 1e-6)

        val flattenDraft = draftBuilder.buildFlattenOrderDraft(
            openPos2,
            StopDecision(true, StopLayer.EOD_0DTE_FLATTEN, 2.50, false, "flatten")
        )
        assertEquals(OrderStrategyCategory.VERTICAL, flattenDraft.strategyCategory)
        assertEquals(OrderType.NET_CREDIT, flattenDraft.orderType)
        assertEquals(2, flattenDraft.legs.size)
        assertEquals(OrderSide.SELL_TO_CLOSE, flattenDraft.legs[0].side)
        assertEquals(longOcc, flattenDraft.legs[0].symbol)
        assertEquals(OrderSide.BUY_TO_CLOSE, flattenDraft.legs[1].side)
        assertEquals(shortOcc, flattenDraft.legs[1].symbol)
    }

    @Test
    fun `always_use_debit_spread forces spread at low IV and fails closed when short leg unavailable`() {
        val fri = LocalDate.of(2026, 6, 5)
        val mon = LocalDate.of(2026, 6, 8)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(fri, LocalTime.of(10, 5, 0))
        val forcedCfg = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
            layer3 = ShortDtePresetCatalog.CONFIG9_TIER13.layer3.copy(alwaysUseDebitSpread = true)
        )
        val spreadChain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 600.0,
            chainVolatility = 0.14,
            riskFreeRate = 0.045,
            contracts = listOf(
                opt(isCall = false, strike = 602.0, exp = mon, dte = 3, bid = 5.18, ask = 5.22, delta = -0.60),
                opt(isCall = false, strike = 595.0, exp = mon, dte = 3, bid = 1.79, ask = 1.81, delta = -0.30)
            ),
            atm30DayIv = 0.14,
            fetchedAtEpochMs = asOfSec * 1000L
        )
        // Low VIX (14.0) + low IV rank (15.0) -> still forces DEBIT_SPREAD
        val forcedRes = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = spreadChain,
            asOfEpochSeconds = asOfSec,
            config = forcedCfg,
            vixValue = 14.0,
            entryIvRank = 15.0
        )
        assertNotNull(forcedRes.plan)
        assertTrue(forcedRes.plan!!.isSpreadSubstitution)
        assertEquals(OptionStructure.DEBIT_SPREAD, forcedRes.plan!!.positionSpec.structure)

        // Single-leg only chain -> fails closed with DEBIT_SPREAD_LEG_UNAVAILABLE
        val singleLegChain = spreadChain.copy(contracts = listOf(spreadChain.contracts.first()))
        val missingShort = layer3.selectOptionContractWithReason(
            symbol = "SPY",
            direction = TradeDirection.PUT,
            chain = singleLegChain,
            asOfEpochSeconds = asOfSec,
            config = forcedCfg,
            vixValue = 14.0,
            entryIvRank = 15.0
        )
        assertNull(missingShort.plan)
        assertEquals("DEBIT_SPREAD_LEG_UNAVAILABLE", missingShort.rejectReason)
    }

    @Test
    fun `D-6 optionBuyingPower clamps sizing and fails closed when non-positive`() {
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13
        // Unclamped: $50k * 2% = $1000 -> floor(1000/400) = 2
        val clamped = layer3.computeAsymmetricPositionSize(
            accountEquity = 50_000.0,
            direction = TradeDirection.PUT,
            gexRegime = GexRegimeLabel.NEGATIVE_GEX,
            entryLimitPrice = 4.00,
            config = cfg,
            hasGexWallMagnet = true,
            availableOptionBuyingPowerUsd = 500.0
        )
        assertTrue(clamped.accepted)
        assertEquals(1, clamped.contracts)
        assertEquals(500.0, clamped.maxDebitUsd, 1e-9)

        val zeroBp = layer3.computeAsymmetricPositionSize(
            accountEquity = 50_000.0,
            direction = TradeDirection.PUT,
            gexRegime = GexRegimeLabel.NEGATIVE_GEX,
            entryLimitPrice = 4.00,
            config = cfg,
            availableOptionBuyingPowerUsd = 0.0
        )
        assertFalse(zeroBp.accepted)
        assertEquals("INSUFFICIENT_OPTION_BUYING_POWER", zeroBp.reason)
    }

    @Test
    fun `D-7 D-8 evaluator replays intraday Phase-1 breakdown, ignores prior-day TICK, and guards mid-bar ratchet`() {
        val dPrev = LocalDate.of(2026, 6, 9)
        val dCur = LocalDate.of(2026, 6, 10)
        val expThu = LocalDate.of(2026, 6, 11)
        val asOfSec = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(10, 5, 0))
        val cfg = ShortDtePresetCatalog.CONFIG9_TIER13

        // 1. Intraday replay recovers Phase-1 breakdown of PDL (595.0) at 09:50 (rvol=1.40) and fires PUT_SETUP_B at 09:55 retest
        val spyBars = mutableListOf<ChartCandle>()
        for (dayOff in 1L..5L) {
            val d = dPrev.minusDays(dayOff)
            spyBars.add(ChartCandle(ShortDteTradingCalendar.toEpochSeconds(d, LocalTime.of(9, 50)), 600.0, 601.0, 599.0, 600.0, 1000L))
        }
        spyBars.add(ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 602.0, 605.0, 595.0, 600.0, 1000L))
        spyBars.add(ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 597.0, 597.5, 595.5, 596.0, 1000L))
        spyBars.add(ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), 595.2, 595.4, 594.0, 594.3, 1400L)) // Phase-1 break < PDL 595.0
        spyBars.add(ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 594.4, 594.9, 593.5, 593.8, 1100L)) // Retest & reject

        val qqqBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 520.0, 521.0, 519.0, 520.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 519.0, 519.5, 517.0, 517.5, 1200L)
        )
        val vixBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 18.2, 18.5, 18.0, 18.2, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), 18.5, 19.0, 18.4, 18.8, 0L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 19.0, 19.8, 18.9, 19.5, 0L)
        )
        val chain = ParsedOptionChain(
            symbol = "SPY",
            underlyingPrice = 593.8,
            chainVolatility = 0.22,
            riskFreeRate = 0.045,
            contracts = listOf(opt(isCall = false, strike = 594.0, exp = expThu, dte = 1, bid = 3.98, ask = 4.02, delta = -0.52)),
            atm30DayIv = 0.22,
            fetchedAtEpochMs = asOfSec * 1000L
        )
        val replayEval = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = asOfSec,
                accountEquity = 50_000.0,
                candles5m = spyBars,
                pairedCandles5m = qqqBars,
                vixCandles5m = vixBars,
                optionChain = chain
            )
        )
        assertTrue(
            replayEval.emittedSignals.any { it.setupType == SetupType.PUT_SETUP_B },
            "Expected replayed PUT_SETUP_B, got ${replayEval.emittedSignals}"
        )

        // 2. Prior-day $TICK >= +400 does NOT bleed into today's CALL alignment gate
        val callBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(9, 30)), 596.0, 602.0, 595.0, 600.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 599.0, 600.5, 598.8, 600.0, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 50)), 600.0, 600.8, 599.6, 600.2, 1000L),
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 600.1, 601.5, 599.95, 601.2, 1200L)
        )
        val staleTickBars = listOf(
            ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dPrev, LocalTime.of(15, 55)), 500.0, 600.0, 450.0, 550.0, 0L)
        )
        val callEval = evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = asOfSec,
                accountEquity = 50_000.0,
                candles5m = callBars,
                pairedCandles5m = listOf(
                    ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 520.0, 521.0, 519.0, 520.0, 1000L),
                    ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 521.0, 523.0, 520.5, 522.5, 1200L)
                ),
                vixCandles5m = listOf(
                    ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 30)), 18.0, 18.2, 17.8, 18.0, 0L),
                    ChartCandle(ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 55)), 17.4, 17.6, 17.1, 17.2, 0L)
                ),
                tickCandles5m = staleTickBars,
                optionChain = chain
            )
        )
        assertTrue(callEval.emittedSignals.none { it.direction == TradeDirection.CALL })

        // 3. Mid-bar (isClosed5mBar = false) does NOT arm profit ratchet
        val openPos = OpenShortDtePosition(
            tradeId = "RATCHET_MIDBAR",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(dCur, LocalTime.of(9, 35)),
            dteAtEntry = 1,
            isCall = false,
            longStrike = 594.0,
            longOptionSymbol = occ.format("SPY", expThu, false, BigDecimal.valueOf(594.0)),
            expiration = expThu,
            entryFillPrice = 4.00,
            initialContracts = 1,
            remainingContracts = 1,
            chartInvalidationLevel = 602.0,
            t1Price = 592.0,
            t2Price = 589.0,
            maxHoldMinutes = 360,
            dteTradingAtEntry = 1
        )
        evaluator.evaluateCycle(
            ShortDteCycleInput(
                config = cfg,
                symbol = "SPY",
                asOfEpochSeconds = asOfSec,
                accountEquity = 50_000.0,
                candles5m = spyBars,
                optionChain = chain,
                openPosition = openPos,
                currentPositionMarkMid = 5.80, // +45% > +40% ratchet arm threshold
                currentPositionBid = 5.75,
                isClosed5mBar = false
            )
        )
        assertFalse(openPos.profitRatchetActive)
    }
}
