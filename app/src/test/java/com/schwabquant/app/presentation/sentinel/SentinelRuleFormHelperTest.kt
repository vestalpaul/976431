package com.schwabquant.app.presentation.sentinel

import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.data.remote.streamer.LiveEquityQuote
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.usecase.OvernightAlertBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class SentinelRuleFormHelperTest {

    @Test
    fun `Dip Buy uses decoupled Execution Guards with 0s hold, 2 ticks, 0_0 sweep floor, Buy Limit CEILING, and collar hint`() {
        val dipDefaults = SentinelRuleFormHelper.defaultsFor(SentinelRuleType.DIP_BUY_ANTI_KNIFE)
        assertEquals("0", dipDefaults.holdSeconds)
        assertEquals("2", dipDefaults.minConsecutiveTicks)
        assertEquals("1.5", dipDefaults.maxSpreadPct)
        assertEquals("0.0", dipDefaults.sweepBufferPct)
        assertTrue(SentinelRuleFormHelper.usesDecoupledExecutionGuards(SentinelRuleType.DIP_BUY_ANTI_KNIFE))
        assertEquals("Execution Guards", SentinelRuleFormHelper.guardSectionTitle(SentinelRuleType.DIP_BUY_ANTI_KNIFE))

        val preview = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "100.00",
            collarPctText = "0.35",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
            isShortPosition = false
        )!!
        assertEquals(100.35, preview.limitPrice, 1e-6)
        assertEquals("$100.35", preview.formattedLimitPrice)
        assertEquals("Buy Limit", preview.orderSideLabel)
        assertTrue(preview.isCollarTighterThanSpread)

        val alertBuilder = OvernightAlertBuilder()
        val dipRule = SentinelRule(
            id = 51L,
            symbol = "NVDA",
            ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
            triggerPrice = BigDecimal("100.00"),
            quantity = 4,
            slippageCollarPct = 0.35
        )
        val exactQuote = LiveEquityQuote("NVDA", bidPrice = 100.00, askPrice = 100.00, securityStatus = "Normal")
        assertEquals(
            BigDecimal("100.35"),
            alertBuilder.buildDipBuyStagingPayload(dipRule, exactQuote).stagedOrderDraft.limitPrice
        )
        assertEquals(
            BigDecimal("100.35"),
            alertBuilder.buildOvernightAlert(dipRule, exactQuote).stagedOrderDraft.limitPrice
        )
        val sellPreview = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "100.00",
            collarPctText = "0.35",
            maxSpreadPctText = "1.5",
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            isShortPosition = false
        )!!
        val sellRule = dipRule.copy(ruleType = SentinelRuleType.LONG_STOP_LOSS)
        assertEquals(
            BigDecimal.valueOf(sellPreview.limitPrice).setScale(2),
            alertBuilder.buildOvernightAlert(sellRule, exactQuote).stagedOrderDraft.limitPrice
        )

        // Sub-cent upward CEILING rounding parity for Dip Buy
        val ceilingCheck = SentinelRuleFormHelper.computeSeamlessLimitPreview(
            triggerPriceText = "10.01",
            collarPctText = "0.35",
            maxSpreadPctText = "0.20",
            ruleType = SentinelRuleType.DIP_BUY_ANTI_KNIFE,
            isShortPosition = false
        )!!
        // 10.01 * 1.0035 = 10.045035 -> CEILING = 10.05
        assertEquals(10.05, ceilingCheck.limitPrice, 1e-6)
        assertFalse(ceilingCheck.isCollarTighterThanSpread)
    }

    @Test
    fun `Chandelier presets, directional validation, and Shadow-Mode entry prefill firewall`() {
        val swingPreset = SentinelRuleFormHelper.chandelierPresetFor(ChandelierBarTimeframe.D1)
        assertEquals(ChandelierConfig.DEFAULT_SWING_ATR_PERIOD, swingPreset.atrPeriod)
        assertEquals(ChandelierConfig.DEFAULT_SWING_K_TIERS, swingPreset.kTiers)

        val intradayPreset = SentinelRuleFormHelper.chandelierPresetFor(ChandelierBarTimeframe.M15)
        assertEquals(ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD, intradayPreset.atrPeriod)
        assertEquals(ChandelierConfig.DEFAULT_INTRADAY_K_TIERS, intradayPreset.kTiers)

        // LONG requires initialStop < entryPrice
        val badLong = SentinelRuleFormHelper.validateChandelierInput(
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            entryPriceText = "100.00",
            initialStopText = "100.00",
            timeframe = ChandelierBarTimeframe.D1,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            extensionGuardEnabled = false
        )
        assertTrue(badLong is SentinelRuleFormHelper.ChandelierValidationResult.Invalid)

        val validLong = SentinelRuleFormHelper.validateChandelierInput(
            ruleType = SentinelRuleType.LONG_STOP_LOSS,
            entryPriceText = "100.00",
            initialStopText = "94.123",
            timeframe = ChandelierBarTimeframe.M5,
            anchorMode = ChandelierAnchorMode.HIGHEST_HIGH,
            triggerMode = ChandelierTriggerMode.INTRABAR_TICK,
            extensionGuardEnabled = true
        ) as SentinelRuleFormHelper.ChandelierValidationResult.Valid
        assertEquals(PositionSide.LONG, validLong.config.side)
        assertEquals(BigDecimal("94.13"), validLong.normalizedInitialStopBd)
        assertEquals(14, validLong.config.atrPeriod)
        assertTrue(validLong.config.extensionGuardEnabled)

        // SHORT requires initialStop > entryPrice
        val badShort = SentinelRuleFormHelper.validateChandelierInput(
            ruleType = SentinelRuleType.SHORT_STOP_LOSS,
            entryPriceText = "100.00",
            initialStopText = "99.00",
            timeframe = ChandelierBarTimeframe.D1,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            extensionGuardEnabled = false
        )
        assertTrue(badShort is SentinelRuleFormHelper.ChandelierValidationResult.Invalid)

        val validShort = SentinelRuleFormHelper.validateChandelierInput(
            ruleType = SentinelRuleType.SHORT_STOP_LOSS,
            entryPriceText = "100.00",
            initialStopText = "105.789",
            timeframe = ChandelierBarTimeframe.D1,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            extensionGuardEnabled = false
        ) as SentinelRuleFormHelper.ChandelierValidationResult.Valid
        assertEquals(PositionSide.SHORT, validShort.config.side)
        assertEquals(BigDecimal("105.78"), validShort.normalizedInitialStopBd)

        // Shadow-Mode Firewall: shadow position averageCost MUST NOT prefill in LIVE mode
        val shadowPos = Position(
            symbol = "NVDA",
            underlyingSymbol = "NVDA",
            category = AssetCategory.EQUITY,
            quantity = BigDecimal("10"),
            averageCost = BigDecimal("125.40"),
            markPrice = BigDecimal("130.00"),
            marketValue = BigDecimal("1300.00"),
            unrealizedPnl = BigDecimal("46.00"),
            unrealizedPnlPercent = 3.67,
            isShadowPosition = true
        )
        assertEquals(
            "125.40",
            SentinelRuleFormHelper.prefillEntryPriceForMode("NVDA", listOf(shadowPos), ExecutionMode.SHADOW)
        )
        assertNull(
            SentinelRuleFormHelper.prefillEntryPriceForMode("NVDA", listOf(shadowPos), ExecutionMode.LIVE)
        )

        // Symmetric Mode Firewall: LIVE position averageCost MUST NOT prefill in SHADOW mode
        val livePos = shadowPos.copy(averageCost = BigDecimal("132.75"), isShadowPosition = false)
        assertEquals(
            "132.75",
            SentinelRuleFormHelper.prefillEntryPriceForMode("NVDA", listOf(livePos), ExecutionMode.LIVE)
        )
        assertNull(
            SentinelRuleFormHelper.prefillEntryPriceForMode("NVDA", listOf(livePos), ExecutionMode.SHADOW)
        )
    }
}
