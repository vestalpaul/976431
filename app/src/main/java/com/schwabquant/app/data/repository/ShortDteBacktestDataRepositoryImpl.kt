package com.schwabquant.app.data.repository

import android.content.Context
import android.net.Uri
import com.schwabquant.app.core.network.TokenBucketRateLimiter
import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainCsvParser
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalChainImportReport
import com.schwabquant.app.core.quant.shortdte.backtest.HistoricalSessionShardLoader
import com.schwabquant.app.core.quant.shortdte.backtest.ImportedChainSymbolCoverage
import com.schwabquant.app.core.quant.shortdte.backtest.PersistedBacktestCandle
import com.schwabquant.app.core.quant.shortdte.backtest.PersistedHistoricalChainSessionShard
import com.schwabquant.app.core.quant.shortdte.backtest.PersistedSymbolBarCachePayload
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestDataset
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestJsonCodec
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestProgress
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.data.remote.api.SchwabMarketDataApi
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.repository.ShortDteBacktestDataRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round
import kotlin.math.sin

/**
 * Manages 30-calendar-day chunked Schwab 5m historical bar caching (behind [TokenBucketRateLimiter],
 * preserving signed `$TICK` bars, atomic writes, 8 MB per-file cap) and imported desktop
 * `rth_open_backtest` option chain shards (64 MB total directory cap, oldest-first eviction).
 *
 * Firewall invariant: NEVER writes `DEMO_SYNTHETIC` bars to disk cache and fails closed in
 * [ExecutionMode.LIVE] whenever Schwab network fails or primary bars are empty.
 */
@Singleton
class ShortDteBacktestDataRepositoryImpl internal constructor(
    private val barsDir: File,
    private val chainsDir: File,
    private val marketDataApi: SchwabMarketDataApi,
    private val rateLimiter: TokenBucketRateLimiter,
    private val historicalChainCsvParser: HistoricalChainCsvParser,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis,
    private val uriStreamOpener: (String) -> InputStream? = { null },
    private val maxBarCacheFileBytes: Long = DEFAULT_MAX_BAR_CACHE_FILE_BYTES,
    private val maxChainDirBytes: Long = DEFAULT_MAX_CHAIN_DIR_BYTES,
    private val autoRefreshCoverageOnInit: Boolean = true
) : ShortDteBacktestDataRepository {

    @Inject
    constructor(
        @ApplicationContext context: Context,
        marketDataApi: SchwabMarketDataApi,
        rateLimiter: TokenBucketRateLimiter,
        historicalChainCsvParser: HistoricalChainCsvParser
    ) : this(
        barsDir = File(context.filesDir, BARS_DIR_NAME),
        chainsDir = File(context.filesDir, CHAINS_DIR_NAME),
        marketDataApi = marketDataApi,
        rateLimiter = rateLimiter,
        historicalChainCsvParser = historicalChainCsvParser,
        ioDispatcher = Dispatchers.IO,
        nowEpochMsProvider = System::currentTimeMillis,
        uriStreamOpener = { uriString ->
            context.contentResolver.openInputStream(Uri.parse(uriString))
        },
        maxBarCacheFileBytes = DEFAULT_MAX_BAR_CACHE_FILE_BYTES,
        maxChainDirBytes = DEFAULT_MAX_CHAIN_DIR_BYTES,
        autoRefreshCoverageOnInit = true
    )

    private val barCacheMutex = Mutex()
    private val chainStorageMutex = Mutex()
    private val initScope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val _importedCoverage = MutableStateFlow<List<ImportedChainSymbolCoverage>>(emptyList())
    override val importedCoverage: StateFlow<List<ImportedChainSymbolCoverage>> =
        _importedCoverage.asStateFlow()

    init {
        if (autoRefreshCoverageOnInit) {
            initScope.launch {
                runCatching { refreshImportedCoverage() }
                    .onFailure { if (it is CancellationException) throw it }
            }
        }
    }

    override suspend fun loadBacktestDataset(
        symbols: List<String>,
        window: ShortDteBacktestWindow,
        executionMode: ExecutionMode,
        forceRefresh: Boolean,
        allowLiveNetwork: Boolean,
        onProgress: ((ShortDteBacktestProgress) -> Unit)?
    ): Result<ShortDteBacktestDataset> = withContext(ioDispatcher) {
        try {
            val primarySymbols = symbols
                .map { SchwabSymbolNormalizer.toDisplaySymbol(it) }
                .filter { it.isNotEmpty() }
                .distinct()
                .ifEmpty { listOf("SPY", "QQQ") }

            val requiredSymbols = buildSet {
                addAll(primarySymbols)
                if ("SPY" in primarySymbols || "QQQ" in primarySymbols) {
                    add("SPY")
                    add("QQQ")
                }
            }.toList()

            val targetSessions = window.sessions + WARMUP_TRADING_SESSIONS
            val nowMs = nowEpochMsProvider()
            val endDateEt = Instant.ofEpochMilli(nowMs)
                .atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
                .toLocalDate()
            val startDateEt = subtractTradingDays(endDateEt, targetSessions)
            val startEpochMs = ShortDteTradingCalendar.toEpochSeconds(startDateEt, LocalTime.of(4, 0)) * 1_000L

            if (executionMode == ExecutionMode.LIVE && !allowLiveNetwork) {
                return@withContext Result.failure(
                    IllegalStateException("Live network disabled in LIVE mode for Short-DTE backtest.")
                )
            }

            val allSymbolsToFetch = requiredSymbols + listOf(VIX_SYMBOL, VXN_SYMBOL, TICK_SYMBOL)
            val barsBySymbol = LinkedHashMap<String, List<ChartCandle>>()
            val warnings = mutableListOf<String>()
            var fetchedLiveCount = 0
            var cachedCount = 0
            var liveFailure: Throwable? = null

            for ((idx, sym) in allSymbolsToFetch.withIndex()) {
                currentCoroutineContext().ensureActive()
                val frac = (idx.toFloat() / allSymbolsToFetch.size.toFloat()).coerceIn(0f, 0.95f)
                onProgress?.invoke(
                    ShortDteBacktestProgress(
                        stage = "Loading 5m history ($sym)",
                        fraction = frac,
                        detail = "${idx + 1}/${allSymbolsToFetch.size}"
                    )
                )

                val cached = barCacheMutex.withLock { readBarCacheLocked(sym) }
                val hasEnoughCache = !forceRefresh &&
                    cached != null &&
                    cached.candles.isNotEmpty() &&
                    countDistinctTradingSessions(cached.candles) >= targetSessions - 2 &&
                    (nowMs - cached.updatedAtEpochMs) < INCREMENTAL_REFRESH_MS

                if (hasEnoughCache) {
                    barsBySymbol[sym] = cached!!.candles.map { it.toChartCandle() }
                    cachedCount++
                    continue
                }

                if (!allowLiveNetwork) {
                    if (cached != null && cached.candles.isNotEmpty()) {
                        barsBySymbol[sym] = cached.candles.map { it.toChartCandle() }
                        cachedCount++
                    }
                    continue
                }

                val existingCandles = if (!forceRefresh) {
                    cached?.candles?.map { it.toChartCandle() }.orEmpty()
                } else {
                    emptyList()
                }
                val fetchStartMs = if (existingCandles.isNotEmpty() &&
                    countDistinctTradingSessions(cached!!.candles) >= targetSessions - 2
                ) {
                    max(startEpochMs, (existingCandles.last().epochSeconds - TAIL_OVERLAP_SECONDS) * 1_000L)
                } else {
                    startEpochMs
                }

                val fetchResult = runCatching {
                    fetchChunked5mBars(
                        symbol = sym,
                        startEpochMs = fetchStartMs,
                        endEpochMs = nowMs
                    )
                }
                fetchResult.onSuccess { freshBars ->
                    val merged = mergeAndTrimBars(existingCandles, freshBars, targetSessions + 10)
                    if (merged.isNotEmpty()) {
                        barsBySymbol[sym] = merged
                        fetchedLiveCount++
                        barCacheMutex.withLock {
                            writeBarCacheLocked(sym, merged, nowMs)
                        }
                    } else if (existingCandles.isNotEmpty()) {
                        barsBySymbol[sym] = existingCandles
                        cachedCount++
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    if (sym in primarySymbols) {
                        liveFailure = err
                    }
                    if (existingCandles.isNotEmpty()) {
                        barsBySymbol[sym] = existingCandles
                        cachedCount++
                        warnings.add("Using cached $sym 5m bars (${err.message ?: "offline"})")
                    } else {
                        warnings.add("$sym 5m fetch failed: ${err.message ?: "network error"}")
                    }
                }
            }

            val hasAllPrimary = primarySymbols.all { barsBySymbol[it].orEmpty().isNotEmpty() }
            if (executionMode == ExecutionMode.LIVE && !hasAllPrimary) {
                return@withContext Result.failure(
                    liveFailure ?: IllegalStateException(
                        "LIVE backtest blocked: missing Schwab 5m bars for ${primarySymbols.filter { barsBySymbol[it].orEmpty().isEmpty() }}"
                    )
                )
            }

            if (hasAllPrimary) {
                val originLabel = when {
                    fetchedLiveCount > 0 && cachedCount > 0 -> "SCHWAB_LIVE+CACHE"
                    fetchedLiveCount > 0 -> "SCHWAB_LIVE"
                    else -> "SCHWAB_CACHE"
                }
                val sessionDates = extractSessionDates(
                    requiredSymbols.flatMap { barsBySymbol[it].orEmpty() }
                )
                val evalDates = sessionDates.takeLast(window.sessions)
                val primaryMap = LinkedHashMap<String, List<PersistedBacktestCandle>>()
                requiredSymbols.forEach { sym ->
                    barsBySymbol[sym]?.let { list ->
                        primaryMap[sym] = list.map(PersistedBacktestCandle::fromChartCandle)
                    }
                }
                return@withContext Result.success(
                    ShortDteBacktestDataset(
                        barsBySymbol = primaryMap,
                        vixBars = barsBySymbol[VIX_SYMBOL].orEmpty().map(PersistedBacktestCandle::fromChartCandle),
                        vxnBars = barsBySymbol[VXN_SYMBOL].orEmpty().map(PersistedBacktestCandle::fromChartCandle),
                        tickBars = barsBySymbol[TICK_SYMBOL].orEmpty().map(PersistedBacktestCandle::fromChartCandle),
                        originLabel = originLabel,
                        sessionDatesIso = sessionDates.map { it.toString() },
                        evaluationStartDateIso = (evalDates.firstOrNull() ?: startDateEt).toString(),
                        evaluationEndDateIso = (evalDates.lastOrNull() ?: endDateEt).toString(),
                        fetchedAtEpochMs = nowMs,
                        warnings = warnings
                    )
                )
            }

            // SHADOW-only deterministic offline fallback (NEVER written to disk cache!)
            val demoDataset = buildDeterministicDemoDataset(
                requiredSymbols = requiredSymbols,
                window = window,
                endDateEt = endDateEt,
                nowMs = nowMs,
                warnings = warnings + "Offline SHADOW fallback: using deterministic multi-session DEMO_SYNTHETIC bars (not cached to disk)."
            )
            Result.success(demoDataset)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override fun createShardLoader(): HistoricalSessionShardLoader =
        HistoricalSessionShardLoader { symbol, sessionDateIso ->
            val file = runCatching { shardFileFor(symbol, sessionDateIso) }.getOrNull()
                ?: return@HistoricalSessionShardLoader null
            if (!file.exists() || !file.isFile) return@HistoricalSessionShardLoader null
            runCatching {
                ShortDteBacktestJsonCodec.decodeSessionShard(file.readText(StandardCharsets.UTF_8))
            }.getOrNull()
        }

    override suspend fun importHistoricalChainStream(
        inputStream: InputStream,
        sourceName: String,
        fallbackSymbol: String?,
        onProgress: ((ShortDteBacktestProgress) -> Unit)?
    ): Result<HistoricalChainImportReport> = withContext(ioDispatcher) {
        try {
            onProgress?.invoke(ShortDteBacktestProgress("Parsing historical chains", 0.1f, sourceName))
            var writtenShards = 0
            var totalEvicted = 0
            val report = chainStorageMutex.withLock {
                val parsedReport = historicalChainCsvParser.parseStream(
                    inputStream = inputStream,
                    sourceName = sourceName,
                    fallbackSymbol = fallbackSymbol,
                    onSessionShard = { shard ->
                        writeMergedShardLocked(shard)
                        totalEvicted += enforceChainDirCapLocked()
                        writtenShards++
                        onProgress?.invoke(
                            ShortDteBacktestProgress(
                                stage = "Importing ${shard.symbol}",
                                fraction = min(0.90f, 0.10f + writtenShards * 0.02f),
                                detail = shard.sessionDateIso
                            )
                        )
                    }
                )
                totalEvicted += enforceChainDirCapLocked()
                parsedReport.copy(evictedShards = totalEvicted)
            }
            refreshImportedCoverage()
            onProgress?.invoke(ShortDteBacktestProgress("Import complete", 1.0f, "${report.sessionsWritten} sessions"))
            Result.success(report)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun importHistoricalChainUri(
        uriString: String,
        displayName: String,
        onProgress: ((ShortDteBacktestProgress) -> Unit)?
    ): Result<HistoricalChainImportReport> = withContext(ioDispatcher) {
        val stream = runCatching { uriStreamOpener(uriString) }.getOrNull()
            ?: return@withContext Result.failure(
                IllegalStateException("Unable to open selected document '$displayName'.")
            )
        stream.use { input ->
            importHistoricalChainStream(
                inputStream = input,
                sourceName = displayName,
                onProgress = onProgress
            )
        }
    }

    override suspend fun clearImportedHistoricalChains(symbol: String?): Result<Unit> =
        withContext(ioDispatcher) {
            try {
                chainStorageMutex.withLock {
                    if (symbol.isNullOrBlank()) {
                        if (chainsDir.exists()) {
                            chainsDir.deleteRecursively()
                        }
                    } else {
                        val safe = sanitizeFileToken(symbol)
                        val basePath = chainsDir.toPath().toAbsolutePath().normalize()
                        val symPath = basePath.resolve(safe).normalize()
                        require(symPath.startsWith(basePath) && symPath != basePath) {
                            "Resolved chain directory escapes base chainsDir for symbol '$symbol'."
                        }
                        val symDir = symPath.toFile()
                        if (symDir.exists()) {
                            symDir.deleteRecursively()
                        }
                    }
                }
                refreshImportedCoverage()
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    override suspend fun refreshImportedCoverage() {
        val coverage = withContext(ioDispatcher) {
            chainStorageMutex.withLock { scanCoverageLocked() }
        }
        _importedCoverage.value = coverage
    }

    private suspend fun fetchChunked5mBars(
        symbol: String,
        startEpochMs: Long,
        endEpochMs: Long
    ): List<ChartCandle> {
        val apiSym = SchwabSymbolNormalizer.toSchwabMarketDataSymbol(symbol)
        val isSigned = SchwabSymbolNormalizer.isSignedInternalSymbol(symbol)
        val collected = LinkedHashMap<Long, ChartCandle>()
        var chunkStart = startEpochMs
        while (chunkStart < endEpochMs) {
            currentCoroutineContext().ensureActive()
            val chunkEnd = min(endEpochMs, chunkStart + CHUNK_30_DAYS_MS)
            rateLimiter.acquire()
            val dto = marketDataApi.getPriceHistory(
                symbol = apiSym,
                periodType = "day",
                period = null,
                frequencyType = "minute",
                frequency = 5,
                startDate = chunkStart,
                endDate = chunkEnd,
                needExtendedHoursData = true
            )
            val normalized = ChartTimeframeMapper.normalizeCandles(
                dtos = dto.candles,
                allowSignedPrices = isSigned
            )
            for (c in normalized) {
                collected[c.epochSeconds] = c
            }
            chunkStart = chunkEnd + 1L
        }
        return collected.values.sortedBy { it.epochSeconds }
    }

    private fun mergeAndTrimBars(
        existing: List<ChartCandle>,
        fresh: List<ChartCandle>,
        maxSessions: Int
    ): List<ChartCandle> {
        val byEpoch = LinkedHashMap<Long, ChartCandle>(existing.size + fresh.size)
        for (c in existing) byEpoch[c.epochSeconds] = c
        for (c in fresh) byEpoch[c.epochSeconds] = c
        val sorted = byEpoch.values.sortedBy { it.epochSeconds }
        val dates = extractSessionDates(sorted)
        if (dates.size <= maxSessions) return sorted
        val cutoffDate = dates[dates.size - maxSessions]
        return sorted.filter {
            !ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate().isBefore(cutoffDate)
        }
    }

    private fun readBarCacheLocked(symbol: String): PersistedSymbolBarCachePayload? {
        val file = barCacheFileFor(symbol)
        if (!file.exists() || !file.isFile || file.length() > maxBarCacheFileBytes) return null
        return runCatching {
            ShortDteBacktestJsonCodec.decodeBarCache(file.readText(StandardCharsets.UTF_8))
        }.getOrNull()
    }

    private fun writeBarCacheLocked(
        symbol: String,
        candles: List<ChartCandle>,
        updatedAtEpochMs: Long
    ) {
        if (candles.isEmpty()) return
        val file = barCacheFileFor(symbol)
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()

        var slice = candles.map(PersistedBacktestCandle::fromChartCandle)
        while (slice.isNotEmpty()) {
            val payload = PersistedSymbolBarCachePayload(
                schemaVersion = 1,
                symbol = symbol,
                updatedAtEpochMs = updatedAtEpochMs,
                candles = slice
            )
            val bytes = ShortDteBacktestJsonCodec.encodeBarCache(payload).toByteArray(StandardCharsets.UTF_8)
            if (bytes.size.toLong() <= maxBarCacheFileBytes) {
                writeBytesAtomically(file, bytes)
                return
            }
            // Trim oldest 20% until within per-file cap
            val drop = max(1, slice.size / 5)
            slice = slice.drop(drop)
        }
    }

    private fun writeMergedShardLocked(shard: PersistedHistoricalChainSessionShard) {
        val file = shardFileFor(shard.symbol, shard.sessionDateIso)
        val parent = file.parentFile
        if (parent != null && !parent.exists()) parent.mkdirs()

        val merged = if (file.exists() && file.isFile) {
            val existing = runCatching {
                ShortDteBacktestJsonCodec.decodeSessionShard(file.readText(StandardCharsets.UTF_8))
            }.getOrNull()
            if (existing != null) {
                val snapMap = LinkedHashMap<Long, com.schwabquant.app.core.quant.shortdte.backtest.PersistedHistoricalChainSnapshot>()
                existing.snapshots.forEach { snapMap[it.asOfEpochSeconds] = it }
                shard.snapshots.forEach { snapMap[it.asOfEpochSeconds] = it }
                shard.copy(snapshots = snapMap.values.sortedBy { it.asOfEpochSeconds })
            } else {
                shard
            }
        } else {
            shard
        }
        val bytes = ShortDteBacktestJsonCodec.encodeSessionShard(merged).toByteArray(StandardCharsets.UTF_8)
        writeBytesAtomically(file, bytes)
    }

    private fun enforceChainDirCapLocked(): Int {
        if (!chainsDir.exists()) return 0
        val shardFiles = chainsDir.walkTopDown()
            .filter { it.isFile && it.name.endsWith(".json") }
            .toMutableList()
        var totalBytes = shardFiles.sumOf { it.length() }
        if (totalBytes <= maxChainDirBytes) return 0

        // Evict oldest session dates first (`YYYY-MM-DD.json`)
        shardFiles.sortWith(compareBy<File> { it.nameWithoutExtension }.thenBy { it.parentFile?.name.orEmpty() })
        var evicted = 0
        for (file in shardFiles) {
            if (totalBytes <= maxChainDirBytes) break
            val len = file.length()
            if (file.delete()) {
                totalBytes -= len
                evicted++
            }
        }
        return evicted
    }

    private fun scanCoverageLocked(): List<ImportedChainSymbolCoverage> {
        if (!chainsDir.exists() || !chainsDir.isDirectory) return emptyList()
        val symDirs = chainsDir.listFiles { f -> f.isDirectory }?.sortedBy { it.name } ?: return emptyList()
        val out = mutableListOf<ImportedChainSymbolCoverage>()
        for (dir in symDirs) {
            val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }?.sortedBy { it.name }.orEmpty()
            if (files.isEmpty()) continue
            val dates = mutableListOf<String>()
            var snapCount = 0
            var totalBytes = 0L
            for (f in files) {
                totalBytes += f.length()
                val shard = runCatching {
                    ShortDteBacktestJsonCodec.decodeSessionShard(f.readText(StandardCharsets.UTF_8))
                }.getOrNull()
                if (shard != null) {
                    dates.add(shard.sessionDateIso)
                    snapCount += shard.snapshots.size
                } else {
                    dates.add(f.nameWithoutExtension)
                }
            }
            out.add(
                ImportedChainSymbolCoverage(
                    symbol = dir.name,
                    sessionDatesIso = dates.distinct().sorted(),
                    snapshotCount = snapCount,
                    totalBytes = totalBytes
                )
            )
        }
        return out
    }

    private fun writeBytesAtomically(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: File(".")
        val tmpFile = File(parent, "${target.name}.tmp")
        try {
            FileOutputStream(tmpFile).use { fos ->
                fos.write(bytes)
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            try {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tmpFile.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
        } catch (t: Throwable) {
            runCatching { tmpFile.delete() }
            if (t is CancellationException) throw t
            throw t
        }
    }

    private fun barCacheFileFor(symbol: String): File =
        File(barsDir, "${sanitizeFileToken(symbol)}_5m.json")

    internal fun shardFileFor(symbol: String, sessionDateIso: String): File {
        val trimmedDate = sessionDateIso.trim()
        val parsedDate = try {
            LocalDate.parse(trimmedDate)
        } catch (e: Exception) {
            throw IllegalArgumentException("Invalid sessionDateIso '$sessionDateIso' for shard path.", e)
        }
        require(parsedDate.toString() == trimmedDate) {
            "Non-canonical sessionDateIso '$sessionDateIso' for shard path."
        }
        val basePath = chainsDir.toPath().toAbsolutePath().normalize()
        val symbolPath = basePath.resolve(sanitizeFileToken(symbol)).normalize()
        val targetPath = symbolPath.resolve("$parsedDate.json").normalize()
        require(symbolPath.startsWith(basePath) && symbolPath != basePath) {
            "Resolved symbol directory escapes chainsDir for '$symbol'."
        }
        require(targetPath.startsWith(symbolPath) && targetPath.parent == symbolPath) {
            "Resolved shard file escapes symbol directory for '$symbol' / '$sessionDateIso'."
        }
        return targetPath.toFile()
    }

    private fun sanitizeFileToken(raw: String): String =
        raw.trim().uppercase(Locale.US)
            .replace("$", "")
            .replace("/", "_")
            .replace("\\", "_")
            .replace(".", "_")
            .filter { it.isLetterOrDigit() || it == '_' || it == '-' }
            .ifEmpty { "UNKNOWN" }

    private fun extractSessionDates(candles: List<ChartCandle>): List<LocalDate> =
        candles.asSequence()
            .map { ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate() }
            .distinct()
            .sorted()
            .toList()

    private fun countDistinctTradingSessions(candles: List<PersistedBacktestCandle>): Int =
        candles.asSequence()
            .map { ShortDteTradingCalendar.toEtZonedDateTime(it.epochSeconds).toLocalDate() }
            .distinct()
            .count()

    private fun subtractTradingDays(endDate: LocalDate, count: Int): LocalDate {
        var cursor = endDate
        while (!ShortDteTradingCalendar.isTradingDay(cursor)) {
            cursor = cursor.minusDays(1)
        }
        var remaining = count.coerceAtLeast(1) - 1
        while (remaining > 0) {
            cursor = cursor.minusDays(1)
            if (ShortDteTradingCalendar.isTradingDay(cursor)) {
                remaining--
            }
        }
        return cursor
    }

    private fun buildDeterministicDemoDataset(
        requiredSymbols: List<String>,
        window: ShortDteBacktestWindow,
        endDateEt: LocalDate,
        nowMs: Long,
        warnings: List<String>
    ): ShortDteBacktestDataset {
        val totalSessions = window.sessions + WARMUP_TRADING_SESSIONS
        val sessionDates = mutableListOf<LocalDate>()
        var cursor = endDateEt
        while (!ShortDteTradingCalendar.isTradingDay(cursor)) cursor = cursor.minusDays(1)
        repeat(totalSessions) {
            sessionDates.add(cursor)
            cursor = cursor.minusDays(1)
            while (!ShortDteTradingCalendar.isTradingDay(cursor)) cursor = cursor.minusDays(1)
        }
        sessionDates.reverse()

        val barsBySym = LinkedHashMap<String, List<PersistedBacktestCandle>>()
        for (sym in requiredSymbols) {
            val basePrice = when (sym) {
                "SPY" -> 585.0
                "QQQ" -> 505.0
                "IWM" -> 225.0
                else -> 200.0
            }
            val seed = abs(sym.hashCode()) % 31
            val list = ArrayList<PersistedBacktestCandle>(sessionDates.size * 78)
            var px = basePrice
            for ((dIdx, date) in sessionDates.withIndex()) {
                val openEpoch = ShortDteTradingCalendar.toEpochSeconds(date, ShortDteTradingCalendar.RTH_OPEN)
                for (slot in 0 until 78) {
                    val epoch = openEpoch + slot * 300L
                    val t = dIdx * 78 + slot
                    val wave = sin((t + seed) * 0.11) * 0.0018 + sin((t + seed) * 0.023) * 0.0012
                    val open = round2(px)
                    val close = round2(max(1.0, px * (1.0 + wave)))
                    val wick = round2(max(0.05, px * 0.0011))
                    val high = round2(max(open, close) + wick)
                    val low = round2(max(0.5, min(open, close) - wick))
                    val vol = (80_000L + (abs(sin(t * 0.27 + seed)) * 120_000.0).toLong())
                    list.add(PersistedBacktestCandle(epoch, open, high, low, close, vol))
                    px = close
                }
            }
            barsBySym[sym] = list
        }

        val vixBars = ArrayList<PersistedBacktestCandle>(sessionDates.size * 78)
        val vxnBars = ArrayList<PersistedBacktestCandle>(sessionDates.size * 78)
        val tickBars = ArrayList<PersistedBacktestCandle>(sessionDates.size * 78)
        for ((dIdx, date) in sessionDates.withIndex()) {
            val openEpoch = ShortDteTradingCalendar.toEpochSeconds(date, ShortDteTradingCalendar.RTH_OPEN)
            for (slot in 0 until 78) {
                val epoch = openEpoch + slot * 300L
                val t = dIdx * 78 + slot
                val vix = round2(19.0 + 3.2 * sin(t * 0.04))
                val vxn = round2(vix + 3.5 + 0.8 * sin(t * 0.07))
                val tick = round2((520.0 * sin(t * 0.19)).coerceIn(-900.0, 900.0))
                vixBars.add(PersistedBacktestCandle(epoch, vix, round2(vix + 0.15), round2(vix - 0.15), vix, 0L))
                vxnBars.add(PersistedBacktestCandle(epoch, vxn, round2(vxn + 0.2), round2(vxn - 0.2), vxn, 0L))
                tickBars.add(PersistedBacktestCandle(epoch, tick, round2(tick + 80.0), round2(tick - 80.0), tick, 0L))
            }
        }

        val evalDates = sessionDates.takeLast(window.sessions)
        return ShortDteBacktestDataset(
            barsBySymbol = barsBySym,
            vixBars = vixBars,
            vxnBars = vxnBars,
            tickBars = tickBars,
            originLabel = DEMO_SYNTHETIC_ORIGIN,
            sessionDatesIso = sessionDates.map { it.toString() },
            evaluationStartDateIso = evalDates.first().toString(),
            evaluationEndDateIso = evalDates.last().toString(),
            fetchedAtEpochMs = nowMs,
            warnings = warnings
        )
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0

    companion object {
        internal const val BARS_DIR_NAME = "short_dte_backtest_bars"
        internal const val CHAINS_DIR_NAME = "short_dte_backtest_chains"
        internal const val DEMO_SYNTHETIC_ORIGIN = "DEMO_SYNTHETIC"
        internal const val DEFAULT_MAX_BAR_CACHE_FILE_BYTES: Long = 8L * 1024L * 1024L
        internal const val DEFAULT_MAX_CHAIN_DIR_BYTES: Long = 64L * 1024L * 1024L
        internal const val WARMUP_TRADING_SESSIONS: Int = 65
        private const val CHUNK_30_DAYS_MS: Long = 30L * 86_400_000L
        private const val TAIL_OVERLAP_SECONDS: Long = 86_400L
        private const val INCREMENTAL_REFRESH_MS: Long = 15L * 60_000L
        private const val VIX_SYMBOL = "\$VIX"
        private const val VXN_SYMBOL = "\$VXN"
        private const val TICK_SYMBOL = "\$TICK"
    }
}
