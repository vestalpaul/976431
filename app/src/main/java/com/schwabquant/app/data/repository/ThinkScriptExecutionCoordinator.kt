package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.thinkscript.BarSeriesData
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.MultiTimeframeBarContext
import com.schwabquant.app.core.quant.thinkscript.SecondarySeriesKey
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptBar
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptBarResampler
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDependencyAnalyzer
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnostic
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnosticSeverity
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEnums
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalOptions
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.repository.MarketDataRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

data class ThinkScriptBatchEvaluationResult(
    val outputs: List<ComputedCustomThinkScriptOutput>,
    val diagnosticsById: Map<String, List<ThinkScriptDiagnostic>>
)

/**
 * Coordinates static MTF dependency analysis, deduplicated rate-limit-safe secondary timeframe
 * fetching/resampling on [ioDispatcher], and sandboxed evaluation on [defaultDispatcher].
 */
@Singleton
class ThinkScriptExecutionCoordinator(
    private val marketDataRepository: MarketDataRepository,
    private val evaluator: ThinkScriptEvaluator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    @Inject
    constructor(
        marketDataRepository: MarketDataRepository,
        evaluator: ThinkScriptEvaluator
    ) : this(
        marketDataRepository = marketDataRepository,
        evaluator = evaluator,
        ioDispatcher = Dispatchers.IO,
        defaultDispatcher = Dispatchers.Default
    )

    @Deprecated("DemoChartCandleProvider is now owned by MarketDataRepository; use constructor without demoChartCandleProvider.")
    constructor(
        marketDataRepository: MarketDataRepository,
        @Suppress("UNUSED_PARAMETER") demoChartCandleProvider: DemoChartCandleProvider,
        evaluator: ThinkScriptEvaluator,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    ) : this(
        marketDataRepository = marketDataRepository,
        evaluator = evaluator,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )

    private data class BaseFetchKey(
        val symbol: String,
        val baseTimeframe: ChartTimeframe
    )

    suspend fun evaluateScripts(
        symbol: String,
        timeframe: ChartTimeframe,
        primaryCandles: List<ChartCandle>,
        isDemoMode: Boolean,
        scripts: List<CustomThinkScriptStudy>,
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = true)
    ): ThinkScriptBatchEvaluationResult {
        val enabledScripts = scripts.filter { it.isEnabled }
        if (primaryCandles.isEmpty() || enabledScripts.isEmpty()) {
            return ThinkScriptBatchEvaluationResult(emptyList(), emptyMap())
        }

        val coroutineCtx = currentCoroutineContext()
        coroutineCtx.ensureActive()

        val primarySymbolUpper = symbol.uppercase(Locale.ROOT)
        val primaryPeriodMs = timeframeToPeriodMs(timeframe)
        val fullPrimaryCount = primaryCandles.size
        val maxEvalBars = maxEvalBarsFor(timeframe)
        val evalOffset = if (maxEvalBars != null && fullPrimaryCount > maxEvalBars) {
            fullPrimaryCount - maxEvalBars
        } else {
            0
        }
        val evalPrimaryCandles = if (evalOffset > 0) {
            primaryCandles.subList(evalOffset, fullPrimaryCount)
        } else {
            primaryCandles
        }

        val prep = withContext(defaultDispatcher) {
            val prepCtx = currentCoroutineContext()
            prepCtx.ensureActive()

            val tsBars = evalPrimaryCandles.map { bar ->
                ThinkScriptBar(
                    epochSeconds = bar.epochSeconds,
                    open = bar.open,
                    high = bar.high,
                    low = bar.low,
                    close = bar.close,
                    volume = bar.volume
                )
            }
            val primarySeries = BarSeriesData.fromThinkScriptBars(tsBars, primaryPeriodMs)

            val requiredKeys = LinkedHashSet<SecondarySeriesKey>()
            val externalFetchKeys = LinkedHashSet<BaseFetchKey>()
            val preWarningsById = LinkedHashMap<String, MutableList<ThinkScriptDiagnostic>>()

            for (script in enabledScripts) {
                prepCtx.ensureActive()
                val scriptWarnings = preWarningsById.getOrPut(script.id) { mutableListOf() }
                val analysis = ThinkScriptDependencyAnalyzer.analyzeDetailed(
                    sourceCode = script.sourceCode,
                    primaryPeriodMs = primaryPeriodMs,
                    primarySymbol = primarySymbolUpper,
                    inputOverrides = script.inputOverrides,
                    options = options,
                    isCancelled = { !prepCtx.isActive }
                )
                scriptWarnings += analysis.warnings

                val scriptExternalFetchKeys = LinkedHashSet<BaseFetchKey>()
                var perScriptCapWarned = false
                var totalCapWarned = false

                for (key in analysis.keys) {
                    val effSymRaw = key.symbol ?: primarySymbolUpper
                    val effSym = ThinkScriptSanitizer.normalizeAndValidateSecondarySymbol(effSymRaw)
                    if (effSym == null) {
                        scriptWarnings += ThinkScriptDiagnostic(
                            line = 1,
                            column = 1,
                            severity = ThinkScriptDiagnosticSeverity.WARNING,
                            message = "Ignoring invalid secondary symbol '${ThinkScriptSanitizer.sanitizeDisplayText(effSymRaw, 32)}'"
                        )
                        continue
                    }

                    val baseTf = baseTimeframeForPeriod(key.periodMs)
                    val fetchKey = BaseFetchKey(effSym, baseTf)
                    val canReusePrimary = (effSym == primarySymbolUpper && baseTf == timeframe) ||
                        canReusePrimaryH1Series(effSym, primarySymbolUpper, timeframe, key.periodMs, baseTf)
                    val needsExternalFetch = !canReusePrimary

                    if (needsExternalFetch) {
                        if (fetchKey !in scriptExternalFetchKeys) {
                            if (scriptExternalFetchKeys.size >= ThinkScriptLimits.MAX_SECONDARY_FETCHES_PER_SCRIPT) {
                                if (!perScriptCapWarned) {
                                    perScriptCapWarned = true
                                    scriptWarnings += ThinkScriptDiagnostic(
                                        line = 1,
                                        column = 1,
                                        severity = ThinkScriptDiagnosticSeverity.WARNING,
                                        message = "Secondary fetch cap (${ThinkScriptLimits.MAX_SECONDARY_FETCHES_PER_SCRIPT} per script) reached; ignoring additional secondary requests"
                                    )
                                }
                                continue
                            }
                            if (fetchKey !in externalFetchKeys &&
                                externalFetchKeys.size >= ThinkScriptLimits.MAX_TOTAL_SECONDARY_FETCHES
                            ) {
                                if (!totalCapWarned) {
                                    totalCapWarned = true
                                    scriptWarnings += ThinkScriptDiagnostic(
                                        line = 1,
                                        column = 1,
                                        severity = ThinkScriptDiagnosticSeverity.WARNING,
                                        message = "Batch secondary fetch cap (${ThinkScriptLimits.MAX_TOTAL_SECONDARY_FETCHES} total) reached; ignoring additional secondary requests"
                                    )
                                }
                                continue
                            }
                            scriptExternalFetchKeys += fetchKey
                            externalFetchKeys += fetchKey
                        }
                    }

                    requiredKeys += if (key.symbol != null) key.copy(symbol = effSym) else key
                }
            }

            Triple(primarySeries, requiredKeys, externalFetchKeys) to preWarningsById
        }

        val primarySeries = prep.first.first
        val requiredKeys = prep.first.second
        val externalFetchKeys = prep.first.third
        val preWarningsById = prep.second

        val anchorEndSec = primaryCandles.lastOrNull()?.epochSeconds
        val fetchedBaseSeries = fetchBaseSeriesConcurrently(
            primarySymbol = primarySymbolUpper,
            primaryTimeframe = timeframe,
            primarySeries = primarySeries,
            fetchKeys = externalFetchKeys,
            isDemoMode = isDemoMode,
            anchorEndEpochSeconds = anchorEndSec
        )

        return withContext(defaultDispatcher) {
            val evalCtx = currentCoroutineContext()
            evalCtx.ensureActive()

            val secondaryMap = LinkedHashMap<SecondarySeriesKey, BarSeriesData>(requiredKeys.size)
            val evalStartMs = primarySeries.timestampsMs.firstOrNull() ?: Long.MIN_VALUE
            for (key in requiredKeys) {
                evalCtx.ensureActive()
                val effSym = key.symbol ?: primarySymbolUpper
                val baseTf = baseTimeframeForPeriod(key.periodMs)
                val canReusePrimaryH1 = canReusePrimaryH1Series(
                    effSym = effSym,
                    primarySymbolUpper = primarySymbolUpper,
                    primaryTimeframe = timeframe,
                    periodMs = key.periodMs,
                    baseTf = baseTf
                )
                val rawBaseSeries = if (canReusePrimaryH1) {
                    primarySeries
                } else {
                    fetchedBaseSeries[BaseFetchKey(effSym, baseTf)]
                        ?: if (effSym.equals(primarySymbolUpper, ignoreCase = true) && key.periodMs >= primaryPeriodMs) {
                            primarySeries
                        } else {
                            null
                        }
                }
                val baseSeries = if (rawBaseSeries != null && rawBaseSeries !== primarySeries && timeframe.isIntraday) {
                    trimSecondaryForWarmup(rawBaseSeries, evalStartMs, SECONDARY_WARMUP_BARS)
                } else {
                    rawBaseSeries
                }
                if (baseSeries != null && baseSeries.size > 0) {
                    val resampled = if (key.periodMs == baseSeries.aggregationPeriodMs) {
                        baseSeries
                    } else {
                        ThinkScriptBarResampler.resample(baseSeries, key.periodMs)
                    }
                    secondaryMap[key] = resampled
                }
            }

            val mtfContext = MultiTimeframeBarContext(
                symbol = primarySymbolUpper,
                primary = primarySeries,
                isIntraday = timeframe.isIntraday,
                secondarySeries = secondaryMap
            )

            val outputs = mutableListOf<ComputedCustomThinkScriptOutput>()
            val diagnosticsById = LinkedHashMap<String, List<ThinkScriptDiagnostic>>()
            for (script in enabledScripts) {
                evalCtx.ensureActive()
                val evalResult = evaluator.evaluateMultiTimeframe(
                    sourceCode = script.sourceCode,
                    context = mtfContext,
                    inputOverrides = script.inputOverrides,
                    options = options,
                    isCancelled = { !evalCtx.isActive }
                )
                if (evalResult.abortedByCancellation) {
                    evalCtx.ensureActive()
                    throw CancellationException("ThinkScript evaluation cancelled")
                }
                val preWarnings = preWarningsById[script.id].orEmpty()
                val combinedDiagnostics = if (preWarnings.isEmpty()) {
                    evalResult.diagnostics
                } else {
                    preWarnings + evalResult.diagnostics
                }
                val withWarnings = if (preWarnings.isEmpty()) {
                    evalResult
                } else {
                    evalResult.copy(diagnostics = combinedDiagnostics)
                }
                val finalResult = if (evalOffset > 0) {
                    padEvalResultForOffset(withWarnings, evalOffset, fullPrimaryCount)
                } else {
                    withWarnings
                }
                diagnosticsById[script.id] = combinedDiagnostics
                outputs += ComputedCustomThinkScriptOutput(
                    studyId = script.id,
                    studyName = script.name,
                    result = finalResult
                )
            }
            ThinkScriptBatchEvaluationResult(outputs, diagnosticsById)
        }
    }

    private suspend fun fetchBaseSeriesConcurrently(
        primarySymbol: String,
        primaryTimeframe: ChartTimeframe,
        primarySeries: BarSeriesData,
        fetchKeys: Set<BaseFetchKey>,
        isDemoMode: Boolean,
        anchorEndEpochSeconds: Long?
    ): Map<BaseFetchKey, BarSeriesData> {
        if (fetchKeys.isEmpty()) return emptyMap()
        val semaphore = Semaphore(MAX_CONCURRENT_FETCHES)
        return coroutineScope {
            val pairs = fetchKeys.map { key ->
                async(ioDispatcher) {
                    if (key.symbol.equals(primarySymbol, ignoreCase = true) && key.baseTimeframe == primaryTimeframe) {
                        return@async key to primarySeries
                    }
                    val validSym = ThinkScriptSanitizer.normalizeAndValidateSecondarySymbol(key.symbol)
                        ?: return@async key to null
                    val candles = semaphore.withPermit {
                        try {
                            marketDataRepository.getChartCandles(
                                symbol = validSym,
                                timeframe = key.baseTimeframe,
                                executionMode = if (isDemoMode) ExecutionMode.SHADOW else ExecutionMode.LIVE,
                                forceRefresh = false,
                                allowLiveNetwork = !isDemoMode,
                                anchorEndEpochSeconds = anchorEndEpochSeconds,
                                minDemoBars = 240
                            ).getOrNull()?.candles.orEmpty()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    }
                    if (candles.isEmpty()) {
                        key to null
                    } else {
                        val tsBars = candles.map { c ->
                            ThinkScriptBar(c.epochSeconds, c.open, c.high, c.low, c.close, c.volume)
                        }
                        val series = BarSeriesData.fromThinkScriptBars(tsBars, timeframeToPeriodMs(key.baseTimeframe))
                        key to series
                    }
                }
            }.awaitAll()

            buildMap {
                for ((k, v) in pairs) {
                    if (v != null) put(k, v)
                }
            }
        }
    }

    companion object {
        private const val MAX_CONCURRENT_FETCHES = 4
        private const val SECONDARY_WARMUP_BARS = 1_200

        fun maxEvalBarsFor(timeframe: ChartTimeframe): Int? = when (timeframe) {
            ChartTimeframe.M1 -> 4_000
            ChartTimeframe.M5 -> 4_000
            ChartTimeframe.M15,
            ChartTimeframe.M30,
            ChartTimeframe.H1 -> 4_500
            ChartTimeframe.D1,
            ChartTimeframe.W1,
            ChartTimeframe.MO1 -> null
        }

        private fun trimSecondaryForWarmup(
            series: BarSeriesData,
            evalStartMs: Long,
            maxWarmupBarsBeforeStart: Int
        ): BarSeriesData {
            if (series.size <= maxWarmupBarsBeforeStart || evalStartMs == Long.MIN_VALUE) return series
            val ts = series.timestampsMs
            var startIdx = 0
            while (startIdx < ts.size && ts[startIdx] < evalStartMs) {
                startIdx++
            }
            val sliceFrom = (startIdx - maxWarmupBarsBeforeStart).coerceAtLeast(0)
            if (sliceFrom <= 0) return series
            return BarSeriesData(
                timestampsMs = ts.copyOfRange(sliceFrom, series.size),
                opens = series.opens.copyOfRange(sliceFrom, series.size),
                highs = series.highs.copyOfRange(sliceFrom, series.size),
                lows = series.lows.copyOfRange(sliceFrom, series.size),
                closes = series.closes.copyOfRange(sliceFrom, series.size),
                volumes = series.volumes.copyOfRange(sliceFrom, series.size),
                aggregationPeriodMs = series.aggregationPeriodMs
            )
        }

        private fun padEvalResultForOffset(
            res: ThinkScriptEvalResult,
            offset: Int,
            targetSize: Int
        ): ThinkScriptEvalResult {
            if (offset <= 0) return res
            val paddedPlots = res.plots.map { plot ->
                val paddedValues = List<Double?>(targetSize) { idx ->
                    if (idx < offset) null else plot.values.getOrNull(idx - offset)
                }
                val paddedRaw = if (plot.rawValues.isNotEmpty()) {
                    DoubleArray(targetSize) { idx ->
                        if (idx < offset) Double.NaN else plot.rawValues.getOrElse(idx - offset) { Double.NaN }
                    }
                } else {
                    plot.rawValues
                }
                val paddedColors = plot.barColorsArgb?.let { cols ->
                    IntArray(targetSize) { idx ->
                        if (idx < offset) 0 else cols.getOrElse(idx - offset) { 0 }
                    }
                }
                plot.copy(
                    values = paddedValues,
                    rawValues = paddedRaw,
                    barColorsArgb = paddedColors
                )
            }
            val paddedClouds = res.clouds.map { cloud ->
                cloud.copy(
                    series1 = List(targetSize) { idx ->
                        if (idx < offset) null else cloud.series1.getOrNull(idx - offset)
                    },
                    series2 = List(targetSize) { idx ->
                        if (idx < offset) null else cloud.series2.getOrNull(idx - offset)
                    }
                )
            }
            val paddedBarColors = res.barPriceColorsArgb?.let { cols ->
                IntArray(targetSize) { idx ->
                    if (idx < offset) 0 else cols.getOrElse(idx - offset) { 0 }
                }
            }
            return res.copy(
                plots = paddedPlots,
                clouds = paddedClouds,
                bubbles = res.bubbles.map { it.copy(barIndex = it.barIndex + offset) },
                verticalLines = res.verticalLines.map { it.copy(barIndex = it.barIndex + offset) },
                orderMarkers = res.orderMarkers.map { it.copy(barIndex = it.barIndex + offset) },
                alerts = res.alerts.map { it.copy(barIndex = it.barIndex + offset) },
                barPriceColorsArgb = paddedBarColors
            )
        }

        fun timeframeToPeriodMs(timeframe: ChartTimeframe): Long = when (timeframe) {
            ChartTimeframe.M1 -> ThinkScriptEnums.MIN_MS
            ChartTimeframe.M5 -> ThinkScriptEnums.FIVE_MIN_MS
            ChartTimeframe.M15 -> ThinkScriptEnums.FIFTEEN_MIN_MS
            ChartTimeframe.M30 -> ThinkScriptEnums.THIRTY_MIN_MS
            ChartTimeframe.H1 -> ThinkScriptEnums.HOUR_MS
            ChartTimeframe.D1 -> ThinkScriptEnums.DAY_MS
            ChartTimeframe.W1 -> ThinkScriptEnums.WEEK_MS
            ChartTimeframe.MO1 -> ThinkScriptEnums.MONTH_MS
        }

        private fun canReusePrimaryH1Series(
            effSym: String,
            primarySymbolUpper: String,
            primaryTimeframe: ChartTimeframe,
            periodMs: Long,
            baseTf: ChartTimeframe
        ): Boolean =
            effSym.equals(primarySymbolUpper, ignoreCase = true) &&
                primaryTimeframe == ChartTimeframe.H1 &&
                baseTf == ChartTimeframe.M30 &&
                periodMs >= ThinkScriptEnums.HOUR_MS &&
                periodMs % ThinkScriptEnums.HOUR_MS == 0L

        fun baseTimeframeForPeriod(periodMs: Long): ChartTimeframe = when {
            periodMs <= ThinkScriptEnums.FOUR_MIN_MS -> ChartTimeframe.M1
            periodMs == ThinkScriptEnums.FIFTEEN_MIN_MS -> ChartTimeframe.M15
            periodMs < ThinkScriptEnums.THIRTY_MIN_MS -> ChartTimeframe.M5
            periodMs <= ThinkScriptEnums.FOUR_HOURS_MS -> ChartTimeframe.M30
            periodMs <= ThinkScriptEnums.FOUR_DAYS_MS -> ChartTimeframe.D1
            periodMs == ThinkScriptEnums.WEEK_MS -> ChartTimeframe.W1
            periodMs >= ThinkScriptEnums.MONTH_MS -> ChartTimeframe.MO1
            else -> ChartTimeframe.D1
        }
    }
}
