package com.schwabquant.app.core.quant.analyzer

import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max

/**
 * Pure-JVM deterministic ladder state machine, guard engine, anchored VWAP calculator,
 * and position invalidation analyzer.
 */
@Singleton
class LadderStateMachine @Inject constructor() {

    fun analyze(bars: List<LadderBarInput>): LadderAnalysisOutput {
        val cleanBars = bars
            .filter {
                it.open.isFinite() &&
                    it.high.isFinite() &&
                    it.low.isFinite() &&
                    it.close.isFinite() &&
                    it.open > 0.0 &&
                    it.high > 0.0 &&
                    it.low > 0.0 &&
                    it.close > 0.0
            }
            .sortedBy { it.isoDate }

        val settledBars = cleanBars.filter { !it.isProvisionalIntraday }
        val provisionalBar = cleanBars.lastOrNull()?.takeIf { it.isProvisionalIntraday }
        val evalBars = if (provisionalBar != null) settledBars + provisionalBar else settledBars
        val settledCount = settledBars.size
        val n = evalBars.size
        val hasTrailingProvisional = provisionalBar != null && settledCount >= 1

        if (evalBars.isEmpty()) {
            return LadderAnalysisOutput(
                activeLadder = ActiveLadderType.NONE,
                bottomLadder = null,
                topLadder = null,
                selloffGuard = null,
                extendedRun = null,
                patternBreaks = emptyList(),
                anchoredVwaps = emptyList(),
                reminderAlert = null,
                monthlyProfile = MonthlyMoveProfile(
                    normalMonthPct = 0.0,
                    worstMonthPct = 0.0,
                    sixMonthReturnPct = null,
                    sixMonthStartDate = null
                ),
                rawRows = emptyList(),
                latestIndicators = null
            )
        }

        val closes = DoubleArray(n) { evalBars[it].close }
        val highs = DoubleArray(n) { evalBars[it].high }
        val lows = DoubleArray(n) { evalBars[it].low }
        val volumes = DoubleArray(n) { evalBars[it].volume.coerceAtLeast(0L).toDouble() }

        val ema8 = computeEmaSeries(closes, 8)
        val ema12 = computeEmaSeries(closes, 12)
        val ema26 = computeEmaSeries(closes, 26)
        val sma10 = computeSmaSeries(closes, 10)
        val sma20 = computeSmaSeries(closes, 20)
        val sma50 = computeSmaSeries(closes, 50)
        val sma200 = computeSmaSeries(closes, 200)
        val volSma20 = computeSmaSeries(volumes, 20)
        val rsi14 = computeWilderRsiSeries(closes, 14)

        val macdLine = arrayOfNulls<Double>(n)
        val macdSignal = arrayOfNulls<Double>(n)
        val macdHistogram = arrayOfNulls<Double>(n)
        computeMacdSeries(ema12, ema26, macdLine, macdSignal, macdHistogram)

        val rawRows = ArrayList<DailyRawIndicatorRow>(n)
        for (i in 0 until n) {
            val bar = evalBars[i]
            rawRows.add(
                DailyRawIndicatorRow(
                    isoDate = bar.isoDate,
                    open = bar.open,
                    high = bar.high,
                    low = bar.low,
                    close = bar.close,
                    volume = bar.volume.coerceAtLeast(0L),
                    ema8 = ema8[i],
                    sma10 = sma10[i],
                    sma20 = sma20[i],
                    sma50 = sma50[i],
                    sma200 = sma200[i],
                    rsi14 = rsi14[i],
                    macdLine = macdLine[i],
                    macdSignal = macdSignal[i],
                    macdHistogram = macdHistogram[i],
                    volSma20 = volSma20[i]
                )
            )
        }

        val return1d = ArrayList<Double>(settledCount)
        val return5d = ArrayList<Double>(settledCount)
        val return21d = ArrayList<Double>(settledCount)
        for (i in 0 until settledCount) {
            if (i >= 1 && closes[i - 1] > 0.0) {
                val r1 = (closes[i] - closes[i - 1]) / closes[i - 1]
                if (r1.isFinite()) return1d.add(r1)
            }
            if (i >= 5 && closes[i - 5] > 0.0) {
                val r5 = (closes[i] - closes[i - 5]) / closes[i - 5]
                if (r5.isFinite()) return5d.add(r5)
            }
            if (i >= 21 && closes[i - 21] > 0.0) {
                val r21 = (closes[i] - closes[i - 21]) / closes[i - 21]
                if (r21.isFinite()) return21d.add(r21)
            }
        }

        val usualDailyMove = median(return1d.map { abs(it) })
        val usualWeeklyMove = median(return5d.map { abs(it) })
        val usualWeeklyMovePct = safeFinite(usualWeeklyMove * 100.0, 0.0)
        val normalMonthPct = safeFinite(median(return21d.map { abs(it) * 100.0 }), 0.0)
        val worstMonthPct = safeFinite(return21d.minOfOrNull { it * 100.0 } ?: 0.0, 0.0)

        val (sixMonthReturnPct, sixMonthStartDate) = if (n > SIX_MONTH_TRADING_SESSIONS) {
            val refIdx = n - 1 - SIX_MONTH_TRADING_SESSIONS
            val base = closes[refIdx]
            val ret = if (base > 0.0) ((closes[n - 1] - base) / base) * 100.0 else Double.NaN
            if (ret.isFinite()) {
                ret to evalBars[refIdx].isoDate
            } else {
                null to null
            }
        } else {
            null to null
        }
        val monthlyProfile = MonthlyMoveProfile(
            normalMonthPct = normalMonthPct,
            worstMonthPct = worstMonthPct,
            sixMonthReturnPct = sixMonthReturnPct,
            sixMonthStartDate = sixMonthStartDate
        )

        // State variables evolved chronologically over settled daily closes only.
        var lastRsi50BarIndex = -1
        var lastCompletedBottomBarIndex = -1
        var lastCompletedPullbackLow: Double? = null
        var lastCompletedPullbackLowDate: String? = null
        var lastCompletedPullbackLowIndex = -1

        // Bottom ladder / pullback state.
        var trackingPullback = false
        var pullbackLow = Double.POSITIVE_INFINITY
        var pullbackLowDate = evalBars[0].isoDate
        var pullbackLowIndex = 0
        var priorPeak = closes[0]
        var priorPeakIndex = 0
        var priorSwingRallyHigh: Double? = null
        var closesAbovePullbackLow = 0

        var bottomActive = false
        var bottomStartBarIndex = -1
        var completedHoldCloses = 0
        var rsiRecoveredAbove40PostActivation = false
        var latestBottomSteps: List<LadderStepCheck> = emptyList()
        var latestBottomStepsCompleted = 0

        // Selloff guard state.
        var guardActive = false
        var guardClearStreak = 0
        var sessionsRsiAtOrBelow30 = 0
        var guardFallbackLow = Double.POSITIVE_INFINITY
        var guardFallbackClosesAboveLow = 0
        var latestSelloffGuard: SelloffGuardState? = null

        // Extended run state.
        var consecutiveRsi70 = 0
        var extendedActive = false
        var currentExtendedTier: ExtendedTier? = null
        var latestExtendedRun: ExtendedRunState? = null

        // Top ladder state.
        var topActive = false
        var topStartBarIndex = -1
        var topRunPeak = highs[0]
        var topRunPeakDate = evalBars[0].isoDate
        var topRunPeakIndex = 0
        var topIsBlowOff = false
        var latestTopSteps: List<LadderStepCheck> = emptyList()
        var latestTopStepsCompleted = 0

        for (i in 0 until settledCount) {
            val bar = settledBars[i]
            val close = closes[i]
            val currentRsi = rsi14[i]
            val currentSma10 = sma10[i]
            val currentSma20 = sma20[i]
            val currentSma50 = sma50[i]

            // --- 1. Bottom Ladder & Pullback Tracking ---
            var activatedBottomThisBar = false
            if (currentRsi != null && currentRsi <= 40.0) {
                if (bottomActive && rsiRecoveredAbove40PostActivation) {
                    // Fresh dip after RSI had already recovered > 40 post-activation -> reset ladder.
                    bottomActive = false
                    completedHoldCloses = 0
                    rsiRecoveredAbove40PostActivation = false
                    trackingPullback = false
                }
                if (!trackingPullback) {
                    val anchorStart = max(
                        if (lastRsi50BarIndex >= 0) lastRsi50BarIndex else 0,
                        if (lastCompletedBottomBarIndex >= 0) lastCompletedBottomBarIndex else 0
                    )
                    var minClose = closes[anchorStart]
                    var minIdx = anchorStart
                    for (j in anchorStart..i) {
                        if (closes[j] <= minClose) {
                            minClose = closes[j]
                            minIdx = j
                        }
                    }
                    val peakStart = max(0, anchorStart - 20)
                    var maxClose = closes[peakStart]
                    var maxIdx = peakStart
                    for (j in peakStart..minIdx) {
                        if (closes[j] >= maxClose) {
                            maxClose = closes[j]
                            maxIdx = j
                        }
                    }
                    trackingPullback = true
                    pullbackLow = minClose
                    pullbackLowDate = settledBars[minIdx].isoDate
                    pullbackLowIndex = minIdx
                    priorPeak = maxClose
                    priorPeakIndex = maxIdx
                    priorSwingRallyHigh = findPriorSwingRallyHigh(closes, priorPeakIndex, pullbackLowIndex)
                    closesAbovePullbackLow = 0
                    for (j in (minIdx + 1)..i) {
                        if (closes[j] > pullbackLow) {
                            closesAbovePullbackLow += 1
                        } else {
                            closesAbovePullbackLow = 0
                        }
                    }
                    if (closesAbovePullbackLow >= 2) {
                        bottomActive = true
                        bottomStartBarIndex = i
                        completedHoldCloses = 0
                        rsiRecoveredAbove40PostActivation = false
                        activatedBottomThisBar = true
                    }
                } else {
                    if (close <= pullbackLow) {
                        pullbackLow = close
                        pullbackLowDate = bar.isoDate
                        pullbackLowIndex = i
                        priorSwingRallyHigh = findPriorSwingRallyHigh(closes, priorPeakIndex, pullbackLowIndex)
                        closesAbovePullbackLow = 0
                        bottomActive = false
                        completedHoldCloses = 0
                        rsiRecoveredAbove40PostActivation = false
                    } else {
                        closesAbovePullbackLow += 1
                        if (!bottomActive && closesAbovePullbackLow >= 2) {
                            bottomActive = true
                            bottomStartBarIndex = i
                            completedHoldCloses = 0
                            rsiRecoveredAbove40PostActivation = false
                            activatedBottomThisBar = true
                        }
                    }
                }
            } else if (trackingPullback) {
                if (close <= pullbackLow) {
                    pullbackLow = close
                    pullbackLowDate = bar.isoDate
                    pullbackLowIndex = i
                    priorSwingRallyHigh = findPriorSwingRallyHigh(closes, priorPeakIndex, pullbackLowIndex)
                    closesAbovePullbackLow = 0
                    bottomActive = false
                    completedHoldCloses = 0
                    rsiRecoveredAbove40PostActivation = false
                } else {
                    closesAbovePullbackLow += 1
                    if (!bottomActive && closesAbovePullbackLow >= 2) {
                        bottomActive = true
                        bottomStartBarIndex = i
                        completedHoldCloses = 0
                        rsiRecoveredAbove40PostActivation = false
                        activatedBottomThisBar = true
                    }
                }
            }

            if (bottomActive) {
                val steps = evaluateBottomSteps(
                    idx = i,
                    closes = closes,
                    ema8 = ema8,
                    sma10 = sma10,
                    sma20 = sma20,
                    macdHistogram = macdHistogram,
                    pullbackLow = pullbackLow,
                    priorPeak = priorPeak,
                    priorSwingRallyHigh = priorSwingRallyHigh,
                    checkProvisionalConflict = false
                )
                latestBottomSteps = steps
                latestBottomStepsCompleted = steps.count { it.met }

                if (latestBottomStepsCompleted == 4) {
                    completedHoldCloses += 1
                    if (completedHoldCloses >= 2) {
                        lastCompletedPullbackLow = pullbackLow
                        lastCompletedPullbackLowDate = pullbackLowDate
                        lastCompletedPullbackLowIndex = pullbackLowIndex
                        bottomActive = false
                        trackingPullback = false
                        completedHoldCloses = 0
                        rsiRecoveredAbove40PostActivation = false
                        lastCompletedBottomBarIndex = i
                    }
                } else {
                    completedHoldCloses = 0
                }

                if (bottomActive && currentRsi != null && currentRsi > 40.0) {
                    rsiRecoveredAbove40PostActivation = true
                } else if (activatedBottomThisBar && currentRsi != null && currentRsi > 40.0) {
                    rsiRecoveredAbove40PostActivation = true
                }
            }

            if (currentRsi != null && currentRsi >= 50.0) {
                lastRsi50BarIndex = i
            }

            // --- 2. Selloff Guard ("Avoid Buying Too Early") ---
            if (currentRsi != null) {
                val fiveDayRet = if (i >= 5 && closes[i - 5] > 0.0) {
                    (close - closes[i - 5]) / closes[i - 5]
                } else {
                    null
                }
                val fiveDayMovePct = safeFinite((fiveDayRet ?: 0.0) * 100.0, 0.0)
                val fallingFast = fiveDayRet != null &&
                    fiveDayRet.isFinite() &&
                    usualWeeklyMove > 0.0 &&
                    fiveDayRet <= -2.0 * usualWeeklyMove

                val closeBelow90Pct50Dma = currentSma50 != null && close <= 0.90 * currentSma50
                val oversoldRecoveryActive = isOversoldRecoveryActive(rsi14, i)
                val momentumTurnActive = isMomentumTurnActive(rsi14, macdHistogram, i)
                val momentumTurnBelow20Dma = momentumTurnActive && currentSma20 != null && close < currentSma20

                val entryTrigger = (currentRsi <= 40.0) ||
                    closeBelow90Pct50Dma ||
                    oversoldRecoveryActive ||
                    momentumTurnActive ||
                    fallingFast

                val activeStressTrigger = (currentRsi <= 40.0) ||
                    closeBelow90Pct50Dma ||
                    fallingFast

                if (!guardActive && entryTrigger) {
                    guardActive = true
                    guardClearStreak = 0
                    sessionsRsiAtOrBelow30 = 0
                    guardFallbackLow = close
                    guardFallbackClosesAboveLow = 0
                } else if (guardActive) {
                    if (close <= guardFallbackLow) {
                        guardFallbackLow = close
                        guardFallbackClosesAboveLow = 0
                    } else {
                        guardFallbackClosesAboveLow += 1
                    }

                    if (activeStressTrigger) {
                        guardClearStreak = 0
                    } else if (currentRsi > 40.0 && currentSma20 != null && close > currentSma20) {
                        guardClearStreak += 1
                        if (guardClearStreak >= 10) {
                            guardActive = false
                            guardClearStreak = 0
                            sessionsRsiAtOrBelow30 = 0
                        }
                    } else {
                        guardClearStreak = 0
                    }
                }

                if (guardActive && currentRsi <= 30.0) {
                    sessionsRsiAtOrBelow30 += 1
                }

                val sellingState = when {
                    trackingPullback -> sellingStateFromCloses(closesAbovePullbackLow)
                    guardActive -> sellingStateFromCloses(guardFallbackClosesAboveLow)
                    else -> SellingAbatementState.ABATED_2_PLUS_CLOSES
                }

                val fallingFastLabel = if (fallingFast) {
                    if (sellingState == SellingAbatementState.MAKING_NEW_LOWS) {
                        "Falling fast"
                    } else {
                        "Fell fast"
                    }
                } else {
                    null
                }

                val intradayRangePct = safeFinite(((bar.high - bar.low) / close) * 100.0, 0.0)

                latestSelloffGuard = SelloffGuardState(
                    isActive = guardActive,
                    rsi14 = currentRsi,
                    sessionsRsiAtOrBelow30 = sessionsRsiAtOrBelow30,
                    sellingState = sellingState,
                    intradayRangePct = intradayRangePct,
                    fallingFast = fallingFast,
                    fallingFastLabel = fallingFastLabel,
                    fiveDayMovePct = fiveDayMovePct,
                    usualWeeklyMovePct = usualWeeklyMovePct,
                    oversoldRecoveryActive = oversoldRecoveryActive,
                    momentumTurnActive = momentumTurnActive,
                    momentumTurnBelow20Dma = momentumTurnBelow20Dma
                )
            }

            // --- 3. Extended Run ("Avoid Selling Too Early") ---
            if (currentRsi != null) {
                if (currentRsi >= 70.0) {
                    consecutiveRsi70 += 1
                } else {
                    consecutiveRsi70 = 0
                }

                val high20Start = max(0, i - 19)
                var high20 = highs[high20Start]
                for (j in high20Start..i) {
                    if (highs[j] > high20) high20 = highs[j]
                }

                val pctAbove50Dma = if (currentSma50 != null && currentSma50 > 0.0) {
                    safeFinite(((close - currentSma50) / currentSma50) * 100.0, 0.0)
                } else {
                    0.0
                }
                val pctOff20DayHigh = if (high20 > 0.0) {
                    safeFinite((((high20 - close) / high20) * 100.0).coerceAtLeast(0.0), 0.0)
                } else {
                    0.0
                }

                val computedTier = resolveExtendedTier(consecutiveRsi70, pctAbove50Dma)
                val runAlive = (currentRsi >= 70.0) ||
                    (currentSma10 != null && close >= 0.95 * high20 && close > currentSma10)
                val clearExtended = (currentRsi < 70.0) &&
                    (close <= 0.95 * high20 || (currentSma10 != null && close < currentSma10))

                if (!extendedActive) {
                    if (runAlive && computedTier != null) {
                        extendedActive = true
                        currentExtendedTier = computedTier
                    }
                } else {
                    if (clearExtended) {
                        extendedActive = false
                        currentExtendedTier = null
                    } else if (computedTier != null) {
                        currentExtendedTier = computedTier
                    }
                }

                latestExtendedRun = if (extendedActive && currentExtendedTier != null) {
                    ExtendedRunState(
                        isActive = true,
                        tier = currentExtendedTier,
                        rsi14 = currentRsi,
                        consecutiveRsi70Sessions = consecutiveRsi70,
                        pctAbove50Dma = pctAbove50Dma,
                        pctOff20DayHigh = pctOff20DayHigh
                    )
                } else {
                    null
                }
            }

            // --- 4. Top Ladder ("Top Ladder 0/4 to 4/4") ---
            val topLookbackStart = max(0, i - 39)
            var qualifiedTopRun = false
            var blowOffFound = false
            var localPeakHigh = highs[topLookbackStart]
            var localPeakIdx = topLookbackStart
            for (j in topLookbackStart..i) {
                if (highs[j] >= localPeakHigh) {
                    localPeakHigh = highs[j]
                    localPeakIdx = j
                }
                val r = rsi14[j]
                val s50 = sma50[j]
                val pct50 = if (s50 != null && s50 > 0.0) {
                    ((closes[j] - s50) / s50) * 100.0
                } else {
                    0.0
                }
                if ((r != null && r >= 70.0) || (pct50.isFinite() && pct50 >= 20.0)) {
                    qualifiedTopRun = true
                }
                if ((r != null && r >= 80.0) || (pct50.isFinite() && pct50 >= 35.0)) {
                    blowOffFound = true
                }
            }
            topRunPeak = localPeakHigh
            topRunPeakIndex = localPeakIdx
            topRunPeakDate = settledBars[localPeakIdx].isoDate
            topIsBlowOff = blowOffFound

            val topSteps = evaluateTopSteps(
                idx = i,
                closes = closes,
                lows = lows,
                sma10 = sma10,
                sma50 = sma50,
                macdHistogram = macdHistogram,
                checkProvisionalConflict = false
            )
            latestTopSteps = topSteps
            latestTopStepsCompleted = topSteps.count { it.met }

            if (qualifiedTopRun && latestTopStepsCompleted >= 1) {
                if (!topActive) {
                    topActive = true
                    topStartBarIndex = i
                }
            } else {
                topActive = false
                topStartBarIndex = -1
            }
        }

        // Snapshot strictly settled state before overlaying optional live provisional RTH readouts.
        val settledBottomSteps = latestBottomSteps
        val settledBottomStepsCompleted = latestBottomStepsCompleted
        val settledTopSteps = latestTopSteps
        val settledTopStepsCompleted = latestTopStepsCompleted
        val settledSelloffGuard = latestSelloffGuard
        val settledExtendedRun = latestExtendedRun

        var displayBottomSteps = settledBottomSteps
        var displayBottomStepsCompleted = settledBottomStepsCompleted
        var displayTopSteps = settledTopSteps
        var displayTopStepsCompleted = settledTopStepsCompleted
        var displaySelloffGuard = settledSelloffGuard
        var displayExtendedRun = settledExtendedRun

        if (hasTrailingProvisional) {
            val provIdx = n - 1
            if (bottomActive) {
                displayBottomSteps = evaluateBottomSteps(
                    idx = provIdx,
                    closes = closes,
                    ema8 = ema8,
                    sma10 = sma10,
                    sma20 = sma20,
                    macdHistogram = macdHistogram,
                    pullbackLow = pullbackLow,
                    priorPeak = priorPeak,
                    priorSwingRallyHigh = priorSwingRallyHigh,
                    checkProvisionalConflict = true
                )
                displayBottomStepsCompleted = displayBottomSteps.count { it.met }
            }
            if (topActive) {
                displayTopSteps = evaluateTopSteps(
                    idx = provIdx,
                    closes = closes,
                    lows = lows,
                    sma10 = sma10,
                    sma50 = sma50,
                    macdHistogram = macdHistogram,
                    checkProvisionalConflict = true
                )
                displayTopStepsCompleted = displayTopSteps.count { it.met }
            }
            if (settledSelloffGuard != null) {
                val provClose = closes[provIdx]
                val provBar = evalBars[provIdx]
                val provFiveDayRet = if (provIdx >= 5 && closes[provIdx - 5] > 0.0) {
                    (provClose - closes[provIdx - 5]) / closes[provIdx - 5]
                } else {
                    null
                }
                val provFiveDayMovePct = if (provFiveDayRet != null) {
                    safeFinite(provFiveDayRet * 100.0, settledSelloffGuard.fiveDayMovePct)
                } else {
                    settledSelloffGuard.fiveDayMovePct
                }
                val provIntradayRangePct = safeFinite(
                    ((provBar.high - provBar.low) / provClose) * 100.0,
                    settledSelloffGuard.intradayRangePct
                )
                displaySelloffGuard = settledSelloffGuard.copy(
                    rsi14 = rsi14[provIdx] ?: settledSelloffGuard.rsi14,
                    intradayRangePct = provIntradayRangePct,
                    fiveDayMovePct = provFiveDayMovePct
                )
            }
            if (settledExtendedRun != null) {
                val provClose = closes[provIdx]
                val provSma50 = sma50[provIdx]
                val high20Start = max(0, provIdx - 19)
                var high20 = highs[high20Start]
                for (j in high20Start..provIdx) {
                    if (highs[j] > high20) high20 = highs[j]
                }
                val provPctAbove50Dma = if (provSma50 != null && provSma50 > 0.0) {
                    safeFinite(((provClose - provSma50) / provSma50) * 100.0, settledExtendedRun.pctAbove50Dma)
                } else {
                    settledExtendedRun.pctAbove50Dma
                }
                val provPctOff20DayHigh = if (high20 > 0.0) {
                    safeFinite(
                        (((high20 - provClose) / high20) * 100.0).coerceAtLeast(0.0),
                        settledExtendedRun.pctOff20DayHigh
                    )
                } else {
                    settledExtendedRun.pctOff20DayHigh
                }
                displayExtendedRun = settledExtendedRun.copy(
                    rsi14 = rsi14[provIdx] ?: settledExtendedRun.rsi14,
                    pctAbove50Dma = provPctAbove50Dma,
                    pctOff20DayHigh = provPctOff20DayHigh
                )
            }
        }

        // --- 5. Mutual Exclusivity Resolution ---
        val activeLadder: ActiveLadderType
        val finalBottomLadder: BottomLadderState?
        val finalTopLadder: TopLadderState?

        when {
            bottomActive && topActive -> {
                if (topStartBarIndex > bottomStartBarIndex) {
                    activeLadder = ActiveLadderType.TOP
                    finalBottomLadder = null
                    finalTopLadder = TopLadderState(
                        isActive = true,
                        startBarIndex = topStartBarIndex,
                        runPeak = topRunPeak,
                        runPeakDate = topRunPeakDate,
                        isBlowOff = topIsBlowOff,
                        stepsCompleted = displayTopStepsCompleted,
                        steps = displayTopSteps
                    )
                } else {
                    activeLadder = ActiveLadderType.BOTTOM
                    finalTopLadder = null
                    finalBottomLadder = BottomLadderState(
                        isActive = true,
                        startBarIndex = bottomStartBarIndex,
                        pullbackLow = pullbackLow,
                        pullbackLowDate = pullbackLowDate,
                        priorPeak = priorPeak,
                        stepsCompleted = displayBottomStepsCompleted,
                        steps = displayBottomSteps,
                        wrongIfPrice = pullbackLow,
                        completedHoldCloses = completedHoldCloses
                    )
                }
            }
            bottomActive -> {
                activeLadder = ActiveLadderType.BOTTOM
                finalTopLadder = null
                finalBottomLadder = BottomLadderState(
                    isActive = true,
                    startBarIndex = bottomStartBarIndex,
                    pullbackLow = pullbackLow,
                    pullbackLowDate = pullbackLowDate,
                    priorPeak = priorPeak,
                    stepsCompleted = displayBottomStepsCompleted,
                    steps = displayBottomSteps,
                    wrongIfPrice = pullbackLow,
                    completedHoldCloses = completedHoldCloses
                )
            }
            topActive -> {
                activeLadder = ActiveLadderType.TOP
                finalBottomLadder = null
                finalTopLadder = TopLadderState(
                    isActive = true,
                    startBarIndex = topStartBarIndex,
                    runPeak = topRunPeak,
                    runPeakDate = topRunPeakDate,
                    isBlowOff = topIsBlowOff,
                    stepsCompleted = displayTopStepsCompleted,
                    steps = displayTopSteps
                )
            }
            else -> {
                activeLadder = ActiveLadderType.NONE
                finalBottomLadder = null
                finalTopLadder = null
            }
        }

        // --- 6. Pattern Breaks (last 5 settled sessions) ---
        val patternBreaks = detectPatternBreaks(
            bars = settledBars,
            closes = closes,
            highs = highs,
            lows = lows,
            macdLine = macdLine
        )

        // --- 7. Structural Swings & Anchored VWAPs (settled anchors/accumulation, live spot proximity) ---
        val settledAtr14 = computeSettledAtr14(settledBars)
        val (structuralSwingLowIdx, structuralSwingHighIdx) = detectStructuralSwings(
            settledBars = settledBars,
            closes = closes,
            highs = highs,
            lows = lows,
            rsi14 = rsi14,
            atr14 = settledAtr14,
            lastCompletedBottomBarIndex = lastCompletedBottomBarIndex,
            lastCompletedPullbackLowIndex = lastCompletedPullbackLowIndex
        )

        val anchoredVwaps = buildAnchoredVwaps(
            settledBars = settledBars,
            closes = closes,
            volSma20 = volSma20,
            usualDailyMove = usualDailyMove,
            activeLadder = activeLadder,
            pullbackLowIndex = pullbackLowIndex,
            runPeakIndex = topRunPeakIndex,
            structuralSwingLowIdx = structuralSwingLowIdx,
            structuralSwingHighIdx = structuralSwingHighIdx,
            liveSpotPrice = closes[n - 1]
        )

        val (structuralInvalidationLow, structuralInvalidationDate) = resolveStructuralInvalidation(
            settledBars = settledBars,
            finalBottomLadder = finalBottomLadder,
            lastCompletedBottomBarIndex = lastCompletedBottomBarIndex,
            lastCompletedPullbackLow = lastCompletedPullbackLow,
            lastCompletedPullbackLowDate = lastCompletedPullbackLowDate,
            structuralSwingLowIdx = structuralSwingLowIdx
        )

        // --- 8. Top Actionable Reminder Alert (strictly settled state) ---
        val reminderAlert = buildReminderAlert(
            activeLadder = activeLadder,
            bottomLadder = finalBottomLadder?.copy(
                stepsCompleted = settledBottomStepsCompleted,
                steps = settledBottomSteps
            ),
            topLadder = finalTopLadder?.copy(
                stepsCompleted = settledTopStepsCompleted,
                steps = settledTopSteps
            ),
            selloffGuard = settledSelloffGuard,
            extendedRun = settledExtendedRun
        )

        return LadderAnalysisOutput(
            activeLadder = activeLadder,
            bottomLadder = finalBottomLadder,
            topLadder = finalTopLadder,
            selloffGuard = displaySelloffGuard,
            extendedRun = displayExtendedRun,
            patternBreaks = patternBreaks,
            anchoredVwaps = anchoredVwaps,
            reminderAlert = reminderAlert,
            monthlyProfile = monthlyProfile,
            rawRows = rawRows,
            latestIndicators = rawRows.lastOrNull(),
            structuralInvalidationLow = structuralInvalidationLow,
            structuralInvalidationDate = structuralInvalidationDate
        )
    }

    /**
     * Computes position P&L and dollar/percentage risk at the pullback low invalidation price.
     * Returns `null` if any input is non-finite or non-positive.
     */
    fun computePositionInvalidation(
        shares: Double,
        avgCost: Double,
        currentPrice: Double,
        pullbackLow: Double
    ): PositionInvalidationMetrics? {
        if (!shares.isFinite() ||
            !avgCost.isFinite() ||
            !currentPrice.isFinite() ||
            !pullbackLow.isFinite() ||
            shares <= 0.0 ||
            avgCost <= 0.0 ||
            currentPrice <= 0.0 ||
            pullbackLow <= 0.0
        ) {
            return null
        }

        val currentPnlPct = ((currentPrice - avgCost) / avgCost) * 100.0
        val lossAtPullbackLowDollars = (pullbackLow - avgCost) * shares
        val lossAtPullbackLowPct = ((pullbackLow - avgCost) / avgCost) * 100.0

        if (!currentPnlPct.isFinite() ||
            !lossAtPullbackLowDollars.isFinite() ||
            !lossAtPullbackLowPct.isFinite()
        ) {
            return null
        }

        return PositionInvalidationMetrics(
            shares = shares,
            avgCost = avgCost,
            currentPnlPct = currentPnlPct,
            pullbackLowPrice = pullbackLow,
            lossAtPullbackLowDollars = lossAtPullbackLowDollars,
            lossAtPullbackLowPct = lossAtPullbackLowPct
        )
    }

    private fun evaluateBottomSteps(
        idx: Int,
        closes: DoubleArray,
        ema8: Array<Double?>,
        sma10: Array<Double?>,
        sma20: Array<Double?>,
        macdHistogram: Array<Double?>,
        pullbackLow: Double,
        priorPeak: Double,
        priorSwingRallyHigh: Double?,
        checkProvisionalConflict: Boolean
    ): List<LadderStepCheck> {
        val close = closes[idx]
        val halfwayTarget = if (priorPeak > pullbackLow) {
            pullbackLow + 0.50 * (priorPeak - pullbackLow)
        } else {
            pullbackLow
        }

        fun step1MetAt(j: Int): Boolean? {
            val e8 = ema8[j] ?: return null
            val s10 = sma10[j] ?: return null
            return closes[j] > e8 && closes[j] > s10
        }

        fun step2MetAt(j: Int): Boolean? {
            val mh = macdHistogram[j] ?: return null
            return mh > 0.0
        }

        fun step3MetAt(j: Int): Boolean? {
            val s20 = sma20[j] ?: return null
            return closes[j] > s20
        }

        fun step4MetAt(j: Int): Boolean {
            return closes[j] >= halfwayTarget ||
                (priorSwingRallyHigh != null && closes[j] > priorSwingRallyHigh)
        }

        val s1Now = step1MetAt(idx) ?: false
        val s1Prev = if (checkProvisionalConflict) step1MetAt(idx - 1) else null
        val s1Conflict = checkProvisionalConflict && s1Prev != null && step1MetAt(idx) != null && s1Now != s1Prev
        val s1Threshold = listOfNotNull(ema8[idx], sma10[idx]).maxOrNull()?.takeIf { it.isFinite() }

        val s2Now = step2MetAt(idx) ?: false
        val s2Prev = if (checkProvisionalConflict) step2MetAt(idx - 1) else null
        val s2Conflict = checkProvisionalConflict && s2Prev != null && step2MetAt(idx) != null && s2Now != s2Prev

        val s3Now = step3MetAt(idx) ?: false
        val s3Prev = if (checkProvisionalConflict) step3MetAt(idx - 1) else null
        val s3Conflict = checkProvisionalConflict && s3Prev != null && step3MetAt(idx) != null && s3Now != s3Prev
        val s3Threshold = sma20[idx]?.takeIf { it.isFinite() }

        val s4Now = step4MetAt(idx)
        val s4Prev = if (checkProvisionalConflict) step4MetAt(idx - 1) else null
        val s4Conflict = checkProvisionalConflict && s4Prev != null && s4Now != s4Prev
        val s4Threshold = if (priorSwingRallyHigh != null && priorSwingRallyHigh < halfwayTarget) {
            priorSwingRallyHigh
        } else {
            halfwayTarget
        }.takeIf { it.isFinite() }

        return listOf(
            LadderStepCheck(
                stepNumber = 1,
                label = "Close > 8 EMA & 10 SMA",
                met = s1Now,
                thresholdPrice = s1Threshold,
                intradayConflict = s1Conflict,
                detail = if (s1Threshold != null) {
                    "Close ${fmt(close)} vs fast MAs ${fmt(s1Threshold)}"
                } else {
                    "Fast MAs warming up"
                }
            ),
            LadderStepCheck(
                stepNumber = 2,
                label = "MACD Histogram > 0",
                met = s2Now,
                thresholdPrice = null,
                intradayConflict = s2Conflict,
                detail = macdHistogram[idx]?.let { "MACD Hist ${fmt(it)}" } ?: "MACD warming up"
            ),
            LadderStepCheck(
                stepNumber = 3,
                label = "Close > 20 SMA",
                met = s3Now,
                thresholdPrice = s3Threshold,
                intradayConflict = s3Conflict,
                detail = if (s3Threshold != null) {
                    "Close ${fmt(close)} vs 20 SMA ${fmt(s3Threshold)}"
                } else {
                    "20 SMA warming up"
                }
            ),
            LadderStepCheck(
                stepNumber = 4,
                label = "Halfway Back / Prior Swing High",
                met = s4Now,
                thresholdPrice = s4Threshold,
                intradayConflict = s4Conflict,
                detail = "Close ${fmt(close)} vs target ${fmt(s4Threshold ?: halfwayTarget)}"
            )
        )
    }

    private fun evaluateTopSteps(
        idx: Int,
        closes: DoubleArray,
        lows: DoubleArray,
        sma10: Array<Double?>,
        sma50: Array<Double?>,
        macdHistogram: Array<Double?>,
        checkProvisionalConflict: Boolean
    ): List<LadderStepCheck> {
        val close = closes[idx]

        fun step1MetAt(j: Int): Boolean? = if (j >= 1) closes[j] < lows[j - 1] else null
        fun step2MetAt(j: Int): Boolean? = sma10[j]?.let { closes[j] < it }
        fun step3MetAt(j: Int): Boolean? = macdHistogram[j]?.let { it < 0.0 }
        fun step4MetAt(j: Int): Boolean? = sma50[j]?.let { closes[j] < it }

        val s1Now = step1MetAt(idx) ?: false
        val s1Prev = if (checkProvisionalConflict) step1MetAt(idx - 1) else null
        val s1Conflict = checkProvisionalConflict && s1Prev != null && step1MetAt(idx) != null && s1Now != s1Prev
        val s1Threshold = if (idx >= 1) lows[idx - 1].takeIf { it.isFinite() } else null

        val s2Now = step2MetAt(idx) ?: false
        val s2Prev = if (checkProvisionalConflict) step2MetAt(idx - 1) else null
        val s2Conflict = checkProvisionalConflict && s2Prev != null && step2MetAt(idx) != null && s2Now != s2Prev
        val s2Threshold = sma10[idx]?.takeIf { it.isFinite() }

        val s3Now = step3MetAt(idx) ?: false
        val s3Prev = if (checkProvisionalConflict) step3MetAt(idx - 1) else null
        val s3Conflict = checkProvisionalConflict && s3Prev != null && step3MetAt(idx) != null && s3Now != s3Prev

        val s4Now = step4MetAt(idx) ?: false
        val s4Prev = if (checkProvisionalConflict) step4MetAt(idx - 1) else null
        val s4Conflict = checkProvisionalConflict && s4Prev != null && step4MetAt(idx) != null && s4Now != s4Prev
        val s4Threshold = sma50[idx]?.takeIf { it.isFinite() }

        return listOf(
            LadderStepCheck(
                stepNumber = 1,
                label = "Close < Prior Day Low",
                met = s1Now,
                thresholdPrice = s1Threshold,
                intradayConflict = s1Conflict,
                detail = if (s1Threshold != null) {
                    "Close ${fmt(close)} vs prior low ${fmt(s1Threshold)}"
                } else {
                    "Prior low unavailable"
                }
            ),
            LadderStepCheck(
                stepNumber = 2,
                label = "Close < 10 SMA",
                met = s2Now,
                thresholdPrice = s2Threshold,
                intradayConflict = s2Conflict,
                detail = if (s2Threshold != null) {
                    "Close ${fmt(close)} vs 10 SMA ${fmt(s2Threshold)}"
                } else {
                    "10 SMA warming up"
                }
            ),
            LadderStepCheck(
                stepNumber = 3,
                label = "MACD Histogram < 0",
                met = s3Now,
                thresholdPrice = null,
                intradayConflict = s3Conflict,
                detail = macdHistogram[idx]?.let { "MACD Hist ${fmt(it)}" } ?: "MACD warming up"
            ),
            LadderStepCheck(
                stepNumber = 4,
                label = "Close < 50 SMA",
                met = s4Now,
                thresholdPrice = s4Threshold,
                intradayConflict = s4Conflict,
                detail = if (s4Threshold != null) {
                    "Close ${fmt(close)} vs 50 SMA ${fmt(s4Threshold)}"
                } else {
                    "50 SMA warming up"
                }
            )
        )
    }

    private fun detectPatternBreaks(
        bars: List<LadderBarInput>,
        closes: DoubleArray,
        highs: DoubleArray,
        lows: DoubleArray,
        macdLine: Array<Double?>
    ): List<PatternBreakSignal> {
        val n = bars.size
        val startIdx = max(1, n - PATTERN_BREAK_LOOKBACK)
        val byCode = LinkedHashMap<String, PatternBreakSignal>()

        for (i in startIdx until n) {
            val date = bars[i].isoDate

            // NEW_ATH over available history up to i - 1 (requires at least 20 prior sessions).
            if (i >= 20) {
                var priorHighMax = highs[0]
                for (j in 1 until i) {
                    if (highs[j] > priorHighMax) priorHighMax = highs[j]
                }
                if (highs[i] > priorHighMax) {
                    byCode["NEW_ATH"] = PatternBreakSignal(
                        code = "NEW_ATH",
                        direction = "BULLISH",
                        date = date,
                        message = "New series high ${fmt(highs[i])} above prior high ${fmt(priorHighMax)}"
                    )
                }
            }

            // 52-week high / low breakouts (requires >= 252 prior trading sessions).
            if (i >= TRADING_DAYS_52W) {
                val wStart = i - TRADING_DAYS_52W
                var high52w = highs[wStart]
                var low52w = lows[wStart]
                for (j in (wStart + 1) until i) {
                    if (highs[j] > high52w) high52w = highs[j]
                    if (lows[j] < low52w) low52w = lows[j]
                }
                if (closes[i] > high52w) {
                    byCode["ABOVE_52W_HIGH"] = PatternBreakSignal(
                        code = "ABOVE_52W_HIGH",
                        direction = "BULLISH",
                        date = date,
                        message = "Close ${fmt(closes[i])} broke above 52W high ${fmt(high52w)}"
                    )
                }
                if (closes[i] < low52w) {
                    byCode["BELOW_52W_LOW"] = PatternBreakSignal(
                        code = "BELOW_52W_LOW",
                        direction = "BEARISH",
                        date = date,
                        message = "Close ${fmt(closes[i])} broke below 52W low ${fmt(low52w)}"
                    )
                }
            }

            val mNow = macdLine[i]
            val mPrev = macdLine[i - 1]
            if (mNow != null && mPrev != null) {
                if (mNow > 0.0 && mPrev <= 0.0) {
                    byCode["MACD_ZERO_CROSS_UP"] = PatternBreakSignal(
                        code = "MACD_ZERO_CROSS_UP",
                        direction = "BULLISH",
                        date = date,
                        message = "MACD line crossed above zero (${fmt(mNow)})"
                    )
                } else if (mNow < 0.0 && mPrev >= 0.0) {
                    byCode["MACD_ZERO_CROSS_DOWN"] = PatternBreakSignal(
                        code = "MACD_ZERO_CROSS_DOWN",
                        direction = "BEARISH",
                        date = date,
                        message = "MACD line crossed below zero (${fmt(mNow)})"
                    )
                }
            }
        }

        return byCode.values.toList()
    }

    private fun computeSettledAtr14(settledBars: List<LadderBarInput>): Double {
        val n = settledBars.size
        if (n == 0) return 0.0
        val trueRanges = DoubleArray(n)
        trueRanges[0] = (settledBars[0].high - settledBars[0].low).coerceAtLeast(0.0)
        for (i in 1 until n) {
            val hl = settledBars[i].high - settledBars[i].low
            val hc = abs(settledBars[i].high - settledBars[i - 1].close)
            val lc = abs(settledBars[i].low - settledBars[i - 1].close)
            val tr = maxOf(hl, hc, lc)
            trueRanges[i] = if (tr.isFinite() && tr > 0.0) tr else 0.0
        }
        if (n < 15) {
            var sum = 0.0
            for (tr in trueRanges) sum += tr
            val mean = sum / n.toDouble()
            return if (mean.isFinite() && mean > 0.0) mean else 0.0
        }
        var seed = 0.0
        for (i in 1..14) seed += trueRanges[i]
        var atr = seed / 14.0
        for (i in 15 until n) {
            atr = (atr * 13.0 + trueRanges[i]) / 14.0
        }
        return if (atr.isFinite() && atr > 0.0) atr else 0.0
    }

    private fun detectStructuralSwings(
        settledBars: List<LadderBarInput>,
        closes: DoubleArray,
        highs: DoubleArray,
        lows: DoubleArray,
        rsi14: Array<Double?>,
        atr14: Double,
        lastCompletedBottomBarIndex: Int,
        lastCompletedPullbackLowIndex: Int
    ): Pair<Int?, Int?> {
        val settledCount = settledBars.size
        if (settledCount < 10) return null to null

        val lookback = minOf(settledCount, STRUCTURAL_SWING_LOOKBACK)
        val startIdx = settledCount - lookback
        val latestClose = closes[settledCount - 1]
        if (!latestClose.isFinite() || latestClose <= 0.0) return null to null

        var minLowIdx = startIdx
        var minLow = lows[startIdx]
        for (j in (startIdx + 1) until settledCount) {
            if (lows[j] <= minLow) {
                minLow = lows[j]
                minLowIdx = j
            }
        }

        val reboundDollars = latestClose - minLow
        val reboundPct = if (minLow > 0.0) reboundDollars / minLow else 0.0
        val lowRsiDipped = (max(0, minLowIdx - 3)..minOf(settledCount - 1, minLowIdx + 3)).any { idx ->
            val r = rsi14[idx]
            r != null && r <= 45.0
        }
        val meaningfulRebound = (atr14 > 0.0 && reboundDollars >= 2.0 * atr14) || reboundPct >= 0.03

        var swingLowIdx: Int? = if (
            minLowIdx < settledCount - 1 &&
            reboundDollars.isFinite() &&
            reboundDollars > 0.0 &&
            (lowRsiDipped || meaningfulRebound)
        ) {
            minLowIdx
        } else {
            null
        }

        if (swingLowIdx == null &&
            lastCompletedBottomBarIndex >= 0 &&
            (settledCount - 1 - lastCompletedBottomBarIndex) <= STRUCTURAL_INVALIDATION_RECENCY_SESSIONS &&
            lastCompletedPullbackLowIndex in settledBars.indices &&
            latestClose > lows[lastCompletedPullbackLowIndex]
        ) {
            swingLowIdx = lastCompletedPullbackLowIndex
        }

        var maxHighIdx = startIdx
        var maxHigh = highs[startIdx]
        for (j in (startIdx + 1) until settledCount) {
            if (highs[j] >= maxHigh) {
                maxHigh = highs[j]
                maxHighIdx = j
            }
        }

        val pullbackDollars = maxHigh - latestClose
        val pullbackPct = if (maxHigh > 0.0) pullbackDollars / maxHigh else 0.0
        val highRsiElevated = (max(0, maxHighIdx - 3)..minOf(settledCount - 1, maxHighIdx + 3)).any { idx ->
            val r = rsi14[idx]
            r != null && r >= 65.0
        }
        val meaningfulPullback = (atr14 > 0.0 && pullbackDollars >= 2.0 * atr14) || pullbackPct >= 0.03

        val swingHighIdx: Int? = if (
            maxHighIdx < settledCount - 1 &&
            maxHighIdx != swingLowIdx &&
            pullbackDollars.isFinite() &&
            pullbackDollars > 0.0 &&
            (highRsiElevated || meaningfulPullback)
        ) {
            maxHighIdx
        } else {
            null
        }

        return swingLowIdx to swingHighIdx
    }

    private fun resolveStructuralInvalidation(
        settledBars: List<LadderBarInput>,
        finalBottomLadder: BottomLadderState?,
        lastCompletedBottomBarIndex: Int,
        lastCompletedPullbackLow: Double?,
        lastCompletedPullbackLowDate: String?,
        structuralSwingLowIdx: Int?
    ): Pair<Double?, String?> {
        if (finalBottomLadder != null && finalBottomLadder.isActive) {
            return finalBottomLadder.wrongIfPrice.takeIf { it.isFinite() && it > 0.0 } to
                finalBottomLadder.pullbackLowDate
        }
        val settledCount = settledBars.size
        if (settledCount > 0 &&
            lastCompletedBottomBarIndex >= 0 &&
            (settledCount - 1 - lastCompletedBottomBarIndex) <= STRUCTURAL_INVALIDATION_RECENCY_SESSIONS &&
            lastCompletedPullbackLow != null &&
            lastCompletedPullbackLow.isFinite() &&
            lastCompletedPullbackLow > 0.0
        ) {
            return lastCompletedPullbackLow to lastCompletedPullbackLowDate
        }
        if (structuralSwingLowIdx != null &&
            structuralSwingLowIdx in settledBars.indices &&
            (settledCount - 1 - structuralSwingLowIdx) <= STRUCTURAL_INVALIDATION_RECENCY_SESSIONS
        ) {
            val bar = settledBars[structuralSwingLowIdx]
            return bar.low.takeIf { it.isFinite() && it > 0.0 } to bar.isoDate
        }
        return null to null
    }

    private fun buildAnchoredVwaps(
        settledBars: List<LadderBarInput>,
        closes: DoubleArray,
        volSma20: Array<Double?>,
        usualDailyMove: Double,
        activeLadder: ActiveLadderType,
        pullbackLowIndex: Int,
        runPeakIndex: Int,
        structuralSwingLowIdx: Int?,
        structuralSwingHighIdx: Int?,
        liveSpotPrice: Double
    ): List<AnchoredVwapPoint> {
        val result = ArrayList<AnchoredVwapPoint>(3)
        val usedAnchorDates = HashSet<String>()

        fun addAnchor(anchorIdx: Int?, anchorType: String) {
            if (anchorIdx == null || anchorIdx !in settledBars.indices) return
            val date = settledBars[anchorIdx].isoDate
            if (date in usedAnchorDates) return
            val point = computeAnchoredVwap(settledBars, anchorIdx, anchorType, liveSpotPrice) ?: return
            usedAnchorDates.add(date)
            result.add(point)
        }

        if (activeLadder == ActiveLadderType.BOTTOM) {
            addAnchor(pullbackLowIndex, "Pullback Low")
        } else {
            addAnchor(structuralSwingLowIdx, "Swing Low")
        }

        if (activeLadder == ActiveLadderType.TOP) {
            addAnchor(runPeakIndex, "Run Peak")
        } else {
            addAnchor(structuralSwingHighIdx, "Swing High")
        }

        if (usualDailyMove > 0.0) {
            val n = settledBars.size
            val searchStart = max(1, n - CATALYST_LOOKBACK_SESSIONS)
            var catalystIdx: Int? = null
            for (i in (n - 1) downTo searchStart) {
                val prevClose = closes[i - 1]
                if (prevClose <= 0.0) continue
                val upMove = (closes[i] - prevClose) / prevClose
                val vSma = volSma20[i]
                val vol = settledBars[i].volume.coerceAtLeast(0L).toDouble()
                if (upMove.isFinite() &&
                    upMove >= 3.0 * usualDailyMove &&
                    vSma != null &&
                    vSma > 0.0 &&
                    vol >= 3.0 * vSma
                ) {
                    catalystIdx = i
                    break
                }
            }
            addAnchor(catalystIdx, "Latest Catalyst Day")
        }

        return result
    }

    private fun computeAnchoredVwap(
        bars: List<LadderBarInput>,
        anchorIndex: Int,
        anchorType: String,
        liveSpotPrice: Double
    ): AnchoredVwapPoint? {
        if (anchorIndex !in bars.indices) return null
        var sumPv = 0.0
        var sumVol = 0.0
        for (i in anchorIndex until bars.size) {
            val bar = bars[i]
            val vol = bar.volume.coerceAtLeast(0L).toDouble()
            if (vol <= 0.0) continue
            val typical = (bar.high + bar.low + bar.close) / 3.0
            if (!typical.isFinite()) continue
            sumPv += typical * vol
            sumVol += vol
        }
        if (!sumVol.isFinite() || sumVol <= 0.0 || !sumPv.isFinite()) return null
        val vwap = sumPv / sumVol
        if (!vwap.isFinite() || vwap <= 0.0) return null
        val spot = if (liveSpotPrice.isFinite() && liveSpotPrice > 0.0) liveSpotPrice else bars.last().close
        val distancePct = ((spot - vwap) / vwap) * 100.0
        if (!distancePct.isFinite()) return null

        return AnchoredVwapPoint(
            anchorType = anchorType,
            anchorDate = bars[anchorIndex].isoDate,
            vwapPrice = vwap,
            distancePct = distancePct
        )
    }

    private fun buildReminderAlert(
        activeLadder: ActiveLadderType,
        bottomLadder: BottomLadderState?,
        topLadder: TopLadderState?,
        selloffGuard: SelloffGuardState?,
        extendedRun: ExtendedRunState?
    ): ReminderAlert? {
        if (selloffGuard != null &&
            selloffGuard.isActive &&
            selloffGuard.sellingState != SellingAbatementState.ABATED_2_PLUS_CLOSES
        ) {
            return null
        }

        if (activeLadder == ActiveLadderType.BOTTOM && bottomLadder != null) {
            return ReminderAlert(
                title = "Selling has abated — Bottom Ladder ${bottomLadder.stepsCompleted}/4",
                summary = "Pullback low ${fmt(bottomLadder.pullbackLow)} (${bottomLadder.pullbackLowDate}) holding; invalidation below ${fmt(bottomLadder.wrongIfPrice)}.",
                severity = ReminderAlertSeverity.ACTIONABLE_BULLISH
            )
        }

        if (activeLadder == ActiveLadderType.TOP && topLadder != null) {
            val severity = if (topLadder.stepsCompleted >= 2 || topLadder.isBlowOff) {
                ReminderAlertSeverity.ACTIONABLE_BEARISH
            } else {
                ReminderAlertSeverity.ACTIONABLE_CAUTION
            }
            return ReminderAlert(
                title = "Run cracking — Top Ladder ${topLadder.stepsCompleted}/4",
                summary = "Off run peak ${fmt(topLadder.runPeak)} (${topLadder.runPeakDate}); ${topLadder.stepsCompleted} of 4 crack checks triggered.",
                severity = severity
            )
        }

        if (extendedRun != null && extendedRun.isActive) {
            return when (extendedRun.tier) {
                ExtendedTier.SIGNIFICANTLY_EXTENDED -> ReminderAlert(
                    title = "Significantly extended run — avoid chasing",
                    summary = "RSI ${fmt(extendedRun.rsi14)} (${extendedRun.consecutiveRsi70Sessions}d >=70) and ${fmt(extendedRun.pctAbove50Dma)}% above 50 DMA.",
                    severity = ReminderAlertSeverity.ACTIONABLE_CAUTION
                )
                ExtendedTier.MEANINGFULLY_STRETCHED -> ReminderAlert(
                    title = "Meaningfully stretched run — trail stops",
                    summary = "RSI ${fmt(extendedRun.rsi14)} (${extendedRun.consecutiveRsi70Sessions}d >=70) and ${fmt(extendedRun.pctAbove50Dma)}% above 50 DMA.",
                    severity = ReminderAlertSeverity.ACTIONABLE_CAUTION
                )
                ExtendedTier.EXTENDED -> null
            }
        }

        return null
    }

    private fun isOversoldRecoveryActive(rsi14: Array<Double?>, idx: Int): Boolean {
        val current = rsi14[idx] ?: return false
        if (current <= 30.0) return false
        val start = max(0, idx - 10)
        for (j in start until idx) {
            val r = rsi14[j]
            if (r != null && r <= 30.0) return true
        }
        return false
    }

    private fun isMomentumTurnActive(
        rsi14: Array<Double?>,
        macdHistogram: Array<Double?>,
        idx: Int
    ): Boolean {
        val currentHist = macdHistogram[idx] ?: return false
        if (currentHist <= 0.0) return false
        val windowStart = max(1, idx - 15)
        for (k in idx downTo windowStart) {
            val hNow = macdHistogram[k] ?: continue
            val hPrev = macdHistogram[k - 1] ?: continue
            if (hNow > 0.0 && hPrev <= 0.0) {
                val rsiStart = max(0, idx - 15)
                for (rIdx in rsiStart..k) {
                    val r = rsi14[rIdx]
                    if (r != null && r <= 30.0) return true
                }
            }
        }
        return false
    }

    private fun resolveExtendedTier(consecutiveRsi70: Int, pctAbove50Dma: Double): ExtendedTier? {
        return when {
            consecutiveRsi70 >= 10 || pctAbove50Dma >= 35.0 -> ExtendedTier.SIGNIFICANTLY_EXTENDED
            consecutiveRsi70 in 5..9 || pctAbove50Dma >= 20.0 -> ExtendedTier.MEANINGFULLY_STRETCHED
            consecutiveRsi70 in 1..4 || pctAbove50Dma >= 10.0 -> ExtendedTier.EXTENDED
            else -> null
        }
    }

    private fun sellingStateFromCloses(closesAboveLow: Int): SellingAbatementState {
        return when {
            closesAboveLow <= 0 -> SellingAbatementState.MAKING_NEW_LOWS
            closesAboveLow == 1 -> SellingAbatementState.ONE_CLOSE_NO_NEW_LOW
            else -> SellingAbatementState.ABATED_2_PLUS_CLOSES
        }
    }

    private fun findPriorSwingRallyHigh(
        closes: DoubleArray,
        priorPeakIndex: Int,
        pullbackLowIndex: Int
    ): Double? {
        if (pullbackLowIndex - priorPeakIndex < 3) return null
        var bestHigh: Double? = null
        for (k in (priorPeakIndex + 1) until pullbackLowIndex) {
            if (closes[k] >= closes[k - 1] && closes[k] > closes[k + 1]) {
                if (bestHigh == null || closes[k] > bestHigh) {
                    bestHigh = closes[k]
                }
            }
        }
        return bestHigh
    }

    private fun computeSmaSeries(values: DoubleArray, period: Int): Array<Double?> {
        val out = arrayOfNulls<Double>(values.size)
        if (period <= 0 || values.size < period) return out
        var sum = 0.0
        for (i in values.indices) {
            sum += values[i]
            if (i >= period) {
                sum -= values[i - period]
            }
            if (i >= period - 1) {
                val avg = sum / period.toDouble()
                out[i] = avg.takeIf { it.isFinite() }
            }
        }
        return out
    }

    private fun computeEmaSeries(values: DoubleArray, period: Int): Array<Double?> {
        val out = arrayOfNulls<Double>(values.size)
        if (period <= 0 || values.size < period) return out
        var seedSum = 0.0
        for (i in 0 until period) {
            seedSum += values[i]
        }
        var prev = seedSum / period.toDouble()
        out[period - 1] = prev.takeIf { it.isFinite() }
        val k = 2.0 / (period + 1).toDouble()
        for (i in period until values.size) {
            val ema = values[i] * k + prev * (1.0 - k)
            out[i] = ema.takeIf { it.isFinite() }
            prev = ema
        }
        return out
    }

    private fun computeWilderRsiSeries(closes: DoubleArray, period: Int): Array<Double?> {
        val out = arrayOfNulls<Double>(closes.size)
        if (period <= 0 || closes.size <= period) return out

        var gainSum = 0.0
        var lossSum = 0.0
        for (i in 1..period) {
            val delta = closes[i] - closes[i - 1]
            if (delta >= 0.0) gainSum += delta else lossSum += -delta
        }

        var avgGain = gainSum / period.toDouble()
        var avgLoss = lossSum / period.toDouble()
        out[period] = rsiFromAverages(avgGain, avgLoss)

        for (i in (period + 1) until closes.size) {
            val delta = closes[i] - closes[i - 1]
            val gain = if (delta > 0.0) delta else 0.0
            val loss = if (delta < 0.0) -delta else 0.0
            avgGain = (avgGain * (period - 1).toDouble() + gain) / period.toDouble()
            avgLoss = (avgLoss * (period - 1).toDouble() + loss) / period.toDouble()
            out[i] = rsiFromAverages(avgGain, avgLoss)
        }
        return out
    }

    private fun rsiFromAverages(avgGain: Double, avgLoss: Double): Double {
        if (!avgGain.isFinite() || !avgLoss.isFinite()) return 50.0
        if (avgGain <= EPSILON && avgLoss <= EPSILON) return 50.0
        if (avgLoss <= EPSILON) return 100.0
        val rs = avgGain / avgLoss
        val rsi = 100.0 - 100.0 / (1.0 + rs)
        return if (rsi.isFinite()) rsi.coerceIn(0.0, 100.0) else 50.0
    }

    private fun computeMacdSeries(
        ema12: Array<Double?>,
        ema26: Array<Double?>,
        macdLineOut: Array<Double?>,
        macdSignalOut: Array<Double?>,
        macdHistOut: Array<Double?>
    ) {
        val n = ema12.size
        var firstMacdIdx = -1
        for (i in 0 until n) {
            val e12 = ema12[i]
            val e26 = ema26[i]
            if (e12 != null && e26 != null) {
                val line = e12 - e26
                if (line.isFinite()) {
                    macdLineOut[i] = line
                    if (firstMacdIdx < 0) firstMacdIdx = i
                }
            }
        }
        if (firstMacdIdx < 0 || n - firstMacdIdx < MACD_SIGNAL_PERIOD) return

        val seedEnd = firstMacdIdx + MACD_SIGNAL_PERIOD - 1
        var seedSum = 0.0
        for (i in firstMacdIdx..seedEnd) {
            seedSum += macdLineOut[i] ?: return
        }
        var prevSig = seedSum / MACD_SIGNAL_PERIOD.toDouble()
        if (prevSig.isFinite()) {
            macdSignalOut[seedEnd] = prevSig
            val line = macdLineOut[seedEnd]
            if (line != null) {
                val hist = line - prevSig
                if (hist.isFinite()) macdHistOut[seedEnd] = hist
            }
        }

        val k = 2.0 / (MACD_SIGNAL_PERIOD + 1).toDouble()
        for (i in (seedEnd + 1) until n) {
            val line = macdLineOut[i] ?: continue
            val sig = line * k + prevSig * (1.0 - k)
            if (sig.isFinite()) {
                macdSignalOut[i] = sig
                val hist = line - sig
                if (hist.isFinite()) macdHistOut[i] = hist
                prevSig = sig
            }
        }
    }

    private fun median(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.filter { it.isFinite() }.sorted()
        if (sorted.isEmpty()) return 0.0
        val m = sorted.size
        val raw = if (m % 2 == 1) {
            sorted[m / 2]
        } else {
            (sorted[m / 2 - 1] + sorted[m / 2]) / 2.0
        }
        return safeFinite(raw, 0.0)
    }

    private fun safeFinite(value: Double, fallback: Double): Double {
        return if (value.isFinite()) value else fallback
    }

    private fun fmt(value: Double): String {
        return if (value.isFinite()) String.format(Locale.US, "%.2f", value) else "0.00"
    }

    companion object {
        private const val EPSILON = 1e-12
        private const val MACD_SIGNAL_PERIOD = 9
        private const val PATTERN_BREAK_LOOKBACK = 5
        private const val TRADING_DAYS_52W = 252
        private const val SIX_MONTH_TRADING_SESSIONS = 126
        private const val CATALYST_LOOKBACK_SESSIONS = 63
        private const val STRUCTURAL_SWING_LOOKBACK = 120
        private const val STRUCTURAL_INVALIDATION_RECENCY_SESSIONS = 60
    }
}
