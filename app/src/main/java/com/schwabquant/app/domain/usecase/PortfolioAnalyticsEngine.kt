package com.schwabquant.app.domain.usecase

import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccPair
import com.schwabquant.app.domain.model.PmccValidationReport
import com.schwabquant.app.domain.model.PmccValidatorConfig
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.UnderlyingPositionGroup
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Canonical portfolio health, concentration, cash reserve, roll-trigger, and PMCC thresholds
 * shared across repository anomaly emission, advisor diagnostics, and pre-trade soft-gates.
 */
object PortfolioHealthThresholds {
    /**
     * Minimum remaining DTE for an option leg to qualify as a LEAPS anchor in health
     * and delta-drift checks. Reconciles prior drift across PortfolioRepositoryImpl (180),
     * GeneratePortfolioAdviceUseCase (90), and PmccValidatorConfig.minLeapsDte (120).
     */
    const val MIN_LEAPS_DTE = 120
    const val LEAPS_MIN_DELTA = 0.65
    const val TICKER_CONCENTRATION_WARNING_PCT = 25.0
    const val TICKER_CONCENTRATION_CRITICAL_PCT = 35.0
    const val SECTOR_CONCENTRATION_WARNING_PCT = 40.0
    const val SECTOR_CONCENTRATION_CRITICAL_PCT = 50.0
    const val CASH_BUFFER_WARNING_PCT = 12.0
    const val CASH_BUFFER_CRITICAL_PCT = 5.0
    const val BEAR_REGIME_TARGET_CASH_PCT = 30.0
    const val BEAR_REGIME_MIN_RED_COUNT = 4
    const val SHORT_ROLL_TRIGGER_DTE = 14
    const val SHORT_ROLL_CRITICAL_DTE = 7
    const val SHORT_ROLL_TRIGGER_DELTA = 0.40
    const val SHORT_ROLL_CRITICAL_DELTA = 0.55
    const val SHORT_PROFIT_TAKE_PCT = 50.0
    const val PAYOFF_SKEW_MAX_RATIO = 2.0
    const val UPSIDE_CAPTURE_MIN_RATIO = 0.50
}

/**
 * Pure-JVM portfolio analytics facade providing unified spot/yield extraction, LEAPS drift
 * detection, concentration eligibility filtering, and canonical PMCC validation config.
 */
@Singleton
class PortfolioAnalyticsEngine @Inject constructor(
    private val validatePmccStructureUseCase: ValidatePmccStructureUseCase
) {

    constructor() : this(ValidatePmccStructureUseCase())

    fun extractSpotByUnderlying(
        positions: List<Position>,
        groups: List<UnderlyingPositionGroup> = emptyList(),
        explicitSpots: Map<String, Double> = emptyMap()
    ): Map<String, Double> = buildMap {
        // 1. Explicit spot overrides
        explicitSpots.forEach { (rawKey, spot) ->
            if (spot.isFinite() && spot > 0.0) {
                val key = SchwabSymbolNormalizer.toDisplaySymbol(rawKey)
                if (key.isNotBlank()) put(key, spot)
            }
        }
        // 2. Equity / ETF markPrice
        positions.forEach { pos ->
            if (pos.category == AssetCategory.EQUITY) {
                val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                if (key.isNotBlank() && !containsKey(key)) {
                    pos.markPrice.toDouble()
                        .takeIf { it.isFinite() && it > 0.0 }
                        ?.let { put(key, it) }
                }
            }
        }
        // 3. Group underlyingSpot
        groups.forEach { group ->
            val key = SchwabSymbolNormalizer.toDisplaySymbol(group.underlyingSymbol)
            if (key.isNotBlank() &&
                !containsKey(key) &&
                group.underlyingSpot.isFinite() &&
                group.underlyingSpot > 0.0
            ) {
                put(key, group.underlyingSpot)
            }
        }
        // 4. Non-option / non-cash underlyingSpot (or Index markPrice)
        positions.forEach { pos ->
            if (pos.category != AssetCategory.OPTION && pos.category != AssetCategory.CASH) {
                val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                if (key.isNotBlank() && !containsKey(key)) {
                    val spot = pos.underlyingSpot?.takeIf { it.isFinite() && it > 0.0 }
                        ?: if (pos.category == AssetCategory.INDEX) {
                            pos.markPrice.toDouble().takeIf { it.isFinite() && it > 0.0 }
                        } else {
                            null
                        }
                    if (spot != null) put(key, spot)
                }
            }
        }
        // 5. Option underlyingSpot fallback (never option contract markPrice)
        positions.forEach { pos ->
            if (pos.category == AssetCategory.OPTION) {
                val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
                if (key.isNotBlank() && !containsKey(key)) {
                    pos.underlyingSpot
                        ?.takeIf { it.isFinite() && it > 0.0 }
                        ?.let { put(key, it) }
                }
            }
        }
    }

    fun extractDividendYieldByUnderlying(
        positions: List<Position>,
        explicitDivYields: Map<String, Double> = emptyMap()
    ): Map<String, Double> = buildMap {
        explicitDivYields.forEach { (rawKey, divYield) ->
            if (divYield.isFinite() && divYield >= 0.0) {
                val key = SchwabSymbolNormalizer.toDisplaySymbol(rawKey)
                if (key.isNotBlank()) put(key, divYield)
            }
        }
        positions.forEach { pos ->
            val div = pos.divYield?.takeIf { it.isFinite() && it >= 0.0 } ?: return@forEach
            val key = SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol)
            if (key.isNotBlank() && !containsKey(key)) put(key, div)
        }
    }

    fun isLeapsDeltaDrift(position: Position): Boolean {
        if (position.category != AssetCategory.OPTION) return false
        if (position.quantity <= BigDecimal.ZERO) return false
        if (position.isCall != true) return false
        val dte = position.daysToExpiration ?: 0
        if (dte < PortfolioHealthThresholds.MIN_LEAPS_DTE) return false
        val delta = position.delta?.takeIf { it.isFinite() } ?: return false
        return abs(delta) < PortfolioHealthThresholds.LEAPS_MIN_DELTA
    }

    fun isConcentrationEligible(group: UnderlyingPositionGroup): Boolean =
        isConcentrationEligible(group.legs)

    fun isConcentrationEligible(legs: List<Position>): Boolean =
        !(legs.isNotEmpty() &&
            legs.all { it.category == AssetCategory.CASH || it.category == AssetCategory.INDEX })

    fun validatePortfolioPmcc(
        positions: List<Position>,
        groups: List<UnderlyingPositionGroup> = emptyList(),
        rollCreditsByLongSymbol: Map<String, Double>? = null,
        explicitSpots: Map<String, Double> = emptyMap(),
        explicitDivYields: Map<String, Double> = emptyMap()
    ): PmccValidationReport {
        val spotByUnderlying = extractSpotByUnderlying(
            positions = positions,
            groups = groups,
            explicitSpots = explicitSpots
        )
        val dividendYieldByUnderlying = extractDividendYieldByUnderlying(
            positions = positions,
            explicitDivYields = explicitDivYields
        )
        return validatePmccStructureUseCase.validatePortfolio(
            positions = positions,
            rollCreditsByLongSymbol = rollCreditsByLongSymbol,
            config = canonicalPmccConfig(),
            spotByUnderlying = spotByUnderlying,
            dividendYieldByUnderlying = dividendYieldByUnderlying
        )
    }

    fun validatePmccBook(
        optionLegs: List<PmccOptionLeg>,
        sharesByUnderlying: Map<String, Double> = emptyMap(),
        rollCreditsByLongSymbol: Map<String, Double>? = null,
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PmccValidationReport =
        validatePmccStructureUseCase.validatePmccBook(
            optionLegs = optionLegs,
            sharesByUnderlying = sharesByUnderlying,
            rollCreditsByLongSymbol = rollCreditsByLongSymbol,
            config = canonicalPmccConfig(),
            spotByUnderlying = spotByUnderlying,
            dividendYieldByUnderlying = dividendYieldByUnderlying
        )

    fun validateCandidateRoll(
        existingPair: PmccPair,
        newShortLeg: PmccOptionLeg,
        netRollCredit: Double,
        spotByUnderlying: Map<String, Double> = emptyMap(),
        dividendYieldByUnderlying: Map<String, Double> = emptyMap()
    ): PmccValidationReport =
        validatePmccStructureUseCase.validateCandidateRoll(
            existingPair = existingPair,
            newShortLeg = newShortLeg,
            netRollCredit = netRollCredit,
            config = canonicalPmccConfig(),
            spotByUnderlying = spotByUnderlying,
            dividendYieldByUnderlying = dividendYieldByUnderlying
        )

    private fun canonicalPmccConfig(): PmccValidatorConfig =
        PmccValidatorConfig(
            minLeapsDte = PortfolioHealthThresholds.MIN_LEAPS_DTE,
            leapsMinDelta = PortfolioHealthThresholds.LEAPS_MIN_DELTA
        )
}
