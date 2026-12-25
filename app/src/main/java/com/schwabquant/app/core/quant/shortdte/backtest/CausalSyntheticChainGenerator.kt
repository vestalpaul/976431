package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt

data class SyntheticPositionMark(
    val markMid: Double,
    val bid: Double,
    val ask: Double
)

/**
 * Pure-JVM port of the desktop Python `CausalSyntheticChainAdapter`.
 * Produces strictly causal Black-Scholes-Merton option chains and Greeks with:
 * - Causal volatility from `$VXN/100` (for QQQ/XND, fallback `$VIX/100`), `$VIX/100` (for SPY/others),
 *   or 20-session causal realized daily HV * 1.10 (default 0.25 * 1.10 when history < 2 closes).
 * - Fractional RTH trading days to expiry (`0DTE` floor = `(1.0 / 390.0) / 252.0`).
 * - Tight synthetic bid/ask spread (`halfSpread = max(0.01, 0.5 * 0.002 * rawPrice)`).
 * - Moneyness-weighted OI (`max(100, round(5000.0 * exp(-3.0 * |K - S| / S)))`).
 * - 21-char OCC symbols matching `OccSymbolFormatter`.
 */
@Singleton
class CausalSyntheticChainGenerator @Inject constructor(
    private val blackScholesEngine: BlackScholesEngine,
    private val occSymbolFormatter: OccSymbolFormatter
) {
    constructor() : this(BlackScholesEngine(), OccSymbolFormatter())

    fun resolveCausalIv(
        symbol: String,
        vixClose: Double?,
        vxnClose: Double?,
        priorDailyCloses: List<Double> = emptyList()
    ): Double {
        val cleanSym = symbol.trim().uppercase(Locale.US).removePrefix("$")
        val preferredVol = when (cleanSym) {
            "QQQ", "XND", "NDX", "NDXP" -> vxnClose?.takeIf { it.isFinite() && it > 0.0 }
                ?: vixClose?.takeIf { it.isFinite() && it > 0.0 }
            else -> vixClose?.takeIf { it.isFinite() && it > 0.0 }
        }
        if (preferredVol != null) {
            return (preferredVol / 100.0).coerceIn(MIN_IV, MAX_IV)
        }

        val validCloses = priorDailyCloses.filter { it.isFinite() && it > 0.0 }.takeLast(REALIZED_VOL_WINDOW + 1)
        val rv = if (validCloses.size >= 3) {
            val logReturns = DoubleArray(validCloses.size - 1) { idx ->
                ln(validCloses[idx + 1] / validCloses[idx])
            }
            val mean = logReturns.average()
            var sumSq = 0.0
            for (r in logReturns) {
                val d = r - mean
                sumSq += d * d
            }
            val variance = sumSq / (logReturns.size - 1).coerceAtLeast(1)
            val annualized = sqrt(max(0.0, variance)) * sqrt(ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR)
            if (annualized.isFinite() && annualized > 0.0) annualized else DEFAULT_RV
        } else {
            DEFAULT_RV
        }
        return (rv * IV_RV_MULTIPLIER).coerceIn(MIN_IV, MAX_IV)
    }

    fun generateChain(
        symbol: String,
        executionSymbol: String = symbol,
        asOfEpochSeconds: Long,
        spot: Double,
        vixClose: Double? = null,
        vxnClose: Double? = null,
        priorDailyCloses: List<Double> = emptyList(),
        riskFreeRate: Double = BlackScholesEngine.DEFAULT_RISK_FREE_RATE,
        divYield: Double = DEFAULT_DIV_YIELD,
        ivOverride: Double? = null
    ): ParsedOptionChain {
        val cleanRoot = normalizeOccRoot(executionSymbol.ifBlank { symbol })
        val safeSpot = if (spot.isFinite() && spot > 0.0) spot else 0.0
        val iv = ivOverride?.takeIf { it.isFinite() && it > 0.0 }?.coerceIn(MIN_IV, MAX_IV)
            ?: resolveCausalIv(
                symbol = symbol,
                vixClose = vixClose,
                vxnClose = vxnClose,
                priorDailyCloses = priorDailyCloses
            )
        if (safeSpot <= 0.0) {
            return ParsedOptionChain(
                symbol = cleanRoot,
                underlyingPrice = 0.0,
                chainVolatility = iv,
                riskFreeRate = riskFreeRate,
                contracts = emptyList(),
                atm30DayIv = iv,
                fetchedAtEpochMs = asOfEpochSeconds * 1_000L
            )
        }

        val asOfDate = ShortDteTradingCalendar.toEtZonedDateTime(asOfEpochSeconds).toLocalDate()
        val strikeStep = if (safeSpot >= 1_000.0) 5.0 else 1.0
        val atmStrike = round(safeSpot / strikeStep) * strikeStep
        val contracts = ArrayList<ParsedOptionContract>(DTE_GRID.size * (NUM_STRIKES_EACH_SIDE * 2 + 1) * 2)

        for (tradingDte in DTE_GRID) {
            val expDate = if (tradingDte == 0) {
                asOfDate
            } else {
                ShortDteTradingCalendar.addTradingDays(asOfDate, tradingDte)
            }
            val calDte = ChronoUnit.DAYS.between(asOfDate, expDate).toInt().coerceAtLeast(0)
            val rawTradingDays = ShortDteTradingCalendar.tradingDaysToExpiry(asOfEpochSeconds, expDate)
            val timeYears = max(
                ZERO_DTE_MIN_TIME_YEARS,
                rawTradingDays / ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR
            )

            for (offset in -NUM_STRIKES_EACH_SIDE..NUM_STRIKES_EACH_SIDE) {
                val rawStrike = atmStrike + offset * strikeStep
                if (rawStrike <= 0.0) continue
                val strike = round2(rawStrike)
                val strikeBd = BigDecimal.valueOf(strike).setScale(2, RoundingMode.HALF_UP)
                val moneyness = abs(strike - safeSpot) / safeSpot
                val oi = max(100, round(5_000.0 * exp(-3.0 * moneyness)).toInt())
                val vol = max(10, oi / 4)

                for (isCall in CALL_AND_PUT) {
                    val greeks = blackScholesEngine.greeks(
                        isCall = isCall,
                        spot = safeSpot,
                        strike = strike,
                        timeYears = timeYears,
                        rate = riskFreeRate,
                        divYield = divYield,
                        iv = iv
                    )
                    val (bid, ask, mid) = buildSyntheticQuote(greeks.price)
                    val spreadPct = if (mid > 0.0) (ask - bid) / mid else 0.0
                    val occ = occSymbolFormatter.format(
                        root = cleanRoot,
                        expiration = expDate,
                        isCall = isCall,
                        strike = strikeBd
                    )
                    contracts.add(
                        ParsedOptionContract(
                            symbol = occ,
                            isCall = isCall,
                            strike = strike,
                            expirationDate = expDate,
                            dte = calDte,
                            bid = bid,
                            ask = ask,
                            mid = mid,
                            last = mid,
                            openInterest = oi,
                            volume = vol,
                            iv = iv,
                            delta = greeks.delta.coerceIn(-1.0, 1.0),
                            gamma = greeks.gamma.coerceAtLeast(0.0),
                            thetaPerDay = greeks.thetaPerDay,
                            vegaPer1Pct = greeks.vegaPer1PctIv.coerceAtLeast(0.0),
                            rhoPer1Pct = greeks.rhoPer1PctRate,
                            intrinsicValue = greeks.intrinsicValue,
                            extrinsicValue = max(0.0, mid - greeks.intrinsicValue),
                            spreadWidthPct = spreadPct,
                            greeksFromBlackScholesFallback = true
                        )
                    )
                }
            }
        }

        return ParsedOptionChain(
            symbol = cleanRoot,
            underlyingPrice = safeSpot,
            chainVolatility = iv,
            riskFreeRate = riskFreeRate,
            contracts = contracts,
            atm30DayIv = iv,
            fetchedAtEpochMs = asOfEpochSeconds * 1_000L
        )
    }

    /**
     * Reprices an open single-leg or vertical debit spread position at an arbitrary [spot] and
     * [asOfEpochSeconds] using Black-Scholes-Merton with the `0DTE` time floor.
     */
    fun repricePositionAtSpot(
        position: OpenShortDtePosition,
        spot: Double,
        asOfEpochSeconds: Long,
        iv: Double,
        riskFreeRate: Double = BlackScholesEngine.DEFAULT_RISK_FREE_RATE,
        divYield: Double = DEFAULT_DIV_YIELD
    ): SyntheticPositionMark {
        val safeSpot = spot.coerceAtLeast(0.01)
        val safeIv = if (iv.isFinite() && iv > 0.0) iv.coerceIn(MIN_IV, MAX_IV) else DEFAULT_RV * IV_RV_MULTIPLIER
        val rawTradingDays = ShortDteTradingCalendar.tradingDaysToExpiry(asOfEpochSeconds, position.expiration)
        val timeYears = max(
            ZERO_DTE_MIN_TIME_YEARS,
            rawTradingDays / ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR
        )

        val longPrice = blackScholesEngine.greeks(
            isCall = position.isCall,
            spot = safeSpot,
            strike = position.longStrike,
            timeYears = timeYears,
            rate = riskFreeRate,
            divYield = divYield,
            iv = safeIv
        ).price
        val (longBid, longAsk, longMid) = buildSyntheticQuote(longPrice)

        val shortStrike = position.shortStrike
        if (shortStrike != null) {
            val shortPrice = blackScholesEngine.greeks(
                isCall = position.isCall,
                spot = safeSpot,
                strike = shortStrike,
                timeYears = timeYears,
                rate = riskFreeRate,
                divYield = divYield,
                iv = safeIv
            ).price
            val (shortBid, shortAsk, shortMid) = buildSyntheticQuote(shortPrice)
            val netMid = max(0.01, round4(longMid - shortMid))
            val netBid = max(0.01, round4(longBid - shortAsk))
            val netAsk = max(netMid, round4(longAsk - shortBid))
            return SyntheticPositionMark(markMid = netMid, bid = netBid, ask = netAsk)
        }

        return SyntheticPositionMark(markMid = longMid, bid = longBid, ask = longAsk)
    }

    private fun buildSyntheticQuote(rawPrice: Double): Triple<Double, Double, Double> {
        val clamped = if (rawPrice.isFinite() && rawPrice > 0.0) rawPrice else 0.01
        val halfSpread = max(MIN_HALF_SPREAD, 0.5 * SPREAD_PCT_OF_MID * clamped)
        val bid = max(0.01, round2(clamped - halfSpread))
        val ask = max(bid, round2(clamped + halfSpread))
        val mid = round4(0.5 * (bid + ask))
        return Triple(bid, ask, mid)
    }

    private fun normalizeOccRoot(raw: String): String {
        val clean = raw.trim().uppercase(Locale.US).removePrefix("$")
        return when (clean) {
            "SPXW" -> "SPX"
            "NDXP" -> "NDX"
            "RUTW" -> "RUT"
            "VIXW" -> "VIX"
            else -> clean.filter { it.isLetterOrDigit() }.take(OccSymbolFormatter.ROOT_WIDTH)
                .ifEmpty { "SPY" }
        }
    }

    companion object {
        const val IV_RV_MULTIPLIER: Double = 1.10
        const val MIN_HALF_SPREAD: Double = 0.01
        const val SPREAD_PCT_OF_MID: Double = 0.002
        const val DEFAULT_RV: Double = 0.25
        const val MIN_IV: Double = 0.05
        const val MAX_IV: Double = 3.00
        const val DEFAULT_DIV_YIELD: Double = 0.013
        const val NUM_STRIKES_EACH_SIDE: Int = 15
        const val REALIZED_VOL_WINDOW: Int = 20
        val ZERO_DTE_MIN_TIME_YEARS: Double =
            (1.0 / ShortDteTradingCalendar.RTH_MINUTES_PER_DAY) / ShortDteTradingCalendar.TRADING_DAYS_PER_YEAR
        val DTE_GRID: IntArray = intArrayOf(0, 1, 2, 3, 5, 7)

        private val CALL_AND_PUT = booleanArrayOf(true, false)

        private fun round2(value: Double): Double = round(value * 100.0) / 100.0
        private fun round4(value: Double): Double = round(value * 10_000.0) / 10_000.0
    }
}
