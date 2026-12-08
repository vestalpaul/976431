package com.schwabquant.app.presentation.sentinel

import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierKTier
import com.schwabquant.app.core.quant.chandelier.ChandelierTickRounder
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.abs

/**
 * Pure-JVM form defaults, section labels, Chandelier presets/validation, and SEAMLESS LIMIT DAY
 * preview helpers for [AddSentinelRuleBottomSheet] and [SentinelViewModel].
 */
object SentinelRuleFormHelper {

    private val PLAIN_DECIMAL_REGEX = Regex("""^\d+(?:\.\d+)?$""")
    private val MAX_CHANDELIER_PRICE = BigDecimal("1000000")
    private val MIN_CHANDELIER_PRICE = BigDecimal("0.0001")

    data class RuleGuardDefaults(
        val holdSeconds: String,
        val minConsecutiveTicks: String,
        val maxSpreadPct: String,
        val sweepBufferPct: String
    )

    data class SeamlessLimitPreview(
        val limitPrice: Double,
        val formattedLimitPrice: String,
        val orderSideLabel: String,
        val isCollarTighterThanSpread: Boolean
    )

    data class ChandelierFormPreset(
        val timeframe: ChandelierBarTimeframe,
        val atrPeriod: Int,
        val kTiers: List<ChandelierKTier>,
        val summaryLabel: String
    )

    sealed interface ChandelierValidationResult {
        data class Valid(
            val timeframe: ChandelierBarTimeframe,
            val entryPrice: Double,
            val initialStop: Double,
            val normalizedInitialStopBd: BigDecimal,
            val config: ChandelierConfig
        ) : ChandelierValidationResult

        data class Invalid(val message: String) : ChandelierValidationResult
    }

    fun defaultsFor(ruleType: SentinelRuleType): RuleGuardDefaults = when (ruleType) {
        SentinelRuleType.TAKE_PROFIT -> RuleGuardDefaults(
            holdSeconds = "0",
            minConsecutiveTicks = "1",
            maxSpreadPct = "1.5",
            sweepBufferPct = "0.0"
        )
        SentinelRuleType.DIP_BUY_ANTI_KNIFE -> RuleGuardDefaults(
            holdSeconds = "0",
            minConsecutiveTicks = "2",
            maxSpreadPct = "1.5",
            sweepBufferPct = "0.0"
        )
        SentinelRuleType.LONG_STOP_LOSS,
        SentinelRuleType.SHORT_STOP_LOSS,
        SentinelRuleType.OVERNIGHT_PRICE_ALERT -> RuleGuardDefaults(
            holdSeconds = "15",
            minConsecutiveTicks = "3",
            maxSpreadPct = "1.5",
            sweepBufferPct = "0.0"
        )
    }

    fun usesDecoupledExecutionGuards(ruleType: SentinelRuleType): Boolean =
        ruleType == SentinelRuleType.TAKE_PROFIT ||
            ruleType == SentinelRuleType.DIP_BUY_ANTI_KNIFE

    fun guardSectionTitle(ruleType: SentinelRuleType): String =
        if (usesDecoupledExecutionGuards(ruleType)) {
            "Execution Guards"
        } else {
            "Anti-Stop-Hunt Microstructure Guards"
        }

    fun supportsChandelierTrailing(ruleType: SentinelRuleType): Boolean =
        ruleType == SentinelRuleType.LONG_STOP_LOSS ||
            ruleType == SentinelRuleType.SHORT_STOP_LOSS

    fun chandelierPresetFor(timeframe: ChandelierBarTimeframe): ChandelierFormPreset =
        when (timeframe) {
            ChandelierBarTimeframe.D1 -> ChandelierFormPreset(
                timeframe = timeframe,
                atrPeriod = ChandelierConfig.DEFAULT_SWING_ATR_PERIOD,
                kTiers = ChandelierConfig.DEFAULT_SWING_K_TIERS,
                summaryLabel = "1D Swing (ATR ${ChandelierConfig.DEFAULT_SWING_ATR_PERIOD} • 3.0 / 2.0 / 1.5R)"
            )
            ChandelierBarTimeframe.M15 -> ChandelierFormPreset(
                timeframe = timeframe,
                atrPeriod = ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD,
                kTiers = ChandelierConfig.DEFAULT_INTRADAY_K_TIERS,
                summaryLabel = "15m Intraday (ATR ${ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD} • 2.0 / 1.5 / 1.0R)"
            )
            ChandelierBarTimeframe.M5 -> ChandelierFormPreset(
                timeframe = timeframe,
                atrPeriod = ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD,
                kTiers = ChandelierConfig.DEFAULT_INTRADAY_K_TIERS,
                summaryLabel = "5m Intraday (ATR ${ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD} • 2.0 / 1.5 / 1.0R)"
            )
        }

    /**
     * Prefills Entry Price from a held equity position strictly inside [activeMode].
     * Enforces symmetric mode isolation: `SHADOW_PAPER` positions never leak into `LIVE`,
     * and `LIVE` positions never leak into `SHADOW`.
     */
    fun prefillEntryPriceForMode(
        symbol: String,
        heldPositions: List<Position>,
        activeMode: ExecutionMode
    ): String? {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        if (displaySym.isBlank()) return null
        val match = heldPositions.firstOrNull { pos ->
            pos.category == AssetCategory.EQUITY &&
                SchwabSymbolNormalizer.toDisplaySymbol(pos.symbol) == displaySym &&
                pos.quantity.compareTo(BigDecimal.ZERO) != 0 &&
                pos.averageCost > BigDecimal.ZERO &&
                pos.isShadowPosition == (activeMode == ExecutionMode.SHADOW)
        } ?: return null

        val avgCost = match.averageCost.toDouble()
        if (!avgCost.isFinite() || avgCost <= 0.0) return null
        val scale = if (match.averageCost >= BigDecimal.ONE) 2 else 4
        return match.averageCost.setScale(scale, RoundingMode.HALF_UP).toPlainString()
    }

    fun validateChandelierInput(
        ruleType: SentinelRuleType,
        entryPriceText: String,
        initialStopText: String,
        timeframe: ChandelierBarTimeframe,
        anchorMode: ChandelierAnchorMode,
        triggerMode: ChandelierTriggerMode,
        extensionGuardEnabled: Boolean
    ): ChandelierValidationResult {
        if (!supportsChandelierTrailing(ruleType)) {
            return ChandelierValidationResult.Invalid(
                "Chandelier trailing is only supported on Long or Short Stop-Loss rules."
            )
        }
        val entry = parsePlainPositiveDouble(entryPriceText)
            ?: return ChandelierValidationResult.Invalid(
                "Enter a valid positive Chandelier Entry Price (>= 0.0001)."
            )
        val initialStop = parsePlainPositiveDouble(initialStopText)
            ?: return ChandelierValidationResult.Invalid(
                "Enter a valid positive Initial Structural Stop (>= 0.0001)."
            )
        if (!entry.isFinite() || entry <= 0.0 || !initialStop.isFinite() || initialStop <= 0.0) {
            return ChandelierValidationResult.Invalid("Entry Price and Initial Stop must be finite and positive.")
        }

        val side = if (ruleType == SentinelRuleType.SHORT_STOP_LOSS) {
            PositionSide.SHORT
        } else {
            PositionSide.LONG
        }

        when (side) {
            PositionSide.LONG -> if (initialStop >= entry) {
                return ChandelierValidationResult.Invalid(
                    "Long Initial Structural Stop must be strictly below Entry Price."
                )
            }
            PositionSide.SHORT -> if (initialStop <= entry) {
                return ChandelierValidationResult.Invalid(
                    "Short Initial Structural Stop must be strictly above Entry Price."
                )
            }
        }

        val roundedStop = ChandelierTickRounder.roundConservative(initialStop, side)
        if (!roundedStop.isFinite() || roundedStop <= 0.0) {
            return ChandelierValidationResult.Invalid("Initial Structural Stop failed Rule 612 rounding.")
        }
        val validPostRound = when (side) {
            PositionSide.LONG -> roundedStop < entry
            PositionSide.SHORT -> roundedStop > entry
        }
        if (!validPostRound || abs(entry - roundedStop) <= 0.0) {
            return ChandelierValidationResult.Invalid(
                "Rule 612 rounded Initial Stop ($roundedStop) must remain strictly on the protective side of Entry ($entry)."
            )
        }

        val roundedBd = BigDecimal.valueOf(roundedStop)
        val scale = if (roundedBd >= BigDecimal.ONE) 2 else 4
        val normalizedStopBd = roundedBd.setScale(scale, RoundingMode.HALF_UP)

        val preset = chandelierPresetFor(timeframe)
        val config = ChandelierConfig(
            side = side,
            atrPeriod = preset.atrPeriod,
            anchorMode = anchorMode,
            triggerMode = triggerMode,
            kTiers = preset.kTiers,
            extensionGuardEnabled = extensionGuardEnabled,
            applyRule612TickRounding = true
        )

        return ChandelierValidationResult.Valid(
            timeframe = timeframe,
            entryPrice = entry,
            initialStop = initialStop,
            normalizedInitialStopBd = normalizedStopBd,
            config = config
        )
    }

    fun computeSeamlessLimitPreview(
        triggerPriceText: String,
        collarPctText: String,
        maxSpreadPctText: String,
        ruleType: SentinelRuleType,
        isShortPosition: Boolean
    ): SeamlessLimitPreview? {
        val triggerBd = DeepLinkIntentSanitizer.parseStrictPositiveDecimal(triggerPriceText) ?: return null
        val trigger = triggerBd.toDouble()
        if (!trigger.isFinite() || trigger <= 0.0) return null

        val collarPct = collarPctText.trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0.0, 10.0) ?: 0.0
        val maxSpreadPct = maxSpreadPctText.trim().toDoubleOrNull()
            ?.takeIf { it.isFinite() }?.coerceIn(0.1, 25.0) ?: 1.5

        val (isBuyToCover, orderSideLabel) = when (ruleType) {
            SentinelRuleType.LONG_STOP_LOSS -> false to "Sell Limit"
            SentinelRuleType.SHORT_STOP_LOSS -> true to "Buy-to-Cover Limit"
            SentinelRuleType.TAKE_PROFIT ->
                if (isShortPosition) true to "Buy-to-Cover Limit" else false to "Sell Limit"
            SentinelRuleType.DIP_BUY_ANTI_KNIFE -> true to "Buy Limit"
            SentinelRuleType.OVERNIGHT_PRICE_ALERT ->
                if (isShortPosition) true to "7:00 AM Buy-to-Cover Limit" else false to "7:00 AM Sell Limit"
        }

        val limitBd = SentinelExecutionStateMachine.computeCollarLimitPrice(
            refPrice = trigger,
            collarPct = collarPct,
            isBuyToCover = isBuyToCover
        )
        val roundedLimit = limitBd.toDouble()
        if (!roundedLimit.isFinite() || roundedLimit <= 0.0) return null

        val formatted = "$${limitBd.toPlainString()}"

        return SeamlessLimitPreview(
            limitPrice = roundedLimit,
            formattedLimitPrice = formatted,
            orderSideLabel = orderSideLabel,
            isCollarTighterThanSpread = collarPct < maxSpreadPct
        )
    }

    private fun parsePlainPositiveDouble(raw: String?): Double? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() && it.length <= 16 } ?: return null
        if (!PLAIN_DECIMAL_REGEX.matches(trimmed)) return null
        val parsed = trimmed.toBigDecimalOrNull() ?: return null
        if (parsed < MIN_CHANDELIER_PRICE || parsed > MAX_CHANDELIER_PRICE) return null
        return parsed.toDouble().takeIf { it.isFinite() && it > 0.0 }
    }
}
