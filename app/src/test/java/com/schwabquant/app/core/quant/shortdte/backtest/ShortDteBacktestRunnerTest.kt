package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.shortdte.DteTierName
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.Layer1Config
import com.schwabquant.app.core.quant.shortdte.Layer2Config
import com.schwabquant.app.core.quant.shortdte.Layer3Config
import com.schwabquant.app.core.quant.shortdte.OptionStructure
import com.schwabquant.app.core.quant.shortdte.RiskLimitsConfig
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import kotlin.math.abs
import kotlin.math.sin

class ShortDteBacktestRunnerTest {

    private val runner = ShortDteBacktestRunner()

    private fun buildMultiSessionDataset(
        sessions: Int = 18,
        endDate: LocalDate = LocalDate.of(2026, 6, 19),
        sharpReversalOnSession: Int? = null
    ): ShortDteBacktestDataset {
        val dates = mutableListOf<LocalDate>()
        var cur = endDate
        while (dates.size < sessions) {
            if (ShortDteTradingCalendar.isTradingDay(cur)) dates.add(cur)
            cur = cur.minusDays(1)
        }
        dates.reverse()

        val spyBars = mutableListOf<PersistedBacktestCandle>()
        val qqqBars = mutableListOf<PersistedBacktestCandle>()
        val vixBars = mutableListOf<PersistedBacktestCandle>()
        val vxnBars = mutableListOf<PersistedBacktestCandle>()
        val tickBars = mutableListOf<PersistedBacktestCandle>()

        var spyPx = 580.0
        var qqqPx = 500.0
        for ((dIdx, date) in dates.withIndex()) {
            val openEp = ShortDteTradingCalendar.toEpochSeconds(date, ShortDteTradingCalendar.RTH_OPEN)
            val prevHigh = spyPx + 1.5
            for (slot in 0 until 78) {
                val ep = openEp + slot * 300L
                val isEvalSpike = sharpReversalOnSession == dIdx && slot in 12..14
                val drift = when {
                    slot in 6..10 -> -0.0012
                    slot in 11..13 -> +0.0014
                    slot in 14..22 -> -0.0020
                    else -> sin((dIdx * 78 + slot) * 0.14) * 0.0009
                }
                val sOpen = spyPx
                val sClose = (spyPx * (1.0 + drift)).coerceAtLeast(500.0)
                val sHigh = if (isEvalSpike) maxOf(sOpen, sClose, prevHigh + 6.0) else maxOf(sOpen, sClose) + 0.35
                val sLow = minOf(sOpen, sClose) - 0.30
                val vol = if (slot in 6..22) 180_000L else 95_000L
                spyBars.add(PersistedBacktestCandle(ep, sOpen, sHigh, sLow, sClose, vol))
                spyPx = sClose

                val qOpen = qqqPx
                val qClose = (qqqPx * (1.0 + drift)).coerceAtLeast(420.0)
                qqqBars.add(PersistedBacktestCandle(ep, qOpen, maxOf(qOpen, qClose) + 0.30, minOf(qOpen, qClose) - 0.30, qClose, vol))
                qqqPx = qClose

                val vixVal = 20.0 + (if (slot in 14..22) 1.6 else 0.3 * sin(slot * 0.2))
                vixBars.add(PersistedBacktestCandle(ep, vixVal, vixVal + 0.2, vixVal - 0.2, vixVal, 0L))
                vxnBars.add(PersistedBacktestCandle(ep, vixVal + 3.0, vixVal + 3.2, vixVal + 2.8, vixVal + 3.0, 0L))
                val tickVal = if (drift > 0) 480.0 else -320.0
                tickBars.add(PersistedBacktestCandle(ep, tickVal, tickVal + 90.0, tickVal - 90.0, tickVal, 0L))
            }
        }

        val evalStart = dates[dates.size / 2]
        return ShortDteBacktestDataset(
            barsBySymbol = mapOf("SPY" to spyBars, "QQQ" to qqqBars),
            vixBars = vixBars,
            vxnBars = vxnBars,
            tickBars = tickBars,
            originLabel = "TEST_SYNTHETIC",
            sessionDatesIso = dates.map { it.toString() },
            evaluationStartDateIso = evalStart.toString(),
            evaluationEndDateIso = dates.last().toString(),
            fetchedAtEpochMs = 1_780_000_000_000L
        )
    }

    @Test
    fun `computes exact 2-side round-trip commissions and finite attribution with A-B diff vs Config 9`() = runTest {
        val dataset = buildMultiSessionDataset(sessions = 18, sharpReversalOnSession = 12)
        val spreadConfig = InstitutionalShortDteConfig(
            accountEquity = 50_000.0,
            primarySymbols = listOf("SPY"),
            layer1 = Layer1Config(blockPositiveGexEntries = false, minVixEntry = 12.0, maxVixEntry = 35.0),
            layer2 = Layer2Config(rollingAnchorLookbackSessions = 5, putSetupAMinRvol = 0.0, wireProfileAndReclaimContext = true),
            layer3 = Layer3Config(alwaysUseDebitSpread = true, minOptionOpenInterest = 100),
            risk = RiskLimitsConfig(
                sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
                maxBaseTradeDollars = 2_000.0,
                commissionPerContract = 0.65,
                historicalIntrabarBsReprice = true
            )
        )

        val comparison = runner.runComparison(
            dataset = dataset,
            request = ShortDteBacktestRunRequest(
                config = spreadConfig,
                profileName = "Spread Candidate",
                window = ShortDteBacktestWindow.SESSIONS_20,
                chainMode = ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY,
                compareVsConfig9 = true
            ),
            chainPortFactory = { mode -> ShortDteBacktestChainPort(mode) }
        )

        val cand = comparison.candidate
        val base = comparison.baselineConfig9
        val diff = comparison.diffVsConfig9
        assertNotNull(base)
        assertNotNull(diff)

        // Verify equity conservation: ending - starting == sum(trade.netPnlUsd)
        val sumNet = cand.trades.sumOf { it.netPnlUsd }
        assertEquals(cand.endingEquityUsd - cand.startingEquityUsd, sumNet, 1e-6)
        assertEquals(cand.grossPnlUsd - cand.totalCommissionsUsd, cand.netPnlUsd, 1e-6)

        // Verify attribution sums match overall summary
        assertEquals(
            cand.tradeCount,
            cand.debitSpreadAttribution.tradeCount + cand.longOptionAttribution.tradeCount
        )
        assertEquals(
            cand.netPnlUsd,
            cand.debitSpreadAttribution.netPnlUsd + cand.longOptionAttribution.netPnlUsd,
            1e-6
        )

        // Verify every trade respects exact 2-side round-trip commission rule
        for (trade in cand.trades) {
            val legCount = if (trade.structure == OptionStructure.DEBIT_SPREAD || trade.runnerLockActive) 2 else 1
            val isSettlementOrEnd = trade.exitReason == "EXPIRATION_SETTLEMENT" || trade.exitReason == "END_OF_WINDOW_MARK"
            val expectedComm = if (isSettlementOrEnd) {
                trade.initialContracts * legCount * 0.65
            } else {
                trade.initialContracts * legCount * 0.65 * 2.0
            }
            assertEquals(expectedComm, trade.commissionsUsd, 1e-6, "Commission mismatch on ${trade.exitReason}")
            assertTrue(trade.returnPct.isFinite() && trade.grossPnlUsd.isFinite() && trade.netPnlUsd.isFinite())
        }

        // Verify A/B diff math
        assertEquals(cand.netPnlUsd - base!!.netPnlUsd, diff!!.netPnlDeltaUsd, 1e-6)
        assertEquals(cand.tradeCount - base.tradeCount, diff.tradeCountDelta)
        assertTrue(cand.profitFactor.isFinite() && cand.sharpeRatio.isFinite())
        assertTrue(base.profitFactor.isFinite() && base.sharpeRatio.isFinite())
    }

    @Test
    fun `intrabar BS wick stop mode never emits CHART_STOP_WICK`() = runTest {
        val dataset = buildMultiSessionDataset(sessions = 18, sharpReversalOnSession = 12)
        val config = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
            primarySymbols = listOf("SPY"),
            layer2 = ShortDtePresetCatalog.CONFIG9_TIER13.layer2.copy(
                rollingAnchorLookbackSessions = 5,
                putSetupAMinRvol = 0.0
            ),
            layer3 = ShortDtePresetCatalog.CONFIG9_TIER13.layer3.copy(
                minOptionOpenInterest = 100
            ),
            risk = ShortDtePresetCatalog.CONFIG9_TIER13.risk.copy(
                historicalIntrabarBsReprice = true,
                intrabarBreakevenStop = true
            )
        )
        val summary = runner.runBacktest(
            dataset = dataset,
            request = ShortDteBacktestRunRequest(
                config = config,
                profileName = "Wick Test",
                window = ShortDteBacktestWindow.SESSIONS_20,
                chainMode = ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY,
                compareVsConfig9 = false
            ),
            chainPort = ShortDteBacktestChainPort(ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY)
        )

        assertTrue(
            summary.trades.none { it.exitReason == "CHART_STOP_WICK" },
            "Intrabar wick repricing must never trigger CHART_STOP"
        )
        assertTrue(summary.sessionsEvaluated > 0)
        assertEquals(abs(summary.endingEquityUsd - summary.startingEquityUsd), abs(summary.netPnlUsd), 1e-6)
    }

    private fun testContract(
        symbol: String,
        expirationIso: String,
        isCall: Boolean,
        strike: Double,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int = 5_000
    ): PersistedHistoricalChainContract = PersistedHistoricalChainContract(
        symbol = symbol,
        expirationIso = expirationIso,
        isCall = isCall,
        strike = strike,
        bid = bid,
        ask = ask,
        mid = 0.5 * (bid + ask),
        iv = 0.20,
        delta = delta,
        gamma = 0.05,
        thetaPerDay = -0.10,
        vegaPer1Pct = 0.12,
        openInterest = oi,
        volume = 500
    )

    private fun buildWarmupBars(
        date: LocalDate,
        basePrice: Double,
        rangeHalf: Double = 1.0,
        vol: Long = 100_000L
    ): List<PersistedBacktestCandle> {
        val openEp = ShortDteTradingCalendar.toEpochSeconds(date, ShortDteTradingCalendar.RTH_OPEN)
        return (0 until 78).map { slot ->
            val ep = openEp + slot * 300L
            PersistedBacktestCandle(ep, basePrice, basePrice + rangeHalf, basePrice - rangeHalf, basePrice, vol)
        }
    }

    @Test
    fun `H2 full scale-out on 1-contract T1 records exact proceeds and unlocks symbol for re-entry`() = runTest {
        val warmupDate = LocalDate.of(2026, 6, 9)
        val evalDate = LocalDate.of(2026, 6, 10)
        val expDate = LocalDate.of(2026, 6, 11)
        val expIso = expDate.toString()
        val expTag = "260611"
        val putOcc = "SPY   ${expTag}P00580000"

        val spyWarm = buildWarmupBars(warmupDate, 580.0, rangeHalf = 2.0)
        val qqqWarm = buildWarmupBars(warmupDate, 500.0, rangeHalf = 2.0)
        val vixWarm = buildWarmupBars(warmupDate, 20.0, rangeHalf = 0.1, vol = 0L)
        val vxnWarm = buildWarmupBars(warmupDate, 23.0, rangeHalf = 0.1, vol = 0L)
        val tickWarm = buildWarmupBars(warmupDate, -100.0, rangeHalf = 50.0, vol = 0L)

        val openEp = ShortDteTradingCalendar.toEpochSeconds(evalDate, ShortDteTradingCalendar.RTH_OPEN)
        // Bar times: slot 0=09:30, 1=09:35, 2=09:40, 3=09:45(close 09:50), 4=09:50(close 09:55),
        // 5=09:55(close 10:00), 6=10:00(close 10:05), 7=10:05(close 10:10), 8=10:10(close 10:15)
        val spyEval = listOf(
            PersistedBacktestCandle(openEp + 0 * 300L, 579.0, 579.5, 578.5, 579.0, 200_000L),
            PersistedBacktestCandle(openEp + 1 * 300L, 581.0, 581.5, 580.5, 581.0, 200_000L),
            PersistedBacktestCandle(openEp + 2 * 300L, 580.0, 580.3, 579.7, 580.0, 200_000L),
            // Slot 3 (bullish setup bar)
            PersistedBacktestCandle(openEp + 3 * 300L, 579.7, 580.2, 579.6, 580.1, 100_000L),
            // Slot 4 (bearish engulfing tagging VWAP ~580.0, close < 580.0 -> PUT_SETUP_A entry #1)
            PersistedBacktestCandle(openEp + 4 * 300L, 580.2, 580.3, 579.2, 579.4, 100_000L),
            // Slot 5 (T1 hit: bid=3.00 -> full 1-contract scale-out)
            PersistedBacktestCandle(openEp + 5 * 300L, 579.4, 579.5, 578.5, 578.7, 100_000L),
            // Slot 6 (bullish setup bar for re-entry)
            PersistedBacktestCandle(openEp + 6 * 300L, 579.2, 579.9, 579.1, 579.8, 100_000L),
            // Slot 7 (bearish engulfing tagging VWAP ~579.8 -> PUT_SETUP_A entry #2)
            PersistedBacktestCandle(openEp + 7 * 300L, 579.9, 580.1, 579.0, 579.1, 100_000L),
            // Slot 8 (flat hold to EOW)
            PersistedBacktestCandle(openEp + 8 * 300L, 579.1, 579.3, 578.9, 579.0, 100_000L)
        )
        val qqqEval = spyEval.mapIndexed { i, b ->
            val q = if (i <= 2) 500.0 else 498.0
            PersistedBacktestCandle(b.epochSeconds, q, q + 0.2, q - 0.2, q, 100_000L)
        }
        val vixEval = spyEval.mapIndexed { i, b ->
            val v = if (i <= 2) 20.0 else 21.0 + i * 0.2
            PersistedBacktestCandle(b.epochSeconds, v, v + 0.1, v - 0.1, v, 0L)
        }
        val vxnEval = vixEval.map { it.copy(open = it.open + 3.0, high = it.high + 3.0, low = it.low + 3.0, close = it.close + 3.0) }
        val tickEval = spyEval.map { PersistedBacktestCandle(it.epochSeconds, -200.0, -100.0, -300.0, -200.0, 0L) }

        val dataset = ShortDteBacktestDataset(
            barsBySymbol = mapOf("SPY" to (spyWarm + spyEval), "QQQ" to (qqqWarm + qqqEval)),
            vixBars = vixWarm + vixEval,
            vxnBars = vxnWarm + vxnEval,
            tickBars = tickWarm + tickEval,
            originLabel = "TEST_H2",
            sessionDatesIso = listOf(warmupDate.toString(), evalDate.toString()),
            evaluationStartDateIso = evalDate.toString(),
            evaluationEndDateIso = evalDate.toString(),
            fetchedAtEpochMs = 1_780_000_000_000L
        )

        val shard = PersistedHistoricalChainSessionShard(
            symbol = "SPY",
            sessionDateIso = evalDate.toString(),
            snapshots = listOf(
                // Entry #1 at 09:55 ET: $2.00 exact
                PersistedHistoricalChainSnapshot(
                    asOfEpochSeconds = openEp + 5 * 300L,
                    spotPrice = 579.4,
                    contracts = listOf(testContract(putOcc, expIso, false, 580.0, 2.00, 2.00, -0.50))
                ),
                // T1 exit at 10:00 ET: bid = $3.00 (+50.5% mid gain)
                PersistedHistoricalChainSnapshot(
                    asOfEpochSeconds = openEp + 6 * 300L,
                    spotPrice = 578.7,
                    contracts = listOf(testContract(putOcc, expIso, false, 580.0, 3.00, 3.02, -0.60))
                ),
                // Entry #2 at 10:10 ET: $2.00 exact
                PersistedHistoricalChainSnapshot(
                    asOfEpochSeconds = openEp + 8 * 300L,
                    spotPrice = 579.1,
                    contracts = listOf(testContract(putOcc, expIso, false, 580.0, 2.00, 2.00, -0.50))
                ),
                // Hold at 10:15 ET
                PersistedHistoricalChainSnapshot(
                    asOfEpochSeconds = openEp + 9 * 300L,
                    spotPrice = 579.0,
                    contracts = listOf(testContract(putOcc, expIso, false, 580.0, 2.10, 2.12, -0.52))
                )
            )
        )

        val config = InstitutionalShortDteConfig(
            accountEquity = 50_000.0,
            primarySymbols = listOf("SPY"),
            shadowModeLogInsideHvn = true,
            layer1 = Layer1Config(
                blockPositiveGexEntries = false,
                positiveGexSizingMult = 1.0,
                counterTrendSizingMult = 1.0,
                minVixEntry = 10.0,
                maxVixEntry = 40.0
            ),
            layer2 = Layer2Config(rollingAnchorLookbackSessions = 5, putSetupAMinRvol = 0.0),
            layer3 = Layer3Config(
                defaultDteTier = DteTierName.TIER_1_2_DTE,
                alwaysUseDebitSpread = false,
                minOptionOpenInterest = 100,
                maxOptionSpreadDollars = 0.10,
                maxOptionSpreadPctOfMid = 0.10,
                highIvRankThreshold = 99.0,
                highVixSpreadThreshold = 50.0
            ),
            risk = RiskLimitsConfig(
                sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
                maxBaseTradeDollars = 300.0,
                deadZonePutSizingMult = 1.0,
                commissionPerContract = 0.65,
                singleContractT1TrailBe = false,
                putT1GainPct = 0.30,
                putT2GainPct = 0.80,
                runnerLockPutGainPct = 2.00,
                historicalIntrabarBsReprice = false,
                globalMaxConsecutiveStops = 5
            )
        )

        val port = ShortDteBacktestChainPort(
            chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
            shardLoader = { sym, d -> if (sym == "SPY" && d == evalDate.toString()) shard else null }
        )
        val summary = runner.runBacktest(
            dataset = dataset,
            request = ShortDteBacktestRunRequest(
                config = config,
                profileName = "H2 Test",
                window = ShortDteBacktestWindow.SESSIONS_20,
                chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
                compareVsConfig9 = false
            ),
            chainPort = port
        )

        assertEquals(
            2,
            summary.tradeCount,
            "Symbol must unlock after 1-contract T1 full scale-out; trades=${summary.trades.map { "${it.tradeId}:${it.exitReason}@${it.exitEpochSeconds}" }} rejects=${summary.rejectReasonCounts}"
        )
        val first = summary.trades.first()
        assertEquals("T1_TARGET", first.exitReason)
        assertTrue(first.t1Done)
        assertEquals(1, first.initialContracts)
        assertEquals(100.0, first.grossPnlUsd, 1e-6)
        assertEquals(1.30, first.commissionsUsd, 1e-6)
        assertEquals(98.70, first.netPnlUsd, 1e-6)
        assertEquals(
            summary.endingEquityUsd - summary.startingEquityUsd,
            summary.trades.sumOf { it.netPnlUsd },
            1e-6
        )
    }

    @Test
    fun `H3 expiration settlement preserves lockedShortCreditPerShare for OTM and ITM zero-risk runners`() = runTest {
        suspend fun runSettlementCase(finalSpot: Double): ShortDteBacktestTrade {
            val warmupDate = LocalDate.of(2026, 6, 9)
            val evalDate = LocalDate.of(2026, 6, 10) // 0DTE expiration on evalDate
            val expIso = evalDate.toString()
            val longOcc = "SPY   260610C00580000"
            val shortOcc = "SPY   260610C00585000"

            val spyWarm = buildWarmupBars(warmupDate, 580.0, rangeHalf = 2.0)
            val qqqWarm = buildWarmupBars(warmupDate, 500.0, rangeHalf = 2.0)
            val vixWarm = buildWarmupBars(warmupDate, 20.0, rangeHalf = 0.1, vol = 0L)
            val vxnWarm = buildWarmupBars(warmupDate, 23.0, rangeHalf = 0.1, vol = 0L)
            val tickWarm = buildWarmupBars(warmupDate, 500.0, rangeHalf = 20.0, vol = 0L)

            val openEp = ShortDteTradingCalendar.toEpochSeconds(evalDate, ShortDteTradingCalendar.RTH_OPEN)
            val spyEval = (0 until 78).map { slot ->
                val ep = openEp + slot * 300L
                when (slot) {
                    0 -> PersistedBacktestCandle(ep, 579.0, 579.5, 578.5, 579.0, 200_000L)
                    1 -> PersistedBacktestCandle(ep, 581.0, 581.5, 580.5, 581.0, 200_000L)
                    2 -> PersistedBacktestCandle(ep, 580.0, 580.3, 579.7, 580.0, 200_000L)
                    // Slot 3: pullback touching VWAP (580.0) & closing bullish > VWAP -> CALL_SETUP_B entry
                    3 -> PersistedBacktestCandle(ep, 580.1, 580.6, 579.9, 580.5, 100_000L)
                    // Slot 4: runner lock triggers on 580C (mid=3.22 >= +60%) selling 585C at bid=2.20
                    4 -> PersistedBacktestCandle(ep, 580.5, 582.5, 580.4, 582.0, 100_000L)
                    // Slot 77: 15:55 -> closes 16:00 ET expiration settlement at finalSpot
                    77 -> PersistedBacktestCandle(ep, finalSpot, finalSpot + 0.1, finalSpot - 0.1, finalSpot, 100_000L)
                    else -> PersistedBacktestCandle(ep, 582.0, 582.2, 581.8, 582.0, 100_000L)
                }
            }
            val qqqEval = spyEval.mapIndexed { i, b ->
                val q = if (i <= 2) 500.0 else 502.0
                PersistedBacktestCandle(b.epochSeconds, q, q + 0.2, q - 0.2, q, 100_000L)
            }
            val vixEval = spyEval.mapIndexed { i, b ->
                val v = if (i <= 2) 20.0 else 18.0
                PersistedBacktestCandle(b.epochSeconds, v, v + 0.1, v - 0.1, v, 0L)
            }
            val vxnEval = vixEval.map { it.copy(open = it.open + 3.0, high = it.high + 3.0, low = it.low + 3.0, close = it.close + 3.0) }
            val tickEval = spyEval.map { PersistedBacktestCandle(it.epochSeconds, 600.0, 700.0, 500.0, 600.0, 0L) }

            val dataset = ShortDteBacktestDataset(
                barsBySymbol = mapOf("SPY" to (spyWarm + spyEval), "QQQ" to (qqqWarm + qqqEval)),
                vixBars = vixWarm + vixEval,
                vxnBars = vxnWarm + vxnEval,
                tickBars = tickWarm + tickEval,
                originLabel = "TEST_H3",
                sessionDatesIso = listOf(warmupDate.toString(), evalDate.toString()),
                evaluationStartDateIso = evalDate.toString(),
                evaluationEndDateIso = evalDate.toString(),
                fetchedAtEpochMs = 1_780_000_000_000L
            )

            val shard = PersistedHistoricalChainSessionShard(
                symbol = "SPY",
                sessionDateIso = evalDate.toString(),
                snapshots = listOf(
                    // Entry bar close (slot 3 close = openEp + 4*300): 580C @ $2.00 exact
                    PersistedHistoricalChainSnapshot(
                        asOfEpochSeconds = openEp + 4 * 300L,
                        spotPrice = 580.5,
                        contracts = listOf(
                            testContract(longOcc, expIso, true, 580.0, 2.00, 2.00, 0.55)
                        )
                    ),
                    // Runner lock bar close (slot 4 close = openEp + 5*300): 580C @ 3.22 mid, 585C @ 2.20 bid
                    PersistedHistoricalChainSnapshot(
                        asOfEpochSeconds = openEp + 5 * 300L,
                        spotPrice = 582.0,
                        contracts = listOf(
                            testContract(longOcc, expIso, true, 580.0, 3.20, 3.24, 0.72),
                            testContract(shortOcc, expIso, true, 585.0, 2.20, 2.24, 0.42)
                        )
                    )
                )
            )

            val config = InstitutionalShortDteConfig(
                accountEquity = 50_000.0,
                primarySymbols = listOf("SPY"),
                shadowModeLogInsideHvn = true,
                layer1 = Layer1Config(
                    blockPositiveGexEntries = false,
                    positiveGexSizingMult = 1.0,
                    counterTrendSizingMult = 1.0,
                    minVixEntry = 10.0,
                    maxVixEntry = 40.0,
                    minVixEntryCall = 10.0
                ),
                layer2 = Layer2Config(rollingAnchorLookbackSessions = 5, callTickMin = 400.0),
                layer3 = Layer3Config(
                    defaultDteTier = DteTierName.TIER_0_DTE,
                    alwaysUseDebitSpread = false,
                    minOptionOpenInterest = 100,
                    maxOptionSpreadDollars = 0.10,
                    maxOptionSpreadPctOfMid = 0.10,
                    highIvRankThreshold = 99.0,
                    highVixSpreadThreshold = 50.0
                ),
                risk = RiskLimitsConfig(
                    putAllocPct = 0.0125,
                    callAllocPct = 0.0125,
                    sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
                    maxBaseTradeDollars = 300.0,
                    deadZonePutSizingMult = 1.0,
                    commissionPerContract = 0.65,
                    singleContractT1TrailBe = true,
                    callT1GainPct = 0.90,
                    runnerLockCallGainPct = 0.45,
                    runnerLockMinWidth = 3.0,
                    runnerLockMaxWidth = 5.0,
                    runnerLockMinOpenInterest = 100,
                    runnerLockMaxSpreadDollars = 0.10,
                    runnerLockMaxSpreadPctOfMid = 0.10,
                    hard0dteFlattenEt = "15:59:59",
                    historicalIntrabarBsReprice = false
                )
            )

            val port = ShortDteBacktestChainPort(
                chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
                shardLoader = { sym, d -> if (sym == "SPY" && d == evalDate.toString()) shard else null }
            )
            val summary = runner.runBacktest(
                dataset = dataset,
                request = ShortDteBacktestRunRequest(
                    config = config,
                    profileName = "H3 Test",
                    window = ShortDteBacktestWindow.SESSIONS_20,
                    chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
                    compareVsConfig9 = false
                ),
                chainPort = port
            )
            assertEquals(
                1,
                summary.tradeCount,
                "Expected 1 trade for finalSpot=$finalSpot; rejects=${summary.rejectReasonCounts}"
            )
            assertEquals(
                summary.endingEquityUsd - summary.startingEquityUsd,
                summary.trades.sumOf { it.netPnlUsd },
                1e-6
            )
            return summary.trades.single()
        }

        val otmTrade = runSettlementCase(finalSpot = 575.0)
        assertEquals("EXPIRATION_SETTLEMENT", otmTrade.exitReason)
        assertTrue(otmTrade.runnerLockActive)
        assertEquals(20.0, otmTrade.grossPnlUsd, 1e-6)
        assertEquals(1.30, otmTrade.commissionsUsd, 1e-6)
        assertEquals(18.70, otmTrade.netPnlUsd, 1e-6)

        val itmTrade = runSettlementCase(finalSpot = 590.0)
        assertEquals("EXPIRATION_SETTLEMENT", itmTrade.exitReason)
        assertTrue(itmTrade.runnerLockActive)
        assertEquals(520.0, itmTrade.grossPnlUsd, 1e-6)
        assertEquals(1.30, itmTrade.commissionsUsd, 1e-6)
        assertEquals(518.70, itmTrade.netPnlUsd, 1e-6)
    }

    @Test
    fun `M1 resets ONH and ONL across multi-session extended-hours streams`() = runTest {
        val d1 = LocalDate.of(2026, 6, 15)
        val d2 = LocalDate.of(2026, 6, 16)
        val d3 = LocalDate.of(2026, 6, 17)

        suspend fun runSession3Probe(tagPriceOnSession3: Double): ShortDteBacktestSummary {
            val spy = mutableListOf<PersistedBacktestCandle>()
            val qqq = mutableListOf<PersistedBacktestCandle>()
            val vix = mutableListOf<PersistedBacktestCandle>()
            val vxn = mutableListOf<PersistedBacktestCandle>()
            val tick = mutableListOf<PersistedBacktestCandle>()

            // Session 1: extreme premarket high=650.0 / low=510.0
            spy.add(PersistedBacktestCandle(ShortDteTradingCalendar.toEpochSeconds(d1, LocalTime.of(8, 0)), 580.0, 650.0, 510.0, 580.0, 50_000L))
            spy.addAll(buildWarmupBars(d1, 570.0, rangeHalf = 0.5))
            // Session 2: normal premarket 579.0..582.0
            spy.add(PersistedBacktestCandle(ShortDteTradingCalendar.toEpochSeconds(d2, LocalTime.of(8, 0)), 580.0, 582.0, 579.0, 580.5, 50_000L))
            spy.addAll(buildWarmupBars(d2, 572.0, rangeHalf = 0.5))
            // Session 3: normal premarket 579.0..582.0 + RTH probe bar rejecting tagPriceOnSession3
            val d3Open = ShortDteTradingCalendar.toEpochSeconds(d3, ShortDteTradingCalendar.RTH_OPEN)
            spy.add(PersistedBacktestCandle(ShortDteTradingCalendar.toEpochSeconds(d3, LocalTime.of(8, 0)), 580.0, 582.0, 579.0, 580.5, 50_000L))
            spy.add(PersistedBacktestCandle(d3Open + 0 * 300L, 574.0, 574.5, 573.5, 574.0, 500_000L))
            spy.add(PersistedBacktestCandle(d3Open + 1 * 300L, 576.0, 576.5, 575.5, 576.0, 500_000L))
            spy.add(PersistedBacktestCandle(d3Open + 2 * 300L, 575.0, 575.5, 574.5, 575.0, 500_000L))
            // Slot 3: setup bar above tagPrice for lower-high rejection
            spy.add(PersistedBacktestCandle(d3Open + 3 * 300L, tagPriceOnSession3 - 0.5, tagPriceOnSession3 + 0.1, tagPriceOnSession3 - 0.8, tagPriceOnSession3 - 0.1, 100L))
            // Slot 4: lower-high bearish candle tagging tagPriceOnSession3 and closing below it
            spy.add(PersistedBacktestCandle(d3Open + 4 * 300L, tagPriceOnSession3 - 0.1, tagPriceOnSession3, tagPriceOnSession3 - 1.2, tagPriceOnSession3 - 1.0, 100L))

            qqq.addAll(buildWarmupBars(d1, 500.0, rangeHalf = 0.5))
            qqq.addAll(buildWarmupBars(d2, 500.0, rangeHalf = 0.5))
            qqq.add(PersistedBacktestCandle(d3Open + 0 * 300L, 500.0, 500.2, 499.8, 500.0, 100_000L))
            qqq.add(PersistedBacktestCandle(d3Open + 1 * 300L, 500.0, 500.2, 499.8, 500.0, 100_000L))
            qqq.add(PersistedBacktestCandle(d3Open + 2 * 300L, 500.0, 500.2, 499.8, 500.0, 100_000L))
            qqq.add(PersistedBacktestCandle(d3Open + 3 * 300L, 498.0, 498.2, 497.8, 498.0, 100_000L))
            qqq.add(PersistedBacktestCandle(d3Open + 4 * 300L, 497.5, 497.7, 497.3, 497.5, 100_000L))

            for (date in listOf(d1, d2)) {
                vix.addAll(buildWarmupBars(date, 20.0, rangeHalf = 0.1, vol = 0L))
                vxn.addAll(buildWarmupBars(date, 23.0, rangeHalf = 0.1, vol = 0L))
                tick.addAll(buildWarmupBars(date, 0.0, rangeHalf = 50.0, vol = 0L))
            }
            for (slot in 0..4) {
                val ep = d3Open + slot * 300L
                val v = 20.0 + slot * 0.3
                vix.add(PersistedBacktestCandle(ep, v, v + 0.1, v - 0.1, v, 0L))
                vxn.add(PersistedBacktestCandle(ep, v + 3.0, v + 3.1, v + 2.9, v + 3.0, 0L))
                tick.add(PersistedBacktestCandle(ep, -100.0, 0.0, -200.0, -100.0, 0L))
            }

            val dataset = ShortDteBacktestDataset(
                barsBySymbol = mapOf("SPY" to spy, "QQQ" to qqq),
                vixBars = vix,
                vxnBars = vxn,
                tickBars = tick,
                originLabel = "TEST_M1",
                sessionDatesIso = listOf(d1.toString(), d2.toString(), d3.toString()),
                evaluationStartDateIso = d3.toString(),
                evaluationEndDateIso = d3.toString(),
                fetchedAtEpochMs = 1_780_000_000_000L
            )
            val config = InstitutionalShortDteConfig(
                accountEquity = 50_000.0,
                primarySymbols = listOf("SPY"),
                layer1 = Layer1Config(blockPositiveGexEntries = false, minVixEntry = 10.0, maxVixEntry = 40.0),
                layer2 = Layer2Config(rollingAnchorLookbackSessions = 5, putSetupAMinRvol = 0.0),
                layer3 = Layer3Config(
                    defaultDteTier = DteTierName.TIER_1_2_DTE,
                    minOptionOpenInterest = 100,
                    maxOptionSpreadDollars = 0.50,
                    maxOptionSpreadPctOfMid = 0.50
                ),
                risk = RiskLimitsConfig(
                    sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
                    maxBaseTradeDollars = 1_500.0,
                    historicalIntrabarBsReprice = false
                )
            )
            return runner.runBacktest(
                dataset = dataset,
                request = ShortDteBacktestRunRequest(
                    config = config,
                    profileName = "M1 Probe",
                    window = ShortDteBacktestWindow.SESSIONS_20,
                    chainMode = ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY,
                    compareVsConfig9 = false
                ),
                chainPort = ShortDteBacktestChainPort(ShortDteBacktestChainMode.CAUSAL_SYNTHETIC_ONLY)
            )
        }

        val extremeProbe = runSession3Probe(tagPriceOnSession3 = 650.0)
        assertEquals(0, extremeProbe.tradeCount, "Session 3 ONH must NOT retain Session 1's 650.0 extreme")

        val freshProbe = runSession3Probe(tagPriceOnSession3 = 582.0)
        assertEquals(1, freshProbe.tradeCount, "Session 3 ONH must reflect Session 3's fresh 582.0 high")
        assertEquals(TradeDirection.PUT, freshProbe.trades.single().direction)
    }

    @Test
    fun `M2 marks overnight multi-DTE debit spread near BS value instead of phantom cash-only drawdown`() = runTest {
        val dWarm = LocalDate.of(2026, 6, 9)
        val d1 = LocalDate.of(2026, 6, 10)
        val d2 = LocalDate.of(2026, 6, 11)
        val expDate = LocalDate.of(2026, 6, 12)
        val expIso = expDate.toString()

        val longOcc = "SPY   260612P00581000"
        val shortOcc = "SPY   260612P00576000"

        val spyWarm = buildWarmupBars(dWarm, 580.0, rangeHalf = 2.0)
        val qqqWarm = buildWarmupBars(dWarm, 500.0, rangeHalf = 2.0)
        val vixWarm = buildWarmupBars(dWarm, 20.0, rangeHalf = 0.1, vol = 0L)
        val vxnWarm = buildWarmupBars(dWarm, 23.0, rangeHalf = 0.1, vol = 0L)
        val tickWarm = buildWarmupBars(dWarm, -100.0, rangeHalf = 50.0, vol = 0L)

        val d1Open = ShortDteTradingCalendar.toEpochSeconds(d1, ShortDteTradingCalendar.RTH_OPEN)
        val d2Open = ShortDteTradingCalendar.toEpochSeconds(d2, ShortDteTradingCalendar.RTH_OPEN)
        val d1Spy = listOf(
            PersistedBacktestCandle(d1Open + 0 * 300L, 579.0, 579.5, 578.5, 579.0, 200_000L),
            PersistedBacktestCandle(d1Open + 1 * 300L, 581.0, 581.5, 580.5, 581.0, 200_000L),
            PersistedBacktestCandle(d1Open + 2 * 300L, 580.0, 580.3, 579.7, 580.0, 200_000L),
            // Bullish setup bar
            PersistedBacktestCandle(d1Open + 3 * 300L, 579.7, 580.2, 579.6, 580.1, 100_000L),
            // Bearish engulfing tagging VWAP -> enters 581/576 debit spread
            PersistedBacktestCandle(d1Open + 4 * 300L, 580.2, 580.3, 579.4, 579.6, 100_000L),
            // Flat close at 579.6 (same spot as entry!) through Day 1 EOD
            PersistedBacktestCandle(d1Open + 5 * 300L, 579.6, 579.7, 579.5, 579.6, 100_000L)
        )
        val d2Spy = listOf(
            PersistedBacktestCandle(d2Open + 0 * 300L, 579.6, 579.8, 579.4, 579.6, 100_000L),
            PersistedBacktestCandle(d2Open + 1 * 300L, 579.6, 579.8, 579.4, 579.6, 100_000L)
        )
        val d1Qqq = d1Spy.mapIndexed { i, b ->
            val q = if (i <= 2) 500.0 else 498.0
            PersistedBacktestCandle(b.epochSeconds, q, q + 0.2, q - 0.2, q, 100_000L)
        }
        val d2Qqq = d2Spy.map { PersistedBacktestCandle(it.epochSeconds, 498.0, 498.2, 497.8, 498.0, 100_000L) }
        val d1Vix = d1Spy.mapIndexed { i, b ->
            val v = if (i <= 2) 20.0 else 21.0 + i * 0.1
            PersistedBacktestCandle(b.epochSeconds, v, v + 0.1, v - 0.1, v, 0L)
        }
        val d2Vix = d2Spy.map { PersistedBacktestCandle(it.epochSeconds, 21.0, 21.1, 20.9, 21.0, 0L) }
        val d1Vxn = d1Vix.map { it.copy(open = it.open + 3.0, high = it.high + 3.0, low = it.low + 3.0, close = it.close + 3.0) }
        val d2Vxn = d2Vix.map { it.copy(open = it.open + 3.0, high = it.high + 3.0, low = it.low + 3.0, close = it.close + 3.0) }
        val d1Tick = d1Spy.map { PersistedBacktestCandle(it.epochSeconds, -100.0, 0.0, -200.0, -100.0, 0L) }
        val d2Tick = d2Spy.map { PersistedBacktestCandle(it.epochSeconds, -100.0, 0.0, -200.0, -100.0, 0L) }

        val dataset = ShortDteBacktestDataset(
            barsBySymbol = mapOf("SPY" to (spyWarm + d1Spy + d2Spy), "QQQ" to (qqqWarm + d1Qqq + d2Qqq)),
            vixBars = vixWarm + d1Vix + d2Vix,
            vxnBars = vxnWarm + d1Vxn + d2Vxn,
            tickBars = tickWarm + d1Tick + d2Tick,
            originLabel = "TEST_M2",
            sessionDatesIso = listOf(dWarm.toString(), d1.toString(), d2.toString()),
            evaluationStartDateIso = d1.toString(),
            evaluationEndDateIso = d2.toString(),
            fetchedAtEpochMs = 1_780_000_000_000L
        )

        val d1EntryEpoch = d1Open + 5 * 300L
        val port = ShortDteBacktestChainPort(
            chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
            shardLoader = { sym, d ->
                if (sym == "SPY" && d == d1.toString()) {
                    // Provide exact BS-consistent quote for the 581/576 debit spread on Day 1 entry (~$2.50 debit)
                    val synth = CausalSyntheticChainGenerator().generateChain(
                        symbol = "SPY",
                        executionSymbol = "SPY",
                        asOfEpochSeconds = d1EntryEpoch,
                        spot = 579.6,
                        vixClose = 21.4
                    )
                    val longC = synth.contracts.first { !it.isCall && it.expirationDate == expDate && abs(it.strike - 581.0) < 0.01 }
                    val shortC = synth.contracts.first { !it.isCall && it.expirationDate == expDate && abs(it.strike - 576.0) < 0.01 }
                    PersistedHistoricalChainSessionShard(
                        symbol = "SPY",
                        sessionDateIso = d1.toString(),
                        snapshots = listOf(
                            PersistedHistoricalChainSnapshot(
                                asOfEpochSeconds = d1EntryEpoch,
                                spotPrice = 579.6,
                                contracts = listOf(
                                    testContract(longOcc, expIso, false, 581.0, longC.mid, longC.mid, -0.60),
                                    testContract(shortOcc, expIso, false, 576.0, shortC.mid, shortC.mid, -0.30)
                                )
                            )
                        )
                    )
                } else {
                    null
                }
            }
        )

        val config = InstitutionalShortDteConfig(
            accountEquity = 50_000.0,
            primarySymbols = listOf("SPY"),
            layer1 = Layer1Config(blockPositiveGexEntries = false, minVixEntry = 10.0, maxVixEntry = 40.0),
            layer2 = Layer2Config(rollingAnchorLookbackSessions = 5, putSetupAMinRvol = 0.0),
            layer3 = Layer3Config(
                defaultDteTier = DteTierName.TIER_1_2_DTE,
                alwaysUseDebitSpread = true,
                minOptionOpenInterest = 100,
                maxOptionSpreadDollars = 0.50,
                maxOptionSpreadPctOfMid = 0.50,
                spreadWidthMinDollars = 5.0,
                spreadWidthMaxDollars = 5.0
            ),
            risk = RiskLimitsConfig(
                sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
                maxBaseTradeDollars = 1_000.0,
                historicalIntrabarBsReprice = false
            )
        )

        val summary = runner.runBacktest(
            dataset = dataset,
            request = ShortDteBacktestRunRequest(
                config = config,
                profileName = "M2 Test",
                window = ShortDteBacktestWindow.SESSIONS_20,
                chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
                compareVsConfig9 = false,
                initialEquityOverride = 50_000.0
            ),
            chainPort = port
        )

        assertEquals(1, summary.tradeCount)
        assertEquals(OptionStructure.DEBIT_SPREAD, summary.trades.single().structure)
        assertEquals(d1.toString(), summary.trades.single().entryDateIso)
        assertEquals(d2.toString(), summary.trades.single().exitDateIso)

        val day1Point = summary.equityCurve.first { it.sessionDateIso == d1.toString() }
        assertTrue(
            day1Point.drawdownPct < 0.25,
            "Day 1 EOD MTM drawdown must be < 0.25% (not cash-only >= 2.0%), got ${day1Point.drawdownPct}%"
        )
        assertEquals(
            summary.endingEquityUsd - summary.startingEquityUsd,
            summary.trades.sumOf { it.netPnlUsd },
            1e-6
        )
    }
}
