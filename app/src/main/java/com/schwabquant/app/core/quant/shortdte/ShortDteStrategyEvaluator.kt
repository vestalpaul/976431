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
    val optionChain: ParsedOptionChain,
    val openPosition: OpenShortDtePosition? = null,
    val currentPositionMarkMid: Double? = null,
    val currentPositionBid: Double? = null,
    val priorSessionAtmIvs: List<Double> = emptyList(),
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
        )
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

            lifecycleEngine.armProfitRatchetIfEligible(openPos, config.risk)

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
        val avwapA: Double?
        val avwapB: Double?
        val avwapC: Double?
        val climaxLowBPrice: Double?
        val compositeStartDate: LocalDate?

        val rollingLb = config.layer2.rollingAnchorLookbackSessions
        if (rollingLb != null) {
            val rolling = layer2Engine.computeRollingMultiAnchorAvwaps(causalBars, rollingLb)
            val lastRolling = rolling.last()
            avwapA = lastRolling.avwapMacroHighA.takeIf { it.isFinite() }
            avwapB = lastRolling.avwapClimaxLowB.takeIf { it.isFinite() }
            avwapC = lastRolling.avwapLowerHighC.takeIf { it.isFinite() }
            climaxLowBPrice = lastRolling.climaxLowBPrice.takeIf { it.isFinite() }
            compositeStartDate = null
        } else if (symAnchors != null) {
            val (aList, bList, cList) = layer2Engine.computeMultiAnchorAvwaps(causalBars, symAnchors)
            avwapA = aList.lastOrNull()?.takeIf { it.isFinite() }
            avwapB = bList.lastOrNull()?.takeIf { it.isFinite() }
            avwapC = cList.lastOrNull()?.takeIf { it.isFinite() }
            climaxLowBPrice = symAnchors.climaxLowB.price
            compositeStartDate = LocalDate.parse(symAnchors.macroHighA.date.trim().take(10))
        } else {
            avwapA = null
            avwapB = null
            avwapC = null
            climaxLowBPrice = null
            compositeStartDate = null
        }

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

        val tickClose = input.tickValues.lastOrNull()?.takeIf { it.isFinite() }
        val tickWindow = input.tickValues.takeLast(config.layer2.callTickWindowBars).filter { it.isFinite() }
        val tickAvg = if (tickWindow.isNotEmpty()) tickWindow.average() else null

        val lastBar = causalBars.last()
        val prevBar = if (causalBars.size >= 2) causalBars[causalBars.size - 2] else lastBar
        val lastVwap = vwapBands.last()
        val rawRvol = rvolSeries.last()
        val rvolVal = if (rawRvol.isFinite()) rawRvol else 1.0

        val barCtx = ClosedBarContext(
            symbol = sym,
            barTimestampEpochSeconds = input.asOfEpochSeconds,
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

        val entryIvRank = computeIvRank(
            currentAtmIv = emIv,
            priorSessionAtmIvs = input.priorSessionAtmIvs,
            lookback = config.layer3.ivRankLookbackSessions,
            minPeriods = config.layer3.ivRankMinPeriods
        )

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
                hasGexWallMagnet = ladder.hasGexWallMagnet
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
            emittedSignals = emittedSignals,
            rejectReasons = rejectReasons
        )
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

    private fun computeIvRank(
        currentAtmIv: Double,
        priorSessionAtmIvs: List<Double>,
        lookback: Int,
        minPeriods: Int
    ): Double? {
        if (!currentAtmIv.isFinite() || currentAtmIv <= 0.0 || priorSessionAtmIvs.size < minPeriods) {
            return null
        }
        val window = priorSessionAtmIvs.takeLast(lookback).filter { it.isFinite() && it > 0.0 }
        if (window.size < minPeriods) return null
        val lo = window.min()
        val hi = window.max()
        return when {
            hi > lo + 1e-12 -> ((currentAtmIv - lo) / (hi - lo) * 100.0).coerceIn(0.0, 100.0)
            currentAtmIv > hi + 1e-12 -> 100.0
            currentAtmIv < lo - 1e-12 -> 0.0
            else -> 50.0
        }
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
