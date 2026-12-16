package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.ChartTimeframe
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

/**
 * Immutable parsed thinkScript program artifact produced by a single parse pass and shared across
 * dependency analysis, validation, and sandboxed evaluation.
 */
class CompiledThinkScript internal constructor(
    internal val program: ThinkScriptProgram,
    val options: ThinkScriptEvalOptions
) {
    val placement: ThinkScriptPlacement get() = program.placement
    val hideOnDaily: Boolean get() = program.hideOnDaily
    val hideOnIntraday: Boolean get() = program.hideOnIntraday
    val declareFlags: Set<ThinkScriptDeclareFlag> get() = program.declareFlags
    val inputs: List<ThinkScriptInputSpec> get() = program.inputs
    val diagnostics: List<ThinkScriptDiagnostic> get() = program.diagnostics
    val hasErrors: Boolean
        get() = program.diagnostics.any { it.severity == ThinkScriptDiagnosticSeverity.ERROR }

    fun toValidationResult(): ThinkScriptValidationResult = ThinkScriptValidationResult(
        placement = program.placement,
        hideOnDaily = program.hideOnDaily,
        inputs = program.inputs,
        diagnostics = program.diagnostics,
        hideOnIntraday = program.hideOnIntraday,
        declareFlags = program.declareFlags
    )
}

/**
 * Narrow pure-JVM seam for fetching base OHLCV bars for secondary symbols/timeframes.
 */
fun interface SecondaryBarSource {
    suspend fun fetchBars(
        symbol: String,
        timeframe: ChartTimeframe,
        anchorEndEpochSeconds: Long?
    ): List<ThinkScriptBar>
}

data class ThinkScriptBatchEvaluationResult(
    val outputs: List<ComputedCustomThinkScriptOutput>,
    val diagnosticsById: Map<String, List<ThinkScriptDiagnostic>>
)

/**
 * Deep pure-JVM thinkScript MTF facade executing a single parse per script:
 * `compile -> analyzeCompiled -> SecondaryBarSource fetch -> warmup trim & resample -> evaluateCompiled -> offset pad`.
 */
@Singleton
class ThinkScriptEngine internal constructor(
    private val evaluator: ThinkScriptEvaluator,
    private val parser: (String, ThinkScriptEvalOptions) -> ThinkScriptProgram
) {

    @Inject
    constructor(evaluator: ThinkScriptEvaluator) : this(
        evaluator = evaluator,
        parser = ThinkScriptParser::parse
    )

    constructor() : this(
        evaluator = ThinkScriptEvaluator(),
        parser = ThinkScriptParser::parse
    )

    private data class BaseFetchKey(
        val symbol: String,
        val baseTimeframe: ChartTimeframe
    )

    private data class BatchPrep(
        val primarySeries: BarSeriesData,
        val compiledScripts: List<Pair<CustomThinkScriptStudy, CompiledThinkScript>>,
        val requiredKeys: Set<SecondarySeriesKey>,
        val externalFetchKeys: Set<BaseFetchKey>,
        val preWarningsById: Map<String, List<ThinkScriptDiagnostic>>
    )

    fun compile(
        sourceCode: String,
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = false)
    ): CompiledThinkScript = CompiledThinkScript(
        program = parser(sourceCode, options),
        options = options
    )

    fun validate(
        sourceCode: String,
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = false)
    ): ThinkScriptValidationResult = compile(sourceCode, options).toValidationResult()

    fun evaluate(
        sourceCode: String,
        bars: List<ThinkScriptBar>,
        isIntraday: Boolean,
        inputOverrides: Map<String, String> = emptyMap(),
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = false),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult {
        val compiled = compile(sourceCode, options)
        val periodMs = BarSeriesData.inferPeriodMs(bars, isIntraday)
        val primary = BarSeriesData.fromThinkScriptBars(bars, periodMs)
        val context = MultiTimeframeBarContext(
            symbol = "CHART",
            primary = primary,
            isIntraday = isIntraday
        )
        return evaluator.evaluateCompiled(
            compiled = compiled,
            context = context,
            inputOverrides = inputOverrides,
            isCancelled = isCancelled
        )
    }

    fun evaluateCompiled(
        compiled: CompiledThinkScript,
        context: MultiTimeframeBarContext,
        inputOverrides: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }
    ): ThinkScriptEvalResult = evaluator.evaluateCompiled(
        compiled = compiled,
        context = context,
        inputOverrides = inputOverrides,
        isCancelled = isCancelled
    )

    suspend fun evaluateBatch(
        symbol: String,
        timeframe: ChartTimeframe,
        primaryBars: List<ThinkScriptBar>,
        scripts: List<CustomThinkScriptStudy>,
        secondaryBarSource: SecondaryBarSource = SecondaryBarSource { _, _, _ -> emptyList() },
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = false),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    ): ThinkScriptBatchEvaluationResult {
        val enabledScripts = scripts.filter { it.isEnabled }
        if (primaryBars.isEmpty() || enabledScripts.isEmpty()) {
            return ThinkScriptBatchEvaluationResult(emptyList(), emptyMap())
        }

        val coroutineCtx = currentCoroutineContext()
        coroutineCtx.ensureActive()

        val primarySymbolUpper = symbol.uppercase(Locale.ROOT)
        val primaryPeriodMs = timeframeToPeriodMs(timeframe)
        val fullPrimaryCount = primaryBars.size
        val maxEvalBars = maxEvalBarsFor(timeframe)
        val evalOffset = if (maxEvalBars != null && fullPrimaryCount > maxEvalBars) {
            fullPrimaryCount - maxEvalBars
        } else {
            0
        }
        val evalPrimaryBars = if (evalOffset > 0) {
            primaryBars.subList(evalOffset, fullPrimaryCount)
        } else {
            primaryBars
        }

        val prep = withContext(defaultDispatcher) {
            val prepCtx = currentCoroutineContext()
            prepCtx.ensureActive()

            val primarySeries = BarSeriesData.fromThinkScriptBars(evalPrimaryBars, primaryPeriodMs)
            val compiledScripts = ArrayList<Pair<CustomThinkScriptStudy, CompiledThinkScript>>(enabledScripts.size)
            val requiredKeys = LinkedHashSet<SecondarySeriesKey>()
            val externalFetchKeys = LinkedHashSet<BaseFetchKey>()
            val preWarningsById = LinkedHashMap<String, MutableList<ThinkScriptDiagnostic>>()

            for (script in enabledScripts) {
                prepCtx.ensureActive()
                val compiled = compile(script.sourceCode, options)
                prepCtx.ensureActive()
                compiledScripts += script to compiled

                val scriptWarnings = preWarningsById.getOrPut(script.id) { mutableListOf() }
                val analysis = ThinkScriptDependencyAnalyzer.analyzeCompiled(
                    compiled = compiled,
                    primaryPeriodMs = primaryPeriodMs,
                    primarySymbol = primarySymbolUpper,
                    inputOverrides = script.inputOverrides,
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

                    if (needsExternalFetch && fetchKey !in scriptExternalFetchKeys) {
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

                    requiredKeys += if (key.symbol != null) key.copy(symbol = effSym) else key
                }
            }

            BatchPrep(
                primarySeries = primarySeries,
                compiledScripts = compiledScripts,
                requiredKeys = requiredKeys,
                externalFetchKeys = externalFetchKeys,
                preWarningsById = preWarningsById
            )
        }

        val anchorEndSec = primaryBars.lastOrNull()?.epochSeconds
        val fetchedBaseSeries = fetchBaseSeriesConcurrently(
            primarySymbol = primarySymbolUpper,
            primaryTimeframe = timeframe,
            primarySeries = prep.primarySeries,
            fetchKeys = prep.externalFetchKeys,
            anchorEndEpochSeconds = anchorEndSec,
            secondaryBarSource = secondaryBarSource,
            ioDispatcher = ioDispatcher
        )

        return withContext(defaultDispatcher) {
            val evalCtx = currentCoroutineContext()
            evalCtx.ensureActive()

            val primarySeries = prep.primarySeries
            val secondaryMap = LinkedHashMap<SecondarySeriesKey, BarSeriesData>(prep.requiredKeys.size)
            val evalStartMs = primarySeries.timestampsMs.firstOrNull() ?: Long.MIN_VALUE

            for (key in prep.requiredKeys) {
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
                    rawBaseSeries.trimForWarmup(evalStartMs, SECONDARY_WARMUP_BARS)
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

            val outputs = ArrayList<ComputedCustomThinkScriptOutput>(prep.compiledScripts.size)
            val diagnosticsById = LinkedHashMap<String, List<ThinkScriptDiagnostic>>(prep.compiledScripts.size)
            for ((script, compiled) in prep.compiledScripts) {
                evalCtx.ensureActive()
                val evalResult = evaluator.evaluateCompiled(
                    compiled = compiled,
                    context = mtfContext,
                    inputOverrides = script.inputOverrides,
                    isCancelled = { !evalCtx.isActive }
                )
                if (evalResult.abortedByCancellation) {
                    evalCtx.ensureActive()
                    throw CancellationException("ThinkScript evaluation cancelled")
                }
                val preWarnings = prep.preWarningsById[script.id].orEmpty()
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
                    withWarnings.padForOffset(evalOffset, fullPrimaryCount)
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
        anchorEndEpochSeconds: Long?,
        secondaryBarSource: SecondaryBarSource,
        ioDispatcher: CoroutineDispatcher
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
                    val bars = semaphore.withPermit {
                        try {
                            secondaryBarSource.fetchBars(
                                symbol = validSym,
                                timeframe = key.baseTimeframe,
                                anchorEndEpochSeconds = anchorEndEpochSeconds
                            )
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Throwable) {
                            emptyList()
                        }
                    }
                    if (bars.isEmpty()) {
                        key to null
                    } else {
                        key to BarSeriesData.fromThinkScriptBars(bars, timeframeToPeriodMs(key.baseTimeframe))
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
        const val MAX_CONCURRENT_FETCHES = 4
        const val SECONDARY_WARMUP_BARS = 1_200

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

        internal fun canReusePrimaryH1Series(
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
