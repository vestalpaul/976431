package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccPair
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.UnderlyingPositionGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class PortfolioAnalyticsEngineTest {

    private val engine = PortfolioAnalyticsEngine()

    @Test
    fun `extractSpotByUnderlying enforces canonical priority order and normalizes symbols`() {
        val positions = listOf(
            // NVDA has equity mark (142.0), group spot (140.0), equity underlyingSpot (139.0), option underlyingSpot (138.0), AND explicit spot (145.0) -> explicit wins
            equityPos(symbol = "NVDA", markPrice = 142.0, underlyingSpot = 139.0),
            optionPos(symbol = "NVDA  280121C00120000", underlying = "NVDA", underlyingSpot = 138.0, markPrice = 40.0),
            // BRK/B equity mark (421.5) beats group spot (418.0) and option underlyingSpot (415.0)
            equityPos(symbol = "BRK/B", markPrice = 421.5, underlyingSpot = 419.0),
            optionPos(symbol = "BRK.B 280121C00350000", underlying = "BRK.B", underlyingSpot = 415.0, markPrice = 80.0),
            // AAPL has group spot (228.0) beating equity underlyingSpot fallback (226.0 when markPrice=0) and option underlyingSpot (224.0)
            equityPos(symbol = "AAPL", markPrice = 0.0, underlyingSpot = 226.0),
            optionPos(symbol = "AAPL  280121C00180000", underlying = "AAPL", underlyingSpot = 224.0, markPrice = 55.0),
            // MSFT has no equity mark and no group spot -> non-option underlyingSpot (412.0) beats option underlyingSpot (408.0)
            equityPos(symbol = "MSFT", markPrice = 0.0, underlyingSpot = 412.0),
            optionPos(symbol = "MSFT  280121C00350000", underlying = "MSFT", underlyingSpot = 408.0, markPrice = 70.0),
            // IWM has only option leg with underlyingSpot (224.5) and option markPrice (48.20) -> uses underlyingSpot (224.5), never option markPrice
            optionPos(symbol = "IWM   280121C00190000", underlying = "IWM", underlyingSpot = 224.5, markPrice = 48.20),
            // AMD has option with null underlyingSpot and markPrice=25.0 -> must NOT pollute spot with option markPrice
            optionPos(symbol = "AMD   280121C00120000", underlying = "AMD", underlyingSpot = null, markPrice = 25.0)
        )
        val groups = listOf(
            group(underlying = "NVDA", underlyingSpot = 140.0),
            group(underlying = "BRK.B", underlyingSpot = 418.0),
            group(underlying = "AAPL", underlyingSpot = 228.0),
            group(underlying = "MSFT", underlyingSpot = 0.0)
        )
        val explicitSpots = mapOf(
            "NVDA" to 145.0,
            "SPY" to Double.NaN,
            "QQQ" to -10.0
        )

        val spots = engine.extractSpotByUnderlying(positions, groups, explicitSpots)

        assertEquals(145.0, spots["NVDA"]!!, 1e-9)
        assertEquals(421.5, spots["BRK.B"]!!, 1e-9)
        assertEquals(228.0, spots["AAPL"]!!, 1e-9)
        assertEquals(412.0, spots["MSFT"]!!, 1e-9)
        assertEquals(224.5, spots["IWM"]!!, 1e-9)
        assertFalse(spots.containsKey("AMD"))
        assertFalse(spots.containsKey("SPY"))
        assertFalse(spots.containsKey("QQQ"))
    }

    @Test
    fun `extractDividendYieldByUnderlying gives priority to explicit yields and filters invalid values`() {
        val positions = listOf(
            equityPos(symbol = "IWM", markPrice = 224.0, divYield = 0.0118),
            equityPos(symbol = "AAPL", markPrice = 225.0, divYield = 0.0044),
            equityPos(symbol = "BAD1", markPrice = 10.0, divYield = -0.02),
            equityPos(symbol = "BAD2", markPrice = 10.0, divYield = Double.NaN)
        )
        val yields = engine.extractDividendYieldByUnderlying(
            positions = positions,
            explicitDivYields = mapOf("iwm" to 0.0150, "BAD3" to Double.POSITIVE_INFINITY)
        )

        assertEquals(0.0150, yields["IWM"]!!, 1e-9)
        assertEquals(0.0044, yields["AAPL"]!!, 1e-9)
        assertFalse(yields.containsKey("BAD1"))
        assertFalse(yields.containsKey("BAD2"))
        assertFalse(yields.containsKey("BAD3"))
    }

    @Test
    fun `isConcentrationEligible excludes CASH and INDEX groups while keeping equity and mixed groups`() {
        val cashPos = Position(
            symbol = "SWVXX",
            underlyingSymbol = "SWVXX",
            category = AssetCategory.CASH,
            quantity = BigDecimal("10000"),
            averageCost = BigDecimal("1.00"),
            markPrice = BigDecimal("1.00"),
            marketValue = BigDecimal("10000.00"),
            unrealizedPnl = BigDecimal.ZERO,
            unrealizedPnlPercent = 0.0
        )
        val indexPos = Position(
            symbol = "\$SPX.X",
            underlyingSymbol = "\$SPX.X",
            category = AssetCategory.INDEX,
            quantity = BigDecimal("2"),
            averageCost = BigDecimal("5800.00"),
            markPrice = BigDecimal("5800.00"),
            marketValue = BigDecimal("11600.00"),
            unrealizedPnl = BigDecimal.ZERO,
            unrealizedPnlPercent = 0.0
        )
        val equityPos = equityPos(symbol = "NVDA", markPrice = 140.0)

        assertFalse(engine.isConcentrationEligible(group("SWVXX", 1.0, listOf(cashPos))))
        assertFalse(engine.isConcentrationEligible(group("\$SPX.X", 5800.0, listOf(indexPos))))
        assertFalse(engine.isConcentrationEligible(group("MIX_CI", 1.0, listOf(cashPos, indexPos))))
        assertTrue(engine.isConcentrationEligible(group("NVDA", 140.0, listOf(equityPos))))
        assertTrue(engine.isConcentrationEligible(group("MIX_CE", 140.0, listOf(cashPos, equityPos))))
        assertTrue(engine.isConcentrationEligible(group("EMPTY", 100.0, emptyList())))
    }

    @Test
    fun `isLeapsDeltaDrift enforces 120 DTE boundary, long call guard, and 0_65 delta cutoff`() {
        // 119 DTE < MIN_LEAPS_DTE (120) -> false
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  270319C00165000", "NVDA", dte = 119, delta = 0.50, isCall = true, qty = 1.0)
            )
        )
        // 120 DTE with delta 0.50 < 0.65 -> true
        assertTrue(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  270320C00165000", "NVDA", dte = 120, delta = 0.50, isCall = true, qty = 1.0)
            )
        )
        // 120 DTE with delta 0.6499 < 0.65 -> true
        assertTrue(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  270320C00165000", "NVDA", dte = 120, delta = 0.6499, isCall = true, qty = 1.0)
            )
        )
        // 120 DTE with delta 0.65 >= 0.65 -> false
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  270320C00165000", "NVDA", dte = 120, delta = 0.65, isCall = true, qty = 1.0)
            )
        )
        // Long put (isCall = false) -> false
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  280121P00165000", "NVDA", dte = 360, delta = -0.45, isCall = false, qty = 1.0)
            )
        )
        // Short call (qty < 0) -> false
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  280121C00165000", "NVDA", dte = 360, delta = 0.30, isCall = true, qty = -1.0)
            )
        )
        // Null or NaN delta -> false
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  280121C00165000", "NVDA", dte = 360, delta = null, isCall = true, qty = 1.0)
            )
        )
        assertFalse(
            engine.isLeapsDeltaDrift(
                optionPos("NVDA  280121C00165000", "NVDA", dte = 360, delta = Double.NaN, isCall = true, qty = 1.0)
            )
        )
        // Non-option -> false
        assertFalse(engine.isLeapsDeltaDrift(equityPos("NVDA", markPrice = 140.0)))
    }

    @Test
    fun `validatePortfolioPmcc and validateCandidateRoll enforce canonical MIN_LEAPS_DTE 120`() {
        val leaps119 = optionPos(
            symbol = "IWM   270319C00190000",
            underlying = "IWM",
            dte = 119,
            delta = 0.80,
            isCall = true,
            qty = 1.0,
            strike = 190.0,
            avgCost = 36.0,
            markPrice = 37.0,
            underlyingSpot = 224.0
        )
        val short30 = optionPos(
            symbol = "IWM   261218C00235000",
            underlying = "IWM",
            dte = 30,
            delta = -0.25,
            isCall = true,
            qty = -1.0,
            strike = 235.0,
            avgCost = 2.50,
            markPrice = 1.80,
            underlyingSpot = 224.0
        )

        val report119 = engine.validatePortfolioPmcc(listOf(leaps119, short30))
        assertTrue(
            report119.findings.any { it.code == ValidatePmccStructureUseCase.CODE_LEAPS_DTE_LOW },
            "119 DTE long call must trigger CODE_LEAPS_DTE_LOW under canonical MIN_LEAPS_DTE=120"
        )

        val report120 = engine.validatePortfolioPmcc(listOf(leaps119.copy(daysToExpiration = 120), short30))
        assertFalse(
            report120.findings.any { it.code == ValidatePmccStructureUseCase.CODE_LEAPS_DTE_LOW },
            "120 DTE long call must pass MIN_LEAPS_DTE=120 without CODE_LEAPS_DTE_LOW"
        )

        val existingPair = report120.pairs.single()
        val rolledShort = PmccOptionLeg(
            symbol = "IWM   270115C00240000",
            underlying = "IWM",
            strike = 240.0,
            dte = 45,
            quantity = -1.0,
            avgCost = 2.10,
            mark = 2.10,
            delta = -0.22,
            isCall = true
        )
        val rollReport = engine.validateCandidateRoll(
            existingPair = existingPair,
            newShortLeg = rolledShort,
            netRollCredit = 0.80,
            spotByUnderlying = mapOf("IWM" to 224.0)
        )
        assertEquals(1, rollReport.pairs.size)
        assertEquals(existingPair.netDebitBasis - 0.80, rollReport.pairs.single().netDebitBasis, 1e-6)
        assertEquals(PmccBasisMode.OPEN_LEG_COST, rollReport.pairs.single().basisMode)
    }

    private fun equityPos(
        symbol: String,
        markPrice: Double,
        underlyingSpot: Double? = markPrice,
        divYield: Double? = null
    ) = Position(
        symbol = symbol,
        underlyingSymbol = symbol,
        category = AssetCategory.EQUITY,
        quantity = BigDecimal("10"),
        averageCost = BigDecimal.valueOf(markPrice),
        markPrice = BigDecimal.valueOf(markPrice),
        marketValue = BigDecimal.valueOf(markPrice * 10.0),
        unrealizedPnl = BigDecimal.ZERO,
        unrealizedPnlPercent = 0.0,
        underlyingSpot = underlyingSpot,
        divYield = divYield
    )

    private fun optionPos(
        symbol: String,
        underlying: String,
        dte: Int = 180,
        delta: Double? = 0.75,
        isCall: Boolean = true,
        qty: Double = 1.0,
        strike: Double = 150.0,
        avgCost: Double = 20.0,
        markPrice: Double = 20.0,
        underlyingSpot: Double? = null
    ) = Position(
        symbol = symbol,
        underlyingSymbol = underlying,
        category = AssetCategory.OPTION,
        quantity = BigDecimal.valueOf(qty),
        averageCost = BigDecimal.valueOf(avgCost),
        markPrice = BigDecimal.valueOf(markPrice),
        marketValue = BigDecimal.valueOf(qty * markPrice * 100.0),
        unrealizedPnl = BigDecimal.ZERO,
        unrealizedPnlPercent = 0.0,
        delta = delta,
        isCall = isCall,
        strike = strike,
        daysToExpiration = dte,
        underlyingSpot = underlyingSpot
    )

    private fun group(
        underlying: String,
        underlyingSpot: Double,
        legs: List<Position> = emptyList()
    ) = UnderlyingPositionGroup(
        underlyingSymbol = underlying,
        underlyingSpot = underlyingSpot,
        betaToSpy = 1.0,
        totalMarketValue = BigDecimal("10000.00"),
        weightPercent = 10.0,
        combinedOpenPnl = BigDecimal.ZERO,
        combinedDayPnl = BigDecimal.ZERO,
        groupNetDelta = 0.0,
        groupNetTheta = 0.0,
        legs = legs
    )
}
