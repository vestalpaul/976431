package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.shortdte.DriverTag
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.OptionStructure
import com.schwabquant.app.core.quant.shortdte.SetupType
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.max

/**
 * Pure-JVM @Serializable models for the Milestone 5 on-device chronological 3-layer
 * Short-DTE Strategy Backtester. Placed inside `com.schwabquant.app.core.quant.shortdte.backtest`
 * so `app/proguard-rules.pro:95-96` automatically preserves all serializers under R8.
 */
@Serializable
enum class ShortDteBacktestWindow(val sessions: Int, val label: String) {
    SESSIONS_20(20, "20d"),
    SESSIONS_60(60, "60d"),
    SESSIONS_130(130, "130d")
}

@Serializable
enum class ShortDteBacktestChainMode(val label: String) {
    IMPORTED_WITH_SYNTHETIC_FALLBACK("Imported + Synthetic"),
    CAUSAL_SYNTHETIC_ONLY("Causal Synthetic")
}

@Serializable
enum class ShortDteChainSnapshotOrigin {
    HISTORICAL_IMPORT,
    CAUSAL_SYNTHETIC
}

@Serializable
data class PersistedBacktestCandle(
    val epochSeconds: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
) {
    fun toChartCandle(): ChartCandle = ChartCandle(
        epochSeconds = epochSeconds,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    companion object {
        fun fromChartCandle(candle: ChartCandle): PersistedBacktestCandle =
            PersistedBacktestCandle(
                epochSeconds = candle.epochSeconds,
                open = candle.open,
                high = candle.high,
                low = candle.low,
                close = candle.close,
                volume = candle.volume
            )
    }
}

@Serializable
data class PersistedSymbolBarCachePayload(
    val schemaVersion: Int = 1,
    val symbol: String,
    val updatedAtEpochMs: Long,
    val candles: List<PersistedBacktestCandle>
)

@Serializable
data class PersistedHistoricalChainContract(
    val symbol: String,
    val expirationIso: String,
    val isCall: Boolean,
    val strike: Double,
    val bid: Double,
    val ask: Double,
    val mid: Double,
    val iv: Double,
    val delta: Double,
    val gamma: Double,
    val thetaPerDay: Double,
    val vegaPer1Pct: Double,
    val openInterest: Int,
    val volume: Int
) {
    fun toParsedOptionContract(asOfDate: LocalDate, spot: Double): ParsedOptionContract {
        val expDate = LocalDate.parse(expirationIso)
        val calDte = ChronoUnit.DAYS.between(asOfDate, expDate).toInt().coerceAtLeast(0)
        val safeBid = bid.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val safeAsk = ask.takeIf { it.isFinite() && it >= safeBid } ?: safeBid
        val safeMid = mid.takeIf { it.isFinite() && it >= 0.0 } ?: (0.5 * (safeBid + safeAsk))
        val intrinsic = if (spot.isFinite() && spot > 0.0) {
            if (isCall) max(0.0, spot - strike) else max(0.0, strike - spot)
        } else {
            0.0
        }
        val extrinsic = max(0.0, safeMid - intrinsic)
        val spreadPct = if (safeMid > 0.0 && safeAsk >= safeBid) (safeAsk - safeBid) / safeMid else 1.0
        return ParsedOptionContract(
            symbol = symbol,
            isCall = isCall,
            strike = strike,
            expirationDate = expDate,
            dte = calDte,
            bid = safeBid,
            ask = safeAsk,
            mid = safeMid,
            last = safeMid,
            openInterest = openInterest.coerceAtLeast(0),
            volume = volume.coerceAtLeast(0),
            iv = iv.takeIf { it.isFinite() && it > 0.0 } ?: 0.25,
            delta = (delta.takeIf { it.isFinite() } ?: 0.0).coerceIn(-1.0, 1.0),
            gamma = (gamma.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0),
            thetaPerDay = thetaPerDay.takeIf { it.isFinite() } ?: 0.0,
            vegaPer1Pct = vegaPer1Pct.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0,
            rhoPer1Pct = 0.0,
            intrinsicValue = intrinsic,
            extrinsicValue = extrinsic,
            spreadWidthPct = spreadPct,
            greeksFromBlackScholesFallback = false
        )
    }
}

@Serializable
data class PersistedHistoricalChainSnapshot(
    val asOfEpochSeconds: Long,
    val spotPrice: Double,
    val contracts: List<PersistedHistoricalChainContract>
)

@Serializable
data class PersistedHistoricalChainSessionShard(
    val schemaVersion: Int = 1,
    val symbol: String,
    val sessionDateIso: String,
    val sourceFileName: String = "",
    val snapshots: List<PersistedHistoricalChainSnapshot>
)

@Serializable
data class ImportedChainSymbolCoverage(
    val symbol: String,
    val sessionDatesIso: List<String>,
    val snapshotCount: Int,
    val totalBytes: Long
) {
    val sessionCount: Int get() = sessionDatesIso.size
    val minDateIso: String? get() = sessionDatesIso.minOrNull()
    val maxDateIso: String? get() = sessionDatesIso.maxOrNull()
}

@Serializable
data class HistoricalChainImportReport(
    val sourceName: String,
    val symbolsImported: List<String>,
    val sessionsWritten: Int,
    val snapshotsWritten: Int,
    val snapshotsSkippedLowQuality: Int,
    val rowsParsed: Long,
    val bytesRead: Long,
    val evictedShards: Int = 0
)

@Serializable
data class ShortDteBacktestDataset(
    val barsBySymbol: Map<String, List<PersistedBacktestCandle>>,
    val vixBars: List<PersistedBacktestCandle>,
    val vxnBars: List<PersistedBacktestCandle>,
    val tickBars: List<PersistedBacktestCandle>,
    val originLabel: String,
    val sessionDatesIso: List<String>,
    val evaluationStartDateIso: String,
    val evaluationEndDateIso: String,
    val fetchedAtEpochMs: Long,
    val warnings: List<String> = emptyList()
) {
    fun symbolCandles(symbol: String): List<ChartCandle> =
        barsBySymbol[symbol.trim().uppercase()].orEmpty().map { it.toChartCandle() }

    fun vixCandles(): List<ChartCandle> = vixBars.map { it.toChartCandle() }

    fun vxnCandles(): List<ChartCandle> = vxnBars.map { it.toChartCandle() }

    fun tickCandles(): List<ChartCandle> = tickBars.map { it.toChartCandle() }

    fun hasAnySymbolBars(): Boolean = barsBySymbol.values.any { it.isNotEmpty() }

    fun evaluationStartDate(): LocalDate? =
        evaluationStartDateIso.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

    fun evaluationEndDate(): LocalDate? =
        evaluationEndDateIso.takeIf { it.isNotBlank() }?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}

@Serializable
data class ShortDteBacktestRunRequest(
    val config: InstitutionalShortDteConfig,
    val profileName: String = "Candidate",
    val window: ShortDteBacktestWindow = ShortDteBacktestWindow.SESSIONS_60,
    val chainMode: ShortDteBacktestChainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
    val compareVsConfig9: Boolean = true,
    val initialEquityOverride: Double? = null
)

@Serializable
data class ShortDteBacktestTrade(
    val tradeId: String,
    val symbol: String,
    val vehicle: String,
    val direction: TradeDirection,
    val setupType: SetupType,
    val structure: OptionStructure,
    val entryEpochSeconds: Long,
    val exitEpochSeconds: Long,
    val entryDateIso: String,
    val exitDateIso: String,
    val expirationIso: String,
    val dteCalendarAtEntry: Int,
    val dteTradingAtEntry: Int,
    val longStrike: Double,
    val shortStrike: Double? = null,
    val longOptionSymbol: String,
    val shortOptionSymbol: String? = null,
    val initialContracts: Int,
    val entryFillPrice: Double,
    val avgExitPrice: Double,
    val grossPnlUsd: Double,
    val commissionsUsd: Double,
    val netPnlUsd: Double,
    val returnPct: Double,
    val exitReason: String,
    val isFullStop: Boolean,
    val t1Done: Boolean,
    val t2Done: Boolean,
    val runnerLockActive: Boolean,
    val mfePct: Double,
    val maePct: Double,
    val entryChainOrigin: ShortDteChainSnapshotOrigin,
    val driverTag: DriverTag
)

@Serializable
data class ShortDteStructureAttribution(
    val label: String,
    val structure: OptionStructure,
    val tradeCount: Int,
    val winCount: Int,
    val winRatePct: Double,
    val grossPnlUsd: Double,
    val commissionsUsd: Double,
    val netPnlUsd: Double,
    val avgNetPnlUsd: Double,
    val profitFactor: Double
)

@Serializable
data class ShortDteEquityPoint(
    val epochSeconds: Long,
    val sessionDateIso: String,
    val equityUsd: Double,
    val drawdownPct: Double,
    val cumulativeNetPnlUsd: Double
)

@Serializable
data class ShortDteBacktestSummary(
    val profileName: String,
    val window: ShortDteBacktestWindow,
    val chainMode: ShortDteBacktestChainMode,
    val datasetOrigin: String,
    val evaluationStartDateIso: String,
    val evaluationEndDateIso: String,
    val sessionsEvaluated: Int,
    val startingEquityUsd: Double,
    val endingEquityUsd: Double,
    val netPnlUsd: Double,
    val grossPnlUsd: Double,
    val totalCommissionsUsd: Double,
    val totalReturnPct: Double,
    val maxDrawdownPct: Double,
    val maxDrawdownUsd: Double,
    val tradeCount: Int,
    val winCount: Int,
    val lossCount: Int,
    val winRatePct: Double,
    val profitFactor: Double,
    val expectancyUsd: Double,
    val sharpeRatio: Double,
    val avgWinUsd: Double,
    val avgLossUsd: Double,
    val putTradeCount: Int,
    val callTradeCount: Int,
    val putNetPnlUsd: Double,
    val callNetPnlUsd: Double,
    val historicalChainSnapshotsUsed: Int,
    val syntheticChainSnapshotsUsed: Int,
    val debitSpreadAttribution: ShortDteStructureAttribution,
    val longOptionAttribution: ShortDteStructureAttribution,
    val equityCurve: List<ShortDteEquityPoint>,
    val trades: List<ShortDteBacktestTrade>,
    val rejectReasonCounts: Map<String, Int> = emptyMap(),
    val warnings: List<String> = emptyList()
)

@Serializable
data class ShortDteAbComparisonDiff(
    val netPnlDeltaUsd: Double,
    val returnPctDelta: Double,
    val winRatePctDelta: Double,
    val profitFactorDelta: Double,
    val maxDrawdownPctDelta: Double,
    val sharpeDelta: Double,
    val tradeCountDelta: Int,
    val commissionsDeltaUsd: Double
)

@Serializable
data class ShortDteBacktestComparisonResult(
    val candidate: ShortDteBacktestSummary,
    val baselineConfig9: ShortDteBacktestSummary? = null,
    val diffVsConfig9: ShortDteAbComparisonDiff? = null
)

data class ShortDteBacktestProgress(
    val stage: String,
    val fraction: Float,
    val detail: String = ""
)

object ShortDteBacktestJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun encodeBarCache(payload: PersistedSymbolBarCachePayload): String =
        json.encodeToString(PersistedSymbolBarCachePayload.serializer(), payload)

    fun decodeBarCache(raw: String): PersistedSymbolBarCachePayload =
        json.decodeFromString(PersistedSymbolBarCachePayload.serializer(), raw)

    fun encodeSessionShard(payload: PersistedHistoricalChainSessionShard): String =
        json.encodeToString(PersistedHistoricalChainSessionShard.serializer(), payload)

    fun decodeSessionShard(raw: String): PersistedHistoricalChainSessionShard =
        json.decodeFromString(PersistedHistoricalChainSessionShard.serializer(), raw)

    fun decodeSnapshot(raw: String): PersistedHistoricalChainSnapshot =
        json.decodeFromString(PersistedHistoricalChainSnapshot.serializer(), raw)

    fun encodeSummary(summary: ShortDteBacktestSummary): String =
        json.encodeToString(ShortDteBacktestSummary.serializer(), summary)

    fun decodeSummary(raw: String): ShortDteBacktestSummary =
        json.decodeFromString(ShortDteBacktestSummary.serializer(), raw)
}

internal fun sanitizeFinite(value: Double, fallback: Double = 0.0): Double =
    if (value.isFinite()) value else fallback

internal fun sessionDateIsoEt(epochSeconds: Long): String =
    ShortDteTradingCalendar.toEtZonedDateTime(epochSeconds).toLocalDate().toString()
