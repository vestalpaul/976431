package com.schwabquant.app.core.quant.shortdte

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ParsedOptionChain
import java.time.LocalDate
import java.util.Locale
import kotlin.math.abs

data class ResolvedIvRankInputs(
    val priorSessionIvs: List<Double>,
    val comparisonAtmIv: Double?,
    val source: String
)

/**
 * Pure-JVM IV-Rank input resolver enforcing apples-to-apples comparisons:
 * - Uses persisted option chain ATM IV history (`CHAIN_ATM_IV`) once >= [minPeriods] prior
 *   sessions exist strictly before `asOfDate`.
 * - During cold start, bootstraps apples-to-apples from daily vol-index closes (`$VXN` preferred
 *   for QQQ with `$VIX` fallback; `$VIX` for SPY/others), comparing today's vol-index close against
 *   prior vol-index closes (`close / 100.0`) so option skew is never ranked against `$VIX` levels.
 */
object ShortDteIvRankResolver {

    const val SOURCE_CHAIN_ATM_IV: String = "CHAIN_ATM_IV"
    const val SOURCE_BOOTSTRAP_VXN_D1: String = "BOOTSTRAP_VXN_D1"
    const val SOURCE_BOOTSTRAP_VIX_D1: String = "BOOTSTRAP_VIX_D1"
    const val SOURCE_UNAVAILABLE: String = "UNAVAILABLE"

    fun preferredBootstrapVolSymbols(symbol: String): List<String> =
        when (symbol.trim().uppercase(Locale.US)) {
            "QQQ" -> listOf("\$VXN", "\$VIX")
            else -> listOf("\$VIX")
        }

    /**
     * Extracts the nearest `tradingDte >= 1` ATM average IV (in `0.01..5.0`) from [chain].
     * Never uses decaying `0DTE` contracts.
     */
    fun extractLive1PlusDteAtmIv(
        chain: ParsedOptionChain,
        spot: Double,
        asOfDate: LocalDate
    ): Double? {
        if (chain.contracts.isEmpty() || !spot.isFinite() || spot <= 0.0) return null
        val byExp = chain.contracts
            .filter { !it.expirationDate.isBefore(asOfDate) }
            .groupBy { it.expirationDate }
        if (byExp.isEmpty()) return null

        for ((exp, contracts) in byExp.entries.sortedBy { it.key }) {
            val tradingDte = ShortDteTradingCalendar.tradingSessionDte(asOfDate, exp)
            if (tradingDte < 1) continue
            val atmCall = contracts.filter { it.isCall && it.mid > 0.0 }.minByOrNull { abs(it.strike - spot) }
            val atmPut = contracts.filter { !it.isCall && it.mid > 0.0 }.minByOrNull { abs(it.strike - spot) }
            if (atmCall != null && atmPut != null && abs(atmCall.strike - atmPut.strike) <= 1.0) {
                val ivs = listOf(atmCall.iv, atmPut.iv).filter {
                    it.isFinite() && it in PersistedDailyAtmIvPoint.MIN_ATM_IV..PersistedDailyAtmIvPoint.MAX_ATM_IV
                }
                if (ivs.isNotEmpty()) {
                    return ivs.average().takeIf {
                        it.isFinite() && it in PersistedDailyAtmIvPoint.MIN_ATM_IV..PersistedDailyAtmIvPoint.MAX_ATM_IV
                    }
                }
            }
        }
        return null
    }

    fun resolve(
        symbol: String,
        asOfDate: LocalDate,
        liveChainAtmIv: Double?,
        storedDailyAtmIvBySymbol: Map<String, List<PersistedDailyAtmIvPoint>>,
        vxnDailyCandles: List<ChartCandle> = emptyList(),
        vixDailyCandles: List<ChartCandle> = emptyList(),
        liveVxnClose: Double? = null,
        liveVixClose: Double? = null,
        lookbackSessions: Int = 60,
        minPeriods: Int = 20
    ): ResolvedIvRankInputs {
        val sym = symbol.trim().uppercase(Locale.US)
        val sanitized = ShortDteDailyAtmIvHistorySanitizer.sanitize(
            raw = storedDailyAtmIvBySymbol,
            maxSessions = maxOf(lookbackSessions, ShortDteDailyAtmIvHistorySanitizer.MAX_DAILY_ATM_IV_SESSIONS)
        )
        val priorStored = sanitized[sym].orEmpty()
            .filter { LocalDate.parse(it.dateIso).isBefore(asOfDate) }
            .sortedBy { LocalDate.parse(it.dateIso) }
        if (priorStored.size >= minPeriods) {
            return ResolvedIvRankInputs(
                priorSessionIvs = priorStored.takeLast(lookbackSessions).map { it.atmIv },
                comparisonAtmIv = liveChainAtmIv?.takeIf {
                    it.isFinite() && it in PersistedDailyAtmIvPoint.MIN_ATM_IV..PersistedDailyAtmIvPoint.MAX_ATM_IV
                },
                source = SOURCE_CHAIN_ATM_IV
            )
        }

        val candidates = preferredBootstrapVolSymbols(sym)
        for (volSym in candidates) {
            val resolved = when (volSym) {
                "\$VXN" -> resolveFromVolIndexDaily(
                    candles = vxnDailyCandles,
                    liveClose = liveVxnClose,
                    asOfDate = asOfDate,
                    lookbackSessions = lookbackSessions,
                    minPeriods = minPeriods,
                    source = SOURCE_BOOTSTRAP_VXN_D1
                )
                "\$VIX" -> resolveFromVolIndexDaily(
                    candles = vixDailyCandles,
                    liveClose = liveVixClose,
                    asOfDate = asOfDate,
                    lookbackSessions = lookbackSessions,
                    minPeriods = minPeriods,
                    source = SOURCE_BOOTSTRAP_VIX_D1
                )
                else -> null
            }
            if (resolved != null) return resolved
        }

        return ResolvedIvRankInputs(
            priorSessionIvs = emptyList(),
            comparisonAtmIv = null,
            source = SOURCE_UNAVAILABLE
        )
    }

    private fun resolveFromVolIndexDaily(
        candles: List<ChartCandle>,
        liveClose: Double?,
        asOfDate: LocalDate,
        lookbackSessions: Int,
        minPeriods: Int,
        source: String
    ): ResolvedIvRankInputs? {
        if (candles.isEmpty()) return null
        val byDate = LinkedHashMap<LocalDate, Double>()
        for (bar in candles) {
            if (!bar.close.isFinite() || bar.close <= 0.0) continue
            val d = ShortDteTradingCalendar.toEtZonedDateTime(bar.epochSeconds).toLocalDate()
            byDate[d] = bar.close
        }
        if (byDate.isEmpty()) return null
        val priorCloses = byDate.entries
            .filter { it.key.isBefore(asOfDate) }
            .sortedBy { it.key }
            .map { it.value / 100.0 }
            .takeLast(lookbackSessions)
        if (priorCloses.size < minPeriods) return null

        val todayVolClose = liveClose?.takeIf { it.isFinite() && it > 0.0 }
            ?: byDate[asOfDate]
            ?: return null
        return ResolvedIvRankInputs(
            priorSessionIvs = priorCloses,
            comparisonAtmIv = todayVolClose / 100.0,
            source = source
        )
    }
}
