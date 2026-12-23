package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.domain.model.OrderDraft
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max

data class ShortDteCycleInput(
    val config: InstitutionalShortDteConfig,
    val symbol: String,
    val asOfEpochSeconds: Long,
    val accountEquity: Double,
    val candles5m: List<ChartCandle>,
    val pairedCandles5m: List<ChartCandle> = emptyList(),
    val vixCandles5m: List<ChartCandle> = emptyList(),
    val tickValues: List<Double> = emptyList(),
    val tickCandles5m: List<ChartCandle> = emptyList(),
    val optionChain: ParsedOptionChain,
    val openPosition: OpenShortDtePosition? = null,
    val currentPositionMarkMid: Double? = null,
    val currentPositionBid: Double? = null,
    val priorSessionAtmIvs: List<Double> = emptyList(),
    val ivRankComparisonValueOverride: Double? = null,
    val availableOptionBuyingPowerUsd: Double? = null,
    val latest1mBarHigh: Double? = null,
    val latest1mBarLow: Double? = null,
    val antiChaseElapsedSeconds: Double? = null,
    val isClosed5mBar: Boolean = true,
    val fallbackIv: Double = 0.25
)

data class ShortDteCycleEvaluation(
    val symbol: String,
    val asOfEpochSeconds: Long,
    val calendarGate: CalendarGateState,
    val gexState: GexRegimeState,
    val timeGate: TimeGateDecision,
    val em1DayDollars: Double,
    val vixClose: Double?,
    val vixVwap: Double?,
    val vixVwapMode: VixVwapMode,
    val entryIvRank: Double? = null,
    val emittedSignals: List<SetupSignal> = emptyList(),
    val selectedSignal: SetupSignal? = null,
    val targetLadder: TargetLadder? = null,
    val optionPlan: SelectedOptionPlan? = null,
    val sizingDecision: SizingDecision? = null,
    val stopDecision: StopDecision? = null,
    val scaleAction: ScaleAction? = null,
    val runnerLockOrder: RunnerLockOrder? = null,
    val orderDraft: OrderDraft? = null,
    val rejectReasons: List<String> = emptyList()
)

/**
 * Pure-JVM facade orchestrating a single deterministic evaluation cycle across Layer 1 (Regime),
 * Layer 2 (Structural Signals & Internals), Layer 3 (Volume Profile, Contract Selection, Sizing),
 * Position Lifecycle (3-Layer Stops, Scaling, Runner Lock), and validated OrderDraft creation.
 */
@Singleton
class ShortDteStrategyEvaluator @Inject constructor(
    private val layer1Engine: ShortDteLayer1RegimeEngine,
    private val layer2Engine: ShortDteLayer2SignalEngine,
    private val layer3Engine: ShortDteLayer3ExecutionEngine,
    private val lifecycleEngine: ShortDtePositionLifecycleEngine,
    private val orderDraftBuilder: ShortDteOrderDraftBuilder
) {
    constructor() : this(
        layer1Engine = ShortDteLayer1RegimeEngine(),
        layer2Engine = ShortDteLayer2SignalEngine(),
        layer3Engine = ShortDteLayer3ExecutionEngine(),
        lifecycleEngine = ShortDtePositionLifecycleEngine(),
        orderDraftBuilder = ShortDteOrderDraftBuilder()
    )

    fun evaluateCycle(
        input: ShortDteCycleInput,
        setupStateMachine: ShortDteSetupStateMachine = ShortDteSetupStateMachine(
            config = input.config.layer2,
            signalEngine = layer2Engine
        ),
        riskTracker: ShortDteSessionRiskTracker = ShortDteSessionRiskTracker(
            startOfDayEquity = input.accountEquity,
            config = input.config.risk
        ),
        ivRankComparisonValueOverride: Double? = input.ivRankComparisonValueOverride
    ): ShortDteCycleEvaluation {
        val config = input.config.requireValid()
        val sym = input.symbol.trim().uppercase()
        val asOfZdt = ShortDteTradingCalendar.toEtZonedDateTime(input.asOfEpochSeconds)
        val asOfDate = asOfZdt.toLocalDate()
        val barDurationSec = 5L * 60L

        val causalBars = input.candles5m.filter { it.epochSeconds + barDurationSec <= input.asOfEpochSeconds }
        val spot = causalBars.lastOrNull()?.close ?: input.optionChain.underlyingPrice

        val causalVixBars = input.vixCandles5m.filter { it.epochSeconds + barDurationSec <= input.asOfEpochSeconds }
        val vixVwapSeries = layer2Engine.computeVixIntradayVwap(causalVixBars)
        val vixClose = causalVixBars.lastOrNull()?.close
        val vixVwap = vixVwapSeries.values.lastOrNull()?.takeIf { it.isFinite() }
        val vixRising = computeVixRising(causalVixBars, asOfDate, config.layer2.vixRisingLookbackBars)

        val calendarGate = layer1Engine.evaluateCalendarGates(input.asOfEpochSeconds, config)
        val gexState = layer1Engine.computeGexProfile(
            chain = input.optionChain,
            asOfEpochSeconds = input.asOfEpochSeconds,
            config = config.layer1,
            vixValue = vixClose
        )

        val (emIv, straddleMap) = layer1Engine.extractChainEmInputs(
            chain = input.optionChain,
            spot = spot,
            asOfDate = asOfDate,
            fallbackIv = input.fallbackIv
        )
        val liquidity = layer2Engine.computeSessionLiquidity(
            candles = causalBars,
            asOfEpochSeconds = input.asOfEpochSeconds,
            barMinutes = 5,
            gapMinPct = config.layer2.gapMinPct
        )
        val priorClose = liquidity.pdc ?: spot
        val emEnvelopes = layer1Engine.computeExpectedMoveEnvelopes(
            priorClose = priorClose.coerceAtLeast(0.01),
            ivAtm = emIv,
            horizons = listOf(1.0, 2.0),
            atmStraddleMidByHorizon = straddleMap,
            config = config.layer1
        )
        val em1Day = emEnvelopes[1.0]?.em1Sigma ?: 0.0

        val baseTimeGate = layer3Engine.evaluateTimeGate(
            asOfEpochSeconds = input.asOfEpochSeconds,
            executionVehicle = config.executionVehicle,
            calendarGate = calendarGate,
            config = config.risk
        )

        // 1. Open Position Management Branch
        val openPos = input.openPosition
        if (openPos != null) {
            val (markMid, markBid) = resolvePositionMark(
                position = openPos,
                chain = input.optionChain,
                overrideMarkMid = input.currentPositionMarkMid,
                overrideBid = input.currentPositionBid
            )
            val stopDecision = lifecycleEngine.evaluateThreeLayerStops(
                position = openPos,
                asOfEpochSeconds = input.asOfEpochSeconds,
                currentMarkMid = markMid,
                currentBid = markBid,
                spot5mClose = spot,
                is5mBarClose = input.isClosed5mBar,
                executionVehicle = config.executionVehicle,
                calendarGate = calendarGate,
                config = config.risk
            )
            if (stopDecision.triggered) {
                val flattenDraft = orderDraftBuilder.buildFlattenOrderDraft(
                    position = openPos,
                    stopDecision = stopDecision
                )
                return ShortDteCycleEvaluation(
                    symbol = sym,
                    asOfEpochSeconds = input.asOfEpochSeconds,
                    calendarGate = calendarGate,
                    gexState = gexState,
                    timeGate = baseTimeGate,
                    em1DayDollars = em1Day,
                    vixClose = vixClose,
                    vixVwap = vixVwap,
                    vixVwapMode = vixVwapSeries.mode,
                    stopDecision = stopDecision,
                    orderDraft = flattenDraft
                )
            }

            val scaleAction = lifecycleEngine.evaluateProfitScaling(
                position = openPos,
                currentMarkMid = markMid,
                spotPrice = spot,
                config = config.risk
            )
            val scaleDraft = if (scaleAction != null && scaleAction.contractsToClose > 0) {
                orderDraftBuilder.buildScaleOutOrderDraft(
                    position = openPos,
                    scaleAction = scaleAction,
                    exitLimitPrice = max(0.01, markBid)
                )
            } else {
                null
            }
            if (scaleAction != null && scaleAction.contractsToClose == 0) {
                lifecycleEngine.applyScaleOutFill(
                    position = openPos,
                    scaleAction = scaleAction,
                    filledContracts = 0
                )
            }

            if (input.isClosed5mBar) {
                lifecycleEngine.armProfitRatchetIfEligible(openPos, config.risk)
            }

            val runnerLock = if (scaleDraft == null) {
                lifecycleEngine.evaluateFreeSpreadRunnerLock(
                    position = openPos,
                    currentLongMark = markMid,
                    chain = input.optionChain,
                    config = config.risk
                )
            } else {
                null
            }
            val lockDraft = if (scaleDraft == null && runnerLock != null) {
                orderDraftBuilder.buildRunnerLockOrderDraft(runnerLock)
            } else {
                null
            }

            return ShortDteCycleEvaluation(
                symbol = sym,
                asOfEpochSeconds = input.asOfEpochSeconds,
                calendarGate = calendarGate,
                gexState = gexState,
                timeGate = baseTimeGate,
                em1DayDollars = em1Day,
                vixClose = vixClose,
                vixVwap = vixVwap,
                vixVwapMode = vixVwapSeries.mode,
                stopDecision = stopDecision,
                scaleAction = scaleAction,
                runnerLockOrder = runnerLock,
                orderDraft = scaleDraft ?: lockDraft
            )
        }

        // 2. New Signal & Entry Pipeline Branch
        if (causalBars.isEmpty()) {
            return ShortDteCycleEvaluation(
                symbol = sym,
                asOfEpochSeconds = input.asOfEpochSeconds,
                calendarGate = calendarGate,
                gexState = gexState,
                timeGate = baseTimeGate,
                em1DayDollars = em1Day,
                vixClose = vixClose,
                vixVwap = vixVwap,
                vixVwapMode = vixVwapSeries.mode,
                rejectReasons = listOf("NO_CAUSAL_5M_BARS")
            )
        }

        val vwapBands = layer2Engine.computeIntradayVwapBands(causalBars)
        val rvolSeries = layer2Engine.computeRvol5m(
            candles5m = causalBars,
            lookbackSessions = config.layer2.rvolLookbackSessions,
            minPeriods = config.layer2.rvolMinPeriods
        )

        val symAnchors = config.anchorPivots[sym]
        val rollingAvwaps: List<RollingAvwapPoint>?
        val fixedAvwapA: List<Double>?
        val fixedAvwapB: List<Double>?
        val fixedAvwapC: List<Double>?
        val climaxLowBPrice: Double?
        val compositeStartDate: LocalDate?

        val rollingLb = config.layer2.rollingAnchorLookbackSessions
        if (rollingLb != null) {
            rollingAvwaps = layer2Engine.computeRollingMultiAnchorAvwaps(causalBars, rollingLb)
            fixedAvwapA = null
            fixedAvwapB = null
            fixedAvwapC = null
            climaxLowBPrice = rollingAvwaps.last().climaxLowBPrice.takeIf { it.isFinite() }
            compositeStartDate = null
        } else if (symAnchors != null) {
            val (aList, bList, cList) = layer2Engine.computeMultiAnchorAvwaps(causalBars, symAnchors)
            rollingAvwaps = null
            fixedAvwapA = aList
            fixedAvwapB = bList
            fixedAvwapC = cList
            climaxLowBPrice = symAnchors.climaxLowB.price
            compositeStartDate = LocalDate.parse(symAnchors.macroHighA.date.trim().take(10))
        } else {
            rollingAvwaps = null
            fixedAvwapA = null
            fixedAvwapB = null
            fixedAvwapC = null
            climaxLowBPrice = null
            compositeStartDate = null
        }
        val lastIdx = causalBars.lastIndex
        val avwapA = rollingAvwaps?.get(lastIdx)?.avwapMacroHighA?.takeIf { it.isFinite() }
            ?: fixedAvwapA?.get(lastIdx)?.takeIf { it.isFinite() }
        val avwapB = rollingAvwaps?.get(lastIdx)?.avwapClimaxLowB?.takeIf { it.isFinite() }
            ?: fixedAvwapB?.get(lastIdx)?.takeIf { it.isFinite() }
        val avwapC = rollingAvwaps?.get(lastIdx)?.avwapLowerHighC?.takeIf { it.isFinite() }
            ?: fixedAvwapC?.get(lastIdx)?.takeIf { it.isFinite() }

        val causalPaired = input.pairedCandles5m.filter { it.epochSeconds + barDurationSec <= input.asOfEpochSeconds }
        val pairedVwapBands = layer2Engine.computeIntradayVwapBands(causalPaired)
        val pairedSpot = causalPaired.lastOrNull()?.close
        val pairedVwap = pairedVwapBands.lastOrNull()?.intradayVwap?.takeIf { it.isFinite() }
        val pairedLiquidity = layer2Engine.computeSessionLiquidity(
            candles = causalPaired,
            asOfEpochSeconds = input.asOfEpochSeconds,
            barMinutes = 5,
            gapMinPct = config.layer2.gapMinPct
        )

        val priorDate = causalBars
            .map { ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate() }
            .filter { it.isBefore(asOfDate) }
            .distinct()
            .maxOrNull()
        val priorDayBars = if (priorDate != null) {
            causalBars.filter { ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate() == priorDate }
        } else {
            emptyList()
        }
        val priorVp = layer3Engine.computeVolumeProfile(
            candles = priorDayBars,
            bucketSize = config.layer3.vpBucketSize,
            valueAreaPct = config.layer3.vpValueAreaPct,
            hvnStdMult = config.layer3.vpHvnStdMult,
            lvnStdMult = config.layer3.vpLvnStdMult,
            lvnPercentile = config.layer3.vpLvnPercentile,
            proportional = config.layer3.vpUseProportionalDistribution,
            barMinutes = 5
        )
        val compVp = layer3Engine.computeVolumeProfile(
            candles = causalBars,
            bucketSize = config.layer3.vpBucketSize,
            valueAreaPct = config.layer3.vpValueAreaPct,
            hvnStdMult = config.layer3.vpHvnStdMult,
            lvnStdMult = config.layer3.vpLvnStdMult,
            lvnPercentile = config.layer3.vpLvnPercentile,
            proportional = config.layer3.vpUseProportionalDistribution,
            asOfEpochSeconds = input.asOfEpochSeconds,
            startDate = compositeStartDate,
            barMinutes = 5
        )

        val profileReclaim = layer2Engine.resolveProfileAndReclaimContext(
            spot = spot,
            priorVolumeProfileHvns = priorVp.hvns,
            liquidity = liquidity,
            pairedPdl = pairedLiquidity.pdl,
            config = config.layer2
        )

        // Replay earlier same-day closed RTH 5m bars so mid-session starts/evaluations
        // recover Phase-1 breakdowns, sweeps, and latches without skipping intraday history.
        if (causalBars.size > 1) {
            for (idx in 0 until lastIdx) {
                val bar = causalBars[idx]
                val barZdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
                if (barZdt.toLocalDate() != asOfDate || !ShortDteTradingCalendar.isWithinRth(barZdt.toLocalTime())) {
                    continue
                }
                val replayCloseEpoch = bar.epochSeconds + barDurationSec
                if (setupStateMachine.activeSessionDateEt == asOfDate) {
                    val lastProcessed = setupStateMachine.lastEvaluatedBarTimestampEpochSeconds
                    if (lastProcessed != null && lastProcessed >= replayCloseEpoch) {
                        continue
                    }
                }
                val replayPrevBar = if (idx >= 1) causalBars[idx - 1] else bar
                val replayVwap = vwapBands[idx]
                val replayRvol = rvolSeries[idx].takeIf { it.isFinite() } ?: 1.0
                val replayLiq = layer2Engine.computeSessionLiquidity(
                    candles = causalBars,
                    asOfEpochSeconds = replayCloseEpoch,
                    barMinutes = 5,
                    gapMinPct = config.layer2.gapMinPct
                )
                val replayPaired = causalPaired.filter { it.epochSeconds + barDurationSec <= replayCloseEpoch }
                val replayPairedVwapBands = if (replayPaired.isNotEmpty()) {
                    layer2Engine.computeIntradayVwapBands(replayPaired)
                } else {
                    emptyList()
                }
                val replayPairedLiq = if (replayPaired.isNotEmpty()) {
                    layer2Engine.computeSessionLiquidity(
                        candles = replayPaired,
                        asOfEpochSeconds = replayCloseEpoch,
                        barMinutes = 5,
                        gapMinPct = config.layer2.gapMinPct
                    )
                } else {
                    null
                }
                val replayVix = causalVixBars.filter { it.epochSeconds + barDurationSec <= replayCloseEpoch }
                val replayVixVwapSeries = if (replayVix.isNotEmpty()) {
                    layer2Engine.computeVixIntradayVwap(replayVix)
                } else {
                    null
                }
                val (replayTickClose, replayTickAvg) = resolveTickStatsAt(
                    asOfCloseSec = replayCloseEpoch,
                    asOfDate = asOfDate,
                    tickCandles5m = input.tickCandles5m,
                    fallbackTickValues = input.tickValues,
                    windowBars = config.layer2.callTickWindowBars
                )
                val replayProfileReclaim = layer2Engine.resolveProfileAndReclaimContext(
                    spot = bar.close,
                    priorVolumeProfileHvns = priorVp.hvns,
                    liquidity = replayLiq,
                    pairedPdl = replayPairedLiq?.pdl,
                    config = config.layer2
                )
                val replayCtx = ClosedBarContext(
                    symbol = sym,
                    barTimestampEpochSeconds = replayCloseEpoch,
                    isClosedBar = true,
                    open5m = bar.open,
                    high5m = bar.high,
                    low5m = bar.low,
                    close5m = bar.close,
                    volume5m = bar.volume.toDouble(),
                    prevOpen5m = replayPrevBar.open,
                    prevHigh5m = replayPrevBar.high,
                    prevLow5m = replayPrevBar.low,
                    prevClose5m = replayPrevBar.close,
                    rvol5m = replayRvol,
                    intradayVwap = replayVwap.intradayVwap,
                    vwapPlus1 = replayVwap.vwapPlus1,
                    vwapMinus1 = replayVwap.vwapMinus1,
                    vwapPlus2 = replayVwap.vwapPlus2,
                    vwapMinus2 = replayVwap.vwapMinus2,
                    liquidity = replayLiq,
                    avwapMacroHighA = rollingAvwaps?.get(idx)?.avwapMacroHighA?.takeIf { it.isFinite() }
                        ?: fixedAvwapA?.get(idx)?.takeIf { it.isFinite() },
                    avwapClimaxLowB = rollingAvwaps?.get(idx)?.avwapClimaxLowB?.takeIf { it.isFinite() }
                        ?: fixedAvwapB?.get(idx)?.takeIf { it.isFinite() },
                    avwapLowerHighC = rollingAvwaps?.get(idx)?.avwapLowerHighC?.takeIf { it.isFinite() }
                        ?: fixedAvwapC?.get(idx)?.takeIf { it.isFinite() },
                    climaxLowBPrice = rollingAvwaps?.get(idx)?.climaxLowBPrice?.takeIf { it.isFinite() }
                        ?: symAnchors?.climaxLowB?.price,
                    upperHvnEdge = replayProfileReclaim.upperHvnEdge,
                    pairedSpot = replayPaired.lastOrNull()?.close,
                    pairedVwap = replayPairedVwapBands.lastOrNull()?.intradayVwap?.takeIf { it.isFinite() },
                    pairedReclaimPivot = replayProfileReclaim.pairedReclaimPivot,
                    primaryReclaimPivot = replayProfileReclaim.primaryReclaimPivot,
                    vixClose = replayVix.lastOrNull()?.close,
                    vixVwap = replayVixVwapSeries?.values?.lastOrNull()?.takeIf { it.isFinite() },
                    vixRising2Bars = computeVixRising(replayVix, asOfDate, config.layer2.vixRisingLookbackBars),
                    tickClose = replayTickClose,
                    tick3BarAvg = replayTickAvg
                )
                setupStateMachine.evaluateBar(replayCtx)
            }
        }

        val (tickClose, tickAvg) = resolveTickStatsAt(
            asOfCloseSec = input.asOfEpochSeconds,
            asOfDate = asOfDate,
            tickCandles5m = input.tickCandles5m,
            fallbackTickValues = input.tickValues,
            windowBars = config.layer2.callTickWindowBars
        )

        val lastBar = causalBars.last()
        val prevBar = if (causalBars.size >= 2) causalBars[causalBars.size - 2] else lastBar
        val lastVwap = vwapBands.last()
        val rawRvol = rvolSeries.last()
        val rvolVal = if (rawRvol.isFinite()) rawRvol else 1.0
        val lastBarCloseEpoch = lastBar.epochSeconds + barDurationSec

        val entryIvRank = layer1Engine.computeIvRank(
            currentAtmIv = ivRankComparisonValueOverride ?: emIv,
            priorSessionAtmIvs = input.priorSessionAtmIvs,
            lookback = config.layer3.ivRankLookbackSessions,
            minPeriods = config.layer3.ivRankMinPeriods
        )

        val barCtx = ClosedBarContext(
            symbol = sym,
            barTimestampEpochSeconds = lastBarCloseEpoch,
            isClosedBar = input.isClosed5mBar,
            open5m = lastBar.open,
            high5m = lastBar.high,
            low5m = lastBar.low,
            close5m = lastBar.close,
            volume5m = lastBar.volume.toDouble(),
            prevOpen5m = prevBar.open,
            prevHigh5m = prevBar.high,
            prevLow5m = prevBar.low,
            prevClose5m = prevBar.close,
            rvol5m = rvolVal,
            intradayVwap = lastVwap.intradayVwap,
            vwapPlus1 = lastVwap.vwapPlus1,
            vwapMinus1 = lastVwap.vwapMinus1,
            vwapPlus2 = lastVwap.vwapPlus2,
            vwapMinus2 = lastVwap.vwapMinus2,
            liquidity = liquidity,
            avwapMacroHighA = avwapA,
            avwapClimaxLowB = avwapB,
            avwapLowerHighC = avwapC,
            climaxLowBPrice = climaxLowBPrice,
            upperHvnEdge = profileReclaim.upperHvnEdge,
            pairedSpot = pairedSpot,
            pairedVwap = pairedVwap,
            pairedReclaimPivot = profileReclaim.pairedReclaimPivot,
            primaryReclaimPivot = profileReclaim.primaryReclaimPivot,
            vixClose = vixClose,
            vixVwap = vixVwap,
            vixRising2Bars = vixRising,
            tickClose = tickClose,
            tick3BarAvg = tickAvg
        )

        val emittedSignals = setupStateMachine.evaluateBar(barCtx)
        if (emittedSignals.isEmpty()) {
            return ShortDteCycleEvaluation(
                symbol = sym,
                asOfEpochSeconds = input.asOfEpochSeconds,
                calendarGate = calendarGate,
                gexState = gexState,
                timeGate = baseTimeGate,
                em1DayDollars = em1Day,
                vixClose = vixClose,
                vixVwap = vixVwap,
                vixVwapMode = vixVwapSeries.mode,
                entryIvRank = entryIvRank,
                emittedSignals = emptyList()
            )
        }

        val todayRthBars = causalBars.filter { bar ->
            val z = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            z.toLocalDate() == asOfDate && ShortDteTradingCalendar.isWithinRth(z.toLocalTime())
        }
        val closed30mCloses = todayRthBars
            .chunked(6)
            .filter { it.size == 6 }
            .map { it.last().close }
        val eightySig = if (priorVp.vah > priorVp.valPrice && todayRthBars.isNotEmpty()) {
            layer3Engine.evaluate80PercentRule(
                priorVal = priorVp.valPrice,
                priorVah = priorVp.vah,
                todayRthOpen = todayRthBars.first().open,
                closed30mCloses = closed30mCloses
            )
        } else {
            null
        }

        val rejectReasons = mutableListOf<String>()
        var latestTimeGate = baseTimeGate

        for (sig in emittedSignals) {
            val l1Verdict = layer1Engine.evaluateEntryRegimeGates(
                direction = sig.direction,
                spotPrice = spot,
                gexState = gexState,
                vixValue = vixClose,
                config = config.layer1
            )
            if (!l1Verdict.passed) {
                rejectReasons.add(l1Verdict.rejectReason ?: "LAYER1_REJECTED")
                continue
            }

            val macroLevels = buildList {
                if (climaxLowBPrice != null) add(climaxLowBPrice)
                if (liquidity.pdl != null) add(liquidity.pdl)
                if (liquidity.pdh != null) add(liquidity.pdh)
            }
            val structLevels = buildList {
                addAll(compVp.lvns)
                if (lastVwap.intradayVwap.isFinite()) add(lastVwap.intradayVwap)
                add(priorClose + em1Day)
                add(priorClose - em1Day)
                if (avwapB != null) add(avwapB)
            }
            val fibFlag = if (symAnchors != null) {
                layer3Engine.computeFibConfluence(
                    candidateLevels = listOf(spot),
                    anchors = symAnchors,
                    activeStructuralLevels = structLevels,
                    enabled = config.optionalFibTiebreakerEnabled,
                    ratios = config.layer3.fibRatios,
                    tolerancePct = config.layer3.fibConfluenceTolerancePct
                )
            } else {
                false
            }

            val ladder = layer3Engine.buildTargetLadder(
                direction = sig.direction,
                spot = spot,
                em1Sigma = em1Day,
                priorProfile = priorVp,
                compositeProfile = compVp,
                gexState = gexState,
                eightyPctSignal = eightySig,
                macroLevels = macroLevels,
                fibConfluenceFlag = fibFlag,
                config = config.layer3,
                layer1Config = config.layer1
            )
            if (ladder == null) {
                rejectReasons.add("TARGET_LADDER_REJECTED")
                continue
            }
            if (ladder.driverTag == DriverTag.INSIDE_HVN && !config.shadowModeLogInsideHvn) {
                rejectReasons.add("INSIDE_HVN")
                continue
            }
            if (sig.direction == TradeDirection.PUT &&
                config.layer3.requirePutGexWallMagnet &&
                !ladder.hasGexWallMagnet
            ) {
                rejectReasons.add("NO_GEX_WALL_MAGNET")
                continue
            }

            val selection = layer3Engine.selectOptionContractWithReason(
                symbol = sym,
                direction = sig.direction,
                chain = input.optionChain,
                asOfEpochSeconds = input.asOfEpochSeconds,
                config = config,
                calendarGate = calendarGate,
                vixValue = vixClose,
                entryIvRank = entryIvRank,
                atmIv = emIv,
                targetT2 = ladder.t2,
                spotPrice = spot,
                chartInvalidationLevel = sig.chartInvalidationLevel,
                accountEquity = input.accountEquity
            )
            val plan = selection.plan
            if (plan == null) {
                rejectReasons.add(selection.rejectReason.ifBlank { "OPTION_SELECTION_REJECTED" })
                continue
            }

            val isAPlus = (ladder.driverTag == DriverTag.AVWAP_LIQ_LVN ||
                ladder.driverTag == DriverTag.AVWAP_LIQ_LVN_WALL_MAGNET) && ladder.traversesLvn
            val tGate = layer3Engine.evaluateTimeGate(
                asOfEpochSeconds = input.asOfEpochSeconds,
                dteCalendar = plan.dteCalendar,
                dteTradingSessions = plan.dteTradingSessions,
                executionVehicle = config.executionVehicle,
                isAPlusLvnAvwap = isAPlus,
                hasGexWallMagnet = ladder.hasGexWallMagnet,
                calendarGate = calendarGate,
                config = config.risk
            )
            latestTimeGate = tGate
            if (!tGate.entriesAllowed) {
                rejectReasons.add(tGate.reason)
                continue
            }

            val riskVerdict = riskTracker.canOpenTrade(sig.direction)
            if (!riskVerdict.allowed) {
                rejectReasons.add(riskVerdict.reason)
                continue
            }

            if (input.latest1mBarHigh != null &&
                input.latest1mBarLow != null &&
                input.antiChaseElapsedSeconds != null
            ) {
                val antiChase = layer3Engine.checkAntiChaseCancel(
                    signalClose = sig.signalClose,
                    bar1mHigh = input.latest1mBarHigh,
                    bar1mLow = input.latest1mBarLow,
                    elapsedSeconds = input.antiChaseElapsedSeconds,
                    config = config.risk
                )
                if (antiChase.shouldCancel) {
                    rejectReasons.add(antiChase.reason)
                    continue
                }
            }

            val sizing = layer3Engine.computeAsymmetricPositionSize(
                accountEquity = input.accountEquity,
                direction = sig.direction,
                gexRegime = gexState.regime,
                entryLimitPrice = plan.entryLimitPrice,
                config = config,
                hasGexWallMagnet = ladder.hasGexWallMagnet,
                availableOptionBuyingPowerUsd = input.availableOptionBuyingPowerUsd
            )
            if (!sizing.accepted) {
                rejectReasons.add(sizing.reason)
                continue
            }

            val entryDraft = orderDraftBuilder.buildEntryOrderDraft(
                plan = plan,
                contracts = sizing.contracts,
                sourceLabel = "Short-DTE ${sig.setupType.name}"
            )
            setupStateMachine.markSignalAccepted(sig, liquidity.sessionDate)

            return ShortDteCycleEvaluation(
                symbol = sym,
                asOfEpochSeconds = input.asOfEpochSeconds,
                calendarGate = calendarGate,
                gexState = gexState,
                timeGate = tGate,
                em1DayDollars = em1Day,
                vixClose = vixClose,
                vixVwap = vixVwap,
                vixVwapMode = vixVwapSeries.mode,
                entryIvRank = entryIvRank,
                emittedSignals = emittedSignals,
                selectedSignal = sig,
                targetLadder = ladder,
                optionPlan = plan,
                sizingDecision = sizing,
                orderDraft = entryDraft,
                rejectReasons = rejectReasons
            )
        }

        return ShortDteCycleEvaluation(
            symbol = sym,
            asOfEpochSeconds = input.asOfEpochSeconds,
            calendarGate = calendarGate,
            gexState = gexState,
            timeGate = latestTimeGate,
            em1DayDollars = em1Day,
            vixClose = vixClose,
            vixVwap = vixVwap,
            vixVwapMode = vixVwapSeries.mode,
            entryIvRank = entryIvRank,
            emittedSignals = emittedSignals,
            rejectReasons = rejectReasons
        )
    }

    private fun resolveTickStatsAt(
        asOfCloseSec: Long,
        asOfDate: LocalDate,
        tickCandles5m: List<ChartCandle>,
        fallbackTickValues: List<Double>,
        windowBars: Int
    ): Pair<Double?, Double?> {
        val values = if (tickCandles5m.isNotEmpty()) {
            tickCandles5m.filter { bar ->
                bar.epochSeconds + 300L <= asOfCloseSec &&
                    ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds).toLocalDate() == asOfDate &&
                    bar.close.isFinite()
            }.map { it.close }
        } else {
            fallbackTickValues.filter { it.isFinite() }
        }
        val tickClose = values.lastOrNull()
        val tickWindow = values.takeLast(windowBars)
        val tickAvg = if (tickWindow.isNotEmpty()) tickWindow.average() else null
        return tickClose to tickAvg
    }

    private fun computeVixRising(
        causalVixBars: List<ChartCandle>,
        asOfDate: LocalDate,
        lookbackBars: Int
    ): Boolean {
        if (causalVixBars.size <= lookbackBars) return false
        val lastIdx = causalVixBars.lastIndex
        val prevIdx = lastIdx - lookbackBars
        val dLast = ShortDteTradingCalendar.toEtZonedDateTime(causalVixBars[lastIdx].epochSeconds).toLocalDate()
        val dPrev = ShortDteTradingCalendar.toEtZonedDateTime(causalVixBars[prevIdx].epochSeconds).toLocalDate()
        return dLast == asOfDate && dPrev == asOfDate &&
            causalVixBars[lastIdx].close > causalVixBars[prevIdx].close
    }

    private fun resolvePositionMark(
        position: OpenShortDtePosition,
        chain: ParsedOptionChain,
        overrideMarkMid: Double?,
        overrideBid: Double?
    ): Pair<Double, Double> {
        if (overrideMarkMid != null && overrideBid != null) {
            return overrideMarkMid to overrideBid
        }
        val canFallbackByStrike = chain.symbol.isBlank() ||
            ShortDteOccRootValidator.matchesUnderlying(
                chain.symbol,
                position.vehicle.ifBlank { position.symbol }
            )
        val longQ = chain.contracts.firstOrNull { it.symbol == position.longOptionSymbol }
            ?: if (canFallbackByStrike) {
                chain.contracts.firstOrNull {
                    it.isCall == position.isCall &&
                        it.expirationDate == position.expiration &&
                        abs(it.strike - position.longStrike) <= 1e-6
                }
            } else {
                null
            }
        val shortStrike = position.shortStrike
        val shortOcc = position.shortOptionSymbol
        val shortQ = when {
            !shortOcc.isNullOrBlank() -> chain.contracts.firstOrNull { it.symbol == shortOcc }
                ?: if (shortStrike != null && canFallbackByStrike) {
                    chain.contracts.firstOrNull {
                        it.isCall == position.isCall &&
                            it.expirationDate == position.expiration &&
                            abs(it.strike - shortStrike) <= 1e-6
                    }
                } else {
                    null
                }
            shortStrike != null && canFallbackByStrike -> chain.contracts.firstOrNull {
                it.isCall == position.isCall &&
                    it.expirationDate == position.expiration &&
                    abs(it.strike - shortStrike) <= 1e-6
            }
            else -> null
        }
        val derivedMid = when {
            longQ != null && shortQ != null -> max(0.01, longQ.mid - shortQ.mid)
            longQ != null -> max(0.01, longQ.mid)
            else -> position.entryFillPrice
        }
        val derivedBid = when {
            longQ != null && shortQ != null -> max(0.01, longQ.bid - shortQ.ask)
            longQ != null -> max(0.01, longQ.bid)
            else -> max(0.01, position.entryFillPrice - 0.01)
        }
        return (overrideMarkMid ?: derivedMid) to (overrideBid ?: derivedBid)
    }
}
