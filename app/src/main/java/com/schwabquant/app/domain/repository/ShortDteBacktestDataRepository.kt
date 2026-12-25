package com.schwabquant.app.domain.repository

import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainImportReport
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalSessionShardLoader
import com.schwabquant.app.core.quant.shortdte.backtest.ImportedChainSymbolCoverage
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestDataset
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestProgress
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.domain.model.ExecutionMode
import kotlinx.coroutines.flow.StateFlow
import java.io.InputStream

/**
 * Pure-JVM repository interface for Milestone 5 backtest historical 5m bars (30-day chunked
 * Schwab cache) and imported desktop `rth_open_backtest` option chain session shards.
 */
interface ShortDteBacktestDataRepository {

    val importedCoverage: StateFlow<List<ImportedChainSymbolCoverage>>

    suspend fun loadBacktestDataset(
        symbols: List<String>,
        window: ShortDteBacktestWindow,
        executionMode: ExecutionMode,
        forceRefresh: Boolean = false,
        allowLiveNetwork: Boolean = true,
        onProgress: ((ShortDteBacktestProgress) -> Unit)? = null
    ): Result<ShortDteBacktestDataset>

    fun createShardLoader(): HistoricalSessionShardLoader

    suspend fun importHistoricalChainStream(
        inputStream: InputStream,
        sourceName: String,
        fallbackSymbol: String? = null,
        onProgress: ((ShortDteBacktestProgress) -> Unit)? = null
    ): Result<HistoricalChainImportReport>

    suspend fun importHistoricalChainUri(
        uriString: String,
        displayName: String,
        onProgress: ((ShortDteBacktestProgress) -> Unit)? = null
    ): Result<HistoricalChainImportReport>

    suspend fun clearImportedHistoricalChains(symbol: String? = null): Result<Unit>

    suspend fun refreshImportedCoverage()
}
