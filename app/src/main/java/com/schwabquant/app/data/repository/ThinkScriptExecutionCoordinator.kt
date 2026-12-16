package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.SecondaryBarSource
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptBar
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEngine
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalOptions
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.repository.MarketDataRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

typealias ThinkScriptBatchEvaluationResult =
    com.schwabquant.app.core.quant.thinkscript.ThinkScriptBatchEvaluationResult

internal class SchwabBarAdapter(
    private val marketDataRepository: MarketDataRepository,
    private val isDemoMode: Boolean
) : SecondaryBarSource {

    override suspend fun fetchBars(
        symbol: String,
        timeframe: ChartTimeframe,
        anchorEndEpochSeconds: Long?
    ): List<ThinkScriptBar> {
        val validSym = ThinkScriptSanitizer.normalizeAndValidateSecondarySymbol(symbol)
            ?: return emptyList()
        val candles = try {
            marketDataRepository.getChartCandles(
                symbol = validSym,
                timeframe = timeframe,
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
        if (candles.isEmpty()) return emptyList()
        return candles.map { c ->
            ThinkScriptBar(
                epochSeconds = c.epochSeconds,
                open = c.open,
                high = c.high,
                low = c.low,
                close = c.close,
                volume = c.volume
            )
        }
    }
}

/**
 * Thin Hilt data adapter delegating thinkScript compilation, static MTF dependency analysis,
 * resampling, evaluation, and offset padding to pure-JVM [ThinkScriptEngine] while feeding
 * secondary OHLCV bars from [MarketDataRepository] via [SchwabBarAdapter].
 */
@Singleton
class ThinkScriptExecutionCoordinator(
    private val marketDataRepository: MarketDataRepository,
    private val engine: ThinkScriptEngine,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    @Inject
    constructor(
        marketDataRepository: MarketDataRepository,
        engine: ThinkScriptEngine
    ) : this(
        marketDataRepository = marketDataRepository,
        engine = engine,
        ioDispatcher = Dispatchers.IO,
        defaultDispatcher = Dispatchers.Default
    )

    constructor(
        marketDataRepository: MarketDataRepository,
        evaluator: ThinkScriptEvaluator,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
    ) : this(
        marketDataRepository = marketDataRepository,
        engine = ThinkScriptEngine(evaluator),
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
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
        engine = ThinkScriptEngine(evaluator),
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher
    )

    suspend fun evaluateScripts(
        symbol: String,
        timeframe: ChartTimeframe,
        primaryCandles: List<ChartCandle>,
        isDemoMode: Boolean,
        scripts: List<CustomThinkScriptStudy>,
        options: ThinkScriptEvalOptions = ThinkScriptEvalOptions(allowLookAhead = true)
    ): ThinkScriptBatchEvaluationResult {
        if (primaryCandles.isEmpty() || scripts.none { it.isEnabled }) {
            return ThinkScriptBatchEvaluationResult(emptyList(), emptyMap())
        }

        currentCoroutineContext().ensureActive()

        val primaryBars = withContext(defaultDispatcher) {
            currentCoroutineContext().ensureActive()
            primaryCandles.map { bar ->
                ThinkScriptBar(
                    epochSeconds = bar.epochSeconds,
                    open = bar.open,
                    high = bar.high,
                    low = bar.low,
                    close = bar.close,
                    volume = bar.volume
                )
            }
        }

        return engine.evaluateBatch(
            symbol = symbol,
            timeframe = timeframe,
            primaryBars = primaryBars,
            scripts = scripts,
            secondaryBarSource = SchwabBarAdapter(marketDataRepository, isDemoMode),
            options = options,
            ioDispatcher = ioDispatcher,
            defaultDispatcher = defaultDispatcher
        )
    }

    companion object {
        fun maxEvalBarsFor(timeframe: ChartTimeframe): Int? =
            ThinkScriptEngine.maxEvalBarsFor(timeframe)

        fun timeframeToPeriodMs(timeframe: ChartTimeframe): Long =
            ThinkScriptEngine.timeframeToPeriodMs(timeframe)

        fun baseTimeframeForPeriod(periodMs: Long): ChartTimeframe =
            ThinkScriptEngine.baseTimeframeForPeriod(periodMs)
    }
}
