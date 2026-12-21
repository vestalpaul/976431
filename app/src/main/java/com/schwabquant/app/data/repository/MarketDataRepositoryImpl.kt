package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.TokenBucketRateLimiter
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.IntradayCandleSanitizer
import com.schwabquant.app.core.quant.OptionChainParser
import com.schwabquant.app.data.local.dao.WatchlistDao
import com.schwabquant.app.data.local.entity.WatchlistEntity
import com.schwabquant.app.data.remote.api.SchwabMarketDataApi
import com.schwabquant.app.data.remote.dto.OptionChainResponseDto
import com.schwabquant.app.data.remote.dto.PriceHistoryResponseDto
import com.schwabquant.app.data.remote.dto.QuoteEntryDto
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.LiquidUniverse
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.TwoYearBarsResult
import com.schwabquant.app.domain.model.Watchlist
import com.schwabquant.app.domain.repository.MarketDataRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class MarketDataRepositoryImpl(
    private val marketDataApi: SchwabMarketDataApi,
    private val watchlistDao: WatchlistDao,
    private val demoChartCandleProvider: DemoChartCandleProvider = DemoChartCandleProvider(),
    private val rateLimiter: TokenBucketRateLimiter = TokenBucketRateLimiter(),
    private val nowProvider: () -> Long = System::currentTimeMillis,
    private val demoOptionChainProvider: DemoOptionChainProvider = DemoOptionChainProvider(),
    private val optionChainParser: OptionChainParser = OptionChainParser()
) : MarketDataRepository {

    @Inject
    constructor(
        marketDataApi: SchwabMarketDataApi,
        watchlistDao: WatchlistDao,
        demoChartCandleProvider: DemoChartCandleProvider,
        rateLimiter: TokenBucketRateLimiter,
        demoOptionChainProvider: DemoOptionChainProvider,
        optionChainParser: OptionChainParser
    ) : this(
        marketDataApi = marketDataApi,
        watchlistDao = watchlistDao,
        demoChartCandleProvider = demoChartCandleProvider,
        rateLimiter = rateLimiter,
        nowProvider = System::currentTimeMillis,
        demoOptionChainProvider = demoOptionChainProvider,
        optionChainParser = optionChainParser
    )

    private data class CachedEntry<T>(
        val data: T,
        val fetchedAtEpochMs: Long
    )

    private data class CachedChainEntry(
        val data: OptionChainResponseDto,
        val fetchedAtEpochMs: Long,
        val strikeCount: Int
    )

    private data class ChainCacheKey(
        val executionMode: ExecutionMode,
        val allowLiveNetwork: Boolean,
        val apiSymbol: String,
        val divYield: Double
    )

    private data class CachedParsedChainEntry(
        val result: OptionChainResult,
        val fetchedAtEpochMs: Long,
        val strikeCount: Int
    )

    private data class ChartCandlesCacheKey(
        val executionMode: ExecutionMode,
        val allowLiveNetwork: Boolean,
        val apiSymbol: String,
        val timeframe: ChartTimeframe,
        val anchorEndEpochSeconds: Long?,
        val minDemoBars: Int
    )

    private data class TwoYearBarsCacheKey(
        val executionMode: ExecutionMode,
        val allowLiveNetwork: Boolean,
        val symbol: String,
        val tradingDateIso: String
    )

    private val seedMutex = Mutex()
    private val quoteCache = ConcurrentHashMap<String, CachedEntry<QuoteEntryDto>>()
    private val optionChainCache = ConcurrentHashMap<String, CachedChainEntry>()
    private val parsedOptionChainCache = ConcurrentHashMap<ChainCacheKey, CachedParsedChainEntry>()
    private val chartCandlesCache = ConcurrentHashMap<ChartCandlesCacheKey, CachedEntry<ChartCandlesResult>>()
    private val priceHistoryCache = ConcurrentHashMap<String, CachedEntry<PriceHistoryResponseDto>>()
    private val dailyClosesByTradingDateCache = ConcurrentHashMap<String, List<ChartCandle>>()
    private val twoYearBarsCache = ConcurrentHashMap<TwoYearBarsCacheKey, TwoYearBarsResult>()
    private val fundamentalsCache = ConcurrentHashMap<String, CachedEntry<FundamentalSummary>>()

    override fun observeWatchlistSymbols(): Flow<List<String>> =
        observeWatchlists().map { lists ->
            val target = lists.firstOrNull { it.isDefault } ?: lists.firstOrNull()
            target?.tickers ?: LiquidUniverse.CORE_25_LIQUID_TICKERS
        }

    override suspend fun addToWatchlist(
        symbol: String,
        category: AssetCategory,
        betaToSpy: Double
    ) {
        ensureDefaultWatchlistsSeeded()
        val defaultList = watchlistDao.findDefault(LiquidUniverse.CORE_25_NAME)
            ?: watchlistDao.getAllOnce().firstOrNull()
            ?: return
        addTickerToWatchlist(defaultList.id, symbol)
    }

    override suspend fun removeFromWatchlist(symbol: String) {
        val defaultList = watchlistDao.findDefault(LiquidUniverse.CORE_25_NAME)
            ?: watchlistDao.getAllOnce().firstOrNull()
            ?: return
        removeTickerFromWatchlist(defaultList.id, symbol)
    }

    override fun observeWatchlists(): Flow<List<Watchlist>> =
        watchlistDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun ensureDefaultWatchlistsSeeded() {
        seedMutex.withLock {
            // Safeguard: skip if default exists OR rows were already migrated by MIGRATION_2_3.
            val existingDefault = watchlistDao.findDefault(LiquidUniverse.CORE_25_NAME)
            if (existingDefault != null || watchlistDao.count() > 0) {
                return@withLock
            }
            val now = nowProvider()
            watchlistDao.insert(
                WatchlistEntity(
                    name = LiquidUniverse.CORE_25_NAME,
                    tickersCsv = LiquidUniverse.CORE_25_LIQUID_TICKERS.joinToString(","),
                    isDefault = true,
                    createdAtEpochMs = now,
                    updatedAtEpochMs = now
                )
            )
        }
    }

    override suspend fun createWatchlist(
        name: String,
        tickers: List<String>
    ): Result<Long> = runCatching {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty()) { "Watchlist name cannot be empty." }
        val existing = watchlistDao.getAllOnce()
        require(existing.none { it.name.equals(cleanName, ignoreCase = true) }) {
            "A watchlist named '$cleanName' already exists."
        }
        val cleanTickers = tickers
            .map { SchwabSymbolNormalizer.toDisplaySymbol(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        val now = nowProvider()
        watchlistDao.insert(
            WatchlistEntity(
                name = cleanName,
                tickersCsv = cleanTickers.joinToString(","),
                isDefault = false,
                createdAtEpochMs = now,
                updatedAtEpochMs = now
            )
        )
    }

    override suspend fun renameWatchlist(watchlistId: Long, newName: String): Result<Unit> = runCatching {
        val cleanName = newName.trim()
        require(cleanName.isNotEmpty()) { "Watchlist name cannot be empty." }
        val entity = watchlistDao.getById(watchlistId)
            ?: error("Watchlist not found.")
        val others = watchlistDao.getAllOnce().filter { it.id != watchlistId }
        require(others.none { it.name.equals(cleanName, ignoreCase = true) }) {
            "A watchlist named '$cleanName' already exists."
        }
        watchlistDao.update(
            entity.copy(
                name = cleanName,
                updatedAtEpochMs = nowProvider()
            )
        )
    }

    override suspend fun deleteWatchlist(watchlistId: Long): Result<Unit> = runCatching {
        val entity = watchlistDao.getById(watchlistId) ?: error("Watchlist not found.")
        require(!entity.isDefault) {
            "Default watchlist '${entity.name}' cannot be deleted."
        }
        watchlistDao.deleteById(watchlistId)
    }

    override suspend fun addTickerToWatchlist(watchlistId: Long, ticker: String): Result<Unit> = runCatching {
        val cleanTicker = SchwabSymbolNormalizer.toDisplaySymbol(ticker)
        require(cleanTicker.isNotEmpty()) { "Ticker symbol cannot be empty." }
        val entity = watchlistDao.getById(watchlistId) ?: error("Watchlist not found.")
        val current = LiquidUniverse.parseTickersCsv(entity.tickersCsv).toMutableList()
        if (cleanTicker !in current) {
            current.add(cleanTicker)
            watchlistDao.update(
                entity.copy(
                    tickersCsv = current.joinToString(","),
                    updatedAtEpochMs = nowProvider()
                )
            )
        }
    }

    override suspend fun removeTickerFromWatchlist(watchlistId: Long, ticker: String): Result<Unit> = runCatching {
        val cleanTicker = SchwabSymbolNormalizer.toDisplaySymbol(ticker)
        val entity = watchlistDao.getById(watchlistId) ?: error("Watchlist not found.")
        val updated = LiquidUniverse.parseTickersCsv(entity.tickersCsv).filterNot { it == cleanTicker }
        watchlistDao.update(
            entity.copy(
                tickersCsv = updated.joinToString(","),
                updatedAtEpochMs = nowProvider()
            )
        )
    }

    override suspend fun getQuotes(
        symbols: List<String>,
        forceRefresh: Boolean
    ): Result<Map<String, QuoteEntryDto>> = try {
        val originals = symbols
            .filter { it.isNotBlank() }
            .distinct()

        if (originals.isEmpty()) {
            Result.success(emptyMap())
        } else {
            val apiToOriginals = LinkedHashMap<String, MutableList<String>>()
            originals.forEach { orig ->
                val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(orig)
                apiToOriginals.getOrPut(apiSym) { mutableListOf() }.add(orig)
            }

            val now = nowProvider()
            val result = linkedMapOf<String, QuoteEntryDto>()
            val toFetchApiSymbols = mutableListOf<String>()

            apiToOriginals.forEach { (apiSym, aliasList) ->
                val cached = if (!forceRefresh) quoteCache[apiSym] else null
                if (cached != null && (now - cached.fetchedAtEpochMs) < QUOTE_CACHE_TTL_MS) {
                    result[apiSym] = cached.data
                    aliasList.forEach { alias -> result[alias] = cached.data }
                } else {
                    toFetchApiSymbols.add(apiSym)
                }
            }

            toFetchApiSymbols.chunked(MAX_QUOTE_BATCH_SIZE).forEach { batch ->
                rateLimiter.acquire()
                val fetched = marketDataApi.getQuotes(batch.joinToString(","))
                val fetchedAt = nowProvider()
                fetched.forEach { (key, dto) ->
                    val apiKey = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(key)
                    quoteCache[apiKey] = CachedEntry(dto, fetchedAt)
                    result[key] = dto
                    result[apiKey] = dto
                    apiToOriginals[apiKey]?.forEach { alias -> result[alias] = dto }
                    val displayAlias = SchwabSymbolNormalizer.toDisplaySymbol(key)
                    result[displayAlias] = dto
                }
            }

            Result.success(result)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    @Deprecated("Use mode-isolated getOptionChain(symbol, executionMode, ...)")
    override suspend fun getOptionChain(
        symbol: String,
        forceRefresh: Boolean
    ): Result<OptionChainResponseDto> =
        fetchOptionChainInternal(
            symbol = symbol,
            minStrikeCount = SchwabSymbolNormalizer.strikeCountForSymbol(symbol),
            forceRefresh = forceRefresh
        )

    @Deprecated("Use mode-isolated getSingleTickerOptionChain(symbol, executionMode, ...)")
    override suspend fun getSingleTickerOptionChain(
        symbol: String,
        forceRefresh: Boolean
    ): Result<OptionChainResponseDto> =
        fetchOptionChainInternal(
            symbol = symbol,
            minStrikeCount = SINGLE_TICKER_STRIKE_COUNT,
            forceRefresh = forceRefresh
        )

    override suspend fun getOptionChain(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean,
        divYield: Double
    ): Result<OptionChainResult> =
        fetchModeIsolatedOptionChain(
            symbol = symbol,
            minStrikeCount = SchwabSymbolNormalizer.strikeCountForSymbol(symbol),
            executionMode = executionMode,
            forceRefresh = forceRefresh,
            allowLiveNetwork = allowLiveNetwork,
            divYield = divYield
        )

    override suspend fun getSingleTickerOptionChain(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean,
        divYield: Double
    ): Result<OptionChainResult> =
        fetchModeIsolatedOptionChain(
            symbol = symbol,
            minStrikeCount = SINGLE_TICKER_STRIKE_COUNT,
            executionMode = executionMode,
            forceRefresh = forceRefresh,
            allowLiveNetwork = allowLiveNetwork,
            divYield = divYield
        )

    private suspend fun fetchOptionChainInternal(
        symbol: String,
        minStrikeCount: Int,
        forceRefresh: Boolean
    ): Result<OptionChainResponseDto> = try {
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        val now = nowProvider()
        val cached = if (!forceRefresh) optionChainCache[apiSym] else null
        if (cached != null &&
            cached.strikeCount >= minStrikeCount &&
            (now - cached.fetchedAtEpochMs) < CHAIN_CACHE_TTL_MS
        ) {
            Result.success(cached.data)
        } else {
            val requestedStrikes = maxOf(minStrikeCount, SchwabSymbolNormalizer.strikeCountForSymbol(apiSym))
            rateLimiter.acquire()
            val fresh = marketDataApi.getOptionChain(
                symbol = apiSym,
                strikeCount = requestedStrikes
            )
            optionChainCache[apiSym] = CachedChainEntry(fresh, nowProvider(), requestedStrikes)
            Result.success(fresh)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private suspend fun fetchModeIsolatedOptionChain(
        symbol: String,
        minStrikeCount: Int,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean,
        divYield: Double
    ): Result<OptionChainResult> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        val now = nowProvider()
        val requestedStrikes = maxOf(minStrikeCount, SchwabSymbolNormalizer.strikeCountForSymbol(apiSym))

        if (executionMode == ExecutionMode.LIVE && !allowLiveNetwork) {
            return Result.failure(
                IllegalStateException("Live network disabled in LIVE mode for option chain $displaySym.")
            )
        }

        val cacheKey = ChainCacheKey(
            executionMode = executionMode,
            allowLiveNetwork = allowLiveNetwork,
            apiSymbol = apiSym,
            divYield = divYield
        )

        if (!forceRefresh) {
            val cached = parsedOptionChainCache[cacheKey]
            if (cached != null &&
                cached.strikeCount >= requestedStrikes &&
                (now - cached.fetchedAtEpochMs) < CHAIN_CACHE_TTL_MS &&
                (executionMode != ExecutionMode.LIVE || cached.result.origin == MarketDataOrigin.LIVE)
            ) {
                return Result.success(cached.result)
            }
        }

        var liveFailure: Throwable? = null
        if (allowLiveNetwork) {
            val liveAttempt = try {
                rateLimiter.acquire()
                val dto = marketDataApi.getOptionChain(
                    symbol = apiSym,
                    strikeCount = requestedStrikes
                )
                val parsed = optionChainParser.parse(
                    dto = dto,
                    divYield = divYield,
                    fetchedAtEpochMs = nowProvider()
                )
                val normalizedChain = if (parsed.symbol.isBlank()) {
                    parsed.copy(symbol = displaySym)
                } else {
                    parsed
                }
                if (normalizedChain.underlyingPrice <= 0.0 || normalizedChain.contracts.isEmpty()) {
                    Result.failure(
                        IllegalStateException("Live option chain empty or invalid for $displaySym.")
                    )
                } else {
                    Result.success(
                        OptionChainResult(
                            symbol = displaySym,
                            chain = normalizedChain,
                            origin = MarketDataOrigin.LIVE
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            val liveResult = liveAttempt.getOrNull()
            if (liveResult != null) {
                parsedOptionChainCache[cacheKey] = CachedParsedChainEntry(
                    result = liveResult,
                    fetchedAtEpochMs = nowProvider(),
                    strikeCount = requestedStrikes
                )
                return Result.success(liveResult)
            }
            liveFailure = liveAttempt.exceptionOrNull()
        }

        if (executionMode == ExecutionMode.LIVE) {
            return Result.failure(
                liveFailure ?: IllegalStateException("Live option chain unavailable for $displaySym.")
            )
        }

        val demoData = demoOptionChainProvider.buildDemoData(displaySym, nowEpochMs = now)
        val demoOrigin = if (allowLiveNetwork) MarketDataOrigin.DEMO_FALLBACK else MarketDataOrigin.DEMO
        val demoResult = OptionChainResult(
            symbol = displaySym,
            chain = demoData.chain,
            origin = demoOrigin,
            volRank = demoData.volRank,
            sma50 = demoData.sma50
        )
        parsedOptionChainCache[cacheKey] = CachedParsedChainEntry(
            result = demoResult,
            fetchedAtEpochMs = nowProvider(),
            strikeCount = requestedStrikes
        )
        return Result.success(demoResult)
    }

    @Deprecated("Use mode-isolated getChartCandles(symbol, timeframe, executionMode, ...)")
    override suspend fun getChartCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        forceRefresh: Boolean
    ): Result<List<ChartCandle>> =
        getChartCandles(
            symbol = symbol,
            timeframe = timeframe,
            executionMode = ExecutionMode.LIVE,
            forceRefresh = forceRefresh,
            allowLiveNetwork = true
        ).map { it.candles }

    override suspend fun getChartCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean,
        anchorEndEpochSeconds: Long?,
        minDemoBars: Int
    ): Result<ChartCandlesResult> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val isSignedInternal = SchwabSymbolNormalizer.isSignedInternalSymbol(displaySym)
        val now = nowProvider()
        val query = ChartTimeframeMapper.toSchwabQuery(
            symbol = symbol,
            timeframe = timeframe,
            nowEpochMs = now
        )
        val ttlMs = if (timeframe.isIntraday) INTRADAY_CHART_CACHE_TTL_MS else DAILY_CHART_CACHE_TTL_MS

        if (executionMode == ExecutionMode.LIVE && !allowLiveNetwork) {
            return Result.failure(
                IllegalStateException("Live network disabled in LIVE mode for $displaySym ${timeframe.label}.")
            )
        }

        val cacheKey = if (executionMode == ExecutionMode.LIVE) {
            ChartCandlesCacheKey(
                executionMode = ExecutionMode.LIVE,
                allowLiveNetwork = true,
                apiSymbol = query.apiSymbol,
                timeframe = timeframe,
                anchorEndEpochSeconds = null,
                minDemoBars = 0
            )
        } else {
            ChartCandlesCacheKey(
                executionMode = ExecutionMode.SHADOW,
                allowLiveNetwork = allowLiveNetwork,
                apiSymbol = query.apiSymbol,
                timeframe = timeframe,
                anchorEndEpochSeconds = anchorEndEpochSeconds,
                minDemoBars = minDemoBars
            )
        }

        if (!forceRefresh) {
            val cached = chartCandlesCache[cacheKey]
            if (cached != null &&
                (now - cached.fetchedAtEpochMs) < ttlMs &&
                (executionMode != ExecutionMode.LIVE ||
                    (cached.data.origin == MarketDataOrigin.LIVE && cached.data.candles.isNotEmpty()))
            ) {
                return Result.success(cached.data)
            }
        }

        var liveFailure: Throwable? = null
        if (allowLiveNetwork) {
            val liveAttempt = try {
                rateLimiter.acquire()
                val primaryAttempt = try {
                    Result.success(
                        marketDataApi.getPriceHistory(
                            symbol = query.apiSymbol,
                            periodType = query.periodType,
                            period = query.period,
                            frequencyType = query.frequencyType,
                            frequency = query.frequency,
                            startDate = query.startDateEpochMs,
                            endDate = query.endDateEpochMs ?: now,
                            needExtendedHoursData = query.needExtendedHoursData
                        )
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }

                val primaryDto = primaryAttempt.getOrNull()
                val fresh = if (primaryDto != null && primaryDto.candles.isNotEmpty()) {
                    primaryDto
                } else if (query.fallbackPeriod != null) {
                    rateLimiter.acquire()
                    marketDataApi.getPriceHistory(
                        symbol = query.apiSymbol,
                        periodType = query.periodType,
                        period = query.fallbackPeriod,
                        frequencyType = query.frequencyType,
                        frequency = query.frequency,
                        startDate = null,
                        endDate = now,
                        needExtendedHoursData = query.needExtendedHoursData
                    )
                } else {
                    primaryAttempt.getOrThrow()
                }

                val normalized = ChartTimeframeMapper.normalizeCandles(
                    dtos = fresh.candles,
                    allowSignedPrices = isSignedInternal
                )
                val sanitized = if (timeframe.isIntraday && !isSignedInternal) {
                    IntradayCandleSanitizer.sanitizeChartCandles(normalized).candles
                } else {
                    normalized
                }
                val resultCandles = if (timeframe == ChartTimeframe.H1) {
                    ChartTimeframeMapper.aggregateToHourlyCandles(sanitized)
                } else {
                    sanitized
                }
                if (resultCandles.isEmpty()) {
                    Result.failure(
                        IllegalStateException("Live ${timeframe.label} chart candles empty for $displaySym.")
                    )
                } else {
                    Result.success(
                        ChartCandlesResult(
                            symbol = displaySym,
                            timeframe = timeframe,
                            candles = resultCandles,
                            origin = MarketDataOrigin.LIVE
                        )
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }

            val liveResult = liveAttempt.getOrNull()
            if (liveResult != null) {
                chartCandlesCache[cacheKey] = CachedEntry(liveResult, nowProvider())
                return Result.success(liveResult)
            }
            liveFailure = liveAttempt.exceptionOrNull()
        }

        if (executionMode == ExecutionMode.LIVE) {
            return Result.failure(
                liveFailure ?: IllegalStateException("Live ${timeframe.label} chart candles unavailable for $displaySym.")
            )
        }

        val rawDemo = if (anchorEndEpochSeconds != null || minDemoBars > 0) {
            demoChartCandleProvider.buildAlignedDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                anchorEndEpochSeconds = anchorEndEpochSeconds,
                minBars = minDemoBars,
                nowEpochMs = now
            )
        } else {
            demoChartCandleProvider.buildDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                nowEpochMs = now
            )
        }
        val sanitizedDemo = if (timeframe.isIntraday && !isSignedInternal) {
            IntradayCandleSanitizer.sanitizeChartCandles(rawDemo).candles
        } else {
            rawDemo
        }
        val demoOrigin = if (allowLiveNetwork) MarketDataOrigin.DEMO_FALLBACK else MarketDataOrigin.DEMO
        val demoResult = ChartCandlesResult(
            symbol = displaySym,
            timeframe = timeframe,
            candles = sanitizedDemo,
            origin = demoOrigin
        )
        chartCandlesCache[cacheKey] = CachedEntry(demoResult, nowProvider())
        return Result.success(demoResult)
    }

    override suspend fun getPriceHistory(
        symbol: String,
        periodType: String,
        period: Int,
        frequencyType: String,
        frequency: Int,
        forceRefresh: Boolean
    ): Result<PriceHistoryResponseDto> = try {
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        val cacheKey = "$apiSym|$periodType|$period|$frequencyType|$frequency"
        val now = nowProvider()
        val cached = if (!forceRefresh) priceHistoryCache[cacheKey] else null
        if (cached != null && (now - cached.fetchedAtEpochMs) < PRICE_HISTORY_CACHE_TTL_MS) {
            Result.success(cached.data)
        } else {
            rateLimiter.acquire()
            val fresh = marketDataApi.getPriceHistory(
                symbol = apiSym,
                periodType = periodType,
                period = period,
                frequencyType = frequencyType,
                frequency = frequency,
                endDate = now
            )
            priceHistoryCache[cacheKey] = CachedEntry(fresh, nowProvider())
            Result.success(fresh)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    override suspend fun getDailyClosesForTradingDate(
        symbol: String,
        tradingDate: LocalDate,
        forceRefresh: Boolean
    ): Result<List<ChartCandle>> = try {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val dateKey = "$displaySym|$tradingDate"
        val cached = if (!forceRefresh) dailyClosesByTradingDateCache[dateKey] else null
        if (cached != null) {
            Result.success(cached)
        } else {
            val candles = getChartCandles(
                symbol = displaySym,
                timeframe = ChartTimeframe.D1,
                executionMode = ExecutionMode.LIVE,
                forceRefresh = forceRefresh
            ).getOrThrow().candles
            if (candles.isNotEmpty()) {
                dailyClosesByTradingDateCache.keys
                    .filter { it.startsWith("$displaySym|") && it != dateKey }
                    .forEach { dailyClosesByTradingDateCache.remove(it) }
                dailyClosesByTradingDateCache[dateKey] = candles
            }
            Result.success(candles)
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    override suspend fun getTwoYearDailyBars(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean
    ): Result<TwoYearBarsResult> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        if (executionMode == ExecutionMode.LIVE && !allowLiveNetwork) {
            return Result.failure(
                IllegalStateException("Live network disabled in LIVE mode for 2-year daily price history $displaySym.")
            )
        }

        val now = nowProvider()
        val tradingDateIso = Instant.ofEpochMilli(now)
            .atZone(ChartTimeframeMapper.NEW_YORK_ZONE)
            .toLocalDate()
            .toString()
        val cacheKey = TwoYearBarsCacheKey(
            executionMode = executionMode,
            allowLiveNetwork = allowLiveNetwork,
            symbol = displaySym,
            tradingDateIso = tradingDateIso
        )

        if (!forceRefresh) {
            twoYearBarsCache[cacheKey]?.let { cached ->
                if (executionMode != ExecutionMode.LIVE ||
                    (cached.origin == MarketDataOrigin.LIVE && cached.bars.isNotEmpty())
                ) {
                    return Result.success(cached)
                }
            }
        }

        var liveFailure: Throwable? = null
        if (allowLiveNetwork) {
            val liveResult = try {
                rateLimiter.acquire()
                val dto = marketDataApi.getPriceHistory(
                    symbol = apiSym,
                    periodType = "year",
                    period = 2,
                    frequencyType = "daily",
                    frequency = 1,
                    endDate = now,
                    needExtendedHoursData = false
                )
                Result.success(ChartTimeframeMapper.normalizeCandles(dto.candles))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val liveBars = liveResult.getOrNull()
            if (!liveBars.isNullOrEmpty()) {
                val entry = TwoYearBarsResult(
                    symbol = displaySym,
                    bars = liveBars,
                    origin = MarketDataOrigin.LIVE,
                    tradingDateIso = tradingDateIso
                )
                twoYearBarsCache.keys
                    .filter {
                        it.executionMode == executionMode &&
                            it.allowLiveNetwork == allowLiveNetwork &&
                            it.symbol == displaySym &&
                            it.tradingDateIso != tradingDateIso
                    }
                    .forEach { twoYearBarsCache.remove(it) }
                twoYearBarsCache[cacheKey] = entry
                return Result.success(entry)
            }
            liveFailure = liveResult.exceptionOrNull()
        }

        if (executionMode == ExecutionMode.LIVE) {
            return Result.failure(
                liveFailure ?: IllegalStateException("Live 2-year daily price history unavailable for $displaySym.")
            )
        }

        val demoBars = demoChartCandleProvider.buildTwoYearDailyDemoBars(displaySym, nowEpochMs = now)
        val demoOrigin = if (allowLiveNetwork) MarketDataOrigin.DEMO_FALLBACK else MarketDataOrigin.DEMO
        val demoEntry = TwoYearBarsResult(
            symbol = displaySym,
            bars = demoBars,
            origin = demoOrigin,
            tradingDateIso = tradingDateIso
        )
        twoYearBarsCache.keys
            .filter {
                it.executionMode == ExecutionMode.SHADOW &&
                    it.allowLiveNetwork == allowLiveNetwork &&
                    it.symbol == displaySym &&
                    it.tradingDateIso != tradingDateIso
            }
            .forEach { twoYearBarsCache.remove(it) }
        twoYearBarsCache[cacheKey] = demoEntry
        return Result.success(demoEntry)
    }

    override suspend fun getFundamentalSummary(
        symbol: String,
        forceRefresh: Boolean
    ): Result<FundamentalSummary?> = try {
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        val now = nowProvider()
        val cached = if (!forceRefresh) fundamentalsCache[apiSym] else null
        if (cached != null && (now - cached.fetchedAtEpochMs) < PRICE_HISTORY_CACHE_TTL_MS) {
            Result.success(cached.data)
        } else {
            rateLimiter.acquire()
            val response = marketDataApi.getInstruments(
                symbol = apiSym,
                projection = "fundamental"
            )
            val entry = response.instruments.firstOrNull {
                it.symbol.equals(apiSym, ignoreCase = true) ||
                    it.fundamental?.symbol.equals(apiSym, ignoreCase = true)
            } ?: response.instruments.firstOrNull()

            if (entry == null) {
                Result.success(null)
            } else {
                val fund = entry.fundamental
                val summary = FundamentalSummary(
                    marketCap = fund?.marketCap?.takeIf { it.isFinite() && it > 0.0 },
                    peRatio = fund?.peRatio?.takeIf { it.isFinite() },
                    divYieldPct = (fund?.divYield ?: fund?.dividendYield)?.takeIf { it.isFinite() && it >= 0.0 },
                    week52High = fund?.high52?.takeIf { it.isFinite() && it > 0.0 },
                    week52Low = fund?.low52?.takeIf { it.isFinite() && it > 0.0 },
                    sector = (entry.sector ?: fund?.sector)?.trim()?.takeIf { it.isNotEmpty() }
                )
                fundamentalsCache[apiSym] = CachedEntry(summary, nowProvider())
                Result.success(summary)
            }
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    private fun WatchlistEntity.toDomain(): Watchlist = Watchlist(
        id = id,
        name = name,
        tickers = LiquidUniverse.parseTickersCsv(tickersCsv),
        isDefault = isDefault,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs
    )

    companion object {
        private const val QUOTE_CACHE_TTL_MS = 5_000L
        private const val CHAIN_CACHE_TTL_MS = 60_000L
        private const val PRICE_HISTORY_CACHE_TTL_MS = 15 * 60_000L
        private const val INTRADAY_CHART_CACHE_TTL_MS = 15_000L
        private const val DAILY_CHART_CACHE_TTL_MS = 5 * 60_000L
        private const val SINGLE_TICKER_STRIKE_COUNT = 100
        private const val MAX_QUOTE_BATCH_SIZE = 50
    }
}
