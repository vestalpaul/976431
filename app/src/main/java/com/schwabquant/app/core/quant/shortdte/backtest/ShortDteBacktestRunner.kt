package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.shortdte.ClosedBarContext
import com.schwabquant.app.core.quant.shortdte.DriverTag
import com.schwabquant.app.core.quant.shortdte.GapDirection
import com.schwabquant.app.core.quant.shortdte.IncrementalVolumeProfile
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.IntradayVwapBandPoint
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.OptionStructure
import com.schwabquant.app.core.quant.shortdte.RollingAvwapPoint
import com.schwabquant.app.core.quant.shortdte.ScaleTranche
import com.schwabquant.app.core.quant.shortdte.SessionLiquidityLevels
import com.schwabquant.app.core.quant.shortdte.SetupType
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer1RegimeEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer2SignalEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteLayer3ExecutionEngine
import com.schwabquant.app.core.quant.shortdte.ShortDteOccRootValidator
import com.schwabquant.app.core.quant.shortdte.ShortDtePositionLifecycleEngine
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteSessionRiskTracker
import com.schwabquant.app.core.quant.shortdte.ShortDteSetupStateMachine
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.StopLayer
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.quant.shortdte.UnfilledGapZone
import com.schwabquant.app.core.quant.shortdte.VolumeProfile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-JVM chronological closed-5m RTH simulator for the 3-Layer Institutional Short-DTE Engine.
 *
 * Strictly read-only local simulation: never calls `OrderRepository`, `ShortDteRuntimeStore`,
 * `ShortDteLiveLeaseManager`, or mutates live runtime state.
 */
@Singleton
class ShortDteBacktestRunner @Inject constructor(
    private val layer1Engine: ShortDteLayer1RegimeEngine,
    private val layer2Engine: ShortDteLayer2SignalEngine,
    private val layer3Engine: ShortDteLayer3ExecutionEngine,
    private val lifecycleEngine: ShortDtePositionLifecycleEngine,
    private val syntheticGenerator: CausalSyntheticChainGenerator
) {
    constructor() : this(
        layer1Engine = ShortDteLayer1RegimeEngine(),
        layer2Engine = ShortDteLayer2SignalEngine(),
        layer3Engine = ShortDteLayer3ExecutionEngine(),
        lifecycleEngine = ShortDtePositionLifecycleEngine(),
        syntheticGenerator = CausalSyntheticChainGenerator()
    )

    private data class BarRef(
        val symbol: String,
        val index: Int,
        val candle: ChartCandle,
        val dateEt: LocalDate,
        val timeEt: LocalTime
    )

    private data class SymbolSeries(
        val symbol: String,
        val candles: List<ChartCandle>,
        val dates: List<LocalDate>,
        val times: List<LocalTime>,
        val vwapBands: List<IntradayVwapBandPoint>,
        val rvolSeries: List<Double>,
        val rollingAvwaps: List<RollingAvwapPoint>?,
        val fixedAvwapA: List<Double>?,
        val fixedAvwapB: List<Double>?,
        val fixedAvwapC: List<Double>?,
        val compositeStartDate: LocalDate?,
        val fixedClimaxLowBPrice: Double?,
        val barsByEpoch: Map<Long, Int>
    )

    private class ActiveTradeLedger(
        val position: OpenShortDtePosition,
        val setupType: SetupType,
        val initialStructure: OptionStructure,
        val entryChainOrigin: ShortDteChainSnapshotOrigin,
        val driverTag: DriverTag,
        val entryDateIso: String,
        var totalEntryNotionalUsd: Double,
        var totalExitProceedsUsd: Double = 0.0,
        var totalExitContracts: Int = 0,
        var totalCommissionsUsd: Double,
        var legCount: Int
    )

    private class SymbolRuntimeState(
        val symbol: String,
        var priorProfile: VolumeProfile = EMPTY_PROFILE,
        var currentDayProfile: IncrementalVolumeProfile,
        var compositeProfile: IncrementalVolumeProfile,
        var priorDayHigh: Double? = null,
        var priorDayLow: Double? = null,
        var priorDayClose: Double? = null,
        var dayHigh: Double? = null,
        var dayLow: Double? = null,
        var dayClose: Double? = null,
        var dayOpen: Double? = null,
        var overnightHigh: Double? = null,
        var overnightLow: Double? = null,
        var overnightResetPending: Boolean = false,
        var orbHigh: Double? = null,
        var orbLow: Double? = null,
        var ibHigh: Double? = null,
        var ibLow: Double? = null,
        val closed30mCloses: MutableList<Double> = mutableListOf(),
        val rth5mClosesToday: MutableList<Double> = mutableListOf(),
        val priorDailyCloses: MutableList<Double> = mutableListOf(),
        val priorSessionAtmIvs: MutableList<Double> = mutableListOf(),
        var lastKnownSessionAtmIv: Double? = null,
        var activeDate: LocalDate? = null
    ) {
        fun recordOvernightBar(candle: ChartCandle) {
            overnightHigh = maxNullable(overnightHigh, candle.high)
            overnightLow = minNullable(overnightLow, candle.low)
        }

        fun recordEveningOvernightBar(candle: ChartCandle) {
            if (overnightResetPending) {
                overnightHigh = null
                overnightLow = null
                overnightResetPending = false
            }
            recordOvernightBar(candle)
        }

        fun onNewSession(newDate: LocalDate, l3Bucket: Double, l3VaPct: Double, l3Hvn: Double, l3LvnStd: Double, l3LvnPct: Double, l3Prop: Boolean, maxIvSessions: Int) {
            if (activeDate != null && activeDate != newDate) {
                if (overnightResetPending) {
                    overnightHigh = null
                    overnightLow = null
                    overnightResetPending = false
                }
                if (dayHigh != null && dayLow != null && dayClose != null) {
                    priorDayHigh = dayHigh
                    priorDayLow = dayLow
                    priorDayClose = dayClose
                    priorDailyCloses.add(dayClose!!)
                }
                if (rth5mClosesToday.isNotEmpty()) {
                    priorProfile = currentDayProfile.snapshot()
                }
                lastKnownSessionAtmIv?.let { iv ->
                    if (iv.isFinite() && iv > 0.0) {
                        priorSessionAtmIvs.add(iv)
                        while (priorSessionAtmIvs.size > maxIvSessions) {
                            priorSessionAtmIvs.removeAt(0)
                        }
                    }
                }
                lastKnownSessionAtmIv = null
                currentDayProfile = IncrementalVolumeProfile(
                    bucketSize = l3Bucket,
                    valueAreaPct = l3VaPct,
                    hvnStdMult = l3Hvn,
                    lvnStdMult = l3LvnStd,
                    lvnPercentile = l3LvnPct,
                    proportional = l3Prop
                )
                dayHigh = null
                dayLow = null
                dayClose = null
                dayOpen = null
                orbHigh = null
                orbLow = null
                ibHigh = null
                ibLow = null
                closed30mCloses.clear()
                rth5mClosesToday.clear()
            }
            activeDate = newDate
        }

        fun recordRthBar(candle: ChartCandle, timeEt: LocalTime, includeInComposite: Boolean) {
            overnightResetPending = true
            if (dayOpen == null) dayOpen = candle.open
            dayHigh = maxNullable(dayHigh, candle.high)
            dayLow = minNullable(dayLow, candle.low)
            dayClose = candle.close
            if (timeEt.isBefore(ORB_UNLOCK_TIME)) {
                orbHigh = maxNullable(orbHigh, candle.high)
                orbLow = minNullable(orbLow, candle.low)
            }
            if (timeEt.isBefore(IB_UNLOCK_TIME)) {
                ibHigh = maxNullable(ibHigh, candle.high)
                ibLow = minNullable(ibLow, candle.low)
            }
            rth5mClosesToday.add(candle.close)
            if (rth5mClosesToday.size % 6 == 0) {
                closed30mCloses.add(candle.close)
            }
            currentDayProfile.addBar(candle.high, candle.low, candle.close, candle.volume.toDouble())
            if (includeInComposite) {
                compositeProfile.addBar(candle.high, candle.low, candle.close, candle.volume.toDouble())
            }
        }

        fun snapshotLiquidity(asOfEpochSeconds: Long, dateEt: LocalDate, timeEt: LocalTime, gapMinPct: Double): SessionLiquidityLevels {
            val orh = if (!timeEt.isBefore(ORB_UNLOCK_TIME)) orbHigh else null
            val orl = if (!timeEt.isBefore(ORB_UNLOCK_TIME)) orbLow else null
            val orMid = if (orh != null && orl != null) 0.5 * (orh + orl) else null
            val ibh = if (!timeEt.isBefore(IB_UNLOCK_TIME)) ibHigh else null
            val ibl = if (!timeEt.isBefore(IB_UNLOCK_TIME)) ibLow else null

            val gaps = mutableListOf<UnfilledGapZone>()
            val pdc = priorDayClose
            val openPx = dayOpen
            if (pdc != null && pdc > 0.0 && openPx != null) {
                val gapPct = (openPx - pdc) / pdc
                if (abs(gapPct) >= gapMinPct) {
                    val dir = if (gapPct > 0.0) GapDirection.UP else GapDirection.DOWN
                    val filled = if (dir == GapDirection.UP) {
                        (dayLow ?: openPx) <= pdc
                    } else {
                        (dayHigh ?: openPx) >= pdc
                    }
                    gaps.add(
                        UnfilledGapZone(
                            sessionDate = dateEt.toString(),
                            priorClose = pdc,
                            sessionOpen = openPx,
                            gapLow = min(pdc, openPx),
                            gapHigh = max(pdc, openPx),
                            gapPct = gapPct,
                            direction = dir,
                            filled = filled
                        )
                    )
                }
            }
            return SessionLiquidityLevels(
                asOfEpochSeconds = asOfEpochSeconds,
                sessionDate = dateEt.toString(),
                pdh = priorDayHigh,
                pdl = priorDayLow,
                pdc = priorDayClose,
                onh = overnightHigh,
                onl = overnightLow,
                orh15 = orh,
                orl15 = orl,
                orMid = orMid,
                ibh60 = ibh,
                ibl60 = ibl,
                unfilledGapZones = gaps
            )
        }
    }

    suspend fun runComparison(
        dataset: ShortDteBacktestDataset,
        request: ShortDteBacktestRunRequest,
        chainPortFactory: (ShortDteBacktestChainMode) -> ShortDteBacktestChainPort,
        onProgress: ((ShortDteBacktestProgress) -> Unit)? = null
    ): ShortDteBacktestComparisonResult {
        onProgress?.invoke(ShortDteBacktestProgress("Running ${request.profileName}", 0.05f, request.window.label))
        val candidateSummary = runBacktest(
            dataset = dataset,
            request = request,
            chainPort = chainPortFactory(request.chainMode),
            onProgress = { p ->
                val scaled = if (request.compareVsConfig9) p.fraction * 0.5f else p.fraction
                onProgress?.invoke(p.copy(fraction = scaled))
            }
        )

        if (!request.compareVsConfig9) {
            return ShortDteBacktestComparisonResult(candidate = candidateSummary)
        }

        currentCoroutineContext().ensureActive()
        val baselineConfig = ShortDtePresetCatalog.CONFIG9_TIER13.copy(
            primarySymbols = request.config.primarySymbols,
            accountEquity = request.config.accountEquity,
            executionVehicle = request.config.executionVehicle,
            macroCatalystsEt = request.config.macroCatalystsEt,
            opexDates = request.config.opexDates,
            risk = ShortDtePresetCatalog.CONFIG9_TIER13.risk.copy(
                sizingMode = request.config.risk.sizingMode,
                maxBaseTradeDollars = request.config.risk.maxBaseTradeDollars
            )
        )
        val baselineRequest = request.copy(
            config = baselineConfig,
            profileName = ShortDtePresetCatalog.CONFIG9_TIER13_NAME,
            compareVsConfig9 = false
        )
        onProgress?.invoke(ShortDteBacktestProgress("Running Config 9 Baseline", 0.52f, request.window.label))
        val baselineSummary = runBacktest(
            dataset = dataset,
            request = baselineRequest,
            chainPort = chainPortFactory(request.chainMode),
            onProgress = { p ->
                onProgress?.invoke(p.copy(fraction = 0.50f + p.fraction * 0.50f))
            }
        )

        val diff = ShortDteAbComparisonDiff(
            netPnlDeltaUsd = sanitizeFinite(candidateSummary.netPnlUsd - baselineSummary.netPnlUsd),
            returnPctDelta = sanitizeFinite(candidateSummary.totalReturnPct - baselineSummary.totalReturnPct),
            winRatePctDelta = sanitizeFinite(candidateSummary.winRatePct - baselineSummary.winRatePct),
            profitFactorDelta = sanitizeFinite(candidateSummary.profitFactor - baselineSummary.profitFactor),
            maxDrawdownPctDelta = sanitizeFinite(candidateSummary.maxDrawdownPct - baselineSummary.maxDrawdownPct),
            sharpeDelta = sanitizeFinite(candidateSummary.sharpeRatio - baselineSummary.sharpeRatio),
            tradeCountDelta = candidateSummary.tradeCount - baselineSummary.tradeCount,
            commissionsDeltaUsd = sanitizeFinite(candidateSummary.totalCommissionsUsd - baselineSummary.totalCommissionsUsd)
        )
        onProgress?.invoke(ShortDteBacktestProgress("Complete", 1.0f, "${candidateSummary.tradeCount} trades"))
        return ShortDteBacktestComparisonResult(
            candidate = candidateSummary,
            baselineConfig9 = baselineSummary,
            diffVsConfig9 = diff
        )
    }

    suspend fun runBacktest(
        dataset: ShortDteBacktestDataset,
        request: ShortDteBacktestRunRequest,
        chainPort: ShortDteBacktestChainPort,
        onProgress: ((ShortDteBacktestProgress) -> Unit)? = null
    ): ShortDteBacktestSummary {
        val config = request.config.requireValid()
        val startingEquity = (request.initialEquityOverride?.takeIf { it.isFinite() && it > 0.0 }
            ?: when (config.risk.sizingMode) {
                ShortDteSizingMode.MAX_TRADE_DOLLARS -> config.risk.impliedStrategyEquity(config.accountEquity)
                ShortDteSizingMode.LIVE_BROKERAGE_NLV -> config.accountEquity
            }).coerceAtLeast(100.0)

        val targetSymbols = config.primarySymbols
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()

        val allSeries = LinkedHashMap<String, SymbolSeries>()
        for (sym in targetSymbols) {
            val raw = dataset.symbolCandles(sym)
            if (raw.isNotEmpty()) {
                allSeries[sym] = buildSymbolSeries(sym, raw, config)
            }
        }
        // Also prepare paired symbol series if available in dataset even if not primary.
        for (pairSym in listOf("SPY", "QQQ")) {
            if (!allSeries.containsKey(pairSym)) {
                val raw = dataset.symbolCandles(pairSym)
                if (raw.isNotEmpty()) {
                    allSeries[pairSym] = buildSymbolSeries(pairSym, raw, config)
                }
            }
        }

        val evalStart = dataset.evaluationStartDate()
            ?: dataset.sessionDatesIso.firstOrNull()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val evalEnd = dataset.evaluationEndDate()
            ?: dataset.sessionDatesIso.lastOrNull()?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

        if (allSeries.isEmpty() || evalStart == null || evalEnd == null) {
            return buildEmptySummary(request, dataset, startingEquity, listOf("No bars available for requested symbols"))
        }

        val vixCandles = dataset.vixCandles()
        val vixByEpoch = vixCandles.associateBy { it.epochSeconds }
        val vixVwapSeries = layer2Engine.computeVixIntradayVwap(vixCandles)
        val vixVwapByEpoch = HashMap<Long, Double>(vixCandles.size)
        val vixRisingByEpoch = HashMap<Long, Boolean>(vixCandles.size)
        val vixLookback = config.layer2.vixRisingLookbackBars
        for (i in vixCandles.indices) {
            val ep = vixCandles[i].epochSeconds
            val vwap = vixVwapSeries.values.getOrNull(i)
            if (vwap != null && vwap.isFinite()) vixVwapByEpoch[ep] = vwap
            if (i >= vixLookback) {
                val dCur = ShortDteTradingCalendar.toEtZonedDateTime(ep).toLocalDate()
                val dPrev = ShortDteTradingCalendar.toEtZonedDateTime(vixCandles[i - vixLookback].epochSeconds).toLocalDate()
                vixRisingByEpoch[ep] = dCur == dPrev && vixCandles[i].close > vixCandles[i - vixLookback].close
            }
        }
        val vxnByEpoch = dataset.vxnCandles().associateBy { it.epochSeconds }
        val tickCandles = dataset.tickCandles()
        val tickWindowBars = config.layer2.callTickWindowBars
        val tickCloseByEpoch = HashMap<Long, Double>(tickCandles.size)
        val tickAvgByEpoch = HashMap<Long, Double>(tickCandles.size)
        val tickSessionBuffer = ArrayDeque<Double>()
        var tickCurDate: LocalDate? = null
        for (bar in tickCandles) {
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds)
            val d = zdt.toLocalDate()
            if (d != tickCurDate) {
                tickCurDate = d
                tickSessionBuffer.clear()
            }
            if (bar.close.isFinite()) {
                tickCloseByEpoch[bar.epochSeconds] = bar.close
                tickSessionBuffer.addLast(bar.close)
                while (tickSessionBuffer.size > tickWindowBars) {
                    tickSessionBuffer.removeFirst()
                }
                tickAvgByEpoch[bar.epochSeconds] = tickSessionBuffer.average()
            }
        }

        // Build chronological stream of all bars across primary + paired symbols sorted by (epochSeconds, symbol).
        val allBarRefs = ArrayList<BarRef>()
        for ((sym, ser) in allSeries) {
            for (i in ser.candles.indices) {
                allBarRefs.add(
                    BarRef(
                        symbol = sym,
                        index = i,
                        candle = ser.candles[i],
                        dateEt = ser.dates[i],
                        timeEt = ser.times[i]
                    )
                )
            }
        }
        allBarRefs.sortWith(compareBy<BarRef> { it.candle.epochSeconds }.thenBy { it.symbol })

        val l3 = config.layer3
        val runtimeStates = HashMap<String, SymbolRuntimeState>(allSeries.size)
        for (sym in allSeries.keys) {
            runtimeStates[sym] = SymbolRuntimeState(
                symbol = sym,
                currentDayProfile = IncrementalVolumeProfile(
                    bucketSize = l3.vpBucketSize,
                    valueAreaPct = l3.vpValueAreaPct,
                    hvnStdMult = l3.vpHvnStdMult,
                    lvnStdMult = l3.vpLvnStdMult,
                    lvnPercentile = l3.vpLvnPercentile,
                    proportional = l3.vpUseProportionalDistribution
                ),
                compositeProfile = IncrementalVolumeProfile(
                    bucketSize = l3.vpBucketSize,
                    valueAreaPct = l3.vpValueAreaPct,
                    hvnStdMult = l3.vpHvnStdMult,
                    lvnStdMult = l3.vpLvnStdMult,
                    lvnPercentile = l3.vpLvnPercentile,
                    proportional = l3.vpUseProportionalDistribution
                )
            )
        }

        val setupStateMachines = HashMap<String, ShortDteSetupStateMachine>()
        val riskTracker = ShortDteSessionRiskTracker(
            startOfDayEquity = startingEquity,
            config = config.risk
        )
        val openLedgers = LinkedHashMap<String, ActiveTradeLedger>()
        val closedTrades = mutableListOf<ShortDteBacktestTrade>()
        val equityCurve = mutableListOf<ShortDteEquityPoint>()
        val rejectCounts = LinkedHashMap<String, Int>()
        val warnings = dataset.warnings.toMutableList()

        var equityUsd = startingEquity
        var peakEquityUsd = startingEquity
        var maxDrawdownUsd = 0.0
        var maxDrawdownPct = 0.0
        var histSnapsUsed = 0
        var synthSnapsUsed = 0
        var tradeSeq = 0
        var lastEvalDate: LocalDate? = null
        var currentStreamDate: LocalDate? = null
        var lastVixClose: Double? = null
        var lastVxnClose: Double? = null
        var lastRthVixClose: Double? = null
        var lastRthVxnClose: Double? = null
        val evaluatedSessions = LinkedHashSet<LocalDate>()

        val evalBarCount = allBarRefs.count {
            ShortDteTradingCalendar.isWithinRth(it.timeEt) &&
                !it.dateEt.isBefore(evalStart) &&
                !it.dateEt.isAfter(evalEnd)
        }.coerceAtLeast(1)
        var processedEvalBars = 0
        val progressStride = (evalBarCount / 20).coerceAtLeast(25)

        val commissionPerContract = config.risk.commissionPerContract
        val multiplier = config.risk.contractMultiplier.toDouble()

        fun computeMarkToMarketEquity(
            asOfEpochSeconds: Long,
            vixForIv: Double?,
            vxnForIv: Double?
        ): Double {
            if (openLedgers.isEmpty()) return equityUsd
            var openMarkUsd = 0.0
            for (ledger in openLedgers.values) {
                val pos = ledger.position
                if (pos.remainingContracts <= 0) continue
                val st = runtimeStates[pos.symbol]
                val spot = st?.dayClose ?: st?.priorDayClose ?: pos.longStrike
                val iv = syntheticGenerator.resolveCausalIv(
                    symbol = pos.symbol,
                    vixClose = vixForIv,
                    vxnClose = vxnForIv,
                    priorDailyCloses = st?.priorDailyCloses.orEmpty()
                )
                val mark = chainPort.repricePositionAtSpot(
                    position = pos,
                    spot = spot,
                    asOfEpochSeconds = asOfEpochSeconds,
                    iv = iv,
                    riskFreeRate = config.layer1.riskFreeRate,
                    divYield = config.layer1.historicalDividendYield
                )
                openMarkUsd += max(0.0, mark.markMid + pos.lockedShortCreditPerShare) * pos.remainingContracts * multiplier
            }
            return equityUsd + openMarkUsd
        }

        fun recordEquityPoint(
            epochSeconds: Long,
            dateEt: LocalDate,
            markToMarketEquityUsd: Double = equityUsd
        ) {
            if (markToMarketEquityUsd > peakEquityUsd) peakEquityUsd = markToMarketEquityUsd
            val ddUsd = max(0.0, peakEquityUsd - markToMarketEquityUsd)
            val ddPct = if (peakEquityUsd > 0.0) (ddUsd / peakEquityUsd) * 100.0 else 0.0
            if (ddUsd > maxDrawdownUsd) maxDrawdownUsd = ddUsd
            if (ddPct > maxDrawdownPct) maxDrawdownPct = ddPct
            equityCurve.add(
                ShortDteEquityPoint(
                    epochSeconds = epochSeconds,
                    sessionDateIso = dateEt.toString(),
                    equityUsd = sanitizeFinite(markToMarketEquityUsd),
                    drawdownPct = sanitizeFinite(ddPct),
                    cumulativeNetPnlUsd = sanitizeFinite(markToMarketEquityUsd - startingEquity)
                )
            )
        }

        fun closeLedger(
            ledger: ActiveTradeLedger,
            exitEpochSeconds: Long,
            exitPricePerShare: Double,
            exitReason: String,
            isFullStop: Boolean,
            chargeExitCommission: Boolean
        ) {
            val pos = ledger.position
            val qty = pos.remainingContracts
            if (qty <= 0) return
            val realizedExitPerShare = max(0.0, exitPricePerShare)
            val proceeds = realizedExitPerShare * qty * multiplier
            val closeComm = if (chargeExitCommission) {
                qty * ledger.legCount * commissionPerContract
            } else {
                0.0
            }
            ledger.totalExitProceedsUsd += proceeds
            ledger.totalExitContracts += qty
            ledger.totalCommissionsUsd += closeComm
            pos.remainingContracts = 0

            val grossPnl = ledger.totalExitProceedsUsd - ledger.totalEntryNotionalUsd
            val netPnl = grossPnl - ledger.totalCommissionsUsd
            equityUsd += (proceeds - closeComm)

            riskTracker.recordTradeClose(
                direction = pos.direction,
                realizedPnlUsd = netPnl,
                isFullStop = isFullStop
            )

            val avgExit = if (ledger.totalExitContracts > 0) {
                ledger.totalExitProceedsUsd / (ledger.totalExitContracts * multiplier)
            } else {
                0.0
            }
            val retPct = if (ledger.totalEntryNotionalUsd > 0.0) {
                (netPnl / ledger.totalEntryNotionalUsd) * 100.0
            } else {
                0.0
            }
            closedTrades.add(
                ShortDteBacktestTrade(
                    tradeId = pos.tradeId,
                    symbol = pos.symbol,
                    vehicle = pos.vehicle,
                    direction = pos.direction,
                    setupType = ledger.setupType,
                    structure = ledger.initialStructure,
                    entryEpochSeconds = pos.entryTimestampEpochSeconds,
                    exitEpochSeconds = exitEpochSeconds,
                    entryDateIso = ledger.entryDateIso,
                    exitDateIso = sessionDateIsoEt(exitEpochSeconds),
                    expirationIso = pos.expiration.toString(),
                    dteCalendarAtEntry = pos.dteAtEntry,
                    dteTradingAtEntry = pos.dteTradingAtEntry ?: 0,
                    longStrike = pos.longStrike,
                    shortStrike = pos.shortStrike,
                    longOptionSymbol = pos.longOptionSymbol,
                    shortOptionSymbol = pos.shortOptionSymbol,
                    initialContracts = pos.initialContracts,
                    entryFillPrice = sanitizeFinite(pos.entryFillPrice),
                    avgExitPrice = sanitizeFinite(avgExit),
                    grossPnlUsd = sanitizeFinite(grossPnl),
                    commissionsUsd = sanitizeFinite(ledger.totalCommissionsUsd),
                    netPnlUsd = sanitizeFinite(netPnl),
                    returnPct = sanitizeFinite(retPct),
                    exitReason = exitReason,
                    isFullStop = isFullStop,
                    t1Done = pos.t1Done,
                    t2Done = pos.t2Done,
                    runnerLockActive = pos.runnerLockActive,
                    mfePct = sanitizeFinite(pos.mfePct),
                    maePct = sanitizeFinite(pos.maePct),
                    entryChainOrigin = ledger.entryChainOrigin,
                    driverTag = ledger.driverTag
                )
            )
            openLedgers.remove(pos.symbol)
        }

        fun applyPartialClose(
            ledger: ActiveTradeLedger,
            contractsToClose: Int,
            exitPricePerShare: Double
        ) {
            val pos = ledger.position
            val qty = contractsToClose.coerceIn(0, pos.remainingContracts)
            if (qty <= 0) return
            val proceeds = max(0.0, exitPricePerShare) * qty * multiplier
            val comm = qty * ledger.legCount * commissionPerContract
            ledger.totalExitProceedsUsd += proceeds
            ledger.totalExitContracts += qty
            ledger.totalCommissionsUsd += comm
            equityUsd += (proceeds - comm)
        }

        fun bumpReject(reason: String) {
            val key = reason.substringBefore('(').substringBefore(':').trim().ifEmpty { "REJECTED" }
            rejectCounts[key] = (rejectCounts[key] ?: 0) + 1
        }

        // Main chronological replay loop
        for (ref in allBarRefs) {
            currentCoroutineContext().ensureActive()

            val sym = ref.symbol
            val series = allSeries[sym] ?: continue
            val state = runtimeStates[sym] ?: continue
            val bar = ref.candle
            val barCloseEpoch = bar.epochSeconds + BAR_5M_SECONDS

            vixByEpoch[bar.epochSeconds]?.close?.takeIf { it.isFinite() && it > 0.0 }?.let {
                lastVixClose = it
            }
            vxnByEpoch[bar.epochSeconds]?.close?.takeIf { it.isFinite() && it > 0.0 }?.let {
                lastVxnClose = it
            }

            if (currentStreamDate != ref.dateEt) {
                currentStreamDate = ref.dateEt
                for (rt in runtimeStates.values) {
                    rt.onNewSession(
                        newDate = ref.dateEt,
                        l3Bucket = l3.vpBucketSize,
                        l3VaPct = l3.vpValueAreaPct,
                        l3Hvn = l3.vpHvnStdMult,
                        l3LvnStd = l3.vpLvnStdMult,
                        l3LvnPct = l3.vpLvnPercentile,
                        l3Prop = l3.vpUseProportionalDistribution,
                        maxIvSessions = l3.ivRankLookbackSessions
                    )
                }
            }

            if (!ShortDteTradingCalendar.isWithinRth(ref.timeEt)) {
                // Capture overnight highs/lows (18:00 prior day - 09:29:59 ET)
                if (ref.timeEt.hour >= 18) {
                    state.recordEveningOvernightBar(bar)
                } else if (ref.timeEt.isBefore(ShortDteTradingCalendar.RTH_OPEN)) {
                    state.recordOvernightBar(bar)
                }
                continue
            }

            val inEvalWindow = !ref.dateEt.isBefore(evalStart) && !ref.dateEt.isAfter(evalEnd)
            val includeInComposite = series.compositeStartDate == null || !ref.dateEt.isBefore(series.compositeStartDate)

            if (!inEvalWindow) {
                // Warmup strictly prior to evalStart: update profiles, daily closes, and daily 1-DTE ATM IVs.
                state.recordRthBar(bar, ref.timeEt, includeInComposite)
                if (state.lastKnownSessionAtmIv == null && ref.timeEt >= LocalTime.of(9, 45)) {
                    val warmIv = syntheticGenerator.resolveCausalIv(
                        symbol = sym,
                        vixClose = lastVixClose,
                        vxnClose = lastVxnClose,
                        priorDailyCloses = state.priorDailyCloses
                    )
                    state.lastKnownSessionAtmIv = warmIv
                }
                continue
            }

            // Global session rollover on evaluation days
            if (lastEvalDate != ref.dateEt) {
                val prevEvalDate = lastEvalDate
                val eodEpoch = ShortDteTradingCalendar.toEpochSeconds(prevEvalDate ?: ref.dateEt, LocalTime.of(16, 0))
                val eodMtm = if (openLedgers.isEmpty()) {
                    equityUsd
                } else {
                    computeMarkToMarketEquity(eodEpoch, lastRthVixClose, lastRthVxnClose)
                }
                if (prevEvalDate != null) {
                    recordEquityPoint(
                        epochSeconds = eodEpoch,
                        dateEt = prevEvalDate,
                        markToMarketEquityUsd = eodMtm
                    )
                }
                lastEvalDate = ref.dateEt
                evaluatedSessions.add(ref.dateEt)
                riskTracker.resetDay(eodMtm)
                setupStateMachines.values.forEach { it.resetSession() }
            }

            vixByEpoch[bar.epochSeconds]?.close?.takeIf { it.isFinite() && it > 0.0 }?.let {
                lastRthVixClose = it
            }
            vxnByEpoch[bar.epochSeconds]?.close?.takeIf { it.isFinite() && it > 0.0 }?.let {
                lastRthVxnClose = it
            }

            processedEvalBars++
            if (onProgress != null && (processedEvalBars == 1 || processedEvalBars % progressStride == 0)) {
                val frac = (processedEvalBars.toFloat() / evalBarCount.toFloat()).coerceIn(0f, 1f)
                onProgress(
                    ShortDteBacktestProgress(
                        stage = "Simulating ${request.profileName}",
                        fraction = frac,
                        detail = ref.dateEt.toString()
                    )
                )
            }

            // Record the just-closed 5m bar BEFORE snapshotting liquidity so ORB/IB/gaps include it.
            val prevBar = if (ref.index > 0) series.candles[ref.index - 1] else bar
            val prevDate = if (ref.index > 0) series.dates[ref.index - 1] else ref.dateEt
            val vwapPoint = series.vwapBands[ref.index]
            val rvolVal = series.rvolSeries[ref.index].takeIf { it.isFinite() } ?: 1.0
            state.recordRthBar(bar, ref.timeEt, includeInComposite)
            val liquidity = state.snapshotLiquidity(
                asOfEpochSeconds = barCloseEpoch,
                dateEt = ref.dateEt,
                timeEt = ShortDteTradingCalendar.toEtZonedDateTime(barCloseEpoch).toLocalTime(),
                gapMinPct = config.layer2.gapMinPct
            )

            // Only trade / manage positions on configured primary symbols.
            if (sym !in targetSymbols) continue

            val barCloseEt = ShortDteTradingCalendar.toEtZonedDateTime(barCloseEpoch)
            val calendarGate = layer1Engine.evaluateCalendarGates(barCloseEpoch, config)
            val currentMtmEquity = computeMarkToMarketEquity(barCloseEpoch, lastVixClose, lastVxnClose)
            val execSym = layer3Engine.resolveExecutionSymbol(
                symbol = sym,
                vehicle = config.executionVehicle,
                accountEquity = currentMtmEquity,
                largeAccountSpxThreshold = l3.largeAccountSpxThreshold
            )
            val resolvedIv = syntheticGenerator.resolveCausalIv(
                symbol = sym,
                vixClose = lastVixClose,
                vxnClose = lastVxnClose,
                priorDailyCloses = state.priorDailyCloses
            )
            if (state.lastKnownSessionAtmIv == null) {
                state.lastKnownSessionAtmIv = resolvedIv
            }

            val resolvedChain = chainPort.resolveChain(
                symbol = sym,
                executionSymbol = execSym,
                asOfEpochSeconds = barCloseEpoch,
                spot = bar.close,
                vixClose = lastVixClose,
                vxnClose = lastVxnClose,
                priorDailyCloses = state.priorDailyCloses,
                riskFreeRate = config.layer1.riskFreeRate,
                divYield = config.layer1.historicalDividendYield
            )
            if (resolvedChain.origin == ShortDteChainSnapshotOrigin.HISTORICAL_IMPORT) {
                histSnapsUsed++
            } else {
                synthSnapsUsed++
            }
            val chain = resolvedChain.chain

            // 1. Open Position Management Branch
            val openLedger = openLedgers[sym]
            if (openLedger != null) {
                val pos = openLedger.position

                // 1a. Expiration Settlement ($0.00 closing commission)
                val isExpired = ref.dateEt.isAfter(pos.expiration) ||
                    (ref.dateEt == pos.expiration && !barCloseEt.toLocalTime().isBefore(ShortDteTradingCalendar.RTH_CLOSE))
                if (isExpired) {
                    val longIntr = if (pos.isCall) max(0.0, bar.close - pos.longStrike) else max(0.0, pos.longStrike - bar.close)
                    val shortIntr = pos.shortStrike?.let { sk ->
                        if (pos.isCall) max(0.0, bar.close - sk) else max(0.0, sk - bar.close)
                    } ?: 0.0
                    val settleValue = max(0.0, longIntr - shortIntr)
                    closeLedger(
                        ledger = openLedger,
                        exitEpochSeconds = barCloseEpoch,
                        exitPricePerShare = settleValue + pos.lockedShortCreditPerShare,
                        exitReason = "EXPIRATION_SETTLEMENT",
                        isFullStop = false,
                        chargeExitCommission = false
                    )
                    continue
                }

                // 1b. Intrabar adverse 5m-wick Black-Scholes stop repricing
                if (config.risk.historicalIntrabarBsReprice) {
                    val adverseSpot = if (pos.direction == TradeDirection.PUT) bar.high else bar.low
                    val wickEpoch = barCloseEpoch - 1L
                    val wickMark = chainPort.repricePositionAtSpot(
                        position = pos,
                        spot = adverseSpot,
                        asOfEpochSeconds = wickEpoch,
                        iv = resolvedIv,
                        riskFreeRate = config.layer1.riskFreeRate,
                        divYield = config.layer1.historicalDividendYield
                    )
                    val wickStop = lifecycleEngine.evaluateThreeLayerStops(
                        position = pos,
                        asOfEpochSeconds = wickEpoch,
                        currentMarkMid = wickMark.markMid,
                        currentBid = wickMark.bid,
                        spot5mClose = null,
                        is5mBarClose = false,
                        executionVehicle = config.executionVehicle,
                        calendarGate = calendarGate,
                        config = config.risk,
                        updateExcursions = false
                    )
                    val allowWickLayer = wickStop.triggered && when (wickStop.layer) {
                        StopLayer.HARD_PREMIUM_STOP -> true
                        StopLayer.PROFIT_RATCHET_STOP -> true
                        StopLayer.BREAKEVEN_STOP -> config.risk.intrabarBreakevenStop
                        else -> false
                    }
                    if (allowWickLayer) {
                        val effectiveExit = wickStop.exitLimitPrice + pos.lockedShortCreditPerShare
                        closeLedger(
                            ledger = openLedger,
                            exitEpochSeconds = wickEpoch,
                            exitPricePerShare = effectiveExit,
                            exitReason = "${wickStop.layer.name}_WICK",
                            isFullStop = wickStop.isFullStop,
                            chargeExitCommission = true
                        )
                        continue
                    }
                }

                // 1c. Closed-5m mark (fallback to BS reprice when leg missing from imported snapshot)
                val (markMid, markBid) = resolvePositionMarkWithBsFallback(
                    position = pos,
                    chain = chain,
                    spot = bar.close,
                    asOfEpochSeconds = barCloseEpoch,
                    iv = resolvedIv,
                    chainPort = chainPort,
                    config = config
                )

                val stopDecision = lifecycleEngine.evaluateThreeLayerStops(
                    position = pos,
                    asOfEpochSeconds = barCloseEpoch,
                    currentMarkMid = markMid,
                    currentBid = markBid,
                    spot5mClose = bar.close,
                    is5mBarClose = true,
                    executionVehicle = config.executionVehicle,
                    calendarGate = calendarGate,
                    config = config.risk,
                    updateExcursions = true
                )
                if (stopDecision.triggered) {
                    val effectiveExit = stopDecision.exitLimitPrice + pos.lockedShortCreditPerShare
                    closeLedger(
                        ledger = openLedger,
                        exitEpochSeconds = barCloseEpoch,
                        exitPricePerShare = effectiveExit,
                        exitReason = stopDecision.layer.name,
                        isFullStop = stopDecision.isFullStop,
                        chargeExitCommission = true
                    )
                    continue
                }

                val scaleAction = lifecycleEngine.evaluateProfitScaling(
                    position = pos,
                    currentMarkMid = markMid,
                    spotPrice = bar.close,
                    config = config.risk
                )
                if (scaleAction != null) {
                    val closeQty = scaleAction.contractsToClose
                    if (closeQty > 0) {
                        val fillExit = max(0.01, markBid) + pos.lockedShortCreditPerShare
                        if (closeQty >= pos.remainingContracts) {
                            if (scaleAction.tranche == ScaleTranche.T1) pos.t1Done = true
                            if (scaleAction.tranche == ScaleTranche.T2) pos.t2Done = true
                            if (scaleAction.moveStopToBreakeven) pos.breakevenStopActive = true
                            closeLedger(
                                ledger = openLedger,
                                exitEpochSeconds = barCloseEpoch,
                                exitPricePerShare = fillExit,
                                exitReason = "${scaleAction.tranche.name}_TARGET",
                                isFullStop = false,
                                chargeExitCommission = true
                            )
                            continue
                        } else {
                            applyPartialClose(openLedger, closeQty, fillExit)
                            lifecycleEngine.applyScaleOutFill(pos, scaleAction, closeQty)
                        }
                    } else {
                        lifecycleEngine.applyScaleOutFill(pos, scaleAction, 0)
                    }
                }

                lifecycleEngine.armProfitRatchetIfEligible(pos, config.risk)

                val lockOrder = lifecycleEngine.evaluateFreeSpreadRunnerLock(
                    position = pos,
                    currentLongMark = markMid,
                    chain = chain,
                    config = config.risk
                )
                if (lockOrder != null) {
                    lifecycleEngine.applyRunnerLockFill(pos, lockOrder, lockOrder.shortLegBid)
                    val lockComm = lockOrder.contracts * commissionPerContract
                    openLedger.totalCommissionsUsd += lockComm
                    openLedger.legCount = 2
                    equityUsd -= lockComm
                }
                continue
            }

            // 2. New Signal & Entry Branch (when flat on this symbol)
            val setupSm = setupStateMachines.getOrPut(sym) {
                ShortDteSetupStateMachine(config = config.layer2, signalEngine = layer2Engine)
            }
            val pairedSym = when (sym) {
                "SPY" -> "QQQ"
                "QQQ" -> "SPY"
                else -> null
            }
            val pairedSeries = pairedSym?.let { allSeries[it] }
            val pairedIdx = pairedSeries?.barsByEpoch?.get(bar.epochSeconds)
            val pairedSpot = pairedIdx?.let { pairedSeries.candles[it].close }
            val pairedVwap = pairedIdx?.let { pairedSeries.vwapBands[it].intradayVwap }?.takeIf { it.isFinite() }
            val pairedState = pairedSym?.let { runtimeStates[it] }

            val profileReclaim = layer2Engine.resolveProfileAndReclaimContext(
                spot = bar.close,
                priorVolumeProfileHvns = state.priorProfile.hvns,
                liquidity = liquidity,
                pairedPdl = pairedState?.priorDayLow,
                config = config.layer2
            )

            val avwapA = series.rollingAvwaps?.get(ref.index)?.avwapMacroHighA?.takeIf { it.isFinite() }
                ?: series.fixedAvwapA?.get(ref.index)?.takeIf { it.isFinite() }
            val avwapB = series.rollingAvwaps?.get(ref.index)?.avwapClimaxLowB?.takeIf { it.isFinite() }
                ?: series.fixedAvwapB?.get(ref.index)?.takeIf { it.isFinite() }
            val avwapC = series.rollingAvwaps?.get(ref.index)?.avwapLowerHighC?.takeIf { it.isFinite() }
                ?: series.fixedAvwapC?.get(ref.index)?.takeIf { it.isFinite() }
            val climaxLowB = series.rollingAvwaps?.get(ref.index)?.climaxLowBPrice?.takeIf { it.isFinite() }
                ?: series.fixedClimaxLowBPrice

            val barCtx = ClosedBarContext(
                symbol = sym,
                barTimestampEpochSeconds = barCloseEpoch,
                isClosedBar = true,
                open5m = bar.open,
                high5m = bar.high,
                low5m = bar.low,
                close5m = bar.close,
                volume5m = bar.volume.toDouble(),
                prevOpen5m = if (prevDate == ref.dateEt) prevBar.open else bar.open,
                prevHigh5m = if (prevDate == ref.dateEt) prevBar.high else bar.high,
                prevLow5m = if (prevDate == ref.dateEt) prevBar.low else bar.low,
                prevClose5m = if (prevDate == ref.dateEt) prevBar.close else bar.close,
                rvol5m = rvolVal,
                intradayVwap = vwapPoint.intradayVwap,
                vwapPlus1 = vwapPoint.vwapPlus1,
                vwapMinus1 = vwapPoint.vwapMinus1,
                vwapPlus2 = vwapPoint.vwapPlus2,
                vwapMinus2 = vwapPoint.vwapMinus2,
                liquidity = liquidity,
                avwapMacroHighA = avwapA,
                avwapClimaxLowB = avwapB,
                avwapLowerHighC = avwapC,
                climaxLowBPrice = climaxLowB,
                upperHvnEdge = profileReclaim.upperHvnEdge,
                pairedSpot = pairedSpot,
                pairedVwap = pairedVwap,
                pairedReclaimPivot = profileReclaim.pairedReclaimPivot,
                primaryReclaimPivot = profileReclaim.primaryReclaimPivot,
                vixClose = lastVixClose,
                vixVwap = vixVwapByEpoch[bar.epochSeconds],
                vixRising2Bars = vixRisingByEpoch[bar.epochSeconds] ?: false,
                tickClose = tickCloseByEpoch[bar.epochSeconds],
                tick3BarAvg = tickAvgByEpoch[bar.epochSeconds]
            )

            val emittedSignals = setupSm.evaluateBar(barCtx)
            if (emittedSignals.isEmpty()) continue

            val gexState = layer1Engine.computeGexProfile(
                chain = chain,
                asOfEpochSeconds = barCloseEpoch,
                config = config.layer1,
                vixValue = lastVixClose
            )
            val (emIv, straddleMap) = layer1Engine.extractChainEmInputs(
                chain = chain,
                spot = bar.close,
                asOfDate = ref.dateEt,
                fallbackIv = resolvedIv
            )
            val priorClose = liquidity.pdc ?: bar.close
            val emEnvelopes = layer1Engine.computeExpectedMoveEnvelopes(
                priorClose = priorClose.coerceAtLeast(0.01),
                ivAtm = emIv,
                horizons = listOf(1.0),
                atmStraddleMidByHorizon = straddleMap,
                config = config.layer1
            )
            val em1Day = emEnvelopes[1.0]?.em1Sigma ?: 0.0
            val compProfile = state.compositeProfile.snapshot()
            val eightySig = if (state.priorProfile.vah > state.priorProfile.valPrice &&
                state.dayOpen != null &&
                state.closed30mCloses.size >= 2
            ) {
                layer3Engine.evaluate80PercentRule(
                    priorVal = state.priorProfile.valPrice,
                    priorVah = state.priorProfile.vah,
                    todayRthOpen = state.dayOpen!!,
                    closed30mCloses = state.closed30mCloses
                )
            } else {
                null
            }
            val entryIvRank = layer1Engine.computeIvRank(
                currentAtmIv = emIv,
                priorSessionAtmIvs = state.priorSessionAtmIvs,
                lookback = l3.ivRankLookbackSessions,
                minPeriods = l3.ivRankMinPeriods
            )

            for (sig in emittedSignals) {
                val l1Verdict = layer1Engine.evaluateEntryRegimeGates(
                    direction = sig.direction,
                    spotPrice = bar.close,
                    gexState = gexState,
                    vixValue = lastVixClose,
                    config = config.layer1
                )
                if (!l1Verdict.passed) {
                    bumpReject(l1Verdict.rejectReason ?: "LAYER1_REJECTED")
                    continue
                }

                val macroLevels = buildList {
                    if (climaxLowB != null) add(climaxLowB)
                    if (liquidity.pdl != null) add(liquidity.pdl)
                    if (liquidity.pdh != null) add(liquidity.pdh)
                }
                val symAnchors = config.anchorPivots[sym]
                val fibFlag = if (symAnchors != null) {
                    layer3Engine.computeFibConfluence(
                        candidateLevels = listOf(bar.close),
                        anchors = symAnchors,
                        activeStructuralLevels = buildList {
                            addAll(compProfile.lvns)
                            if (vwapPoint.intradayVwap.isFinite()) add(vwapPoint.intradayVwap)
                            add(priorClose + em1Day)
                            add(priorClose - em1Day)
                            if (avwapB != null) add(avwapB)
                        },
                        enabled = config.optionalFibTiebreakerEnabled,
                        ratios = l3.fibRatios,
                        tolerancePct = l3.fibConfluenceTolerancePct
                    )
                } else {
                    false
                }

                val ladder = layer3Engine.buildTargetLadder(
                    direction = sig.direction,
                    spot = bar.close,
                    em1Sigma = em1Day,
                    priorProfile = state.priorProfile,
                    compositeProfile = compProfile,
                    gexState = gexState,
                    eightyPctSignal = eightySig,
                    macroLevels = macroLevels,
                    fibConfluenceFlag = fibFlag,
                    config = l3,
                    layer1Config = config.layer1
                )
                if (ladder == null) {
                    bumpReject("TARGET_LADDER_REJECTED")
                    continue
                }
                if (ladder.driverTag == DriverTag.INSIDE_HVN && !config.shadowModeLogInsideHvn) {
                    bumpReject("INSIDE_HVN")
                    continue
                }
                if (sig.direction == TradeDirection.PUT && l3.requirePutGexWallMagnet && !ladder.hasGexWallMagnet) {
                    bumpReject("NO_GEX_WALL_MAGNET")
                    continue
                }

                val selection = layer3Engine.selectOptionContractWithReason(
                    symbol = sym,
                    direction = sig.direction,
                    chain = chain,
                    asOfEpochSeconds = barCloseEpoch,
                    config = config,
                    calendarGate = calendarGate,
                    vixValue = lastVixClose,
                    entryIvRank = entryIvRank,
                    atmIv = emIv,
                    targetT2 = ladder.t2,
                    spotPrice = bar.close,
                    chartInvalidationLevel = sig.chartInvalidationLevel,
                    accountEquity = currentMtmEquity
                )
                val plan = selection.plan
                if (plan == null) {
                    bumpReject(selection.rejectReason.ifBlank { "OPTION_SELECTION_REJECTED" })
                    continue
                }

                val isAPlus = (ladder.driverTag == DriverTag.AVWAP_LIQ_LVN ||
                    ladder.driverTag == DriverTag.AVWAP_LIQ_LVN_WALL_MAGNET) && ladder.traversesLvn
                val tGate = layer3Engine.evaluateTimeGate(
                    asOfEpochSeconds = barCloseEpoch,
                    dteCalendar = plan.dteCalendar,
                    dteTradingSessions = plan.dteTradingSessions,
                    executionVehicle = config.executionVehicle,
                    isAPlusLvnAvwap = isAPlus,
                    hasGexWallMagnet = ladder.hasGexWallMagnet,
                    calendarGate = calendarGate,
                    config = config.risk
                )
                if (!tGate.entriesAllowed) {
                    bumpReject(tGate.window.name)
                    continue
                }

                val riskVerdict = riskTracker.canOpenTrade(sig.direction)
                if (!riskVerdict.allowed) {
                    bumpReject(riskVerdict.reason)
                    continue
                }

                val sizingEquity = when (config.risk.sizingMode) {
                    ShortDteSizingMode.MAX_TRADE_DOLLARS -> startingEquity
                    ShortDteSizingMode.LIVE_BROKERAGE_NLV -> currentMtmEquity
                }
                val sizing = layer3Engine.computeAsymmetricPositionSize(
                    accountEquity = sizingEquity,
                    direction = sig.direction,
                    gexRegime = gexState.regime,
                    entryLimitPrice = plan.entryLimitPrice,
                    config = config,
                    hasGexWallMagnet = ladder.hasGexWallMagnet
                )
                if (!sizing.accepted || sizing.contracts < 1) {
                    bumpReject(sizing.reason)
                    continue
                }

                val spec = plan.positionSpec
                val longLeg = spec.legs.firstOrNull() ?: continue
                val shortLeg = spec.legs.getOrNull(1)
                val legCount = spec.legs.size.coerceAtLeast(1)
                val entryNotional = plan.entryLimitPrice * sizing.contracts * multiplier
                val entryComm = sizing.contracts * legCount * commissionPerContract
                if (equityUsd < entryNotional + entryComm) {
                    bumpReject("INSUFFICIENT_EQUITY")
                    continue
                }
                equityUsd -= (entryNotional + entryComm)
                setupSm.markSignalAccepted(sig, ref.dateEt.toString())

                tradeSeq++
                val pos = OpenShortDtePosition(
                    tradeId = "bt_$tradeSeq",
                    symbol = sym,
                    vehicle = plan.executionSymbol,
                    direction = spec.direction,
                    entryTimestampEpochSeconds = barCloseEpoch,
                    dteAtEntry = plan.dteCalendar,
                    isCall = spec.direction == TradeDirection.CALL,
                    longStrike = spec.longStrike,
                    longOptionSymbol = longLeg.contract.symbol,
                    expiration = spec.expiration,
                    entryFillPrice = plan.entryLimitPrice,
                    initialContracts = sizing.contracts,
                    remainingContracts = sizing.contracts,
                    chartInvalidationLevel = sig.chartInvalidationLevel,
                    t1Price = ladder.t1,
                    t2Price = ladder.t2,
                    shortStrike = spec.shortStrike,
                    shortOptionSymbol = shortLeg?.contract?.symbol,
                    maxHoldMinutes = plan.intendedMaxHoldMinutes,
                    dteTradingAtEntry = plan.dteTradingSessions
                )
                openLedgers[sym] = ActiveTradeLedger(
                    position = pos,
                    setupType = sig.setupType,
                    initialStructure = spec.structure,
                    entryChainOrigin = resolvedChain.origin,
                    driverTag = ladder.driverTag,
                    entryDateIso = ref.dateEt.toString(),
                    totalEntryNotionalUsd = entryNotional,
                    totalCommissionsUsd = entryComm,
                    legCount = legCount
                )
                break
            }
        }

        // Close any still-open positions at END_OF_WINDOW_MARK
        val finalDate = lastEvalDate ?: evalEnd
        val finalEpoch = ShortDteTradingCalendar.toEpochSeconds(finalDate, LocalTime.of(16, 0))
        val remainingLedgers = openLedgers.values.toList()
        for (ledger in remainingLedgers) {
            val pos = ledger.position
            val lastSpot = runtimeStates[pos.symbol]?.dayClose
                ?: runtimeStates[pos.symbol]?.priorDayClose
                ?: pos.longStrike
            val iv = syntheticGenerator.resolveCausalIv(
                symbol = pos.symbol,
                vixClose = lastVixClose,
                vxnClose = lastVxnClose,
                priorDailyCloses = runtimeStates[pos.symbol]?.priorDailyCloses.orEmpty()
            )
            val mark = chainPort.repricePositionAtSpot(
                position = pos,
                spot = lastSpot,
                asOfEpochSeconds = finalEpoch,
                iv = iv,
                riskFreeRate = config.layer1.riskFreeRate,
                divYield = config.layer1.historicalDividendYield
            )
            closeLedger(
                ledger = ledger,
                exitEpochSeconds = finalEpoch,
                exitPricePerShare = mark.markMid + pos.lockedShortCreditPerShare,
                exitReason = "END_OF_WINDOW_MARK",
                isFullStop = false,
                chargeExitCommission = false
            )
        }

        if (lastEvalDate != null) {
            recordEquityPoint(epochSeconds = finalEpoch, dateEt = finalDate, markToMarketEquityUsd = equityUsd)
        }

        return buildSummary(
            request = request,
            dataset = dataset,
            startingEquityUsd = startingEquity,
            endingEquityUsd = equityUsd,
            maxDrawdownUsd = maxDrawdownUsd,
            maxDrawdownPct = maxDrawdownPct,
            sessionsEvaluated = evaluatedSessions.size,
            evalStart = evalStart,
            evalEnd = evalEnd,
            histSnapsUsed = histSnapsUsed,
            synthSnapsUsed = synthSnapsUsed,
            equityCurve = equityCurve,
            trades = closedTrades,
            rejectReasonCounts = rejectCounts,
            warnings = warnings
        )
    }

    private fun buildSymbolSeries(
        symbol: String,
        rawCandles: List<ChartCandle>,
        config: InstitutionalShortDteConfig
    ): SymbolSeries {
        val sorted = rawCandles.sortedBy { it.epochSeconds }.distinctBy { it.epochSeconds }
        val dates = ArrayList<LocalDate>(sorted.size)
        val times = ArrayList<LocalTime>(sorted.size)
        val byEpoch = HashMap<Long, Int>(sorted.size)
        for (i in sorted.indices) {
            val zdt = ShortDteTradingCalendar.toEtZonedDateTime(sorted[i].epochSeconds)
            dates.add(zdt.toLocalDate())
            times.add(zdt.toLocalTime())
            byEpoch[sorted[i].epochSeconds] = i
        }
        val vwapBands = layer2Engine.computeIntradayVwapBands(sorted)
        val rvolSeries = layer2Engine.computeRvol5m(
            candles5m = sorted,
            lookbackSessions = config.layer2.rvolLookbackSessions,
            minPeriods = config.layer2.rvolMinPeriods
        )
        val symAnchors = config.anchorPivots[symbol]
        val rollingLb = config.layer2.rollingAnchorLookbackSessions
        val rollingAvwaps: List<RollingAvwapPoint>?
        val fixedA: List<Double>?
        val fixedB: List<Double>?
        val fixedC: List<Double>?
        val compositeStart: LocalDate?
        val fixedClimaxLowB: Double?
        if (rollingLb != null) {
            rollingAvwaps = layer2Engine.computeRollingMultiAnchorAvwaps(sorted, rollingLb)
            fixedA = null
            fixedB = null
            fixedC = null
            compositeStart = null
            fixedClimaxLowB = null
        } else if (symAnchors != null) {
            val (a, b, c) = layer2Engine.computeMultiAnchorAvwaps(sorted, symAnchors)
            rollingAvwaps = null
            fixedA = a
            fixedB = b
            fixedC = c
            compositeStart = runCatching { LocalDate.parse(symAnchors.macroHighA.date.trim().take(10)) }.getOrNull()
            fixedClimaxLowB = symAnchors.climaxLowB.price
        } else {
            rollingAvwaps = null
            fixedA = null
            fixedB = null
            fixedC = null
            compositeStart = null
            fixedClimaxLowB = null
        }

        return SymbolSeries(
            symbol = symbol,
            candles = sorted,
            dates = dates,
            times = times,
            vwapBands = vwapBands,
            rvolSeries = rvolSeries,
            rollingAvwaps = rollingAvwaps,
            fixedAvwapA = fixedA,
            fixedAvwapB = fixedB,
            fixedAvwapC = fixedC,
            compositeStartDate = compositeStart,
            fixedClimaxLowBPrice = fixedClimaxLowB,
            barsByEpoch = byEpoch
        )
    }

    private fun resolvePositionMarkWithBsFallback(
        position: OpenShortDtePosition,
        chain: ParsedOptionChain,
        spot: Double,
        asOfEpochSeconds: Long,
        iv: Double,
        chainPort: ShortDteBacktestChainPort,
        config: InstitutionalShortDteConfig
    ): Pair<Double, Double> {
        val canFallbackByStrike = chain.symbol.isBlank() ||
            ShortDteOccRootValidator.matchesUnderlying(chain.symbol, position.vehicle.ifBlank { position.symbol })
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
        val shortQ = if (shortStrike != null) {
            position.shortOptionSymbol?.let { occ ->
                chain.contracts.firstOrNull { it.symbol == occ }
            } ?: if (canFallbackByStrike) {
                chain.contracts.firstOrNull {
                    it.isCall == position.isCall &&
                        it.expirationDate == position.expiration &&
                        abs(it.strike - shortStrike) <= 1e-6
                }
            } else {
                null
            }
        } else {
            null
        }
        val needBs = longQ == null || (shortStrike != null && shortQ == null)
        if (!needBs) {
            return if (shortQ != null) {
                max(0.01, longQ!!.mid - shortQ.mid) to max(0.01, longQ.bid - shortQ.ask)
            } else {
                max(0.01, longQ!!.mid) to max(0.01, longQ.bid)
            }
        }
        val reprice = chainPort.repricePositionAtSpot(
            position = position,
            spot = spot,
            asOfEpochSeconds = asOfEpochSeconds,
            iv = iv,
            riskFreeRate = config.layer1.riskFreeRate,
            divYield = config.layer1.historicalDividendYield
        )
        return reprice.markMid to reprice.bid
    }

    private fun buildSummary(
        request: ShortDteBacktestRunRequest,
        dataset: ShortDteBacktestDataset,
        startingEquityUsd: Double,
        endingEquityUsd: Double,
        maxDrawdownUsd: Double,
        maxDrawdownPct: Double,
        sessionsEvaluated: Int,
        evalStart: LocalDate,
        evalEnd: LocalDate,
        histSnapsUsed: Int,
        synthSnapsUsed: Int,
        equityCurve: List<ShortDteEquityPoint>,
        trades: List<ShortDteBacktestTrade>,
        rejectReasonCounts: Map<String, Int>,
        warnings: List<String>
    ): ShortDteBacktestSummary {
        val tradeCount = trades.size
        val wins = trades.filter { it.netPnlUsd > 0.0 }
        val losses = trades.filter { it.netPnlUsd <= 0.0 }
        val grossPnl = trades.sumOf { it.grossPnlUsd }
        val totalComm = trades.sumOf { it.commissionsUsd }
        val netPnl = endingEquityUsd - startingEquityUsd
        val totalReturnPct = if (startingEquityUsd > 0.0) (netPnl / startingEquityUsd) * 100.0 else 0.0
        val winRatePct = if (tradeCount > 0) (wins.size.toDouble() / tradeCount) * 100.0 else 0.0
        val sumWins = wins.sumOf { it.netPnlUsd }
        val sumLossesAbs = losses.sumOf { abs(it.netPnlUsd) }
        val profitFactor = when {
            sumLossesAbs > 1e-9 -> min(99.99, sumWins / sumLossesAbs)
            sumWins > 0.0 -> 99.99
            else -> 0.0
        }
        val expectancyUsd = if (tradeCount > 0) trades.sumOf { it.netPnlUsd } / tradeCount else 0.0
        val avgWinUsd = if (wins.isNotEmpty()) sumWins / wins.size else 0.0
        val avgLossUsd = if (losses.isNotEmpty()) losses.sumOf { it.netPnlUsd } / losses.size else 0.0

        val sharpe = computeDailySharpe(startingEquityUsd, equityCurve)
        val putTrades = trades.filter { it.direction == TradeDirection.PUT }
        val callTrades = trades.filter { it.direction == TradeDirection.CALL }

        val spreadAttr = buildAttribution(
            label = "Vertical Debit Spreads",
            structure = OptionStructure.DEBIT_SPREAD,
            trades = trades.filter { it.structure == OptionStructure.DEBIT_SPREAD }
        )
        val singleAttr = buildAttribution(
            label = "Single-Leg Long Options",
            structure = OptionStructure.LONG_OPTION,
            trades = trades.filter { it.structure == OptionStructure.LONG_OPTION }
        )

        return ShortDteBacktestSummary(
            profileName = request.profileName,
            window = request.window,
            chainMode = request.chainMode,
            datasetOrigin = dataset.originLabel,
            evaluationStartDateIso = evalStart.toString(),
            evaluationEndDateIso = evalEnd.toString(),
            sessionsEvaluated = sessionsEvaluated,
            startingEquityUsd = sanitizeFinite(startingEquityUsd),
            endingEquityUsd = sanitizeFinite(endingEquityUsd),
            netPnlUsd = sanitizeFinite(netPnl),
            grossPnlUsd = sanitizeFinite(grossPnl),
            totalCommissionsUsd = sanitizeFinite(totalComm),
            totalReturnPct = sanitizeFinite(totalReturnPct),
            maxDrawdownPct = sanitizeFinite(maxDrawdownPct),
            maxDrawdownUsd = sanitizeFinite(maxDrawdownUsd),
            tradeCount = tradeCount,
            winCount = wins.size,
            lossCount = losses.size,
            winRatePct = sanitizeFinite(winRatePct),
            profitFactor = sanitizeFinite(profitFactor),
            expectancyUsd = sanitizeFinite(expectancyUsd),
            sharpeRatio = sanitizeFinite(sharpe),
            avgWinUsd = sanitizeFinite(avgWinUsd),
            avgLossUsd = sanitizeFinite(avgLossUsd),
            putTradeCount = putTrades.size,
            callTradeCount = callTrades.size,
            putNetPnlUsd = sanitizeFinite(putTrades.sumOf { it.netPnlUsd }),
            callNetPnlUsd = sanitizeFinite(callTrades.sumOf { it.netPnlUsd }),
            historicalChainSnapshotsUsed = histSnapsUsed,
            syntheticChainSnapshotsUsed = synthSnapsUsed,
            debitSpreadAttribution = spreadAttr,
            longOptionAttribution = singleAttr,
            equityCurve = equityCurve,
            trades = trades,
            rejectReasonCounts = rejectReasonCounts,
            warnings = warnings
        )
    }

    private fun buildAttribution(
        label: String,
        structure: OptionStructure,
        trades: List<ShortDteBacktestTrade>
    ): ShortDteStructureAttribution {
        val count = trades.size
        val wins = trades.filter { it.netPnlUsd > 0.0 }
        val losses = trades.filter { it.netPnlUsd <= 0.0 }
        val gross = trades.sumOf { it.grossPnlUsd }
        val comm = trades.sumOf { it.commissionsUsd }
        val net = trades.sumOf { it.netPnlUsd }
        val winSum = wins.sumOf { it.netPnlUsd }
        val lossSumAbs = losses.sumOf { abs(it.netPnlUsd) }
        val pf = when {
            lossSumAbs > 1e-9 -> min(99.99, winSum / lossSumAbs)
            winSum > 0.0 -> 99.99
            else -> 0.0
        }
        return ShortDteStructureAttribution(
            label = label,
            structure = structure,
            tradeCount = count,
            winCount = wins.size,
            winRatePct = sanitizeFinite(if (count > 0) (wins.size.toDouble() / count) * 100.0 else 0.0),
            grossPnlUsd = sanitizeFinite(gross),
            commissionsUsd = sanitizeFinite(comm),
            netPnlUsd = sanitizeFinite(net),
            avgNetPnlUsd = sanitizeFinite(if (count > 0) net / count else 0.0),
            profitFactor = sanitizeFinite(pf)
        )
    }

    private fun computeDailySharpe(
        startingEquityUsd: Double,
        equityCurve: List<ShortDteEquityPoint>
    ): Double {
        if (equityCurve.size < 2 || startingEquityUsd <= 0.0) return 0.0
        val dailyReturns = DoubleArray(equityCurve.size)
        var prevEq = startingEquityUsd
        for (i in equityCurve.indices) {
            val curEq = equityCurve[i].equityUsd
            dailyReturns[i] = if (prevEq > 0.0) (curEq - prevEq) / prevEq else 0.0
            prevEq = curEq
        }
        val mean = dailyReturns.average()
        var sumSq = 0.0
        for (r in dailyReturns) {
            val d = r - mean
            sumSq += d * d
        }
        val stdev = sqrt(sumSq / (dailyReturns.size - 1).coerceAtLeast(1))
        if (!stdev.isFinite() || stdev <= 1e-12) return 0.0
        return (mean / stdev) * sqrt(ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR)
    }

    private fun buildEmptySummary(
        request: ShortDteBacktestRunRequest,
        dataset: ShortDteBacktestDataset,
        startingEquityUsd: Double,
        warnings: List<String>
    ): ShortDteBacktestSummary {
        val emptySpread = buildAttribution("Vertical Debit Spreads", OptionStructure.DEBIT_SPREAD, emptyList())
        val emptySingle = buildAttribution("Single-Leg Long Options", OptionStructure.LONG_OPTION, emptyList())
        return ShortDteBacktestSummary(
            profileName = request.profileName,
            window = request.window,
            chainMode = request.chainMode,
            datasetOrigin = dataset.originLabel,
            evaluationStartDateIso = dataset.evaluationStartDateIso,
            evaluationEndDateIso = dataset.evaluationEndDateIso,
            sessionsEvaluated = 0,
            startingEquityUsd = sanitizeFinite(startingEquityUsd),
            endingEquityUsd = sanitizeFinite(startingEquityUsd),
            netPnlUsd = 0.0,
            grossPnlUsd = 0.0,
            totalCommissionsUsd = 0.0,
            totalReturnPct = 0.0,
            maxDrawdownPct = 0.0,
            maxDrawdownUsd = 0.0,
            tradeCount = 0,
            winCount = 0,
            lossCount = 0,
            winRatePct = 0.0,
            profitFactor = 0.0,
            expectancyUsd = 0.0,
            sharpeRatio = 0.0,
            avgWinUsd = 0.0,
            avgLossUsd = 0.0,
            putTradeCount = 0,
            callTradeCount = 0,
            putNetPnlUsd = 0.0,
            callNetPnlUsd = 0.0,
            historicalChainSnapshotsUsed = 0,
            syntheticChainSnapshotsUsed = 0,
            debitSpreadAttribution = emptySpread,
            longOptionAttribution = emptySingle,
            equityCurve = emptyList(),
            trades = emptyList(),
            warnings = dataset.warnings + warnings
        )
    }

    companion object {
        private const val BAR_5M_SECONDS = 300L
        private val ORB_UNLOCK_TIME: LocalTime = LocalTime.of(9, 45, 0)
        private val IB_UNLOCK_TIME: LocalTime = LocalTime.of(10, 30, 0)
        private val EMPTY_PROFILE = VolumeProfile(
            buckets = emptyList(),
            volumes = emptyList(),
            poc = 0.0,
            vah = 0.0,
            valPrice = 0.0,
            hvns = emptyList(),
            lvns = emptyList(),
            totalVolume = 0.0,
            meanVolume = 0.0,
            stdVolume = 0.0
        )

        private fun maxNullable(a: Double?, b: Double): Double = if (a == null) b else max(a, b)
        private fun minNullable(a: Double?, b: Double): Double = if (a == null) b else min(a, b)
    }
}
