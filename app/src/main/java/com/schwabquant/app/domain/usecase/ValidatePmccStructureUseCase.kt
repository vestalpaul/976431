package com.schwabquant.app.domain.usecase

import com.schwabquant.app.core.quant.BlackScholesEngine
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.PmccFinding
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccPair
import com.schwabquant.app.domain.model.PmccSeverity
import com.schwabquant.app.domain.model.PmccValidationReport
import com.schwabquant.app.domain.model.PmccValidatorConfig
import com.schwabquant.app.domain.model.Position
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Deterministic 2-Stage, 5-Gate PMCC Structural Validator & Pre-Trade Roll Gatekeeper.
 *
 * Stage 1 (`pairPmccPositions`): Allocates equity-covered short calls first (`floor(shares/100)`),
 * splits multi-contract option legs into 1-lot units, and monotonically pairs remaining shorts
 * with the lowest-strike eligible long LEAPS (`long.dte > short.dte`), consolidating identical pairs.
 *
 * Stage 2 (`validatePmccBook` / `validateCandidateRoll`): Enforces Geometry, Cost Basis (STC Unwind
 * or Exercise-at-Parity, with `supersededBy` precedence when geometry blocks), Delta, Hygiene, and Orphan gates.
 */
@Singleton
class ValidatePmccStructureUseCase @Inject constructor(
    private val blackScholesEngine: BlackScholesEngine
) {

    constructor() : this(BlackScholesEngine())

    data class PairingStageResult(
        val pairs: List<PmccPair>,
        val coveredByEquityShorts: List<PmccOptionLeg>,
        val uncoveredShortCalls: List<PmccOptionLeg>,
        val unhedgedLeaps: List<PmccOptionLeg>
    )

    private data class StcUnwindProjection(
        val calibratedLeapsIv: Double?,
        val unwindStressedIv: Double?,
        val projectedLeapsExitValueAtShortStrike: Double,
        val projectedLeapsExtrinsicAtShortStrike: Double,
        val unwindBufferAtShortStrike: Double,
        val unwindBufferAtOvershoot: Double,
        val usedParityFallback: Boolean
    )

    fun validatePortfolio(
        positions: List<Position>,
        rollCreditsByLongSymbol: Map<String, Double>? = null,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PmccValidationReport {
        val sharesByUnderlying = HashMap<String, Double>()
        val effectiveSpots = HashMap<String, Double>()
        val effectiveDivs = HashMap<String, Double>()

        positions.forEach { pos ->
            val sym = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
            if (pos.category == AssetCategory.EQUITY) {
                val shares = pos.quantity.toDouble()
                if (shares > 0.0) {
                    sharesByUnderlying[sym] = (sharesByUnderlying[sym] ?: 0.0) + shares
                }
            }
            val spot = pos.underlyingSpot?.takeIf { it.isFinite() && it > 0.0 }
                ?: if (pos.category == AssetCategory.EQUITY) {
                    pos.markPrice.toDouble().takeIf { it.isFinite() && it > 0.0 }
                } else {
                    null
                }
            if (spot != null && !effectiveSpots.containsKey(sym)) {
                effectiveSpots[sym] = spot
            }
            val divYield = pos.divYield?.takeIf { it.isFinite() && it >= 0.0 }
            if (divYield != null && !effectiveDivs.containsKey(sym)) {
                effectiveDivs[sym] = divYield
            }
        }

        spotByUnderlying.forEach { (k, v) ->
            if (v.isFinite() && v > 0.0) {
                effectiveSpots[SchwabSymbolNormalizer.toDisplaySymbol(k)] = v
            }
        }
        dividendYieldByUnderlying.forEach { (k, v) ->
            if (v.isFinite() && v >= 0.0) {
                effectiveDivs[SchwabSymbolNormalizer.toDisplaySymbol(k)] = v
            }
        }

        val callLegs = positions.mapNotNull { pos ->
            if (pos.category != AssetCategory.OPTION) return@mapNotNull null
            if (pos.isCall != true) return@mapNotNull null
            val qty = pos.quantity.toDouble()
            if (abs(qty) < 1e-6) return@mapNotNull null
            PmccOptionLeg(
                symbol = pos.symbol,
                underlying = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol),
                strike = pos.strike ?: return@mapNotNull null,
                dte = pos.daysToExpiration ?: 0,
                quantity = qty,
                avgCost = pos.averageCost.toDouble(),
                mark = pos.markPrice.toDouble(),
                delta = pos.delta ?: 0.0,
                isCall = true,
                expirationIsoDate = pos.expirationDate,
                iv = pos.impliedVolatility
            )
        }

        return validatePmccBook(
            optionLegs = callLegs,
            sharesByUnderlying = sharesByUnderlying,
            rollCreditsByLongSymbol = rollCreditsByLongSymbol,
            config = config,
            spotByUnderlying = effectiveSpots,
            dividendYieldByUnderlying = effectiveDivs
        )
    }

    fun pairPmccPositions(
        optionLegs: List<PmccOptionLeg>,
        sharesByUnderlying: Map<String, Double> = emptyMap(),
        rollCreditsByLongSymbol: Map<String, Double>? = null,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PairingStageResult {
        val normalizedShares = HashMap<String, Double>()
        sharesByUnderlying.forEach { (k, v) ->
            val clean = SchwabSymbolNormalizer.toDisplaySymbol(k)
            normalizedShares[clean] = (normalizedShares[clean] ?: 0.0) + v
        }

        val normalizedSpots = HashMap<String, Double>()
        spotByUnderlying.forEach { (k, v) ->
            if (v.isFinite() && v > 0.0) {
                normalizedSpots[SchwabSymbolNormalizer.toDisplaySymbol(k)] = v
            }
        }

        val normalizedDivs = HashMap<String, Double>()
        dividendYieldByUnderlying.forEach { (k, v) ->
            if (v.isFinite() && v >= 0.0) {
                normalizedDivs[SchwabSymbolNormalizer.toDisplaySymbol(k)] = v
            }
        }

        val legsByUnderlying = optionLegs
            .filter { it.isCall && abs(it.quantity) >= 1e-6 }
            .map { it.copy(underlying = SchwabSymbolNormalizer.toDisplaySymbol(it.underlying)) }
            .groupBy { it.underlying }

        val consolidatedPairs = mutableListOf<PmccPair>()
        val coveredEquityShorts = mutableListOf<PmccOptionLeg>()
        val uncoveredShorts = mutableListOf<PmccOptionLeg>()
        val unhedgedLeaps = mutableListOf<PmccOptionLeg>()

        legsByUnderlying.keys.sorted().forEach { underlying ->
            val legs = legsByUnderlying[underlying].orEmpty()
            val equityLots = floor(max(0.0, normalizedShares[underlying] ?: 0.0) / 100.0).toInt()

            val longUnits = mutableListOf<PmccOptionLeg>()
            val shortUnits = mutableListOf<PmccOptionLeg>()

            legs.forEach { leg ->
                val count = abs(leg.quantity).roundToInt().coerceAtLeast(1)
                if (leg.quantity > 0.0) {
                    repeat(count) { longUnits += leg.copy(quantity = 1.0) }
                } else {
                    repeat(count) { shortUnits += leg.copy(quantity = -1.0) }
                }
            }

            // 1. Allocate equity covered-call capacity to shortest-DTE, lowest-strike short calls first.
            val shortsSortedForEquity = shortUnits.sortedWith(
                compareBy<PmccOptionLeg> { it.dte }
                    .thenBy { it.strike }
                    .thenBy { it.symbol }
            )
            val coveredIndices = mutableSetOf<Int>()
            val equityCoveredBuckets = LinkedHashMap<String, PmccOptionLeg>()
            for (idx in shortsSortedForEquity.indices) {
                if (coveredIndices.size >= equityLots) break
                val shortUnit = shortsSortedForEquity[idx]
                coveredIndices += idx
                val existing = equityCoveredBuckets[shortUnit.symbol]
                equityCoveredBuckets[shortUnit.symbol] = if (existing == null) {
                    shortUnit.copy(quantity = -1.0)
                } else {
                    existing.copy(quantity = existing.quantity - 1.0)
                }
            }
            coveredEquityShorts += equityCoveredBuckets.values

            val remainingShorts = shortsSortedForEquity
                .filterIndexed { idx, _ -> idx !in coveredIndices }
                .sortedWith(
                    compareBy<PmccOptionLeg> { it.strike }
                        .thenBy { it.dte }
                        .thenBy { it.symbol }
                )

            val remainingLongs = longUnits
                .sortedWith(
                    compareBy<PmccOptionLeg> { it.strike }
                        .thenByDescending { it.dte }
                        .thenBy { it.symbol }
                )
                .toMutableList()

            val unitPairs = mutableListOf<Pair<PmccOptionLeg, PmccOptionLeg>>()
            val localUncovered = LinkedHashMap<String, PmccOptionLeg>()

            // 2. Monotonically pair each short 1-lot with the lowest-strike eligible long (long.dte > short.dte).
            for (shortUnit in remainingShorts) {
                val chosenIdx = selectLongIndexForShort(remainingLongs, shortUnit)
                if (chosenIdx >= 0) {
                    val longUnit = remainingLongs.removeAt(chosenIdx)
                    unitPairs += (longUnit to shortUnit)
                } else {
                    val prev = localUncovered[shortUnit.symbol]
                    localUncovered[shortUnit.symbol] = if (prev == null) {
                        shortUnit.copy(quantity = -1.0)
                    } else {
                        prev.copy(quantity = prev.quantity - 1.0)
                    }
                }
            }
            uncoveredShorts += localUncovered.values

            val localUnhedged = LinkedHashMap<String, PmccOptionLeg>()
            remainingLongs.filter { it.dte >= config.minLeapsDte }.forEach { leaps ->
                val prev = localUnhedged[leaps.symbol]
                localUnhedged[leaps.symbol] = if (prev == null) {
                    leaps.copy(quantity = 1.0)
                } else {
                    prev.copy(quantity = prev.quantity + 1.0)
                }
            }
            unhedgedLeaps += localUnhedged.values

            // 3. Consolidate identical (long.symbol, short.symbol) 1-lot pairs into multi-contract pairs.
            val underlyingSpot = normalizedSpots[underlying]
            val underlyingDivYield = normalizedDivs[underlying] ?: config.dividendYield
            unitPairs.groupBy { it.first.symbol to it.second.symbol }.values.forEach { grouped ->
                val longSample = grouped.first().first
                val shortSample = grouped.first().second
                val contracts = grouped.size
                consolidatedPairs += buildEvaluatedPair(
                    underlying = underlying,
                    longLeg = longSample.copy(quantity = contracts.toDouble()),
                    shortLeg = shortSample.copy(quantity = -contracts.toDouble()),
                    contracts = contracts,
                    explicitRollCredits = rollCreditsByLongSymbol?.get(longSample.symbol),
                    explicitBasisMode = null,
                    overrideNetDebitBasis = null,
                    config = config,
                    spot = underlyingSpot,
                    dividendYield = underlyingDivYield
                )
            }
        }

        return PairingStageResult(
            pairs = consolidatedPairs,
            coveredByEquityShorts = coveredEquityShorts,
            uncoveredShortCalls = uncoveredShorts,
            unhedgedLeaps = unhedgedLeaps
        )
    }

    fun validatePmccBook(
        optionLegs: List<PmccOptionLeg>,
        sharesByUnderlying: Map<String, Double> = emptyMap(),
        rollCreditsByLongSymbol: Map<String, Double>? = null,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PmccValidationReport {
        val staged = pairPmccPositions(
            optionLegs = optionLegs,
            sharesByUnderlying = sharesByUnderlying,
            rollCreditsByLongSymbol = rollCreditsByLongSymbol,
            config = config,
            spotByUnderlying = spotByUnderlying,
            dividendYieldByUnderlying = dividendYieldByUnderlying
        )

        val allFindings = mutableListOf<PmccFinding>()
        staged.pairs.forEach { pair -> allFindings += pair.findings }

        // Gate 5: Orphans
        staged.uncoveredShortCalls.forEach { shortLeg ->
            allFindings += PmccFinding(
                code = CODE_UNCOVERED_SHORT_CALL,
                severity = PmccSeverity.CRITICAL,
                message = "Uncovered short call ${shortLeg.symbol} (${abs(shortLeg.quantity).roundToInt()}x K=${fmt2(shortLeg.strike)}, ${shortLeg.dte} DTE) has no long LEAPS or 100-share cover.",
                underlying = shortLeg.underlying,
                pairLabel = shortLeg.symbol
            )
        }

        val passed = staged.pairs.all { it.passed } &&
            staged.uncoveredShortCalls.isEmpty() &&
            allFindings.none { it.severity != PmccSeverity.INFO }

        return PmccValidationReport(
            pairs = staged.pairs,
            findings = allFindings,
            coveredByEquityShorts = staged.coveredByEquityShorts,
            uncoveredShortCalls = staged.uncoveredShortCalls,
            unhedgedLeaps = staged.unhedgedLeaps,
            passed = passed
        )
    }

    fun validateCandidateRoll(
        existingPair: PmccPair,
        newShortLeg: PmccOptionLeg,
        netRollCredit: Double,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PmccValidationReport {
        val contracts = existingPair.contracts.coerceAtLeast(1)
        val normalizedShort = newShortLeg.copy(
            underlying = existingPair.underlying,
            quantity = -contracts.toDouble()
        )
        val newNetDebitBasis = existingPair.netDebitBasis - netRollCredit
        val newClosedCredits = existingPair.closedRollCredits + netRollCredit

        val underlyingSpot = spotByUnderlying.entries
            .firstOrNull { SchwabSymbolNormalizer.toDisplaySymbol(it.key) == existingPair.underlying }
            ?.value
            ?.takeIf { it.isFinite() && it > 0.0 }
        val underlyingDivYield = dividendYieldByUnderlying.entries
            .firstOrNull { SchwabSymbolNormalizer.toDisplaySymbol(it.key) == existingPair.underlying }
            ?.value
            ?.takeIf { it.isFinite() && it >= 0.0 }
            ?: config.dividendYield

        val rolledPair = buildEvaluatedPair(
            underlying = existingPair.underlying,
            longLeg = existingPair.longLeg,
            shortLeg = normalizedShort,
            contracts = contracts,
            explicitRollCredits = newClosedCredits,
            explicitBasisMode = existingPair.basisMode,
            overrideNetDebitBasis = newNetDebitBasis,
            config = config,
            spot = underlyingSpot,
            dividendYield = underlyingDivYield
        )

        val findings = rolledPair.findings.toMutableList()
        if (existingPair.longLeg.dte <= normalizedShort.dte) {
            findings += PmccFinding(
                code = CODE_UNCOVERED_SHORT_CALL,
                severity = PmccSeverity.CRITICAL,
                message = "Candidate short ${normalizedShort.symbol} (${normalizedShort.dte} DTE) expires on/after LEAPS ${existingPair.longLeg.symbol} (${existingPair.longLeg.dte} DTE).",
                underlying = existingPair.underlying,
                pairLabel = pairLabel(existingPair.longLeg, normalizedShort)
            )
        }

        val pairWithDteCheck = rolledPair.copy(
            findings = findings,
            passed = findings.none { it.severity != PmccSeverity.INFO }
        )

        return PmccValidationReport(
            pairs = listOf(pairWithDteCheck),
            findings = findings,
            coveredByEquityShorts = emptyList(),
            uncoveredShortCalls = if (existingPair.longLeg.dte <= normalizedShort.dte) listOf(normalizedShort) else emptyList(),
            unhedgedLeaps = emptyList(),
            passed = pairWithDteCheck.passed
        )
    }

    fun resolveUnwindStressedIv(
        sigma0: Double,
        config: PmccValidatorConfig = PmccValidatorConfig()
    ): Double {
        val effectiveFloor = minOf(sigma0, config.unwindMinIvFloor)
        return (sigma0 * config.unwindIvHaircutMultiplier)
            .coerceAtMost(sigma0)
            .coerceAtLeast(effectiveFloor)
            .coerceIn(0.01, 5.0)
    }

    fun resolveUnwindStressedIv(
        leapsLeg: PmccOptionLeg,
        underlyingSpot: Double?,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        dividendYield: Double = config.dividendYield
    ): Double? {
        val q = dividendYield.takeIf { it.isFinite() && it >= 0.0 } ?: config.dividendYield
        val sigma0 = calibrateLeapsIv(
            longLeg = leapsLeg,
            spot = underlyingSpot,
            config = config,
            dividendYield = q
        ) ?: return null
        return resolveUnwindStressedIv(sigma0 = sigma0, config = config)
    }

    fun solveMinSafeUnwindStrikeAtZeroCredit(
        leapsLeg: PmccOptionLeg,
        effectiveLeapsDebit: Double,
        representativeShortDte: Int,
        underlyingSpot: Double?,
        config: PmccValidatorConfig = PmccValidatorConfig(),
        dividendYield: Double = config.dividendYield
    ): Double {
        val parityFallback = leapsLeg.strike + max(effectiveLeapsDebit, 0.0)
        if (!effectiveLeapsDebit.isFinite()) return parityFallback
        if (effectiveLeapsDebit <= 0.0) return leapsLeg.strike

        val remainingDays = (leapsLeg.dte - representativeShortDte).coerceAtLeast(0)
        val q = dividendYield.takeIf { it.isFinite() && it >= 0.0 } ?: config.dividendYield
        val sigmaUnwind = resolveUnwindStressedIv(
            leapsLeg = leapsLeg,
            underlyingSpot = underlyingSpot,
            config = config,
            dividendYield = q
        )
        if (remainingDays <= 0 || sigmaUnwind == null) {
            return parityFallback
        }

        val remainingYears = remainingDays / 365.0
        var low = leapsLeg.strike
        var high = leapsLeg.strike + max(effectiveLeapsDebit, 1.0)

        val vAtLow = blackScholesEngine.price(
            isCall = true,
            spot = low,
            strike = leapsLeg.strike,
            timeYears = remainingYears,
            rate = config.riskFreeRate,
            divYield = q,
            iv = sigmaUnwind
        )
        if (vAtLow >= effectiveLeapsDebit) return low

        val vAtHigh = blackScholesEngine.price(
            isCall = true,
            spot = high,
            strike = leapsLeg.strike,
            timeYears = remainingYears,
            rate = config.riskFreeRate,
            divYield = q,
            iv = sigmaUnwind
        )
        if (vAtHigh < effectiveLeapsDebit) return parityFallback

        repeat(40) {
            val mid = 0.5 * (low + high)
            val vMid = blackScholesEngine.price(
                isCall = true,
                spot = mid,
                strike = leapsLeg.strike,
                timeYears = remainingYears,
                rate = config.riskFreeRate,
                divYield = q,
                iv = sigmaUnwind
            )
            if (vMid >= effectiveLeapsDebit) {
                high = mid
            } else {
                low = mid
            }
        }
        return high
    }

    private fun calibrateLeapsIv(
        longLeg: PmccOptionLeg,
        spot: Double?,
        config: PmccValidatorConfig,
        dividendYield: Double
    ): Double? {
        val calibrated = if (spot != null && spot.isFinite() && spot > 0.0 &&
            longLeg.mark.isFinite() && longLeg.mark > 0.0 && longLeg.dte > 0
        ) {
            blackScholesEngine.solveImpliedVolatility(
                marketPrice = longLeg.mark,
                spot = spot,
                strike = longLeg.strike,
                timeYears = longLeg.dte / 365.0,
                rate = config.riskFreeRate,
                dividendYield = dividendYield,
                isCall = true
            )
        } else {
            null
        }
        return calibrated ?: longLeg.iv?.takeIf { it.isFinite() && it in 0.01..5.0 }
    }

    private fun projectStcUnwind(
        longLeg: PmccOptionLeg,
        shortLeg: PmccOptionLeg,
        widthBufferBasis: Double,
        spot: Double?,
        dividendYield: Double,
        config: PmccValidatorConfig
    ): StcUnwindProjection {
        val remainingDays = (longLeg.dte - shortLeg.dte).coerceAtLeast(0)
        val q = dividendYield.takeIf { it.isFinite() && it >= 0.0 } ?: config.dividendYield
        val sigma0 = calibrateLeapsIv(
            longLeg = longLeg,
            spot = spot,
            config = config,
            dividendYield = q
        )
        val parityIntrinsic = max(0.0, shortLeg.strike - longLeg.strike)

        if (remainingDays <= 0 || sigma0 == null) {
            return StcUnwindProjection(
                calibratedLeapsIv = sigma0,
                unwindStressedIv = null,
                projectedLeapsExitValueAtShortStrike = parityIntrinsic,
                projectedLeapsExtrinsicAtShortStrike = 0.0,
                unwindBufferAtShortStrike = widthBufferBasis,
                unwindBufferAtOvershoot = widthBufferBasis,
                usedParityFallback = true
            )
        }

        val remainingYears = remainingDays / 365.0
        val sigmaUnwind = resolveUnwindStressedIv(sigma0 = sigma0, config = config)

        val vLeapsAtShort = blackScholesEngine.price(
            isCall = true,
            spot = shortLeg.strike,
            strike = longLeg.strike,
            timeYears = remainingYears,
            rate = config.riskFreeRate,
            divYield = q,
            iv = sigmaUnwind
        )
        val extrinsicAtShort = (vLeapsAtShort - max(0.0, shortLeg.strike - longLeg.strike)).coerceAtLeast(0.0)
        val unwindBufferAtShortStrike = widthBufferBasis + extrinsicAtShort

        val sOver = shortLeg.strike * (1.0 + config.unwindOvershootPct)
        val vLeapsAtOver = blackScholesEngine.price(
            isCall = true,
            spot = sOver,
            strike = longLeg.strike,
            timeYears = remainingYears,
            rate = config.riskFreeRate,
            divYield = q,
            iv = sigmaUnwind
        )
        val extrinsicAtOver = (vLeapsAtOver - max(0.0, sOver - longLeg.strike)).coerceAtLeast(0.0)
        val unwindBufferAtOvershoot = widthBufferBasis + extrinsicAtOver

        return StcUnwindProjection(
            calibratedLeapsIv = sigma0,
            unwindStressedIv = sigmaUnwind,
            projectedLeapsExitValueAtShortStrike = vLeapsAtShort,
            projectedLeapsExtrinsicAtShortStrike = extrinsicAtShort,
            unwindBufferAtShortStrike = unwindBufferAtShortStrike,
            unwindBufferAtOvershoot = unwindBufferAtOvershoot,
            usedParityFallback = false
        )
    }

    private fun selectLongIndexForShort(
        availableLongs: List<PmccOptionLeg>,
        shortUnit: PmccOptionLeg
    ): Int {
        // Prefer valid diagonal (short.strike > long.strike) with lowest long strike
        val strictIdx = availableLongs.indexOfFirst { long ->
            long.dte > shortUnit.dte && shortUnit.strike > long.strike + 1e-6
        }
        if (strictIdx >= 0) return strictIdx

        // Next preserve exact calendars (e.g., C165/C165)
        val calendarIdx = availableLongs.indexOfFirst { long ->
            long.dte > shortUnit.dte && abs(shortUnit.strike - long.strike) <= 1e-6
        }
        if (calendarIdx >= 0) return calendarIdx

        // Otherwise take lowest-strike longer-dated long so inversions get caught explicitly by Gate 1
        return availableLongs.indexOfFirst { long -> long.dte > shortUnit.dte }
    }

    private fun buildEvaluatedPair(
        underlying: String,
        longLeg: PmccOptionLeg,
        shortLeg: PmccOptionLeg,
        contracts: Int,
        explicitRollCredits: Double?,
        explicitBasisMode: PmccBasisMode?,
        overrideNetDebitBasis: Double?,
        config: PmccValidatorConfig,
        spot: Double? = null,
        dividendYield: Double = config.dividendYield
    ): PmccPair {
        val label = pairLabel(longLeg, shortLeg)
        val strikeWidth = shortLeg.strike - longLeg.strike
        val hasExplicitLedgerCredits = explicitBasisMode == PmccBasisMode.LEDGER_ADJUSTED ||
            (explicitBasisMode == null && explicitRollCredits != null)

        val closedCredits = explicitRollCredits ?: 0.0
        val basisMode = explicitBasisMode ?: if (hasExplicitLedgerCredits) {
            PmccBasisMode.LEDGER_ADJUSTED
        } else {
            PmccBasisMode.OPEN_LEG_COST
        }

        val netDebitBasis = overrideNetDebitBasis ?: when (basisMode) {
            PmccBasisMode.LEDGER_ADJUSTED -> longLeg.avgCost - shortLeg.avgCost - closedCredits
            PmccBasisMode.OPEN_LEG_COST -> longLeg.avgCost - shortLeg.avgCost
            PmccBasisMode.MARK_TO_MARKET -> longLeg.mark - shortLeg.mark
        }

        val widthBufferBasis = strikeWidth - netDebitBasis
        val widthBufferMark = strikeWidth - (longLeg.mark - shortLeg.mark)
        val longDeltaAbs = abs(longLeg.delta)
        val shortDeltaAbs = abs(shortLeg.delta)
        val netDelta = longDeltaAbs - shortDeltaAbs

        val unwind = projectStcUnwind(
            longLeg = longLeg,
            shortLeg = shortLeg,
            widthBufferBasis = widthBufferBasis,
            spot = spot,
            dividendYield = dividendYield,
            config = config
        )

        val findings = mutableListOf<PmccFinding>()

        if (basisMode == PmccBasisMode.OPEN_LEG_COST && overrideNetDebitBasis == null) {
            findings += PmccFinding(
                code = CODE_BASIS_UNADJUSTED_FOR_ROLLS,
                severity = PmccSeverity.INFO,
                message = "Using open leg cost (${fmt2(longLeg.avgCost)} - ${fmt2(shortLeg.avgCost)}); prior closed short roll credits are not supplied.",
                underlying = underlying,
                pairLabel = label
            )
        }

        // Gate 1: Geometry
        var geometryBlocker: String? = null
        if (strikeWidth < -1e-6) {
            geometryBlocker = CODE_INVERTED_DIAGONAL
            findings += PmccFinding(
                code = CODE_INVERTED_DIAGONAL,
                severity = PmccSeverity.CRITICAL,
                message = "Inverted diagonal: short strike $${fmt2(shortLeg.strike)} < long strike $${fmt2(longLeg.strike)} (width -$${fmt2(abs(strikeWidth))}).",
                underlying = underlying,
                pairLabel = label
            )
        } else if (abs(strikeWidth) <= 1e-6) {
            geometryBlocker = CODE_ZERO_WIDTH_CALENDAR
            findings += PmccFinding(
                code = CODE_ZERO_WIDTH_CALENDAR,
                severity = PmccSeverity.CRITICAL,
                message = "Zero-width calendar spread at K=$${fmt2(longLeg.strike)} caps upside profit cleanly against $${fmt2(netDebitBasis)} debit.",
                underlying = underlying,
                pairLabel = label
            )
        }

        // Gate 2: Cost Basis
        when (config.exitAssumption) {
            PmccExitAssumption.STC_UNWIND -> {
                val primaryBuffer = unwind.unwindBufferAtShortStrike
                val thinThreshold = max(config.thinBufferFloor, config.thinBufferPct * max(netDebitBasis, 0.0))
                if (primaryBuffer < -1e-6) {
                    findings += PmccFinding(
                        code = CODE_UNWIND_BASIS_BREACH,
                        severity = PmccSeverity.ERROR,
                        message = "STC unwind breach: projected unwind buffer ${signedDollar(primaryBuffer)} < $0.00 (parity floor ${signedDollar(widthBufferBasis)}, net debit $${fmt2(netDebitBasis)}).",
                        underlying = underlying,
                        pairLabel = label,
                        supersededBy = geometryBlocker
                    )
                } else if (geometryBlocker == null &&
                    (unwind.unwindBufferAtOvershoot < -1e-6 || primaryBuffer < thinThreshold)
                ) {
                    findings += PmccFinding(
                        code = CODE_UNWIND_BUFFER_THIN,
                        severity = PmccSeverity.WARNING,
                        message = "Thin STC unwind buffer ${signedDollar(primaryBuffer)} (overshoot +${(config.unwindOvershootPct * 100.0).roundToInt()}%: ${signedDollar(unwind.unwindBufferAtOvershoot)}, floor $${fmt2(thinThreshold)}).",
                        underlying = underlying,
                        pairLabel = label
                    )
                } else if (geometryBlocker == null && widthBufferBasis < -1e-6) {
                    findings += PmccFinding(
                        code = CODE_PARITY_FLOOR_BELOW_BASIS,
                        severity = PmccSeverity.INFO,
                        message = "Parity floor ${signedDollar(widthBufferBasis)} is below basis, but STC unwind at $${fmt2(shortLeg.strike)} retains +$${fmt2(unwind.projectedLeapsExtrinsicAtShortStrike)} LEAPS extrinsic (buffer ${signedDollar(primaryBuffer)}).",
                        underlying = underlying,
                        pairLabel = label
                    )
                }
            }

            PmccExitAssumption.EXERCISE_AT_PARITY -> {
                if (widthBufferBasis < -1e-6) {
                    findings += PmccFinding(
                        code = CODE_WIDTH_TO_DEBIT_BREACH,
                        severity = PmccSeverity.ERROR,
                        message = "Width-to-debit breach: strike width $${fmt2(strikeWidth)} < net debit $${fmt2(netDebitBasis)} (buffer ${signedDollar(widthBufferBasis)}).",
                        underlying = underlying,
                        pairLabel = label,
                        supersededBy = geometryBlocker
                    )
                } else if (geometryBlocker == null) {
                    val minSafeBuffer = max(config.thinBufferFloor, config.thinBufferPct * max(netDebitBasis, 0.0))
                    if (widthBufferBasis < minSafeBuffer) {
                        findings += PmccFinding(
                            code = CODE_WIDTH_BUFFER_THIN,
                            severity = PmccSeverity.WARNING,
                            message = "Thin PMCC width buffer +$${fmt2(widthBufferBasis)} < min safety floor $${fmt2(minSafeBuffer)}.",
                            underlying = underlying,
                            pairLabel = label
                        )
                    }
                }
            }
        }

        // Gate 3: Delta
        if (longDeltaAbs < config.leapsMinDelta) {
            findings += PmccFinding(
                code = CODE_LEAPS_DELTA_LOW,
                severity = PmccSeverity.ERROR,
                message = "LEAPS delta ${fmt2(longDeltaAbs)} < ${fmt2(config.leapsMinDelta)} minimum threshold.",
                underlying = underlying,
                pairLabel = label
            )
        } else if (longDeltaAbs < config.leapsTargetDelta) {
            findings += PmccFinding(
                code = CODE_LEAPS_DELTA_MARGINAL,
                severity = PmccSeverity.WARNING,
                message = "LEAPS delta ${fmt2(longDeltaAbs)} below ideal ${fmt2(config.leapsTargetDelta)} target.",
                underlying = underlying,
                pairLabel = label
            )
        }

        if (netDelta < config.netDeltaMin) {
            findings += PmccFinding(
                code = CODE_NET_DELTA_COMPRESSED,
                severity = PmccSeverity.WARNING,
                message = "Net diagonal delta ${fmt2(netDelta)} < ${fmt2(config.netDeltaMin)} floor (short call absorbing LEAPS upside).",
                underlying = underlying,
                pairLabel = label
            )
        }

        // Gate 4: Hygiene
        if (longLeg.dte < config.minLeapsDte) {
            findings += PmccFinding(
                code = CODE_LEAPS_DTE_LOW,
                severity = PmccSeverity.WARNING,
                message = "Long leg ${longLeg.dte} DTE < ${config.minLeapsDte} DTE LEAPS threshold.",
                underlying = underlying,
                pairLabel = label
            )
        }
        if (shortDeltaAbs >= config.shortItmRollDelta && shortLeg.dte <= config.shortItmRollDte) {
            findings += PmccFinding(
                code = CODE_SHORT_ITM_ROLL_TRIGGER,
                severity = PmccSeverity.WARNING,
                message = "Short call ${fmt2(shortDeltaAbs)}Δ (${shortLeg.dte} DTE) triggered ITM roll rule (>= ${fmt2(config.shortItmRollDelta)}Δ & <= ${config.shortItmRollDte} DTE).",
                underlying = underlying,
                pairLabel = label
            )
        }

        val passed = findings.none { it.severity != PmccSeverity.INFO }
        return PmccPair(
            underlying = underlying,
            longLeg = longLeg,
            shortLeg = shortLeg,
            contracts = contracts,
            strikeWidth = strikeWidth,
            netDebitBasis = netDebitBasis,
            basisMode = basisMode,
            closedRollCredits = closedCredits,
            widthBufferBasis = widthBufferBasis,
            widthBufferMark = widthBufferMark,
            netDelta = netDelta,
            findings = findings,
            passed = passed,
            exitAssumption = config.exitAssumption,
            calibratedLeapsIv = unwind.calibratedLeapsIv,
            unwindStressedIv = unwind.unwindStressedIv,
            projectedLeapsExitValueAtShortStrike = unwind.projectedLeapsExitValueAtShortStrike,
            projectedLeapsExtrinsicAtShortStrike = unwind.projectedLeapsExtrinsicAtShortStrike,
            unwindBufferAtShortStrike = unwind.unwindBufferAtShortStrike,
            unwindBufferAtOvershoot = unwind.unwindBufferAtOvershoot,
            usedParityFallback = unwind.usedParityFallback
        )
    }

    private fun pairLabel(longLeg: PmccOptionLeg, shortLeg: PmccOptionLeg): String =
        "${longLeg.underlying} +C${stripZero(longLeg.strike)}/-C${stripZero(shortLeg.strike)}"

    private fun stripZero(v: Double): String =
        if (abs(v - v.roundToInt()) < 1e-4) v.roundToInt().toString() else fmt2(v)

    private fun signedDollar(v: Double): String =
        if (v >= 0) "+$${fmt2(v)}" else "-$${fmt2(abs(v))}"

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    companion object {
        const val CODE_INVERTED_DIAGONAL = "INVERTED_DIAGONAL"
        const val CODE_ZERO_WIDTH_CALENDAR = "ZERO_WIDTH_CALENDAR"
        const val CODE_WIDTH_TO_DEBIT_BREACH = "WIDTH_TO_DEBIT_BREACH"
        const val CODE_WIDTH_BUFFER_THIN = "WIDTH_BUFFER_THIN"
        const val CODE_UNWIND_BASIS_BREACH = "UNWIND_BASIS_BREACH"
        const val CODE_UNWIND_BUFFER_THIN = "UNWIND_BUFFER_THIN"
        const val CODE_PARITY_FLOOR_BELOW_BASIS = "PARITY_FLOOR_BELOW_BASIS"
        const val CODE_LEAPS_DELTA_LOW = "LEAPS_DELTA_LOW"
        const val CODE_LEAPS_DELTA_MARGINAL = "LEAPS_DELTA_MARGINAL"
        const val CODE_NET_DELTA_COMPRESSED = "NET_DELTA_COMPRESSED"
        const val CODE_LEAPS_DTE_LOW = "LEAPS_DTE_LOW"
        const val CODE_SHORT_ITM_ROLL_TRIGGER = "SHORT_ITM_ROLL_TRIGGER"
        const val CODE_UNCOVERED_SHORT_CALL = "UNCOVERED_SHORT_CALL"
        const val CODE_BASIS_UNADJUSTED_FOR_ROLLS = "BASIS_UNADJUSTED_FOR_ROLLS"
    }
}
