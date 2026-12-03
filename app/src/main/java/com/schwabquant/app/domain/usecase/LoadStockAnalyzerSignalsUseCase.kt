package com.schwabquant.app.domain.usecase

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.analyzer.LadderBarInput
import com.schwabquant.app.core.quant.analyzer.LadderOddsProvider
import com.schwabquant.app.core.quant.analyzer.StockAnalyzerEngine
import com.schwabquant.app.data.remote.dto.QuoteEntryDto
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.StockAnalyzerReport
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.OAuthStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Loads 2-year daily OHLCV, live fundamentals, and provisional RTH intraday bar (when open),
 * enforces LIVE vs SHADOW provenance isolation, and runs [StockAnalyzerEngine].
 */
@Singleton
class LoadStockAnalyzerSignalsUseCase(
    private val marketDataRepository: MarketDataRepository,
    private val authRepository: AuthRepository,
    private val stockAnalyzerEngine: StockAnalyzerEngine,
    private val ladderOddsProvider: LadderOddsProvider,
    private val marketSessionResolver: MarketSessionResolver = MarketSessionResolver(),
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    @Inject
    constructor(
        marketDataRepository: MarketDataRepository,
        authRepository: AuthRepository,
        stockAnalyzerEngine: StockAnalyzerEngine,
        ladderOddsProvider: LadderOddsProvider,
        marketSessionResolver: MarketSessionResolver
    ) : this(
        marketDataRepository = marketDataRepository,
        authRepository = authRepository,
        stockAnalyzerEngine = stockAnalyzerEngine,
        ladderOddsProvider = ladderOddsProvider,
        marketSessionResolver = marketSessionResolver,
        nowEpochMsProvider = System::currentTimeMillis,
        defaultDispatcher = Dispatchers.Default
    )

    fun isRegularTradingHours(nowEpochMs: Long = nowEpochMsProvider()): Boolean =
        marketSessionResolver.resolve(Instant.ofEpochMilli(nowEpochMs)) == MarketSessionWindow.REGULAR

    suspend fun execute(
        symbol: String,
        executionMode: ExecutionMode,
        positions: List<Position>,
        accountHash: String?,
        forceRefresh: Boolean = false
    ): Result<StockAnalyzerReport> = try {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val authState = authRepository.observeAuthState().first()
        val canUseLive = authState.status == OAuthStatus.AUTHENTICATED ||
            authState.status == OAuthStatus.REFRESH_EXPIRING_SOON

        val twoYearResult = marketDataRepository.getTwoYearDailyBars(
            symbol = displaySym,
            executionMode = executionMode,
            forceRefresh = forceRefresh,
            allowLiveNetwork = canUseLive
        ).getOrThrow()

        if (executionMode == ExecutionMode.LIVE && twoYearResult.origin != MarketDataOrigin.LIVE) {
            error("Live 2-year daily bars unavailable for $displaySym.")
        }

        val nowMs = nowEpochMsProvider()
        val isRth = isRegularTradingHours(nowMs)
        val isLiveBars = twoYearResult.origin == MarketDataOrigin.LIVE

        var fundamentals = if (isLiveBars) {
            marketDataRepository.getFundamentalSummary(displaySym, forceRefresh = forceRefresh).getOrNull()
        } else {
            null
        }

        val quoteDto: QuoteEntryDto? = if (canUseLive && isLiveBars && (isRth || fundamentals == null)) {
            val quotesMap = marketDataRepository.getQuotes(listOf(displaySym), forceRefresh = forceRefresh)
                .getOrNull()
            quotesMap?.get(displaySym)
                ?: quotesMap?.get(SchwabSymbolNormalizer.toApiSymbol(displaySym))
                ?: quotesMap?.values?.firstOrNull()
        } else {
            null
        }

        fundamentals = mergeQuoteFundamentals(fundamentals, quoteDto)

        val baseLadderBars = twoYearResult.bars.map { candle ->
            candle.toLadderBarInput(isProvisionalIntraday = false)
        }
        val finalBars = if (isLiveBars && isRth && quoteDto != null) {
            mergeProvisionalIntradayBar(
                bars = baseLadderBars,
                quoteDto = quoteDto,
                todayIso = Instant.ofEpochMilli(nowMs)
                    .atZone(ChartTimeframeMapper.NEW_YORK_ZONE)
                    .toLocalDate()
                    .toString()
            )
        } else {
            baseLadderBars
        }

        if (finalBars.isEmpty()) {
            error("No valid OHLCV bars available for $displaySym.")
        }

        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        val safePositions = if (executionMode == ExecutionMode.LIVE && isShadowAccount) {
            emptyList()
        } else if (executionMode == ExecutionMode.LIVE) {
            positions.filter { !it.isShadowPosition }
        } else {
            positions
        }

        val oddsTable = ladderOddsProvider.load()
        val report = withContext(defaultDispatcher) {
            stockAnalyzerEngine.analyze(
                symbol = displaySym,
                origin = twoYearResult.origin,
                bars = finalBars,
                fundamentals = fundamentals,
                positions = safePositions,
                executionMode = executionMode,
                ladderOdds = oddsTable,
                computedAtEpochMs = nowMs
            )
        }
        Result.success(report)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun ChartCandle.toLadderBarInput(isProvisionalIntraday: Boolean): LadderBarInput {
        val isoDate = Instant.ofEpochSecond(epochSeconds)
            .atZone(ChartTimeframeMapper.NEW_YORK_ZONE)
            .toLocalDate()
            .toString()
        return LadderBarInput(
            isoDate = isoDate,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = volume.coerceAtLeast(0L),
            isProvisionalIntraday = isProvisionalIntraday
        )
    }

    private fun mergeProvisionalIntradayBar(
        bars: List<LadderBarInput>,
        quoteDto: QuoteEntryDto,
        todayIso: String
    ): List<LadderBarInput> {
        val quote = quoteDto.quote ?: return bars
        val lastPrice = (quote.lastPrice ?: quote.mark)?.takeIf { it.isFinite() && it > 0.0 }
            ?: return bars
        val lastBar = bars.lastOrNull()
        val openPx = quote.openPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: lastBar?.takeIf { it.isoDate == todayIso }?.open
            ?: quote.closePrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: lastPrice
        val highRaw = quote.highPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: lastBar?.takeIf { it.isoDate == todayIso }?.high
            ?: lastPrice
        val lowRaw = quote.lowPrice?.takeIf { it.isFinite() && it > 0.0 }
            ?: lastBar?.takeIf { it.isoDate == todayIso }?.low
            ?: lastPrice
        val highPx = maxOf(highRaw, openPx, lastPrice)
        val lowPx = minOf(lowRaw, openPx, lastPrice)
        val volume = quote.totalVolume?.takeIf { it.isFinite() && it >= 0.0 }?.toLong()
            ?: lastBar?.takeIf { it.isoDate == todayIso }?.volume
            ?: 0L

        val provisionalBar = LadderBarInput(
            isoDate = todayIso,
            open = openPx,
            high = highPx,
            low = lowPx,
            close = lastPrice,
            volume = volume,
            isProvisionalIntraday = true
        )

        return when {
            lastBar == null -> listOf(provisionalBar)
            lastBar.isoDate == todayIso -> bars.dropLast(1) + provisionalBar
            lastBar.isoDate < todayIso -> bars + provisionalBar
            else -> bars
        }
    }

    private fun mergeQuoteFundamentals(
        existing: FundamentalSummary?,
        quoteDto: QuoteEntryDto?
    ): FundamentalSummary? {
        val quoteFund = quoteDto?.fundamental
        if (existing == null && quoteFund == null) return null
        val pe = existing?.peRatio ?: quoteFund?.peRatio?.takeIf { it.isFinite() }
        val divYield = existing?.divYieldPct
            ?: (quoteFund?.divYield ?: quoteFund?.dividendYield)?.takeIf { it.isFinite() && it >= 0.0 }
        val w52High = existing?.week52High ?: quoteFund?.high52?.takeIf { it.isFinite() && it > 0.0 }
        val w52Low = existing?.week52Low ?: quoteFund?.low52?.takeIf { it.isFinite() && it > 0.0 }
        return FundamentalSummary(
            marketCap = existing?.marketCap,
            peRatio = pe,
            divYieldPct = divYield,
            week52High = w52High,
            week52Low = w52Low,
            sector = existing?.sector
        )
    }
}
