package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import java.util.Locale

fun interface HistoricalSessionShardLoader {
    fun loadSessionShard(symbol: String, sessionDateIso: String): PersistedHistoricalChainSessionShard?
}

data class ResolvedBacktestChain(
    val chain: ParsedOptionChain,
    val origin: ShortDteChainSnapshotOrigin,
    val snapshotEpochSeconds: Long
)

/**
 * Strictly causal historical option chain lookup port with a 2-session-per-symbol LRU cache
 * and clean fallback to [CausalSyntheticChainGenerator].
 *
 * Causality invariants:
 * - Only returns snapshots from the SAME ET trading session (`sameSessionOnly = true`).
 * - Strictly forbids future snapshots (`snapshot.asOfEpochSeconds <= asOfEpochSeconds`).
 * - Enforces maximum snapshot staleness (`asOfEpochSeconds - snapshot.asOfEpochSeconds <= maxStalenessSeconds`).
 */
class ShortDteBacktestChainPort(
    val chainMode: ShortDteBacktestChainMode,
    private val shardLoader: HistoricalSessionShardLoader? = null,
    private val syntheticGenerator: CausalSyntheticChainGenerator = CausalSyntheticChainGenerator(),
    private val maxStalenessSeconds: Long = DEFAULT_MAX_STALENESS_SECONDS
) {
    private val lruBySymbol = HashMap<String, LinkedHashMap<String, OptionalShard>>()

    private class OptionalShard(val shard: PersistedHistoricalChainSessionShard?)

    fun resolveChain(
        symbol: String,
        executionSymbol: String = symbol,
        asOfEpochSeconds: Long,
        spot: Double,
        vixClose: Double? = null,
        vxnClose: Double? = null,
        priorDailyCloses: List<Double> = emptyList(),
        riskFreeRate: Double = BlackScholesEngine.DEFAULT_RISK_FREE_RATE,
        divYield: Double = CausalSyntheticChainGenerator.DEFAULT_DIV_YIELD
    ): ResolvedBacktestChain {
        val cleanSym = symbol.trim().uppercase(Locale.US).removePrefix("$")
        val cleanExec = executionSymbol.trim().uppercase(Locale.US).removePrefix("$").ifEmpty { cleanSym }
        val asOfDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
        val sessionIso = asOfDate.toString()

        if (chainMode == ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK && shardLoader != null) {
            val shard = getOrLoadShard(cleanExec, sessionIso)
                ?: if (cleanExec != cleanSym) getOrLoadShard(cleanSym, sessionIso) else null
            if (shard != null && shard.sessionDateIso == sessionIso && shard.snapshots.isNotEmpty()) {
                val causalSnap = shard.snapshots
                    .asSequence()
                    .filter { snap ->
                        snap.asOfEpochSeconds <= asOfEpochSeconds &&
                            (asOfEpochSeconds - snap.asOfEpochSeconds) <= maxStalenessSeconds &&
                            ShortDteTradingCalendar.toEtZonedDateTime(snap.asOfEpochSeconds).toLocalDate() == asOfDate
                    }
                    .maxByOrNull { it.asOfEpochSeconds }
                if (causalSnap != null && causalSnap.contracts.isNotEmpty()) {
                    val effectiveSpot = if (spot.isFinite() && spot > 0.0) {
                        spot
                    } else {
                        causalSnap.spotPrice
                    }
                    val parsedContracts = causalSnap.contracts.map { c ->
                        c.toParsedOptionContract(asOfDate = asOfDate, spot = effectiveSpot)
                    }
                    val ivEstimate = syntheticGenerator.resolveCausalIv(
                        symbol = cleanSym,
                        vixClose = vixClose,
                        vxnClose = vxnClose,
                        priorDailyCloses = priorDailyCloses
                    )
                    return ResolvedBacktestChain(
                        chain = ParsedOptionChain(
                            symbol = cleanExec,
                            underlyingPrice = effectiveSpot,
                            chainVolatility = ivEstimate,
                            riskFreeRate = riskFreeRate,
                            contracts = parsedContracts,
                            atm30DayIv = ivEstimate,
                            fetchedAtEpochMs = causalSnap.asOfEpochSeconds * 1_000L
                        ),
                        origin = ShortDteChainSnapshotOrigin.HISTORICAL_IMPORT,
                        snapshotEpochSeconds = causalSnap.asOfEpochSeconds
                    )
                }
            }
        }

        val synthetic = syntheticGenerator.generateChain(
            symbol = cleanSym,
            executionSymbol = cleanExec,
            asOfEpochSeconds = asOfEpochSeconds,
            spot = spot,
            vixClose = vixClose,
            vxnClose = vxnClose,
            priorDailyCloses = priorDailyCloses,
            riskFreeRate = riskFreeRate,
            divYield = divYield
        )
        return ResolvedBacktestChain(
            chain = synthetic,
            origin = ShortDteChainSnapshotOrigin.CAUSAL_SYNTHETIC,
            snapshotEpochSeconds = asOfEpochSeconds
        )
    }

    fun repricePositionAtSpot(
        position: OpenShortDtePosition,
        spot: Double,
        asOfEpochSeconds: Long,
        iv: Double,
        riskFreeRate: Double = BlackScholesEngine.DEFAULT_RISK_FREE_RATE,
        divYield: Double = CausalSyntheticChainGenerator.DEFAULT_DIV_YIELD
    ): SyntheticPositionMark = syntheticGenerator.repricePositionAtSpot(
        position = position,
        spot = spot,
        asOfEpochSeconds = asOfEpochSeconds,
        iv = iv,
        riskFreeRate = riskFreeRate,
        divYield = divYield
    )

    private fun getOrLoadShard(symbol: String, sessionDateIso: String): PersistedHistoricalChainSessionShard? {
        val symCache = lruBySymbol.getOrPut(symbol) {
            object : LinkedHashMap<String, OptionalShard>(4, 0.75f, true) {
                override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, OptionalShard>?): Boolean =
                    size > MAX_CACHED_SESSIONS_PER_SYMBOL
            }
        }
        val existing = symCache[sessionDateIso]
        if (existing != null) {
            return existing.shard
        }
        val loaded = shardLoader?.loadSessionShard(symbol, sessionDateIso)
        symCache[sessionDateIso] = OptionalShard(loaded)
        return loaded
    }

    companion object {
        const val DEFAULT_MAX_STALENESS_SECONDS: Long = 600L
        const val MAX_CACHED_SESSIONS_PER_SYMBOL: Int = 2
    }
}
