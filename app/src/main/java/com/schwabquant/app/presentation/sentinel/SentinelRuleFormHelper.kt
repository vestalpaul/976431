package com.schwabquant.app.presentation.sentinel

import com.schwabquant.app.core.security.DeepLinkIntentSanitizer
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.usecase.SentinelExecutionStateMachine
import java.util.Locale

/**
 * Pure-JVM form defaults, section labels, and SEAMLESS LIMIT DAY preview helpers for
 * [AddSentinelRuleBottomSheet] and [SentinelViewModel].
 */
object SentinelRuleFormHelper {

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

    fun defaultsFor(ruleType: SentinelRuleType): RuleGuardDefaults = when (ruleType) {
        SentinelRuleType.TAKE_PROFIT -> RuleGuardDefaults(
            holdSeconds = "0",
            minConsecutiveTicks = "1",
            maxSpreadPct = "1.5",
            sweepBufferPct = "0.0"
        )
        SentinelRuleType.LONG_STOP_LOSS,
        SentinelRuleType.SHORT_STOP_LOSS,
        SentinelRuleType.DIP_BUY_ANTI_KNIFE,
        SentinelRuleType.OVERNIGHT_PRICE_ALERT -> RuleGuardDefaults(
            holdSeconds = "15",
            minConsecutiveTicks = "3",
            maxSpreadPct = "1.5",
            sweepBufferPct = "0.0"
        )
    }

    fun guardSectionTitle(ruleType: SentinelRuleType): String =
        if (ruleType == SentinelRuleType.TAKE_PROFIT) {
            "Execution Guards"
        } else {
            "Anti-Stop-Hunt Microstructure Guards"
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
}
