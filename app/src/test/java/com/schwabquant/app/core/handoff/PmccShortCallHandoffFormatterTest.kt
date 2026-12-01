package com.schwabquant.app.core.handoff

import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class PmccShortCallHandoffFormatterTest {

    private val useCase = EvaluateOptimalShortCallsUseCase()
    private val formatter = PmccShortCallHandoffFormatter()

    @Test
    fun `format renders top 5 markdown table ledger adjusted basis and zero account hashes`() {
        val leaps = PmccOptionLeg(
            symbol = "NVDA  280121C00085000",
            underlying = "NVDA",
            strike = 85.0,
            dte = 422,
            quantity = 1.0,
            avgCost = 71.91,
            mark = 73.00,
            delta = 0.88,
            isCall = true,
            expirationIsoDate = "2028-01-21"
        )
        val exp30 = LocalDate.of(2026, 12, 25)
        val chain = (0..6).map { i ->
            val strike = 156.0 + i * 2.0
            val bid = 6.20 - i * 0.40
            val ask = bid + 0.10
            val mid = (bid + ask) * 0.5
            ParsedOptionContract(
                symbol = "NVDA  261225C00${(strike * 1000).toInt()}",
                isCall = true,
                strike = strike,
                expirationDate = exp30,
                dte = 30,
                bid = bid,
                ask = ask,
                mid = mid,
                last = mid,
                openInterest = 1000,
                volume = 300,
                iv = 0.45,
                delta = (0.33 - i * 0.02).coerceIn(0.20, 0.35),
                gamma = 0.02,
                thetaPerDay = -0.10,
                vegaPer1Pct = 0.12,
                rhoPer1Pct = 0.04,
                intrinsicValue = 0.0,
                extrinsicValue = mid,
                spreadWidthPct = (ask - bid) / mid,
                greeksFromBlackScholesFallback = false
            )
        }

        val evalResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            closedRollCreditsPerShare = 6.0,
            config = ShortCallFilterConfig(deltaPreset = ShortCallDeltaPreset.STANDARD)
        )
        assertEquals(7, evalResult.candidates.size)

        val markdown = formatter.format(evalResult, spotPrice = 141.44, maxCandidates = 5)

        assertTrue(markdown.contains("LEDGER_ADJUSTED"))
        assertTrue(markdown.contains("STANDARD_INCOME"))
        assertTrue(markdown.contains("Top 5 Short Call Candidates"))
        assertTrue(markdown.contains("| #1 |"))
        assertTrue(markdown.contains("| #5 |"))
        assertFalse(markdown.contains("| #6 |"))
        assertFalse(markdown.contains("SHADOW_PAPER"))
        assertFalse(markdown.contains("accountHash", ignoreCase = true))
    }

    @Test
    fun `format includes RECOVERY_MODE guidance banner when LEAPS delta is below 0_65`() {
        val driftedLeaps = PmccOptionLeg(
            symbol = "NVDA  280121C00165000",
            underlying = "NVDA",
            strike = 165.0,
            dte = 422,
            quantity = 1.0,
            avgCost = 37.63,
            mark = 24.00,
            delta = 0.51,
            isCall = true,
            expirationIsoDate = "2028-01-21"
        )
        val chain = listOf(
            ParsedOptionContract(
                symbol = "NVDA  261225C00175000",
                isCall = true,
                strike = 175.0,
                expirationDate = LocalDate.of(2026, 12, 25),
                dte = 30,
                bid = 1.20,
                ask = 1.30,
                mid = 1.25,
                last = 1.25,
                openInterest = 900,
                volume = 250,
                iv = 0.45,
                delta = 0.15,
                gamma = 0.01,
                thetaPerDay = -0.05,
                vegaPer1Pct = 0.08,
                rhoPer1Pct = 0.03,
                intrinsicValue = 0.0,
                extrinsicValue = 1.25,
                spreadWidthPct = 0.10 / 1.25,
                greeksFromBlackScholesFallback = false
            )
        )

        val evalResult = useCase.evaluate(
            leapsLeg = driftedLeaps,
            chainCalls = chain
        )
        val markdown = formatter.format(evalResult, spotPrice = 141.44)

        assertTrue(markdown.contains("RECOVERY_MODE"))
        assertTrue(markdown.contains("RECOVERY_MODE Guidance"))
        assertTrue(markdown.contains("Recovery Mode"))
        assertTrue(markdown.contains("WIDTH_TO_DEBIT_BREACH"))
        assertFalse(markdown.contains("SHADOW_PAPER"))
        assertFalse(markdown.contains("accountHash", ignoreCase = true))
    }
}
