package com.schwabquant.app.domain.repository

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.data.remote.dto.OptionChainResponseDto
import com.schwabquant.app.data.remote.dto.PriceHistoryResponseDto
import com.schwabquant.app.data.remote.dto.QuoteEntryDto
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.TwoYearBarsResult
import com.schwabquant.app.domain.model.Watchlist
import kotlinx.coroutines.flow.Flow
import java.time.LocalDate

interface MarketDataRepository {
    fun observeWatchlistSymbols(): Flow<List<String>>
    suspend fun addToWatchlist(symbol: String, category: AssetCategory, betaToSpy: Double = 1.0)
    suspend fun removeFromWatchlist(symbol: String)

    fun observeWatchlists(): Flow<List<Watchlist>>
    suspend fun ensureDefaultWatchlistsSeeded()
    suspend fun createWatchlist(name: String, tickers: List<String> = emptyList()): Result<Long>
    suspend fun renameWatchlist(watchlistId: Long, newName: String): Result<Unit>
    suspend fun deleteWatchlist(watchlistId: Long): Result<Unit>
    suspend fun addTickerToWatchlist(watchlistId: Long, ticker: String): Result<Unit>
    suspend fun removeTickerFromWatchlist(watchlistId: Long, ticker: String): Result<Unit>

    suspend fun getQuotes(
        symbols: List<String>,
        forceRefresh: Boolean = false
    ): Result<Map<String, QuoteEntryDto>>

    @Deprecated("Use mode-isolated getOptionChain(symbol, executionMode, ...)")
    suspend fun getOptionChain(
        symbol: String,
        forceRefresh: Boolean = false
    ): Result<OptionChainResponseDto>

    @Deprecated("Use mode-isolated getSingleTickerOptionChain(symbol, executionMode, ...)")
    suspend fun getSingleTickerOptionChain(
        symbol: String,
        forceRefresh: Boolean = false
    ): Result<OptionChainResponseDto> = getOptionChain(symbol, forceRefresh)

    @Deprecated("Use mode-isolated getChartCandles(symbol, timeframe, executionMode, ...)")
    suspend fun getChartCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        forceRefresh: Boolean = false
    ): Result<List<ChartCandle>> = Result.failure(UnsupportedOperationException("getChartCandles not implemented"))

    suspend fun getChartCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean = true,
        anchorEndEpochSeconds: Long? = null,
        minDemoBars: Int = 0
    ): Result<ChartCandlesResult> = Result.failure(UnsupportedOperationException("getChartCandles not implemented"))

    suspend fun getOptionChain(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean = true,
        divYield: Double = 0.0
    ): Result<OptionChainResult> = Result.failure(UnsupportedOperationException("getOptionChain not implemented"))

    suspend fun getSingleTickerOptionChain(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean = true,
        divYield: Double = 0.0
    ): Result<OptionChainResult> = getOptionChain(symbol, executionMode, forceRefresh, allowLiveNetwork, divYield)

    suspend fun getPriceHistory(
        symbol: String,
        periodType: String = "year",
        period: Int = 1,
        frequencyType: String = "daily",
        frequency: Int = 1,
        forceRefresh: Boolean = false
    ): Result<PriceHistoryResponseDto>

    suspend fun getDailyClosesForTradingDate(
        symbol: String,
        tradingDate: LocalDate,
        forceRefresh: Boolean = false
    ): Result<List<ChartCandle>> =
        getChartCandles(symbol, ChartTimeframe.D1, ExecutionMode.LIVE, forceRefresh).map { it.candles }

    suspend fun getTwoYearDailyBars(
        symbol: String,
        executionMode: ExecutionMode,
        forceRefresh: Boolean = false,
        allowLiveNetwork: Boolean = true
    ): Result<TwoYearBarsResult> = Result.failure(UnsupportedOperationException("getTwoYearDailyBars not implemented"))

    suspend fun getFundamentalSummary(
        symbol: String,
        forceRefresh: Boolean = false
    ): Result<FundamentalSummary?> = Result.success(null)
}
