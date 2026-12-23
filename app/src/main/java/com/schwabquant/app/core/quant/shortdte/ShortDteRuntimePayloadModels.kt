package com.schwabquant.app.core.quant.shortdte

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.util.Locale

/**
 * Serializable runtime persistence models for Short-DTE open positions and session risk state.
 * Placed in `package com.schwabquant.app.core.quant.shortdte` to inherit the existing ProGuard/R8
 * keep rule (`app/proguard-rules.pro:95-96`).
 *
 * `ShortDteRuntimeStorePayload` intentionally omits any `liveArmed` field so disk state can
 * never auto-arm LIVE auto-execution after process death or tampering.
 */
@Serializable
data class PersistedShortDtePosition(
    val tradeId: String,
    val symbol: String,
    val vehicle: String,
    val direction: TradeDirection,
    val entryTimestampEpochSeconds: Long,
    val dteAtEntry: Int,
    val isCall: Boolean,
    val longStrike: Double,
    val longOptionSymbol: String,
    val expirationIsoDate: String,
    val entryFillPrice: Double,
    val initialContracts: Int,
    val remainingContracts: Int,
    val chartInvalidationLevel: Double,
    val t1Price: Double,
    val t2Price: Double,
    val shortStrike: Double? = null,
    val shortOptionSymbol: String? = null,
    val t1Done: Boolean = false,
    val t2Done: Boolean = false,
    val breakevenStopActive: Boolean = false,
    val runnerLockActive: Boolean = false,
    val lockedShortCreditPerShare: Double = 0.0,
    val mfePct: Double = 0.0,
    val maePct: Double = 0.0,
    val maxHoldMinutes: Int? = null,
    val dteTradingAtEntry: Int? = null,
    val profitRatchetActive: Boolean = false
) {
    fun toDomainOrNull(): OpenShortDtePosition? {
        if (tradeId.isBlank() || symbol.isBlank() || longOptionSymbol.isBlank()) return null
        val expiration = runCatching { LocalDate.parse(expirationIsoDate.trim()) }.getOrNull()
            ?: return null
        if (isCall != (direction == TradeDirection.CALL)) return null
        if (dteAtEntry < 0) return null
        if (initialContracts < 1 || remainingContracts !in 1..initialContracts) return null
        if (!longStrike.isFinite() || longStrike <= 0.0) return null
        if (!entryFillPrice.isFinite() || entryFillPrice <= 0.0) return null
        if (!chartInvalidationLevel.isFinite() || chartInvalidationLevel <= 0.0) return null
        if (!t1Price.isFinite() || t1Price <= 0.0) return null
        if (!t2Price.isFinite() || t2Price <= 0.0) return null
        if (!lockedShortCreditPerShare.isFinite() || lockedShortCreditPerShare < 0.0) return null
        if (!mfePct.isFinite() || !maePct.isFinite()) return null
        if (maxHoldMinutes != null && maxHoldMinutes <= 0) return null
        if (dteTradingAtEntry != null && dteTradingAtEntry < 0) return null

        val hasShortStrike = shortStrike != null
        val hasShortSymbol = !shortOptionSymbol.isNullOrBlank()
        if (hasShortStrike != hasShortSymbol) return null
        if (shortStrike != null && (!shortStrike.isFinite() || shortStrike <= 0.0)) return null
        if (runnerLockActive && shortStrike == null) return null

        return OpenShortDtePosition(
            tradeId = tradeId.trim(),
            symbol = symbol.trim(),
            vehicle = vehicle.trim(),
            direction = direction,
            entryTimestampEpochSeconds = entryTimestampEpochSeconds,
            dteAtEntry = dteAtEntry,
            isCall = isCall,
            longStrike = longStrike,
            longOptionSymbol = longOptionSymbol,
            expiration = expiration,
            entryFillPrice = entryFillPrice,
            initialContracts = initialContracts,
            remainingContracts = remainingContracts,
            chartInvalidationLevel = chartInvalidationLevel,
            t1Price = t1Price,
            t2Price = t2Price,
            shortStrike = shortStrike,
            shortOptionSymbol = shortOptionSymbol?.takeIf { it.isNotBlank() },
            t1Done = t1Done,
            t2Done = t2Done,
            breakevenStopActive = breakevenStopActive,
            runnerLockActive = runnerLockActive,
            lockedShortCreditPerShare = lockedShortCreditPerShare,
            mfePct = mfePct,
            maePct = maePct,
            maxHoldMinutes = maxHoldMinutes,
            dteTradingAtEntry = dteTradingAtEntry,
            profitRatchetActive = profitRatchetActive
        )
    }

    companion object {
        fun fromDomain(position: OpenShortDtePosition): PersistedShortDtePosition =
            PersistedShortDtePosition(
                tradeId = position.tradeId,
                symbol = position.symbol,
                vehicle = position.vehicle,
                direction = position.direction,
                entryTimestampEpochSeconds = position.entryTimestampEpochSeconds,
                dteAtEntry = position.dteAtEntry,
                isCall = position.isCall,
                longStrike = position.longStrike,
                longOptionSymbol = position.longOptionSymbol,
                expirationIsoDate = position.expiration.toString(),
                entryFillPrice = position.entryFillPrice,
                initialContracts = position.initialContracts,
                remainingContracts = position.remainingContracts,
                chartInvalidationLevel = position.chartInvalidationLevel,
                t1Price = position.t1Price,
                t2Price = position.t2Price,
                shortStrike = position.shortStrike,
                shortOptionSymbol = position.shortOptionSymbol,
                t1Done = position.t1Done,
                t2Done = position.t2Done,
                breakevenStopActive = position.breakevenStopActive,
                runnerLockActive = position.runnerLockActive,
                lockedShortCreditPerShare = position.lockedShortCreditPerShare,
                mfePct = position.mfePct,
                maePct = position.maePct,
                maxHoldMinutes = position.maxHoldMinutes,
                dteTradingAtEntry = position.dteTradingAtEntry,
                profitRatchetActive = position.profitRatchetActive
            )
    }
}

@Serializable
data class PersistedShortDteSessionRisk(
    val sessionDateIso: String,
    val startOfDayEquity: Double,
    val consecutiveFullStops: Int = 0,
    val callFullStopsToday: Int = 0,
    val dailyRealizedPnlUsd: Double = 0.0
) {
    fun toDomainPairOrNull(
        config: RiskLimitsConfig
    ): Pair<LocalDate, ShortDteSessionRiskTracker>? {
        val date = runCatching { LocalDate.parse(sessionDateIso.trim()) }.getOrNull() ?: return null
        if (!startOfDayEquity.isFinite() || startOfDayEquity <= 0.0) return null
        if (consecutiveFullStops < 0 || callFullStopsToday < 0) return null
        if (!dailyRealizedPnlUsd.isFinite()) return null
        return date to ShortDteSessionRiskTracker(
            startOfDayEquity = startOfDayEquity,
            config = config,
            consecutiveFullStops = consecutiveFullStops,
            callFullStopsToday = callFullStopsToday,
            dailyRealizedPnlUsd = dailyRealizedPnlUsd
        )
    }

    companion object {
        fun fromDomain(
            date: LocalDate,
            tracker: ShortDteSessionRiskTracker
        ): PersistedShortDteSessionRisk = PersistedShortDteSessionRisk(
            sessionDateIso = date.toString(),
            startOfDayEquity = tracker.startOfDayEquity,
            consecutiveFullStops = tracker.consecutiveFullStops,
            callFullStopsToday = tracker.callFullStopsToday,
            dailyRealizedPnlUsd = tracker.dailyRealizedPnlUsd
        )
    }
}

@Serializable
enum class ShortDteLifecycleOrderKind {
    EXIT,
    SCALE_OUT,
    RUNNER_LOCK
}

@Serializable
data class PersistedShortDteLifecycleOrder(
    val orderId: String,
    val tradeId: String,
    val symbol: String,
    val kind: ShortDteLifecycleOrderKind,
    val expectedContracts: Int,
    val limitPrice: Double,
    val submittedAtEpochMs: Long,
    val isFullStop: Boolean = false,
    val scaleTranche: ScaleTranche? = null,
    val moveStopToBreakeven: Boolean = false,
    val runnerLockShortStrike: Double? = null,
    val runnerLockShortOptionSymbol: String? = null,
    val runnerLockShortLegBid: Double? = null
) {
    fun toValidOrNull(): PersistedShortDteLifecycleOrder? {
        val cleanOrderId = orderId.trim()
        val cleanTradeId = tradeId.trim()
        val cleanSymbol = symbol.trim()
        if (cleanOrderId.isEmpty() || cleanTradeId.isEmpty() || cleanSymbol.isEmpty()) return null
        if (expectedContracts < 1) return null
        if (!limitPrice.isFinite() || limitPrice <= 0.0) return null
        if (kind == ShortDteLifecycleOrderKind.SCALE_OUT && scaleTranche == null) return null
        var cleanShortOcc: String? = runnerLockShortOptionSymbol?.trim()?.takeIf { it.isNotEmpty() }
        if (kind == ShortDteLifecycleOrderKind.RUNNER_LOCK) {
            val strike = runnerLockShortStrike ?: return null
            val shortOcc = cleanShortOcc ?: return null
            val bid = runnerLockShortLegBid ?: return null
            if (!strike.isFinite() || strike <= 0.0 || !bid.isFinite() || bid <= 0.0) {
                return null
            }
            cleanShortOcc = shortOcc
        }
        return copy(
            orderId = cleanOrderId,
            tradeId = cleanTradeId,
            symbol = cleanSymbol,
            runnerLockShortOptionSymbol = cleanShortOcc
        )
    }
}

@Serializable
data class PersistedDailyAtmIvPoint(
    val dateIso: String,
    val atmIv: Double
) {
    fun toValidOrNull(): PersistedDailyAtmIvPoint? {
        val cleanDate = dateIso.trim()
        if (runCatching { LocalDate.parse(cleanDate) }.isFailure) return null
        if (!atmIv.isFinite() || atmIv !in MIN_ATM_IV..MAX_ATM_IV) return null
        return PersistedDailyAtmIvPoint(dateIso = cleanDate, atmIv = atmIv)
    }

    companion object {
        const val MIN_ATM_IV: Double = 0.01
        const val MAX_ATM_IV: Double = 5.0
    }
}

object ShortDteDailyAtmIvHistorySanitizer {
    const val MAX_DAILY_ATM_IV_SESSIONS: Int = 60

    fun sanitize(
        raw: Map<String, List<PersistedDailyAtmIvPoint>>,
        maxSessions: Int = MAX_DAILY_ATM_IV_SESSIONS
    ): Map<String, List<PersistedDailyAtmIvPoint>> {
        if (raw.isEmpty() || maxSessions <= 0) return emptyMap()
        val out = LinkedHashMap<String, List<PersistedDailyAtmIvPoint>>(raw.size)
        raw.forEach { (rawSym, points) ->
            val sym = rawSym.trim().uppercase(Locale.US)
            if (sym.isEmpty()) return@forEach
            val byDate = LinkedHashMap<LocalDate, PersistedDailyAtmIvPoint>()
            for (pt in points) {
                val valid = pt.toValidOrNull() ?: continue
                val date = LocalDate.parse(valid.dateIso)
                byDate[date] = valid
            }
            if (byDate.isNotEmpty()) {
                val sorted = byDate.entries
                    .sortedBy { it.key }
                    .map { it.value }
                    .takeLast(maxSessions)
                out[sym] = sorted
            }
        }
        return out
    }

    /**
     * Records a single valid daily ATM IV observation per `(symbol, date)`. Does not overwrite
     * an existing valid point for that date so disk persistence runs at most once per day.
     */
    fun recordOncePerDay(
        current: Map<String, List<PersistedDailyAtmIvPoint>>,
        symbol: String,
        date: LocalDate,
        atmIv: Double,
        maxSessions: Int = MAX_DAILY_ATM_IV_SESSIONS
    ): Pair<Map<String, List<PersistedDailyAtmIvPoint>>, Boolean> {
        val sym = symbol.trim().uppercase(Locale.US)
        if (sym.isEmpty() || !atmIv.isFinite() || atmIv !in PersistedDailyAtmIvPoint.MIN_ATM_IV..PersistedDailyAtmIvPoint.MAX_ATM_IV) {
            return current to false
        }
        val dateIso = date.toString()
        val existingList = current[sym].orEmpty()
        if (existingList.any { it.dateIso == dateIso && it.toValidOrNull() != null }) {
            return current to false
        }
        val updated = current.toMutableMap()
        updated[sym] = existingList + PersistedDailyAtmIvPoint(dateIso = dateIso, atmIv = atmIv)
        return sanitize(updated, maxSessions = maxSessions) to true
    }
}

@Serializable
data class ShortDteRuntimeStorePayload(
    val schemaVersion: Int = 1,
    val shadowArmed: Boolean = false,
    val shadowOpenPositions: List<PersistedShortDtePosition> = emptyList(),
    val liveOpenPositions: List<PersistedShortDtePosition> = emptyList(),
    val shadowRisk: PersistedShortDteSessionRisk? = null,
    val liveRisk: PersistedShortDteSessionRisk? = null,
    val shadowPendingLifecycleOrders: List<PersistedShortDteLifecycleOrder> = emptyList(),
    val livePendingLifecycleOrders: List<PersistedShortDteLifecycleOrder> = emptyList(),
    val dailyAtmIvBySymbol: Map<String, List<PersistedDailyAtmIvPoint>> = emptyMap()
)

object ShortDteRuntimeJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encodePayload(payload: ShortDteRuntimeStorePayload): String =
        json.encodeToString(ShortDteRuntimeStorePayload.serializer(), payload)

    fun decodePayload(rawJson: String): ShortDteRuntimeStorePayload =
        json.decodeFromString(ShortDteRuntimeStorePayload.serializer(), rawJson)
}
