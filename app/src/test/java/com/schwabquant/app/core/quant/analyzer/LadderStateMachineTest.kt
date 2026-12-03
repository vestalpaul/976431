package com.schwabquant.app.core.quant.analyzer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class LadderStateMachineTest {

    private val machine = LadderStateMachine()

    @Test
    fun bottomLadderActivatesAfterTwoClosesOffPullbackLowAndClearsAfterTwoFull4of4Closes() {
        val bars = mutableListOf<LadderBarInput>()

        // Bars 0..49: oscillating neutral-bullish range (RSI ~55.7 in [50, 60], < 1% above 50SMA) peaking at 124.5
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c, volume = 1_000_000L))
        }

        // Bars 50..59: 10-day selloff down to pullbackLow = 95.0 (RSI drops <= 30)
        val selloffCloses = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloffCloses.forEachIndexed { offset, c ->
            bars.add(bar(50 + offset, c, volume = 1_500_000L))
        }

        // At bar 59 (making new low 95.0): Bottom Ladder inactive, reminderAlert suppressed
        val atLow = machine.analyze(bars)
        assertEquals(ActiveLadderType.NONE, atLow.activeLadder)
        assertNull(atLow.bottomLadder)
        assertEquals(SellingAbatementState.MAKING_NEW_LOWS, atLow.selloffGuard?.sellingState)
        assertNull(atLow.reminderAlert)

        // Bar 60: 1 close off low (96.0 > 95.0) -> still inactive, reminderAlert still null
        bars.add(bar(60, 96.0, volume = 1_200_000L))
        val oneCloseOff = machine.analyze(bars)
        assertEquals(ActiveLadderType.NONE, oneCloseOff.activeLadder)
        assertNull(oneCloseOff.bottomLadder)
        assertEquals(SellingAbatementState.ONE_CLOSE_NO_NEW_LOW, oneCloseOff.selloffGuard?.sellingState)
        assertNull(oneCloseOff.reminderAlert)

        // Bar 61: 2nd consecutive close strictly above pullbackLow -> Bottom Ladder activates!
        bars.add(bar(61, 97.5, volume = 1_200_000L))
        val activated = machine.analyze(bars)
        assertEquals(ActiveLadderType.BOTTOM, activated.activeLadder)
        val bottom = activated.bottomLadder
        assertNotNull(bottom)
        assertTrue(bottom!!.isActive)
        assertEquals(61, bottom.startBarIndex)
        assertEquals(95.0, bottom.pullbackLow, 1e-6)
        assertEquals(95.0, bottom.wrongIfPrice, 1e-6)
        assertEquals(bars[59].isoDate, bottom.pullbackLowDate)
        assertEquals(124.5, bottom.priorPeak, 1e-6)
        assertEquals(0, bottom.completedHoldCloses)
        assertEquals(4, bottom.steps.size)
        assertEquals(ReminderAlertSeverity.ACTIONABLE_BULLISH, activated.reminderAlert?.severity)
        assertTrue(activated.reminderAlert?.title?.startsWith("Selling has abated — Bottom Ladder") == true)

        // Rally cleanly through all 4 steps and verify 2-close 4/4 exit rule
        var firstFourOfFourOut: LadderAnalysisOutput? = null
        var clearedOut: LadderAnalysisOutput? = null
        var nextClose = 99.5
        for (idx in 62..85) {
            bars.add(bar(idx, nextClose, volume = 1_300_000L))
            nextClose += 2.0
            val out = machine.analyze(bars)
            if (firstFourOfFourOut == null) {
                if (out.bottomLadder?.stepsCompleted == 4) {
                    firstFourOfFourOut = out
                }
            } else {
                clearedOut = out
                break
            }
        }

        assertNotNull(firstFourOfFourOut, "Expected Bottom Ladder to reach 4/4 during rally")
        assertEquals(ActiveLadderType.BOTTOM, firstFourOfFourOut!!.activeLadder)
        assertEquals(4, firstFourOfFourOut.bottomLadder?.stepsCompleted)
        assertEquals(1, firstFourOfFourOut.bottomLadder?.completedHoldCloses)

        assertNotNull(clearedOut)
        assertEquals(ActiveLadderType.NONE, clearedOut!!.activeLadder)
        assertNull(clearedOut.bottomLadder)
    }

    @Test
    fun bottomLadderFlagsProvisionalIntradayConflictWithoutClearingOnIntradayBar() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c))
        }
        val selloff = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloff.forEachIndexed { offset, c -> bars.add(bar(50 + offset, c)) }
        bars.add(bar(60, 96.0))
        bars.add(bar(61, 97.5))

        // Rally until settled bar sits above 20 SMA (Step 3 met = true)
        var step3MetIndex = -1
        for (idx in 62..75) {
            bars.add(bar(idx, 99.5 + (idx - 62) * 2.0))
            val out = machine.analyze(bars)
            val s3 = out.bottomLadder?.steps?.firstOrNull { it.stepNumber == 3 }
            if (s3?.met == true) {
                step3MetIndex = idx
                break
            }
        }
        assertTrue(step3MetIndex > 61)

        // Append provisional intraday bar dipping back below 20 SMA (but > pullbackLow 95.0)
        val settledSma20 = machine.analyze(bars).latestIndicators!!.sma20!!
        bars.add(
            LadderBarInput(
                isoDate = dateForIndex(step3MetIndex + 1),
                open = settledSma20 + 0.5,
                high = settledSma20 + 0.5,
                low = 96.0,
                close = settledSma20 - 1.5,
                volume = 900_000L,
                isProvisionalIntraday = true
            )
        )

        val provisionalOut = machine.analyze(bars)
        assertEquals(ActiveLadderType.BOTTOM, provisionalOut.activeLadder)
        val s3 = provisionalOut.bottomLadder!!.steps.first { it.stepNumber == 3 }
        assertFalse(s3.met)
        assertTrue(s3.intradayConflict)
    }

    @Test
    fun selloffGuardPersistsTenSessionsAfterRecoveryAndDetectsFallingFast() {
        val bars = mutableListOf<LadderBarInput>()

        // Bars 0..49: gentle oscillating uptrend with small ~1% weekly variance
        for (i in 0 until 50) {
            val wobble = if (i % 2 == 0) 0.4 else -0.4
            bars.add(bar(i, 100.0 + 0.2 * i + wobble))
        }

        // Bars 50..54: sharp 5-day crash (-3.5% per day) -> Falling fast + making new lows
        var p = bars.last().close
        for (i in 50..54) {
            p *= 0.965
            bars.add(bar(i, p))
        }

        val crashOut = machine.analyze(bars)
        val crashGuard = crashOut.selloffGuard
        assertNotNull(crashGuard)
        assertTrue(crashGuard!!.isActive)
        assertTrue(crashGuard.fallingFast)
        assertEquals("Falling fast", crashGuard.fallingFastLabel)
        assertEquals(SellingAbatementState.MAKING_NEW_LOWS, crashGuard.sellingState)
        assertTrue(crashGuard.sessionsRsiAtOrBelow30 >= 1)

        // Bar 55: small bounce off low while 5d move is still <= -2x usual weekly move -> "Fell fast"
        bars.add(bar(55, p * 1.008))
        val bounceOut = machine.analyze(bars)
        assertTrue(bounceOut.selloffGuard!!.isActive)
        assertTrue(bounceOut.selloffGuard!!.fallingFast)
        assertEquals("Fell fast", bounceOut.selloffGuard!!.fallingFastLabel)
        assertEquals(SellingAbatementState.ONE_CLOSE_NO_NEW_LOW, bounceOut.selloffGuard!!.sellingState)

        // Recover strongly above 20 SMA with RSI > 40 and track 10 consecutive clean sessions
        var cleanSessions = 0
        var activeAtNine = false
        var clearedAtTen = false
        var recPrice = bars.last().close * 1.12
        for (i in 56..90) {
            recPrice *= 1.003
            bars.add(bar(i, recPrice))
            val out = machine.analyze(bars)
            val row = out.latestIndicators!!
            val guard = out.selloffGuard!!
            val isCleanRecoveryBar = (row.rsi14 ?: 0.0) > 40.0 &&
                row.sma20 != null &&
                row.close > row.sma20 &&
                !guard.fallingFast &&
                (row.sma50 == null || row.close > 0.90 * row.sma50)

            if (isCleanRecoveryBar) {
                cleanSessions += 1
                if (cleanSessions == 9) {
                    activeAtNine = guard.isActive
                } else if (cleanSessions == 10) {
                    clearedAtTen = !guard.isActive
                    break
                }
            } else {
                cleanSessions = 0
            }
        }

        assertTrue(activeAtNine, "Selloff guard must remain active through 9 recovery sessions")
        assertTrue(clearedAtTen, "Selloff guard must clear on the 10th consecutive recovery session")
    }

    @Test
    fun topLadderBlowOffAndMutualExclusivityRecencyTieBreaker() {
        val bars = mutableListOf<LadderBarInput>()

        // Bars 0..49: flat base around 100.0
        for (i in 0 until 50) {
            bars.add(bar(i, 100.0 + 0.05 * i))
        }

        // Bars 50..65: explosive blow-off (+4% per session -> RSI >= 80, > 35% above 50 SMA)
        var price = bars.last().close
        for (i in 50..65) {
            price *= 1.04
            bars.add(bar(i, price))
        }

        // Bar 66: crack below prior day low and 10 SMA -> Top Ladder activates (startBarIndex = 66)
        val priorLow = bars[65].low
        bars.add(bar(66, priorLow * 0.92))
        val topOut = machine.analyze(bars)
        assertEquals(ActiveLadderType.TOP, topOut.activeLadder)
        assertNotNull(topOut.topLadder)
        assertTrue(topOut.topLadder!!.isActive)
        assertTrue(topOut.topLadder!!.isBlowOff)
        assertEquals(66, topOut.topLadder!!.startBarIndex)
        assertTrue(topOut.topLadder!!.stepsCompleted >= 1)
        assertTrue(topOut.reminderAlert?.title?.startsWith("Run cracking — Top Ladder") == true)

        // Bars 67..77: sharp drop below 50 SMA and RSI <= 40 while Top Ladder remains within 40 bars
        var downPrice = bars.last().close
        for (i in 67..77) {
            downPrice *= 0.93
            bars.add(bar(i, downPrice))
        }

        // Bars 78..79: 2 consecutive closes strictly above bar 77 low while still below 50 SMA
        // Bottom Ladder activates at startBarIndex = 79 > topStartBarIndex = 66 -> Bottom wins!
        bars.add(bar(78, downPrice * 1.02))
        bars.add(bar(79, downPrice * 1.04))

        val tieBreakOut = machine.analyze(bars)
        assertEquals(ActiveLadderType.BOTTOM, tieBreakOut.activeLadder)
        assertNotNull(tieBreakOut.bottomLadder)
        assertNull(tieBreakOut.topLadder)
        assertEquals(79, tieBreakOut.bottomLadder!!.startBarIndex)
    }

    @Test
    fun extendedRunTiersAndClearRule() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = 100.0 + if (i % 2 == 0) 0.6 else -0.6
            bars.add(bar(i, c))
        }

        var sawExtended = false
        var sawExtendedSilentAlert = false
        var sawMeaningfullyStretched = false
        var sawSignificantlyExtended = false
        var sawCautionAlert = false

        var p = bars.last().close
        for (i in 50..75) {
            p *= 1.022
            bars.add(bar(i, p))
            val out = machine.analyze(bars)
            val ext = out.extendedRun
            if (ext != null && ext.isActive) {
                when (ext.tier) {
                    ExtendedTier.EXTENDED -> {
                        sawExtended = true
                        if (out.activeLadder == ActiveLadderType.NONE && out.reminderAlert == null) {
                            sawExtendedSilentAlert = true
                        }
                    }
                    ExtendedTier.MEANINGFULLY_STRETCHED -> {
                        sawMeaningfullyStretched = true
                        if (out.reminderAlert?.severity == ReminderAlertSeverity.ACTIONABLE_CAUTION) {
                            sawCautionAlert = true
                        }
                    }
                    ExtendedTier.SIGNIFICANTLY_EXTENDED -> {
                        sawSignificantlyExtended = true
                        if (out.reminderAlert?.severity == ReminderAlertSeverity.ACTIONABLE_CAUTION) {
                            sawCautionAlert = true
                        }
                    }
                }
            }
        }

        assertTrue(sawExtended)
        assertTrue(sawExtendedSilentAlert)
        assertTrue(sawMeaningfullyStretched)
        assertTrue(sawSignificantlyExtended)
        assertTrue(sawCautionAlert)

        // Break below 95% of 20-day high & below 10 SMA with RSI < 70 -> ExtendedRun clears
        val idxBase = bars.size
        bars.add(bar(idxBase, bars.last().close * 0.90))
        bars.add(bar(idxBase + 1, bars.last().close * 0.92))
        bars.add(bar(idxBase + 2, bars.last().close * 0.94))
        val clearedOut = machine.analyze(bars)
        assertNull(clearedOut.extendedRun)
    }

    @Test
    fun anchoredVwapTypicalPriceAndCatalystDayDetection() {
        val bars = mutableListOf<LadderBarInput>()

        // Bars 0..59: tight sideways band so usualDailyMove = 0.002 (0.2%) and volSma20 = 1,000,000
        for (i in 0 until 60) {
            val c = if (i % 2 == 0) 100.0 else 100.2
            bars.add(
                LadderBarInput(
                    isoDate = dateForIndex(i),
                    open = 100.0,
                    high = 100.5,
                    low = 99.5,
                    close = c,
                    volume = 1_000_000L
                )
            )
        }

        // Bar 60: Catalyst day (+9.78% >= 3 * 0.2%, volume 5M >= 3 * 1M)
        bars.add(
            LadderBarInput(
                isoDate = dateForIndex(60),
                open = 101.0,
                high = 112.0,
                low = 101.0,
                close = 110.0,
                volume = 5_000_000L
            )
        )
        // Bar 61: Follow-through bar
        bars.add(
            LadderBarInput(
                isoDate = dateForIndex(61),
                open = 110.0,
                high = 115.0,
                low = 109.0,
                close = 112.0,
                volume = 2_000_000L
            )
        )

        val out = machine.analyze(bars)
        val catalystVwap = out.anchoredVwaps.firstOrNull { it.anchorType == "Latest Catalyst Day" }
        assertNotNull(catalystVwap)
        assertEquals(bars[60].isoDate, catalystVwap!!.anchorDate)

        val tp60 = (112.0 + 101.0 + 110.0) / 3.0
        val tp61 = (115.0 + 109.0 + 112.0) / 3.0
        val expectedVwap = (tp60 * 5_000_000.0 + tp61 * 2_000_000.0) / 7_000_000.0
        val expectedDist = ((112.0 - expectedVwap) / expectedVwap) * 100.0

        assertEquals(expectedVwap, catalystVwap.vwapPrice, 1e-9)
        assertEquals(expectedDist, catalystVwap.distancePct, 1e-9)

        // Zero-volume bars skip Anchored VWAP cleanly without NaN/Infinity
        val zeroVolBars = bars.map { it.copy(volume = 0L) }
        val zeroVolOut = machine.analyze(zeroVolBars)
        assertTrue(zeroVolOut.anchoredVwaps.isEmpty())
    }

    @Test
    fun positionInvalidationMathAndZeroDivisionGuards() {
        val valid = machine.computePositionInvalidation(
            shares = 100.0,
            avgCost = 100.0,
            currentPrice = 110.0,
            pullbackLow = 92.0
        )
        assertNotNull(valid)
        assertEquals(10.0, valid!!.currentPnlPct, 1e-9)
        assertEquals(92.0, valid.pullbackLowPrice, 1e-9)
        assertEquals(-800.0, valid.lossAtPullbackLowDollars, 1e-9)
        assertEquals(-8.0, valid.lossAtPullbackLowPct, 1e-9)

        // Zero, negative, and non-finite guards
        assertNull(machine.computePositionInvalidation(0.0, 100.0, 110.0, 92.0))
        assertNull(machine.computePositionInvalidation(100.0, 0.0, 110.0, 92.0))
        assertNull(machine.computePositionInvalidation(100.0, 100.0, 0.0, 92.0))
        assertNull(machine.computePositionInvalidation(100.0, 100.0, 110.0, 0.0))
        assertNull(machine.computePositionInvalidation(-5.0, 100.0, 110.0, 92.0))
        assertNull(machine.computePositionInvalidation(Double.NaN, 100.0, 110.0, 92.0))
        assertNull(machine.computePositionInvalidation(100.0, Double.POSITIVE_INFINITY, 110.0, 92.0))
        assertNull(machine.computePositionInvalidation(100.0, 100.0, Double.NEGATIVE_INFINITY, 92.0))

        // Empty bars return finite defaults cleanly
        val emptyOut = machine.analyze(emptyList())
        assertEquals(ActiveLadderType.NONE, emptyOut.activeLadder)
        assertTrue(emptyOut.monthlyProfile.normalMonthPct.isFinite())
        assertTrue(emptyOut.monthlyProfile.worstMonthPct.isFinite())
    }

    @Test
    fun bottomLadderDoesNotSelfClearOnLowRsiActivationAndResetsOnNewLowOrFreshDip() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c))
        }
        val selloff = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloff.forEachIndexed { offset, c -> bars.add(bar(50 + offset, c)) }

        // Activate at bar 61 while RSI is still <= 40
        bars.add(bar(60, 95.8))
        bars.add(bar(61, 96.5))
        val activatedLowRsi = machine.analyze(bars)
        assertTrue((activatedLowRsi.latestIndicators?.rsi14 ?: 100.0) <= 40.0)
        assertEquals(ActiveLadderType.BOTTOM, activatedLowRsi.activeLadder)

        // New low at bar 62 clears Bottom Ladder; 2 closes above 94.0 reactivate it
        bars.add(bar(62, 94.0))
        val newLowOut = machine.analyze(bars)
        assertEquals(ActiveLadderType.NONE, newLowOut.activeLadder)
        assertNull(newLowOut.bottomLadder)

        bars.add(bar(63, 94.8))
        bars.add(bar(64, 95.6))
        val reactivatedOut = machine.analyze(bars)
        assertEquals(ActiveLadderType.BOTTOM, reactivatedOut.activeLadder)
        assertEquals(94.0, reactivatedOut.bottomLadder?.pullbackLow ?: 0.0, 1e-6)
        assertEquals(64, reactivatedOut.bottomLadder?.startBarIndex)
    }

    @Test
    fun patternBreaksDetectMacdZeroCrossAnd52WeekBreakout() {
        val bars = mutableListOf<LadderBarInput>()
        // 255 bars flat/gentle range around 100..105, then dip, then surge above 52W high & MACD > 0
        for (i in 0 until 230) {
            val c = 100.0 + (i % 6) * 0.5
            bars.add(bar(i, c))
        }
        for (i in 230 until 245) {
            bars.add(bar(i, 100.0 - (i - 229) * 0.6))
        }
        var p = bars.last().close
        for (i in 245 until 262) {
            p += 1.8
            bars.add(bar(i, p))
        }

        val out = machine.analyze(bars)
        val codes = out.patternBreaks.map { it.code }.toSet()
        assertTrue(codes.contains("NEW_ATH"), "Expected NEW_ATH in $codes")
        assertTrue(codes.contains("ABOVE_52W_HIGH"), "Expected ABOVE_52W_HIGH in $codes")
    }

    @Test
    fun provisionalIntradayBarDoesNotAdvanceBottomLadderActivationOrEmitBullishAlert() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c, volume = 1_000_000L))
        }
        val selloffCloses = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloffCloses.forEachIndexed { offset, c ->
            bars.add(bar(50 + offset, c, volume = 1_500_000L))
        }
        // Only 1 settled close strictly above pullbackLow (95.0) -> still 1 close off low, NOT active.
        bars.add(bar(60, 96.0, volume = 1_200_000L))

        val provisionalSecondClose = LadderBarInput(
            isoDate = dateForIndex(61),
            open = 96.5,
            high = 98.5,
            low = 96.2,
            close = 98.0,
            volume = 1_200_000L,
            isProvisionalIntraday = true
        )
        val provisionalOut = machine.analyze(bars + provisionalSecondClose)
        assertEquals(ActiveLadderType.NONE, provisionalOut.activeLadder)
        assertNull(provisionalOut.bottomLadder)
        assertEquals(SellingAbatementState.ONE_CLOSE_NO_NEW_LOW, provisionalOut.selloffGuard?.sellingState)
        assertNull(provisionalOut.reminderAlert)

        // Settling that same bar at the close must activate Bottom Ladder and emit bullish alert.
        val settledOut = machine.analyze(bars + provisionalSecondClose.copy(isProvisionalIntraday = false))
        assertEquals(ActiveLadderType.BOTTOM, settledOut.activeLadder)
        assertNotNull(settledOut.bottomLadder)
        assertEquals(ReminderAlertSeverity.ACTIONABLE_BULLISH, settledOut.reminderAlert?.severity)
    }

    @Test
    fun provisionalIntradayBarDoesNotWipeOrIncrementSettledCompletedHoldCloses() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c, volume = 1_000_000L))
        }
        val selloff = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloff.forEachIndexed { offset, c -> bars.add(bar(50 + offset, c, volume = 1_500_000L)) }
        bars.add(bar(60, 96.0, volume = 1_200_000L))
        bars.add(bar(61, 97.5, volume = 1_200_000L))

        var nextClose = 99.5
        var nextIdx = 62
        var settledAtFirst4of4: LadderAnalysisOutput? = null
        while (nextIdx <= 85) {
            bars.add(bar(nextIdx, nextClose, volume = 1_300_000L))
            val out = machine.analyze(bars)
            nextIdx += 1
            nextClose += 2.0
            if (out.bottomLadder?.stepsCompleted == 4) {
                settledAtFirst4of4 = out
                break
            }
        }
        assertNotNull(settledAtFirst4of4)
        assertEquals(1, settledAtFirst4of4!!.bottomLadder?.completedHoldCloses)

        // 1. Provisional 4/4 bar must NOT increment completedHoldCloses to 2 / clear the ladder.
        val provHoldBar = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = nextClose,
            high = nextClose + 1.0,
            low = nextClose - 0.5,
            close = nextClose + 0.5,
            volume = 900_000L,
            isProvisionalIntraday = true
        )
        val provHoldOut = machine.analyze(bars + provHoldBar)
        assertEquals(ActiveLadderType.BOTTOM, provHoldOut.activeLadder)
        assertEquals(1, provHoldOut.bottomLadder?.completedHoldCloses)
        assertEquals(4, provHoldOut.bottomLadder?.stepsCompleted)

        // 2. Provisional dip below Step 4 & Step 3 must flag conflict without wiping completedHoldCloses = 1.
        val settledSma20 = settledAtFirst4of4.latestIndicators!!.sma20!!
        val provDipBar = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = settledSma20 + 0.5,
            high = settledSma20 + 0.5,
            low = 96.0,
            close = settledSma20 - 1.5,
            volume = 900_000L,
            isProvisionalIntraday = true
        )
        val provDipOut = machine.analyze(bars + provDipBar)
        assertEquals(ActiveLadderType.BOTTOM, provDipOut.activeLadder)
        assertEquals(1, provDipOut.bottomLadder?.completedHoldCloses)
        assertTrue((provDipOut.bottomLadder?.stepsCompleted ?: 4) < 4)
        assertTrue(provDipOut.bottomLadder!!.steps.first { it.stepNumber == 3 }.intradayConflict)
    }

    @Test
    fun provisionalIntradayBarDoesNotClearSelloffGuardAtTenthSession() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val wobble = if (i % 2 == 0) 0.4 else -0.4
            bars.add(bar(i, 100.0 + 0.2 * i + wobble))
        }
        var p = bars.last().close
        for (i in 50..54) {
            p *= 0.965
            bars.add(bar(i, p))
        }

        var cleanSessions = 0
        var recPrice = bars.last().close * 1.12
        var nextIdx = 55
        while (nextIdx <= 90 && cleanSessions < 9) {
            recPrice *= 1.003
            bars.add(bar(nextIdx, recPrice))
            val out = machine.analyze(bars)
            val row = out.latestIndicators!!
            val guard = out.selloffGuard!!
            val isCleanRecoveryBar = (row.rsi14 ?: 0.0) > 40.0 &&
                row.sma20 != null &&
                row.close > row.sma20 &&
                !guard.fallingFast &&
                (row.sma50 == null || row.close > 0.90 * row.sma50)
            if (isCleanRecoveryBar) {
                cleanSessions += 1
            } else {
                cleanSessions = 0
            }
            nextIdx += 1
        }
        assertEquals(9, cleanSessions)
        assertTrue(machine.analyze(bars).selloffGuard!!.isActive)

        // 10th clean recovery bar as provisional RTH tick must NOT clear SelloffGuard.
        val tenthRecoveryClose = recPrice * 1.003
        val provisionalTenth = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = tenthRecoveryClose,
            high = tenthRecoveryClose * 1.005,
            low = tenthRecoveryClose * 0.995,
            close = tenthRecoveryClose,
            volume = 1_000_000L,
            isProvisionalIntraday = true
        )
        val provisionalOut = machine.analyze(bars + provisionalTenth)
        assertTrue(provisionalOut.selloffGuard!!.isActive)

        // Settling that 10th bar clears SelloffGuard.
        val settledOut = machine.analyze(bars + provisionalTenth.copy(isProvisionalIntraday = false))
        assertFalse(settledOut.selloffGuard!!.isActive)
    }

    @Test
    fun provisionalIntradayBarDoesNotIncrementResetOrClearExtendedRunState() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = 100.0 + if (i % 2 == 0) 0.6 else -0.6
            bars.add(bar(i, c))
        }

        var p = bars.last().close
        var nextIdx = 50
        var settledOut: LadderAnalysisOutput? = null
        while (nextIdx <= 75) {
            p *= 1.022
            bars.add(bar(nextIdx, p))
            val out = machine.analyze(bars)
            nextIdx += 1
            if ((out.extendedRun?.consecutiveRsi70Sessions ?: 0) >= 2) {
                settledOut = out
                break
            }
        }
        assertNotNull(settledOut?.extendedRun)
        val settledConsec = settledOut!!.extendedRun!!.consecutiveRsi70Sessions

        // 1. Provisional spike bar with RSI >= 70 must NOT increment consecutiveRsi70Sessions.
        val spikePrice = p * 1.03
        val provSpike = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = p,
            high = spikePrice * 1.01,
            low = p * 0.99,
            close = spikePrice,
            volume = 1_200_000L,
            isProvisionalIntraday = true
        )
        val provSpikeOut = machine.analyze(bars + provSpike)
        assertNotNull(provSpikeOut.extendedRun)
        assertEquals(settledConsec, provSpikeOut.extendedRun!!.consecutiveRsi70Sessions)

        // 2. Provisional crash bar below 95% 20D high & 10 SMA with RSI < 70 must NOT reset streak or clear ExtendedRun.
        val crashPrice = p * 0.85
        val provCrash = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = p,
            high = p,
            low = crashPrice,
            close = crashPrice,
            volume = 1_500_000L,
            isProvisionalIntraday = true
        )
        val provCrashOut = machine.analyze(bars + provCrash)
        assertNotNull(provCrashOut.extendedRun)
        assertTrue(provCrashOut.extendedRun!!.isActive)
        assertEquals(settledConsec, provCrashOut.extendedRun!!.consecutiveRsi70Sessions)

        // 3. Settling the crash bar clears ExtendedRun.
        val settledCrashOut = machine.analyze(bars + provCrash.copy(isProvisionalIntraday = false))
        assertNull(settledCrashOut.extendedRun)
    }

    @Test
    fun completedBottomLadderPersistsSwingLowAvwapAndStructuralInvalidationWhileIgnoringProvisionalBar() {
        val bars = mutableListOf<LadderBarInput>()
        for (i in 0 until 50) {
            val c = if (i == 49) 124.5 else 123.5 + if (i % 2 == 0) 0.5 else -0.5
            bars.add(bar(i, c, volume = 1_000_000L))
        }
        val selloff = listOf(120.0, 116.0, 112.0, 108.0, 104.0, 101.0, 98.5, 97.0, 96.0, 95.0)
        selloff.forEachIndexed { offset, c -> bars.add(bar(50 + offset, c, volume = 1_500_000L)) }
        bars.add(bar(60, 96.0, volume = 1_200_000L))
        bars.add(bar(61, 97.5, volume = 1_200_000L))

        var first4of4 = false
        var clearedOut: LadderAnalysisOutput? = null
        var nextClose = 99.5
        var nextIdx = 62
        while (nextIdx <= 85) {
            bars.add(bar(nextIdx, nextClose, volume = 1_300_000L))
            val out = machine.analyze(bars)
            nextIdx += 1
            nextClose += 2.0
            if (!first4of4) {
                if (out.bottomLadder?.stepsCompleted == 4) {
                    first4of4 = true
                }
            } else {
                clearedOut = out
                break
            }
        }

        assertNotNull(clearedOut)
        assertEquals(ActiveLadderType.NONE, clearedOut!!.activeLadder)
        assertNull(clearedOut.bottomLadder)
        assertNull(clearedOut.reminderAlert)

        val swingLowAvwap = clearedOut.anchoredVwaps.firstOrNull { it.anchorType == "Swing Low" }
        assertNotNull(swingLowAvwap, "Expected persistent Swing Low AVWAP after 4/4 Bottom Ladder graduation")
        assertEquals(bars[59].isoDate, swingLowAvwap!!.anchorDate)
        assertTrue(swingLowAvwap.vwapPrice.isFinite() && swingLowAvwap.vwapPrice > 0.0)
        assertEquals(95.0, clearedOut.structuralInvalidationLow ?: 0.0, 1e-6)
        assertEquals(bars[59].isoDate, clearedOut.structuralInvalidationDate)

        // Trailing provisional intraday bar plunging below 95 must not mutate settled swing anchors or invalidation low.
        val provisionalPlunge = LadderBarInput(
            isoDate = dateForIndex(nextIdx),
            open = nextClose,
            high = nextClose,
            low = 85.0,
            close = 86.0,
            volume = 2_000_000L,
            isProvisionalIntraday = true
        )
        val provisionalOut = machine.analyze(bars + provisionalPlunge)
        val provSwingLow = provisionalOut.anchoredVwaps.firstOrNull { it.anchorType == "Swing Low" }
        assertNotNull(provSwingLow)
        assertEquals(swingLowAvwap.anchorDate, provSwingLow!!.anchorDate)
        assertEquals(swingLowAvwap.vwapPrice, provSwingLow.vwapPrice, 1e-9)
        assertEquals(95.0, provisionalOut.structuralInvalidationLow ?: 0.0, 1e-6)
        assertEquals(bars[59].isoDate, provisionalOut.structuralInvalidationDate)
    }

    private fun bar(index: Int, close: Double, volume: Long = 1_000_000L): LadderBarInput {
        return LadderBarInput(
            isoDate = dateForIndex(index),
            open = close,
            high = close * 1.01,
            low = close * 0.99,
            close = close,
            volume = volume
        )
    }

    private fun dateForIndex(index: Int): String {
        return LocalDate.of(2025, 1, 1).plusDays(index.toLong()).toString()
    }
}
