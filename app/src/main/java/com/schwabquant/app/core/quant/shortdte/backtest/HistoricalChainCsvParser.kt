package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.io.BufferedReader
import java.io.FilterInputStream
import java.io.InputStream
import java.io.InputStreamReader
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max

/**
 * Streaming pure-JVM parser for desktop `rth_open_backtest` `{SYMBOL}_chains.csv` and
 * JSON/JSONL historical option chain dumps.
 *
 * Guarantees:
 * - Enforces `MAX_IMPORT_STREAM_BYTES` (150 MB) strictly while streaming via [ByteCountingInputStream].
 * - Retains only contracts with `dteCalendar in 0..14` relative to `as_of_et` date (America/New_York).
 * - Requires `validQuoteRatio >= 0.50` per `(symbol, asOfEpochSeconds)` snapshot; skips low-quality snapshots.
 * - Solves missing IV/Greeks using [BlackScholesEngine] and normalizes OCC symbols to 21 chars.
 * - Buffers at most ONE `(symbol, sessionDateIso)` shard in memory at a time, invoking [onSessionShard]
 *   on session rollovers and at EOF so large files never blow mobile heap.
 */
@Singleton
class HistoricalChainCsvParser @Inject constructor(
    private val blackScholesEngine: BlackScholesEngine,
    private val occSymbolFormatter: OccSymbolFormatter
) {
    constructor() : this(BlackScholesEngine(), OccSymbolFormatter())

    private val jsonParser: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private data class SnapshotBuffer(
        val symbol: String,
        val asOfEpochSeconds: Long,
        var spotPrice: Double,
        var totalRows: Int = 0,
        var validQuoteRows: Int = 0,
        val contracts: MutableList<PersistedHistoricalChainContract> = mutableListOf()
    )

    private class SessionAccumulator(
        val symbol: String,
        val sessionDateIso: String
    ) {
        val snapshotsByTs = LinkedHashMap<Long, SnapshotBuffer>()
    }

    fun parseStream(
        inputStream: InputStream,
        sourceName: String,
        fallbackSymbol: String? = null,
        riskFreeRate: Double = BlackScholesEngine.DEFAULT_RISK_FREE_RATE,
        divYield: Double = CausalSyntheticChainGenerator.DEFAULT_DIV_YIELD,
        onSessionShard: (PersistedHistoricalChainSessionShard) -> Unit
    ): HistoricalChainImportReport {
        val cleanSource = sourceName.trim().ifEmpty { "imported_chains" }
        val inferredSymbol = (fallbackSymbol?.trim()?.takeIf { it.isNotEmpty() }
            ?: inferSymbolFromFileName(cleanSource))
            ?.uppercase(Locale.US)
            ?.removePrefix("$")

        val counting = ByteCountingInputStream(inputStream, MAX_IMPORT_STREAM_BYTES)
        val reader = BufferedReader(InputStreamReader(counting, StandardCharsets.UTF_8), 64 * 1024)

        var rowsParsed = 0L
        var sessionsWritten = 0
        var snapshotsWritten = 0
        var snapshotsSkippedLowQuality = 0
        val symbolsSeen = LinkedHashSet<String>()

        val firstNonBlank = readNextNonBlankLine(reader)
            ?: return HistoricalChainImportReport(
                sourceName = cleanSource,
                symbolsImported = emptyList(),
                sessionsWritten = 0,
                snapshotsWritten = 0,
                snapshotsSkippedLowQuality = 0,
                rowsParsed = 0L,
                bytesRead = counting.bytesRead
            )

        val trimmedFirst = firstNonBlank.removePrefix("\uFEFF").trim()
        if (trimmedFirst.startsWith("{") || trimmedFirst.startsWith("[")) {
            val result = parseJsonLinesOrObject(
                firstLine = trimmedFirst,
                reader = reader,
                cleanSource = cleanSource,
                inferredSymbol = inferredSymbol,
                riskFreeRate = riskFreeRate,
                divYield = divYield,
                onSessionShard = onSessionShard
            )
            return HistoricalChainImportReport(
                sourceName = cleanSource,
                symbolsImported = result.symbolsImported.toList(),
                sessionsWritten = result.sessionsWritten,
                snapshotsWritten = result.snapshotsWritten,
                snapshotsSkippedLowQuality = result.snapshotsSkippedLowQuality,
                rowsParsed = result.rowsParsed,
                bytesRead = counting.bytesRead
            )
        }

        val headerCols = splitCsvLine(trimmedFirst).map { it.trim().lowercase(Locale.US) }
        val colIndex = headerCols.withIndex().associate { (idx, name) -> name to idx }
        val isHeaderValid = colIndex.containsKey("as_of_et") ||
            colIndex.containsKey("expiration") ||
            colIndex.containsKey("strike")
        require(isHeaderValid) {
            "Unrecognized historical chain CSV header in '$cleanSource'. Expected rth_open_backtest columns."
        }

        // Flush completed session shards keyed by symbol as sessionDateIso rolls forward
        val openSessionsBySymbol = LinkedHashMap<String, SessionAccumulator>()

        fun flushSession(session: SessionAccumulator) {
            val finalized = mutableListOf<PersistedHistoricalChainSnapshot>()
            for (snap in session.snapshotsByTs.values.sortedBy { it.asOfEpochSeconds }) {
                val ratio = if (snap.totalRows > 0) {
                    snap.validQuoteRows.toDouble() / snap.totalRows.toDouble()
                } else {
                    0.0
                }
                if (ratio < MIN_VALID_QUOTE_RATIO || snap.contracts.isEmpty()) {
                    snapshotsSkippedLowQuality++
                } else {
                    finalized.add(
                        PersistedHistoricalChainSnapshot(
                            asOfEpochSeconds = snap.asOfEpochSeconds,
                            spotPrice = snap.spotPrice,
                            contracts = snap.contracts
                        )
                    )
                    snapshotsWritten++
                }
            }
            if (finalized.isNotEmpty()) {
                symbolsSeen.add(session.symbol)
                sessionsWritten++
                onSessionShard(
                    PersistedHistoricalChainSessionShard(
                        schemaVersion = 1,
                        symbol = session.symbol,
                        sessionDateIso = session.sessionDateIso,
                        sourceFileName = cleanSource,
                        snapshots = finalized
                    )
                )
            }
        }

        var line: String? = reader.readLine()
        while (line != null) {
            val trimmed = line.trim()
            if (trimmed.isNotEmpty()) {
                val fields = splitCsvLine(trimmed)
                val parsedRow = parseCsvRow(
                    fields = fields,
                    colIndex = colIndex,
                    inferredSymbol = inferredSymbol,
                    riskFreeRate = riskFreeRate,
                    divYield = divYield
                )
                if (parsedRow != null) {
                    rowsParsed++
                    val existing = openSessionsBySymbol[parsedRow.symbol]
                    val acc = if (existing == null) {
                        SessionAccumulator(parsedRow.symbol, parsedRow.sessionDateIso).also {
                            openSessionsBySymbol[parsedRow.symbol] = it
                        }
                    } else if (existing.sessionDateIso != parsedRow.sessionDateIso) {
                        flushSession(existing)
                        SessionAccumulator(parsedRow.symbol, parsedRow.sessionDateIso).also {
                            openSessionsBySymbol[parsedRow.symbol] = it
                        }
                    } else {
                        existing
                    }
                    val snap = acc.snapshotsByTs.getOrPut(parsedRow.asOfEpochSeconds) {
                        SnapshotBuffer(
                            symbol = parsedRow.symbol,
                            asOfEpochSeconds = parsedRow.asOfEpochSeconds,
                            spotPrice = parsedRow.spotPrice
                        )
                    }
                    if (parsedRow.spotPrice > 0.0) {
                        snap.spotPrice = parsedRow.spotPrice
                    }
                    snap.totalRows++
                    if (parsedRow.isValidQuote) {
                        snap.validQuoteRows++
                    }
                    if (parsedRow.contract != null) {
                        snap.contracts.add(parsedRow.contract)
                    }
                }
            }
            line = reader.readLine()
        }

        // Flush remaining open sessions
        openSessionsBySymbol.values.forEach { flushSession(it) }
        openSessionsBySymbol.clear()

        return HistoricalChainImportReport(
            sourceName = cleanSource,
            symbolsImported = symbolsSeen.toList(),
            sessionsWritten = sessionsWritten,
            snapshotsWritten = snapshotsWritten,
            snapshotsSkippedLowQuality = snapshotsSkippedLowQuality,
            rowsParsed = rowsParsed,
            bytesRead = counting.bytesRead
        )
    }

    private data class JsonParseAccum(
        val symbolsImported: LinkedHashSet<String> = linkedSetOf(),
        var sessionsWritten: Int = 0,
        var snapshotsWritten: Int = 0,
        var snapshotsSkippedLowQuality: Int = 0,
        var rowsParsed: Long = 0L
    )

    private fun parseJsonLinesOrObject(
        firstLine: String,
        reader: BufferedReader,
        cleanSource: String,
        inferredSymbol: String?,
        riskFreeRate: Double,
        divYield: Double,
        onSessionShard: (PersistedHistoricalChainSessionShard) -> Unit
    ): JsonParseAccum {
        val accum = JsonParseAccum()
        // If the first line looks like a complete JSON shard or snapshot object, decode it directly.
        if (firstLine.startsWith("{") && firstLine.contains("\"snapshots\"")) {
            val sb = StringBuilder(firstLine.length.coerceAtMost(MAX_SINGLE_JSON_SHARD_CHARS))
            sb.append(firstLine)
            val buffer = CharArray(8192)
            var needNewline = true
            while (true) {
                val read = reader.read(buffer)
                if (read == -1) break
                if (needNewline) {
                    if (sb.length + 1 > MAX_SINGLE_JSON_SHARD_CHARS) {
                        throw IllegalArgumentException(
                            "Historical chain JSON shard exceeds maximum size of $MAX_SINGLE_JSON_SHARD_CHARS characters."
                        )
                    }
                    sb.append('\n')
                    needNewline = false
                }
                if (sb.length + read > MAX_SINGLE_JSON_SHARD_CHARS) {
                    throw IllegalArgumentException(
                        "Historical chain JSON shard exceeds maximum size of $MAX_SINGLE_JSON_SHARD_CHARS characters."
                    )
                }
                sb.append(buffer, 0, read)
            }
            val shard = try {
                ShortDteBacktestJsonCodec.decodeSessionShard(sb.toString())
            } catch (e: Exception) {
                throw IllegalArgumentException("Malformed historical chain JSON shard in '$cleanSource': ${e.message}", e)
            }
            val trimmedDate = shard.sessionDateIso.trim()
            val expectedDate = try {
                LocalDate.parse(trimmedDate)
            } catch (e: Exception) {
                throw IllegalArgumentException("Invalid sessionDateIso '$trimmedDate' in historical chain JSON shard.", e)
            }
            require(expectedDate.toString() == trimmedDate) {
                "Non-canonical sessionDateIso '$trimmedDate' in historical chain JSON shard."
            }
            val sym = shard.symbol.trim().uppercase(Locale.US).removePrefix("$")
            val occRoot = normalizeOccRootOrNull(sym)
                ?: throw IllegalArgumentException("Invalid symbol '${shard.symbol}' in historical chain JSON shard.")

            val filteredSnapshots = shard.snapshots.mapNotNull { snap ->
                if (snap.asOfEpochSeconds <= 0L ||
                    ShortDteTradingCalendar.toEtZonedDateTime(snap.asOfEpochSeconds).toLocalDate() != expectedDate
                ) {
                    accum.snapshotsSkippedLowQuality++
                    return@mapNotNull null
                }
                val inDteContracts = snap.contracts.mapNotNull { c ->
                    val exp = runCatching { LocalDate.parse(c.expirationIso.trim()) }.getOrNull() ?: return@mapNotNull null
                    val dte = ChronoUnit.DAYS.between(expectedDate, exp).toInt()
                    if (dte in MIN_DTE_CALENDAR..MAX_DTE_CALENDAR) c to exp else null
                }
                val validContracts = inDteContracts.mapNotNull { (c, expDate) ->
                    val strikeOk = c.strike.isFinite() && c.strike in MIN_OCC_STRIKE..MAX_OCC_STRIKE
                    val bidOk = c.bid.isFinite() && c.bid >= 0.0
                    val askOk = c.ask.isFinite() && c.ask >= c.bid && (c.bid > 0.0 || c.ask > 0.0)
                    if (!strikeOk || !bidOk || !askOk) return@mapNotNull null
                    val effectiveMid = when {
                        c.mid.isFinite() && c.mid > 0.0 -> c.mid
                        c.bid > 0.0 -> 0.5 * (c.bid + c.ask)
                        else -> 0.5 * c.ask
                    }
                    val midOk = effectiveMid.isFinite() && effectiveMid > 0.0 &&
                        if (c.bid > 0.0) effectiveMid in c.bid..c.ask else effectiveMid <= c.ask
                    val greeksOk = c.iv.isFinite() && c.delta.isFinite() && c.gamma.isFinite() &&
                        c.thetaPerDay.isFinite() && c.vegaPer1Pct.isFinite()
                    if (!midOk || !greeksOk) return@mapNotNull null
                    val occSymbol = c.symbol.trim().takeIf {
                        it.length == OccSymbolFormatter.OCC_TOTAL_LENGTH && occSymbolFormatter.parse(it) != null
                    } ?: occSymbolFormatter.format(
                        root = occRoot,
                        expiration = expDate,
                        isCall = c.isCall,
                        strike = BigDecimal.valueOf(c.strike).setScale(3, RoundingMode.HALF_UP)
                    )
                    c.copy(
                        symbol = occSymbol,
                        expirationIso = expDate.toString(),
                        mid = effectiveMid
                    )
                }
                val ratio = if (inDteContracts.isNotEmpty()) {
                    validContracts.size.toDouble() / inDteContracts.size.toDouble()
                } else {
                    0.0
                }
                if (ratio < MIN_VALID_QUOTE_RATIO || validContracts.isEmpty()) {
                    accum.snapshotsSkippedLowQuality++
                    null
                } else {
                    accum.rowsParsed += validContracts.size
                    accum.snapshotsWritten++
                    snap.copy(contracts = validContracts)
                }
            }
            if (filteredSnapshots.isNotEmpty()) {
                accum.symbolsImported.add(sym)
                accum.sessionsWritten++
                onSessionShard(
                    shard.copy(
                        symbol = sym,
                        sessionDateIso = expectedDate.toString(),
                        sourceFileName = shard.sourceFileName.ifBlank { cleanSource },
                        snapshots = filteredSnapshots.sortedBy { it.asOfEpochSeconds }
                    )
                )
            }
            return accum
        }

        // Otherwise treat as streaming JSONL (each line either a row object or a snapshot object)
        val openSessions = LinkedHashMap<String, SessionAccumulator>()
        fun flushSession(session: SessionAccumulator) {
            val finalized = mutableListOf<PersistedHistoricalChainSnapshot>()
            for (snap in session.snapshotsByTs.values.sortedBy { it.asOfEpochSeconds }) {
                val ratio = if (snap.totalRows > 0) snap.validQuoteRows.toDouble() / snap.totalRows.toDouble() else 0.0
                if (ratio < MIN_VALID_QUOTE_RATIO || snap.contracts.isEmpty()) {
                    accum.snapshotsSkippedLowQuality++
                } else {
                    finalized.add(
                        PersistedHistoricalChainSnapshot(
                            asOfEpochSeconds = snap.asOfEpochSeconds,
                            spotPrice = snap.spotPrice,
                            contracts = snap.contracts
                        )
                    )
                    accum.snapshotsWritten++
                }
            }
            if (finalized.isNotEmpty()) {
                accum.symbolsImported.add(session.symbol)
                accum.sessionsWritten++
                onSessionShard(
                    PersistedHistoricalChainSessionShard(
                        schemaVersion = 1,
                        symbol = session.symbol,
                        sessionDateIso = session.sessionDateIso,
                        sourceFileName = cleanSource,
                        snapshots = finalized
                    )
                )
            }
        }

        var currentLine: String? = firstLine
        while (currentLine != null) {
            val trimmed = currentLine.trim()
            if (trimmed.startsWith("{")) {
                val obj = runCatching { jsonParser.decodeFromString(JsonObject.serializer(), trimmed) }.getOrNull()
                if (obj != null) {
                    val row = parseJsonRowObject(obj, inferredSymbol, riskFreeRate, divYield)
                    if (row != null) {
                        accum.rowsParsed++
                        val existing = openSessions[row.symbol]
                        val acc = if (existing == null) {
                            SessionAccumulator(row.symbol, row.sessionDateIso).also { openSessions[row.symbol] = it }
                        } else if (existing.sessionDateIso != row.sessionDateIso) {
                            flushSession(existing)
                            SessionAccumulator(row.symbol, row.sessionDateIso).also { openSessions[row.symbol] = it }
                        } else {
                            existing
                        }
                        val snap = acc.snapshotsByTs.getOrPut(row.asOfEpochSeconds) {
                            SnapshotBuffer(row.symbol, row.asOfEpochSeconds, row.spotPrice)
                        }
                        if (row.spotPrice > 0.0) snap.spotPrice = row.spotPrice
                        snap.totalRows++
                        if (row.isValidQuote) snap.validQuoteRows++
                        if (row.contract != null) snap.contracts.add(row.contract)
                    }
                }
            }
            currentLine = reader.readLine()
        }
        openSessions.values.forEach { flushSession(it) }
        return accum
    }

    private data class ParsedRow(
        val symbol: String,
        val sessionDateIso: String,
        val asOfEpochSeconds: Long,
        val spotPrice: Double,
        val isValidQuote: Boolean,
        val contract: PersistedHistoricalChainContract?
    )

    private fun parseCsvRow(
        fields: List<String>,
        colIndex: Map<String, Int>,
        inferredSymbol: String?,
        riskFreeRate: Double,
        divYield: Double
    ): ParsedRow? {
        fun col(vararg names: String): String? {
            for (n in names) {
                val idx = colIndex[n] ?: continue
                if (idx in fields.indices) {
                    val v = fields[idx].trim()
                    if (v.isNotEmpty()) return v
                }
            }
            return null
        }
        return parseFieldMap(
            asOfRaw = col("as_of_et", "timestamp_et", "as_of", "timestamp"),
            underlyingRaw = col("underlying", "symbol", "root") ?: inferredSymbol,
            spotRaw = col("spot_price", "underlying_price", "spot")?.toDoubleOrNull(),
            optionSymbolRaw = col("option_symbol", "occ_symbol", "contract_symbol"),
            expirationRaw = col("expiration", "expiration_date", "exp_date", "expiry"),
            rightRaw = col("right", "option_type", "put_call", "type"),
            strikeRaw = col("strike", "strike_price")?.toDoubleOrNull(),
            bidRaw = col("bid", "bid_price")?.toDoubleOrNull(),
            askRaw = col("ask", "ask_price")?.toDoubleOrNull(),
            midRaw = col("mid", "mark", "mid_price")?.toDoubleOrNull(),
            ivRaw = col("iv", "implied_volatility", "volatility")?.toDoubleOrNull(),
            deltaRaw = col("delta")?.toDoubleOrNull(),
            gammaRaw = col("gamma")?.toDoubleOrNull(),
            thetaRaw = col("theta")?.toDoubleOrNull(),
            vegaRaw = col("vega")?.toDoubleOrNull(),
            oiRaw = col("open_interest", "oi")?.toDoubleOrNull()?.toInt(),
            volumeRaw = col("volume", "total_volume")?.toDoubleOrNull()?.toInt(),
            riskFreeRate = riskFreeRate,
            divYield = divYield
        )
    }

    private fun parseJsonRowObject(
        obj: JsonObject,
        inferredSymbol: String?,
        riskFreeRate: Double,
        divYield: Double
    ): ParsedRow? {
        fun str(vararg keys: String): String? {
            for (k in keys) {
                val prim = obj[k] as? JsonPrimitive ?: continue
                val v = prim.contentOrNull?.trim()
                if (!v.isNullOrEmpty()) return v
            }
            return null
        }
        fun dbl(vararg keys: String): Double? {
            for (k in keys) {
                val prim = obj[k] as? JsonPrimitive ?: continue
                val v = prim.doubleOrNull ?: prim.contentOrNull?.trim()?.toDoubleOrNull()
                if (v != null && v.isFinite()) return v
            }
            return null
        }
        fun intVal(vararg keys: String): Int? {
            for (k in keys) {
                val prim = obj[k] as? JsonPrimitive ?: continue
                val v = prim.intOrNull ?: prim.doubleOrNull?.toInt()
                if (v != null) return v
            }
            return null
        }
        return parseFieldMap(
            asOfRaw = str("as_of_et", "timestamp_et", "as_of", "timestamp"),
            underlyingRaw = str("underlying", "symbol", "root") ?: inferredSymbol,
            spotRaw = dbl("spot_price", "underlying_price", "spot"),
            optionSymbolRaw = str("option_symbol", "occ_symbol", "contract_symbol"),
            expirationRaw = str("expiration", "expiration_date", "exp_date", "expiry"),
            rightRaw = str("right", "option_type", "put_call", "type"),
            strikeRaw = dbl("strike", "strike_price"),
            bidRaw = dbl("bid", "bid_price"),
            askRaw = dbl("ask", "ask_price"),
            midRaw = dbl("mid", "mark", "mid_price"),
            ivRaw = dbl("iv", "implied_volatility", "volatility"),
            deltaRaw = dbl("delta"),
            gammaRaw = dbl("gamma"),
            thetaRaw = dbl("theta"),
            vegaRaw = dbl("vega"),
            oiRaw = intVal("open_interest", "oi"),
            volumeRaw = intVal("volume", "total_volume"),
            riskFreeRate = riskFreeRate,
            divYield = divYield
        )
    }

    private fun parseFieldMap(
        asOfRaw: String?,
        underlyingRaw: String?,
        spotRaw: Double?,
        optionSymbolRaw: String?,
        expirationRaw: String?,
        rightRaw: String?,
        strikeRaw: Double?,
        bidRaw: Double?,
        askRaw: Double?,
        midRaw: Double?,
        ivRaw: Double?,
        deltaRaw: Double?,
        gammaRaw: Double?,
        thetaRaw: Double?,
        vegaRaw: Double?,
        oiRaw: Int?,
        volumeRaw: Int?,
        riskFreeRate: Double,
        divYield: Double
    ): ParsedRow? {
        if (asOfRaw.isNullOrBlank() || underlyingRaw.isNullOrBlank()) return null
        val asOfZdt = parseAsOfTimestampEt(asOfRaw) ?: return null
        val asOfEpochSeconds = asOfZdt.toEpochSecond()
        val asOfDate = asOfZdt.toLocalDate()
        val symbol = underlyingRaw.trim().uppercase(Locale.US).removePrefix("$")
        if (symbol.isEmpty()) return null

        val spot = spotRaw?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val expDate = expirationRaw?.trim()?.take(10)?.let {
            runCatching { LocalDate.parse(it) }.getOrNull()
        } ?: return null

        val dteCal = ChronoUnit.DAYS.between(asOfDate, expDate).toInt()
        if (dteCal !in MIN_DTE_CALENDAR..MAX_DTE_CALENDAR) {
            return null
        }

        val isCall = when (rightRaw?.trim()?.uppercase(Locale.US)) {
            "C", "CALL" -> true
            "P", "PUT" -> false
            else -> optionSymbolRaw?.trim()?.let { occSymbolFormatter.parse(it)?.isCall } ?: return null
        }
        val strike = strikeRaw?.takeIf { it.isFinite() && it in MIN_OCC_STRIKE..MAX_OCC_STRIKE }
            ?: optionSymbolRaw?.trim()?.let { occSymbolFormatter.parse(it)?.strike?.toDouble() }
                ?.takeIf { it.isFinite() && it in MIN_OCC_STRIKE..MAX_OCC_STRIKE }
            ?: return null
        val occRoot = normalizeOccRootOrNull(symbol) ?: return null

        val bid = bidRaw?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val ask = askRaw?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val explicitMid = midRaw?.takeIf { it.isFinite() && it > 0.0 }
        val mid = when {
            explicitMid != null -> explicitMid
            bid > 0.0 && ask >= bid -> 0.5 * (bid + ask)
            ask > 0.0 && bid == 0.0 -> 0.5 * ask
            else -> 0.0
        }
        val isValidQuote = mid > 0.0 && ask >= bid && (bid > 0.0 || ask > 0.0)
        if (!isValidQuote) {
            return ParsedRow(
                symbol = symbol,
                sessionDateIso = asOfDate.toString(),
                asOfEpochSeconds = asOfEpochSeconds,
                spotPrice = spot,
                isValidQuote = false,
                contract = null
            )
        }

        val occSymbol = optionSymbolRaw?.trim()?.takeIf {
            it.length == OccSymbolFormatter.OCC_TOTAL_LENGTH && occSymbolFormatter.parse(it) != null
        } ?: occSymbolFormatter.format(
            root = occRoot,
            expiration = expDate,
            isCall = isCall,
            strike = BigDecimal.valueOf(strike).setScale(3, RoundingMode.HALF_UP)
        )

        val rawTradingDays = ShortDteTradingCalendar.tradingDaysToExpiry(asOfEpochSeconds, expDate)
        val timeYears = max(
            CausalSyntheticChainGenerator.ZERO_DTE_MIN_TIME_YEARS,
            rawTradingDays / ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR
        )

        val rawIv = ivRaw?.takeIf { it.isFinite() && it > 0.0 }?.let { if (it > 3.0) it / 100.0 else it }
        val solvedIv = rawIv
            ?: if (spot > 0.0 && mid > 0.0) {
                blackScholesEngine.impliedVolatility(
                    isCall = isCall,
                    marketPrice = mid,
                    spot = spot,
                    strike = strike,
                    timeYears = timeYears,
                    rate = riskFreeRate,
                    divYield = divYield
                )
            } else {
                null
            }
            ?: FALLBACK_IV

        val needGreeks = deltaRaw == null || !deltaRaw.isFinite() ||
            gammaRaw == null || !gammaRaw.isFinite() ||
            thetaRaw == null || !thetaRaw.isFinite() ||
            vegaRaw == null || !vegaRaw.isFinite()

        val bs = if (needGreeks && spot > 0.0) {
            blackScholesEngine.greeks(
                isCall = isCall,
                spot = spot,
                strike = strike,
                timeYears = timeYears,
                rate = riskFreeRate,
                divYield = divYield,
                iv = solvedIv
            )
        } else {
            null
        }

        val contract = PersistedHistoricalChainContract(
            symbol = occSymbol,
            expirationIso = expDate.toString(),
            isCall = isCall,
            strike = strike,
            bid = bid,
            ask = ask,
            mid = mid,
            iv = solvedIv.coerceIn(CausalSyntheticChainGenerator.MIN_IV, CausalSyntheticChainGenerator.MAX_IV),
            delta = (deltaRaw?.takeIf { it.isFinite() } ?: bs?.delta ?: 0.0).coerceIn(-1.0, 1.0),
            gamma = (gammaRaw?.takeIf { it.isFinite() && it >= 0.0 } ?: bs?.gamma ?: 0.0),
            thetaPerDay = (thetaRaw?.takeIf { it.isFinite() } ?: bs?.thetaPerDay ?: 0.0),
            vegaPer1Pct = (vegaRaw?.takeIf { it.isFinite() && it >= 0.0 } ?: bs?.vegaPer1PctIv ?: 0.0),
            openInterest = (oiRaw ?: 0).coerceAtLeast(0),
            volume = (volumeRaw ?: 0).coerceAtLeast(0)
        )

        return ParsedRow(
            symbol = symbol,
            sessionDateIso = asOfDate.toString(),
            asOfEpochSeconds = asOfEpochSeconds,
            spotPrice = spot,
            isValidQuote = true,
            contract = contract
        )
    }

    private fun parseAsOfTimestampEt(raw: String): java.time.ZonedDateTime? {
        val trimmed = raw.trim()
        val numeric = trimmed.toLongOrNull()
        if (numeric != null && numeric > 0L) {
            val epochSec = if (numeric > 100_000_000_000L) numeric / 1_000L else numeric
            return Instant.ofEpochSecond(epochSec).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
        }
        return runCatching { ShortDteTradingCalendar.parseEtTimestamp(trimmed) }.getOrNull()
    }

    private fun normalizeOccRootOrNull(raw: String): String? {
        val clean = raw.trim().uppercase(Locale.US).removePrefix("$")
        return when (clean) {
            "SPXW" -> "SPX"
            "NDXP" -> "NDX"
            "RUTW" -> "RUT"
            "VIXW" -> "VIX"
            else -> clean.filter { it in 'A'..'Z' || it in '0'..'9' }
                .take(OccSymbolFormatter.ROOT_WIDTH)
                .takeIf { it.isNotEmpty() }
        }
    }

    private fun readNextNonBlankLine(reader: BufferedReader): String? {
        val sb = StringBuilder()
        while (true) {
            val ch = reader.read()
            if (ch == -1) {
                return if (sb.isNotEmpty() && sb.any { !it.isWhitespace() }) sb.toString() else null
            }
            if (ch == '\n'.code || ch == '\r'.code) {
                if (ch == '\r'.code) {
                    reader.mark(1)
                    val next = reader.read()
                    if (next != '\n'.code && next != -1) {
                        reader.reset()
                    }
                }
                if (sb.isNotEmpty() && sb.any { !it.isWhitespace() }) {
                    return sb.toString()
                }
                sb.setLength(0)
                continue
            }
            if (sb.length >= MAX_SINGLE_JSON_SHARD_CHARS) {
                throw IllegalArgumentException(
                    "Historical chain import line exceeds maximum length of $MAX_SINGLE_JSON_SHARD_CHARS characters."
                )
            }
            sb.append(ch.toChar())
        }
    }

    private fun splitCsvLine(line: String): List<String> {
        val out = ArrayList<String>(20)
        val cur = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' -> {
                    if (inQuotes && i + 1 < line.length && line[i + 1] == '"') {
                        cur.append('"')
                        i++
                    } else {
                        inQuotes = !inQuotes
                    }
                }
                ch == ',' && !inQuotes -> {
                    out.add(cur.toString())
                    cur.setLength(0)
                }
                else -> cur.append(ch)
            }
            i++
        }
        out.add(cur.toString())
        return out
    }

    private fun inferSymbolFromFileName(fileName: String): String? {
        val base = fileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBefore('.')
        val token = base.substringBefore('_').trim().uppercase(Locale.US)
        return token.takeIf { it.isNotEmpty() && it.length <= 6 && it.all { ch -> ch.isLetterOrDigit() } }
    }

    private class ByteCountingInputStream(
        source: InputStream,
        private val maxBytes: Long
    ) : FilterInputStream(source) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b != -1) {
                bytesRead++
                checkCap()
            }
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count > 0) {
                bytesRead += count.toLong()
                checkCap()
            }
            return count
        }

        private fun checkCap() {
            if (bytesRead > maxBytes) {
                throw IllegalArgumentException(
                    "Historical chain import stream exceeds maximum size of $maxBytes bytes."
                )
            }
        }
    }

    companion object {
        const val MAX_IMPORT_STREAM_BYTES: Long = 150L * 1024L * 1024L
        const val MAX_SINGLE_JSON_SHARD_CHARS: Int = 8 * 1024 * 1024
        const val MIN_DTE_CALENDAR: Int = 0
        const val MAX_DTE_CALENDAR: Int = 14
        const val MIN_VALID_QUOTE_RATIO: Double = 0.50
        private const val MIN_OCC_STRIKE: Double = 0.001
        private const val MAX_OCC_STRIKE: Double = 99_999.99
        private const val FALLBACK_IV: Double = 0.25
    }
}
