package com.schwabquant.app.domain.usecase

import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallDtePreset
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.ShortCallOperatingMode
import com.schwabquant.app.domain.model.TradingSession
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

class EvaluateOptimalShortCallsUseCaseTest {

    private val useCase = EvaluateOptimalShortCallsUseCase()

    @Test
    fun `nvdaHealthyLeapsStandardIncome selects 30d 0_27 delta 160C rank 1 and excludes inverted or zero bid`() {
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
        val chain = listOf(
            // Inverted strike < $85 -> excluded
            makeCall(
                symbol = "NVDA  261225C00080000",
                strike = 80.0,
                expDate = exp30,
                dte = 30,
                bid = 61.50,
                ask = 62.50,
                delta = 0.96,
                oi = 200
            ),
            // Zero bid -> excluded
            makeCall(
                symbol = "NVDA  261225C00180000",
                strike = 180.0,
                expDate = exp30,
                dte = 30,
                bid = 0.0,
                ask = 0.40,
                delta = 0.25,
                oi = 800
            ),
            // Too hot delta 0.45 -> excluded by AUTO STANDARD [0.20, 0.35]
            makeCall(
                symbol = "NVDA  261225C00145000",
                strike = 145.0,
                expDate = exp30,
                dte = 30,
                bid = 6.10,
                ask = 6.20,
                delta = 0.45,
                oi = 1500
            ),
            // Wide/illiquid candidate inside delta band (12% spread, OI=60)
            makeCall(
                symbol = "NVDA  261225C00162500",
                strike = 162.5,
                expDate = exp30,
                dte = 30,
                bid = 2.25,
                ask = 2.55,
                delta = 0.26,
                oi = 60
            ),
            // Optimal 30 DTE 0.27Δ $160C (tight spread ~1.8%, high OI 1200, basis safe)
            makeCall(
                symbol = "NVDA  261225C00160000",
                strike = 160.0,
                expDate = exp30,
                dte = 30,
                bid = 5.45,
                ask = 5.55,
                delta = 0.27,
                oi = 1200
            )
        )

        val result = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain
        )

        assertEquals(ShortCallOperatingMode.STANDARD_INCOME, result.operatingMode)
        assertNull(result.recoveryGuidance)
        assertEquals(PmccBasisMode.OPEN_LEG_COST, result.basisMode)
        assertEquals(3, result.filteredOutCount)
        assertEquals(2, result.candidates.size)

        val top = result.candidates.first()
        assertEquals("NVDA  261225C00160000", top.occSymbol)
        assertEquals(160.0, top.strike, 1e-6)
        assertTrue(top.passesAllPmccGates)
        assertTrue(top.widthBufferBasis > 0.0)
        assertTrue(top.compositeScore > result.candidates[1].compositeScore)
    }

    @Test
    fun `nvdaDriftedLeapsRecoveryMode excludes below 165 keeps 0_10_to_0_20 delta and flags width breach`() {
        val leaps = PmccOptionLeg(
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

        val exp32 = LocalDate.of(2026, 12, 27)
        val chain = listOf(
            // Below LEAPS strike 165 -> MUST be excluded
            makeCall(
                symbol = "NVDA  261227C00155000",
                strike = 155.0,
                expDate = exp32,
                dte = 32,
                bid = 3.10,
                ask = 3.20,
                delta = 0.19,
                oi = 900
            ),
            // Higher delta 0.25 -> excluded in RECOVERY_MODE AUTO [0.10, 0.20]
            makeCall(
                symbol = "NVDA  261227C00167500",
                strike = 167.5,
                expDate = exp32,
                dte = 32,
                bid = 2.00,
                ask = 2.10,
                delta = 0.25,
                oi = 700
            ),
            // Eligible recovery candidate >= 165 in 0.10-0.20Δ, width = 10 < (37.63 - 1.25) -> WIDTH_TO_DEBIT_BREACH
            makeCall(
                symbol = "NVDA  261227C00175000",
                strike = 175.0,
                expDate = exp32,
                dte = 32,
                bid = 1.20,
                ask = 1.30,
                delta = 0.15,
                oi = 1100
            )
        )

        val result = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain
        )

        assertEquals(ShortCallOperatingMode.RECOVERY_MODE, result.operatingMode)
        assertNotNull(result.recoveryGuidance)
        assertEquals(2, result.filteredOutCount)
        assertEquals(1, result.candidates.size)

        val cand = result.candidates.single()
        assertEquals(175.0, cand.strike, 1e-6)
        assertTrue(cand.strike >= leaps.strike)
        assertFalse(cand.passesAllPmccGates)
        assertTrue(cand.pmccFindings.any { it.code == ValidatePmccStructureUseCase.CODE_UNWIND_BASIS_BREACH })
        assertTrue(cand.widthBufferBasis < 0.0)

        val parityResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            config = ShortCallFilterConfig(exitAssumption = PmccExitAssumption.EXERCISE_AT_PARITY)
        )
        assertTrue(
            parityResult.candidates.single().pmccFindings.any {
                it.code == ValidatePmccStructureUseCase.CODE_WIDTH_TO_DEBIT_BREACH
            }
        )
    }

    @Test
    fun `ledgerAdjustedCreditsUnlockBasisSafeCandidate flips negative buffer to positive and boosts score`() {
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
        // Strike 155 => width = 70.0.
        // Without credits: netDebit = 71.91 - 3.50 = 68.41 -> buffer = +1.59; use strike 152 => width = 67.0:
        // Without credits: netDebit = 71.91 - 3.50 = 68.41 -> buffer = -1.41 (breach!)
        // With 6.00 closed credits: netDebit = 71.91 - 3.50 - 6.00 = 62.41 -> buffer = +4.59 (safe!)
        val chain = listOf(
            makeCall(
                symbol = "NVDA  261225C00152000",
                strike = 152.0,
                expDate = LocalDate.of(2026, 12, 25),
                dte = 30,
                bid = 3.45,
                ask = 3.55,
                delta = 0.30,
                oi = 1000
            )
        )

        val openResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            closedRollCreditsPerShare = null
        )
        val ledgerResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            closedRollCreditsPerShare = 6.0
        )

        assertEquals(PmccBasisMode.OPEN_LEG_COST, openResult.basisMode)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, ledgerResult.basisMode)

        val openCand = openResult.candidates.single()
        val ledgerCand = ledgerResult.candidates.single()

        assertTrue(openCand.widthBufferBasis < 0.0)
        assertFalse(openCand.passesAllPmccGates)
        assertTrue(ledgerCand.widthBufferBasis > 0.0)
        assertTrue(ledgerCand.passesAllPmccGates)
        assertEquals(PmccBasisMode.LEDGER_ADJUSTED, ledgerCand.basisMode)
        assertTrue(ledgerCand.compositeScore > openCand.compositeScore)
    }

    @Test
    fun `exDivEarlyAssignmentPenalty deducts 5 points and flags exDivAssignmentRisk`() {
        val leaps = PmccOptionLeg(
            symbol = "AAPL  280121C00150000",
            underlying = "AAPL",
            strike = 150.0,
            dte = 420,
            quantity = 1.0,
            avgCost = 65.00,
            mark = 68.00,
            delta = 0.85,
            isCall = true,
            expirationIsoDate = "2028-01-21"
        )
        val expDate = LocalDate.of(2026, 12, 25)
        val chain = listOf(
            makeCall(
                symbol = "AAPL  261225C00225000",
                strike = 225.0,
                expDate = expDate,
                dte = 30,
                bid = 1.95,
                ask = 2.05,
                delta = 0.27,
                oi = 800,
                extrinsicValue = 0.20
            )
        )

        val cleanResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            exDivDate = null,
            upcomingDividendAmount = null
        )
        val exDivResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            exDivDate = LocalDate.of(2026, 12, 10),
            upcomingDividendAmount = 0.25
        )

        val cleanCand = cleanResult.candidates.single()
        val exDivCand = exDivResult.candidates.single()

        assertFalse(cleanCand.exDivAssignmentRisk)
        assertTrue(exDivCand.exDivAssignmentRisk)
        assertEquals(cleanCand.compositeScore - 5, exDivCand.compositeScore)
    }

    @Test
    fun `stageOrderDraftRespectsShadowAndLiveAccountHash for single open and diagonal roll`() {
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
        val chain = listOf(
            makeCall(
                symbol = "NVDA  261225C00160000",
                strike = 160.0,
                expDate = LocalDate.of(2026, 12, 25),
                dte = 30,
                bid = 5.42,
                ask = 5.50,
                delta = 0.27,
                oi = 1200
            )
        )

        val liveSecretHash = "SECRET_LIVE_HASH_ABC123"
        assertEquals("SHADOW_PAPER", useCase.resolveSafeAccountHash(ExecutionMode.SHADOW, liveSecretHash))
        assertEquals("SECRET_LIVE_HASH_ABC123", useCase.resolveSafeAccountHash(ExecutionMode.LIVE, "  $liveSecretHash  "))

        // 1. Fresh short call open
        val openEval = useCase.evaluate(leapsLeg = leaps, chainCalls = chain)
        val cand = openEval.candidates.single()

        val shadowDraft = useCase.buildOrderDraft(
            candidate = cand,
            leapsLeg = leaps,
            executionMode = ExecutionMode.SHADOW,
            accountHash = liveSecretHash
        )
        assertEquals(OrderStrategyCategory.SINGLE_OPTION, shadowDraft.strategyCategory)
        assertEquals(OrderType.LIMIT, shadowDraft.orderType)
        assertEquals(TradingSession.NORMAL, shadowDraft.session)
        assertEquals(OrderDuration.DAY, shadowDraft.duration)
        assertEquals(BigDecimal("5.46"), shadowDraft.limitPrice)
        assertEquals(1, shadowDraft.legs.size)
        assertEquals(OrderSide.SELL_TO_OPEN, shadowDraft.legs.single().side)
        assertFalse(shadowDraft.sourceLabel.contains(liveSecretHash))

        val shadowTicket = useCase.buildOrderTicket(
            candidate = cand,
            leapsLeg = leaps,
            executionMode = ExecutionMode.SHADOW,
            accountHash = liveSecretHash
        )
        assertEquals("SHADOW_PAPER", shadowTicket.accountHash)
        assertEquals(ExecutionMode.SHADOW, shadowTicket.executionMode)

        // 2. Diagonal roll from currentShortLeg
        val currentShort = PmccOptionLeg(
            symbol = "NVDA  261211C00150000",
            underlying = "NVDA",
            strike = 150.0,
            dte = 16,
            quantity = -1.0,
            avgCost = 4.00,
            mark = 3.20,
            delta = 0.48,
            isCall = true,
            expirationIsoDate = "2026-12-11"
        )
        val rollEval = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            currentShortLeg = currentShort,
            config = ShortCallFilterConfig()
        )
        val rollCand = rollEval.candidates.single()
        assertTrue(rollCand.isNetCreditRoll)
        assertEquals(5.46 - 3.20, rollCand.netRollCredit ?: 0.0, 1e-6)

        val liveRollTicket = useCase.buildOrderTicket(
            candidate = rollCand,
            leapsLeg = leaps,
            currentShortLeg = currentShort,
            executionMode = ExecutionMode.LIVE,
            accountHash = "  $liveSecretHash  "
        )
        assertEquals(liveSecretHash, liveRollTicket.accountHash)
        assertEquals(ExecutionMode.LIVE, liveRollTicket.executionMode)
        assertEquals("DIAGONAL", liveRollTicket.complexStrategyType)
        assertEquals(OrderType.NET_CREDIT, liveRollTicket.orderType)
        assertEquals(BigDecimal("2.26"), liveRollTicket.limitPrice)
        assertEquals(2, liveRollTicket.legs.size)
        assertEquals(OrderSide.BUY_TO_CLOSE, liveRollTicket.legs[0].side)
        assertEquals(OrderSide.SELL_TO_OPEN, liveRollTicket.legs[1].side)
    }

    @Test
    fun `roll strategy classifies CALENDAR VERTICAL DIAGONAL, clamps even-money roll, sets net mid quotes, and fails closed on SHADOW_PAPER hash`() {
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
        val currentShort = PmccOptionLeg(
            symbol = "NVDA  261225C00165000",
            underlying = "NVDA",
            strike = 165.0,
            dte = 25,
            quantity = -1.0,
            avgCost = 3.20,
            mark = 3.20,
            delta = 0.25,
            isCall = true,
            expirationIsoDate = "2026-12-25"
        )

        // 1. Same strike rolled out in time -> CALENDAR (plus normalized self-roll exclusion check)
        val exp53 = LocalDate.of(2027, 1, 22)
        val selfCall = makeCall("NVDA  261225C00165000", 165.0, LocalDate.of(2026, 12, 25), 25, 3.15, 3.25, 0.25, 1000)
        val calendarCall = makeCall("NVDA  270122C00165000", 165.0, exp53, 53, 5.10, 5.20, 0.28, 1200)
        val calendarEval = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = listOf(selfCall, calendarCall),
            currentShortLeg = currentShort,
            config = ShortCallFilterConfig(dtePreset = com.schwabquant.app.domain.model.ShortCallDtePreset.ALL)
        )
        assertEquals(1, calendarEval.candidates.size)
        val calCand = calendarEval.candidates.single()
        val calDraft = useCase.buildOrderDraft(
            candidate = calCand,
            leapsLeg = leaps,
            currentShortLeg = currentShort,
            executionMode = ExecutionMode.LIVE,
            accountHash = "LIVE_HASH_OK"
        )
        assertEquals(OrderStrategyCategory.CALENDAR, calDraft.strategyCategory)
        assertEquals(BigDecimal("1.95"), calDraft.limitPrice)
        assertNull(calDraft.estimatedBid)
        assertNull(calDraft.estimatedAsk)
        assertEquals(1.95, calDraft.estimatedMid!!, 1e-6)

        // 2. Same expiration rolled up in strike -> VERTICAL
        val exp25 = LocalDate.of(2026, 12, 25)
        val verticalCand = com.schwabquant.app.domain.model.OptimalShortCallCandidate(
            occSymbol = "NVDA  261225C00170000",
            underlying = "NVDA",
            strike = 170.0,
            expirationDate = exp25,
            dte = 25,
            bid = 2.05,
            ask = 2.15,
            mid = 2.10,
            spreadPct = 4.76,
            openInterest = 900,
            volume = 250,
            delta = 0.19,
            thetaPerDay = -0.09,
            iv = 0.45,
            extrinsicValue = 2.10,
            netDebitBasisAfterCredit = 69.81,
            strikeWidth = 85.0,
            widthBufferBasis = 15.19,
            widthBufferMark = 15.19,
            upsideMaxProfitPerShare = 15.19,
            netPairDelta = 0.69,
            annualizedRocPct = 35.0,
            cyclesToRecoverBasis = 34,
            isNetCreditRoll = false,
            netRollCredit = -1.10,
            operatingMode = ShortCallOperatingMode.STANDARD_INCOME,
            basisMode = PmccBasisMode.OPEN_LEG_COST,
            compositeScore = 76,
            passesAllPmccGates = true,
            pmccFindings = emptyList(),
            exDivAssignmentRisk = false,
            rationaleTags = listOf("NET_DEBIT_ROLL")
        )
        val vertDraft = useCase.buildOrderDraft(
            candidate = verticalCand,
            leapsLeg = leaps,
            currentShortLeg = currentShort,
            executionMode = ExecutionMode.SHADOW
        )
        assertEquals(OrderStrategyCategory.VERTICAL, vertDraft.strategyCategory)
        assertEquals(OrderType.NET_DEBIT, vertDraft.orderType)
        assertEquals(1.10, vertDraft.estimatedMid!!, 1e-6)
        assertNull(vertDraft.estimatedBid)
        assertNull(vertDraft.estimatedAsk)

        // 3. Even-money roll (|netRollCredit| == 0.002) clamps limitPrice to $0.01 & builds Schwab JSON cleanly
        val evenCand = calCand.copy(
            occSymbol = "NVDA  270122C00172500",
            strike = 172.5,
            mid = 3.202,
            bid = 3.19,
            ask = 3.214,
            netRollCredit = 0.002,
            isNetCreditRoll = true
        )
        val evenDraft = useCase.buildOrderDraft(
            candidate = evenCand,
            leapsLeg = leaps,
            currentShortLeg = currentShort,
            executionMode = ExecutionMode.LIVE,
            accountHash = "LIVE_HASH_OK"
        )
        assertEquals(OrderStrategyCategory.DIAGONAL, evenDraft.strategyCategory)
        assertEquals(BigDecimal("0.01"), evenDraft.limitPrice)
        assertEquals(0.01, evenDraft.estimatedMid!!, 1e-6)
        assertNull(evenDraft.estimatedBid)
        assertNull(evenDraft.estimatedAsk)
        val evenTicket = evenDraft.toOrderTicket(accountHash = "LIVE_HASH_OK", executionMode = ExecutionMode.LIVE)
        val payloadDto = com.schwabquant.app.core.quant.SchwabOrderPayloadBuilder().build(evenTicket)
        assertEquals("0.01", payloadDto.price)

        // 4. Fail closed when LIVE mode receives SHADOW_PAPER or legacy SHADOW hash
        assertEquals("", useCase.resolveSafeAccountHash(ExecutionMode.LIVE, "SHADOW_PAPER"))
        assertEquals("", useCase.resolveSafeAccountHash(ExecutionMode.LIVE, "SHADOW"))
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            useCase.buildOrderDraft(
                candidate = calCand,
                leapsLeg = leaps,
                currentShortLeg = currentShort,
                executionMode = ExecutionMode.LIVE,
                accountHash = "SHADOW_PAPER"
            )
        }
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            useCase.buildOrderDraft(
                candidate = calCand,
                leapsLeg = leaps,
                currentShortLeg = currentShort,
                executionMode = ExecutionMode.LIVE,
                accountHash = "  shadow "
            )
        }
    }

    @Test
    fun `nvda165LeapsWith190ShortClearsStrictBasisSafeUnderStcUnwindAndFlipsUnderParity`() {
        val leaps = PmccOptionLeg(
            symbol = "NVDA  280121C00165000",
            underlying = "NVDA",
            strike = 165.0,
            dte = 422,
            quantity = 1.0,
            avgCost = 37.63,
            mark = 24.15,
            delta = 0.78,
            isCall = true,
            expirationIsoDate = "2028-01-21"
        )
        val exp51 = LocalDate.of(2027, 1, 15)
        val chain = listOf(
            makeCall(
                symbol = "NVDA  270115C00190000",
                strike = 190.0,
                expDate = exp51,
                dte = 51,
                bid = 2.52,
                ask = 2.62,
                delta = 0.20,
                oi = 1200
            )
        )

        val stcResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            config = ShortCallFilterConfig(
                dtePreset = ShortCallDtePreset.EXTENDED,
                deltaPreset = ShortCallDeltaPreset.STANDARD,
                strictBasisSafeOnly = true,
                exitAssumption = PmccExitAssumption.STC_UNWIND
            ),
            underlyingSpot = 144.94
        )

        assertEquals(PmccExitAssumption.STC_UNWIND, stcResult.exitAssumption)
        assertEquals(202.63, stcResult.minSafeParityStrikeAtZeroCredit, 0.01)
        assertTrue(stcResult.minSafeUnwindStrikeAtZeroCredit < stcResult.minSafeParityStrikeAtZeroCredit)
        assertTrue(stcResult.minSafeUnwindStrikeAtZeroCredit < 202.63)
        assertNotNull(stcResult.unwindIvUsed)
        assertEquals(1, stcResult.candidates.size)

        val cand = stcResult.candidates.single()
        assertEquals(190.0, cand.strike, 1e-6)
        assertTrue(cand.passesAllPmccGates)
        assertTrue((cand.unwindBufferAtShortStrike ?: -1.0) > 10.0)
        assertTrue(cand.parityWidthBufferBasis < 0.0)

        val parityResult = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            config = ShortCallFilterConfig(
                dtePreset = ShortCallDtePreset.EXTENDED,
                deltaPreset = ShortCallDeltaPreset.STANDARD,
                strictBasisSafeOnly = true,
                exitAssumption = PmccExitAssumption.EXERCISE_AT_PARITY
            ),
            underlyingSpot = 144.94
        )

        assertEquals(PmccExitAssumption.EXERCISE_AT_PARITY, parityResult.exitAssumption)
        assertTrue(parityResult.candidates.isEmpty())
        assertEquals(1, parityResult.filteredOutCount)
    }

    @Test
    fun `itmShortRoll accounts for openShortClosePnl in header basis safe strikes ROC and cycles`() {
        val leaps = PmccOptionLeg(
            symbol = "NVDA  280121C00100000",
            underlying = "NVDA",
            strike = 100.0,
            dte = 400,
            quantity = 1.0,
            avgCost = 45.00,
            mark = 50.00,
            delta = 0.85,
            isCall = true,
            expirationIsoDate = "2028-01-21",
            iv = 0.30
        )
        val openShort = PmccOptionLeg(
            symbol = "NVDA  261211C00140000",
            underlying = "NVDA",
            strike = 140.0,
            dte = 14,
            quantity = -1.0,
            avgCost = 4.00,
            mark = 12.00,
            delta = 0.72,
            isCall = true,
            expirationIsoDate = "2026-12-11"
        )
        val chain = listOf(
            makeCall(
                symbol = "NVDA  261225C00155000",
                strike = 155.0,
                expDate = LocalDate.of(2026, 12, 25),
                dte = 30,
                bid = 3.95,
                ask = 4.05,
                delta = 0.28,
                oi = 1000
            )
        )

        val result = useCase.evaluate(
            leapsLeg = leaps,
            chainCalls = chain,
            currentShortLeg = openShort,
            closedRollCreditsPerShare = 0.0,
            underlyingSpot = 148.0
        )

        assertEquals(45.00, result.effectiveLeapsDebit, 1e-6)
        assertEquals(-8.00, result.openShortClosePnlPerShare!!, 1e-6)
        assertEquals(53.00, result.postCloseEffectiveDebit, 1e-6)
        assertEquals(153.00, result.minSafeParityStrikeAtZeroCredit, 1e-6)

        val validator = ValidatePmccStructureUseCase()
        val expectedUnwindAt53 = validator.solveMinSafeUnwindStrikeAtZeroCredit(
            leapsLeg = leaps,
            effectiveLeapsDebit = 53.00,
            representativeShortDte = 30,
            underlyingSpot = 148.0
        )
        val staleUnwindAt45 = validator.solveMinSafeUnwindStrikeAtZeroCredit(
            leapsLeg = leaps,
            effectiveLeapsDebit = 45.00,
            representativeShortDte = 30,
            underlyingSpot = 148.0
        )
        assertEquals(expectedUnwindAt53, result.minSafeUnwindStrikeAtZeroCredit, 1e-4)
        assertTrue(result.minSafeUnwindStrikeAtZeroCredit > staleUnwindAt45)

        val cand = result.candidates.single()
        assertEquals(49.00, cand.netDebitBasisAfterCredit, 1e-6)
        val expectedRoc = (4.00 / 53.00) * (365.0 / 30.0) * 100.0
        assertEquals(expectedRoc, cand.annualizedRocPct, 1e-4)
        assertEquals(14, cand.cyclesToRecoverBasis)
    }

    private fun makeCall(
        symbol: String,
        strike: Double,
        expDate: LocalDate,
        dte: Int,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int,
        extrinsicValue: Double? = null
    ): ParsedOptionContract {
        val mid = if (bid > 0.0 && ask >= bid) (bid + ask) * 0.5 else 0.0
        val spreadRatio = if (mid > 0.0) (ask - bid) / mid else 1.0
        return ParsedOptionContract(
            symbol = symbol,
            isCall = true,
            strike = strike,
            expirationDate = expDate,
            dte = dte,
            bid = bid,
            ask = ask,
            mid = mid,
            last = mid,
            openInterest = oi,
            volume = oi / 2,
            iv = 0.48,
            delta = delta,
            gamma = 0.02,
            thetaPerDay = -0.10,
            vegaPer1Pct = 0.14,
            rhoPer1Pct = 0.05,
            intrinsicValue = 0.0,
            extrinsicValue = extrinsicValue ?: mid,
            spreadWidthPct = spreadRatio,
            greeksFromBlackScholesFallback = false
        )
    }
}
