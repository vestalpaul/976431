package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.AccountSummary
import com.schwabquant.app.domain.model.AggregatedGreeks
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.RiskRuleCode
import com.schwabquant.app.domain.model.RiskSeverity
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.UnderlyingPositionGroup
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate
import java.time.ZoneId

class EvaluatePreTradeRisksUseCaseTest {

    private val useCase = EvaluatePreTradeRisksUseCase()
    private val nyZone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 11, 19)

    @Test
    fun `flags PMCC upside loss risk and PMCP weak structure and inverted diagonals without hard block`() {
        // 1. PMCC Debit >= Width (width = 230 - 190 = 40, debit = 42.00 >= 40)
        val badPmcc = OrderDraft(
            strategyCategory = OrderStrategyCategory.DIAGONAL,
            underlyingSymbol = "IWM",
            orderType = OrderType.NET_DEBIT,
            limitPrice = BigDecimal("42.00"),
            legs = listOf(
                OrderLeg("IWM   280121C00190000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, strike = 190.0, isCall = true),
                OrderLeg("IWM   261218C00230000", AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1, strike = 230.0, isCall = true)
            )
        )
        val pmccRes = useCase.evaluate(badPmcc, null, emptyList(), today = today)
        assertFalse(pmccRes.isBlocked)
        assertTrue(pmccRes.warnings.any { it.code == RiskRuleCode.PMCC_UPSIDE_LOSS_RISK })

        // 2. PMCP Weak Structure (width = 260 - 220 = 40, 85% = 34.0, debit = 36.50 > 34)
        val weakPmcp = OrderDraft(
            strategyCategory = OrderStrategyCategory.DIAGONAL,
            underlyingSymbol = "IWM",
            orderType = OrderType.NET_DEBIT,
            limitPrice = BigDecimal("36.50"),
            legs = listOf(
                OrderLeg("IWM   270618P00260000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, strike = 260.0, isCall = false),
                OrderLeg("IWM   261218P00220000", AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1, strike = 220.0, isCall = false)
            )
        )
        val pmcpRes = useCase.evaluate(weakPmcp, null, emptyList(), today = today)
        assertFalse(pmcpRes.isBlocked)
        assertTrue(pmcpRes.warnings.any { it.code == RiskRuleCode.PMCP_WEAK_STRUCTURE })

        // 3. Inverted Call Diagonal (Short 210 < Long 220)
        val inverted = badPmcc.copy(
            legs = listOf(
                OrderLeg("IWM   280121C00220000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, strike = 220.0, isCall = true),
                OrderLeg("IWM   261218C00210000", AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1, strike = 210.0, isCall = true)
            )
        )
        val invRes = useCase.evaluate(inverted, null, emptyList(), today = today)
        assertFalse(invRes.isBlocked)
        assertTrue(invRes.warnings.any { it.code == RiskRuleCode.INVERTED_DIAGONAL })
    }

    @Test
    fun `flags margin borrow, ticker and sector concentration, and low cash reserve`() {
        // Portfolio NetLiq = 10,000; Cash = 2,500; NVDA Tech = 2,200; MSFT Tech = 1,800 (Sector Tech = 4,000 = 40%)
        val snapshot = sampleSnapshot(
            netLiq = 10_000.0,
            settledCash = 2_500.0,
            groups = listOf(
                group("NVDA", 2_200.0),
                group("MSFT", 1_800.0)
            )
        )

        // Buying $2,800 of NVDA pushes:
        // - Cash from 2,500 to -300 -> MARGIN_BORROW_WARNING & LOW_CASH_RESERVE (< 12%)
        // - NVDA to 5,000 (50% > 25%) & Tech sector to 6,800 (68% > 40%) -> CONCENTRATION_BREACH
        val bigBuy = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("140.00"),
            legs = listOf(
                OrderLeg("NVDA", AssetCategory.EQUITY, OrderSide.BUY, 20, estimatedUnitPrice = BigDecimal("140.00"))
            ),
            estimatedBpr = 2_800.0
        )

        val res = useCase.evaluate(bigBuy, snapshot, emptyList(), today = today)
        assertFalse(res.isBlocked)
        val codes = res.warnings.map { it.code }.toSet()
        assertTrue(RiskRuleCode.MARGIN_BORROW_WARNING in codes)
        assertTrue(RiskRuleCode.CONCENTRATION_BREACH in codes)
        assertTrue(RiskRuleCode.LOW_CASH_RESERVE in codes)

        // Now verify Sector-only breach even if single ticker AAPL stays <= 25% (1,500 / 10,000 = 15% <= 25%, Tech = 5,500 = 55% > 40%)
        val sectorBuy = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "AAPL",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("225.00"),
            legs = listOf(OrderLeg("AAPL", AssetCategory.EQUITY, OrderSide.BUY, 5)),
            estimatedBpr = 1_125.0
        )
        val sectorRes = useCase.evaluate(sectorBuy, snapshot, emptyList(), today = today)
        assertTrue(sectorRes.warnings.any {
            it.code == RiskRuleCode.CONCENTRATION_BREACH && it.metricDetail.contains("Technology")
        })
    }

    @Test
    fun `flags bidirectional wash sale hazard and excludes puts as stock replacement`() {
        val lossTime = today.minusDays(5).atStartOfDay(nyZone).toInstant().toEpochMilli()
        val buyCallTime = today.minusDays(8).atStartOfDay(nyZone).toInstant().toEpochMilli()

        val lossHistory = listOf(
            WashSaleLot(1L, "NVDA", "NVDA", "EQUITY", "SELL", 10, 130.0, -400.0, lossTime, "MANUAL")
        )

        // Direction B: Opening Call BUY_TO_OPEN within 30d of equity loss -> WASH_SALE_WARNING
        val openCall = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("12.00"),
            legs = listOf(OrderLeg("NVDA  270115C00150000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, isCall = true))
        )
        assertTrue(
            useCase.evaluate(openCall, null, lossHistory, today = today).warnings.any {
                it.code == RiskRuleCode.WASH_SALE_WARNING
            }
        )

        // Opening Put BUY_TO_OPEN must NOT trigger wash sale on stock loss
        val openPut = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("10.00"),
            legs = listOf(OrderLeg("NVDA  270115P00120000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, isCall = false))
        )
        assertFalse(
            useCase.evaluate(openPut, null, lossHistory, today = today).warnings.any {
                it.code == RiskRuleCode.WASH_SALE_WARNING
            }
        )

        // Direction A: Closing NVDA stock at a loss ($125 < $140 avg cost) after Call acquisition 8d ago
        val snapWithLong = sampleSnapshot(
            netLiq = 50_000.0,
            settledCash = 20_000.0,
            groups = emptyList(),
            positions = listOf(
                Position(
                    symbol = "NVDA",
                    underlyingSymbol = "NVDA",
                    category = AssetCategory.EQUITY,
                    quantity = BigDecimal("10"),
                    averageCost = BigDecimal("140.00"),
                    markPrice = BigDecimal("125.00"),
                    marketValue = BigDecimal("1250.00"),
                    unrealizedPnl = BigDecimal("-150.00"),
                    unrealizedPnlPercent = -10.7
                )
            )
        )
        val sellAtLoss = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("125.00"),
            legs = listOf(OrderLeg("NVDA", AssetCategory.EQUITY, OrderSide.SELL, 10, estimatedUnitPrice = BigDecimal("125.00")))
        )
        val replacementHistory = listOf(
            WashSaleLot(2L, "NVDA", "NVDA  280121C00165000", "OPTION", "BUY_TO_OPEN", 1, 45.0, null, buyCallTime, "DEMO")
        )
        assertTrue(
            useCase.evaluate(sellAtLoss, snapWithLong, replacementHistory, today = today).warnings.any {
                it.code == RiskRuleCode.WASH_SALE_WARNING
            }
        )
    }

    @Test
    fun `flags earnings before short expiration and imminent ex div critical hazard`() {
        val earningsDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.VERTICAL,
            underlyingSymbol = "AAPL",
            orderType = OrderType.NET_CREDIT,
            limitPrice = BigDecimal("1.50"),
            knownEarningsDateIso = today.plusDays(10).toString(),
            legs = listOf(
                OrderLeg("AAPL  261218P00220000", AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1, expirationIsoDate = today.plusDays(29).toString()),
                OrderLeg("AAPL  261218P00215000", AssetCategory.OPTION, OrderSide.BUY_TO_OPEN, 1, expirationIsoDate = today.plusDays(29).toString())
            )
        )
        val earnRes = useCase.evaluate(earningsDraft, null, emptyList(), today = today)
        assertTrue(earnRes.warnings.any { it.code == RiskRuleCode.EARNINGS_OR_EXDIV_HAZARD })

        val exDivAlerts = listOf(
            ExDivRadarAlert(
                optionSymbol = "IWM   261218C00220000",
                underlyingSymbol = "IWM",
                strike = 220.0,
                underlyingSpot = 225.0,
                optionMark = 5.20,
                extrinsicValue = 0.20,
                dividendAmount = 0.65,
                exDivDate = today.plusDays(1),
                daysUntilExDiv = 1L,
                shortContracts = 1,
                riskLevel = ExDivRiskLevel.CRITICAL,
                rationale = "Ex-div tomorrow with thin extrinsic"
            )
        )
        val iwmDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "IWM",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("2.10"),
            legs = listOf(OrderLeg("IWM   261218C00230000", AssetCategory.OPTION, OrderSide.SELL_TO_OPEN, 1))
        )
        val exDivRes = useCase.evaluate(iwmDraft, null, emptyList(), exDivAlerts = exDivAlerts, today = today)
        assertTrue(exDivRes.warnings.any { it.code == RiskRuleCode.EARNINGS_OR_EXDIV_HAZARD })
    }

    @Test
    fun `M-4 missing portfolio snapshot emits PORTFOLIO_TELEMETRY_UNAVAILABLE only when required`() {
        val draft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "QQQ",
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("480.00"),
            legs = listOf(OrderLeg("QQQ", AssetCategory.EQUITY, OrderSide.BUY, 2))
        )

        val liveWithoutTelemetry = useCase.evaluate(
            draft = draft,
            snapshot = null,
            washSaleHistory = emptyList(),
            today = today,
            requirePortfolioTelemetry = true
        )
        assertFalse(liveWithoutTelemetry.isBlocked)
        assertTrue(liveWithoutTelemetry.requiresSoftGateDialog)
        assertTrue(liveWithoutTelemetry.warnings.any { it.code == RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE })

        val shadowWithoutTelemetry = useCase.evaluate(
            draft = draft,
            snapshot = null,
            washSaleHistory = emptyList(),
            today = today,
            requirePortfolioTelemetry = false
        )
        assertFalse(shadowWithoutTelemetry.warnings.any { it.code == RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE })

        val liveWithTelemetry = useCase.evaluate(
            draft = draft,
            snapshot = sampleSnapshot(netLiq = 50_000.0, settledCash = 25_000.0, groups = emptyList()),
            washSaleHistory = emptyList(),
            today = today,
            requirePortfolioTelemetry = true
        )
        assertFalse(liveWithTelemetry.warnings.any { it.code == RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE })
    }

    @Test
    fun `MEDIUM-7 normalizes slash and dot symbols across concentration groups and sector map`() {
        val brkSlashDraft = com.schwabquant.app.domain.model.OrderDraft(
            strategyCategory = com.schwabquant.app.domain.model.OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "BRK/B",
            orderType = com.schwabquant.app.domain.model.OrderType.LIMIT,
            session = com.schwabquant.app.domain.model.TradingSession.NORMAL,
            duration = com.schwabquant.app.domain.model.OrderDuration.DAY,
            limitPrice = java.math.BigDecimal("420.00"),
            legs = listOf(
                com.schwabquant.app.domain.model.OrderLeg(
                    symbol = "brk/b",
                    category = com.schwabquant.app.domain.model.AssetCategory.EQUITY,
                    side = com.schwabquant.app.domain.model.OrderSide.BUY,
                    quantity = 10,
                    underlyingSymbol = "BRK/B",
                    estimatedUnitPrice = java.math.BigDecimal("420.00")
                )
            ),
            estimatedBpr = 4_200.0
        )

        // Existing BRK.B group ($10k) + new BRK/B order ($4.2k) on $50k NetLiq = 28.4% > 25% concentration threshold
        val assessment = useCase.evaluate(
            draft = brkSlashDraft,
            snapshot = sampleSnapshot(
                netLiq = 50_000.0,
                settledCash = 25_000.0,
                groups = listOf(group("BRK.B", 10_000.0))
            ),
            washSaleHistory = emptyList(),
            today = today,
            requirePortfolioTelemetry = false
        )
        assertTrue(assessment.warnings.any { it.code == RiskRuleCode.CONCENTRATION_BREACH })
        org.junit.jupiter.api.Assertions.assertEquals("Financials", com.schwabquant.app.domain.model.TickerSectorMap.sectorFor("BRK/B"))
        org.junit.jupiter.api.Assertions.assertEquals("Financials", com.schwabquant.app.domain.model.TickerSectorMap.sectorFor("brk.b"))
    }

    @Test
    fun `LOW-2 excludes CASH and INDEX groups from pre-trade sector concentration checks`() {
        val cashPos = Position(
            symbol = "SWVXX",
            underlyingSymbol = "SWVXX",
            category = AssetCategory.CASH,
            quantity = BigDecimal("50000"),
            averageCost = BigDecimal("1.00"),
            markPrice = BigDecimal("1.00"),
            marketValue = BigDecimal("50000.00"),
            unrealizedPnl = BigDecimal.ZERO,
            unrealizedPnlPercent = 0.0
        )
        val indexPos = Position(
            symbol = "\$SPX.X",
            underlyingSymbol = "\$SPX.X",
            category = AssetCategory.INDEX,
            quantity = BigDecimal("5"),
            averageCost = BigDecimal("5800.00"),
            markPrice = BigDecimal("5800.00"),
            marketValue = BigDecimal("29000.00"),
            unrealizedPnl = BigDecimal.ZERO,
            unrealizedPnlPercent = 0.0
        )
        val snapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 20_000.0,
            groups = listOf(
                UnderlyingPositionGroup("SWVXX", 1.0, 0.0, BigDecimal("50000.00"), 50.0, BigDecimal.ZERO, BigDecimal.ZERO, 0.0, 0.0, listOf(cashPos)),
                UnderlyingPositionGroup("\$SPX.X", 5800.0, 0.0, BigDecimal("29000.00"), 29.0, BigDecimal.ZERO, BigDecimal.ZERO, 0.0, 0.0, listOf(indexPos))
            ),
            positions = listOf(cashPos, indexPos)
        )
        val smallUnmappedBuy = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "ACME",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("50.00"),
            legs = listOf(OrderLeg("ACME", AssetCategory.EQUITY, OrderSide.BUY, 10)),
            estimatedBpr = 500.0
        )

        val assessment = useCase.evaluate(smallUnmappedBuy, snapshot, emptyList(), today = today)
        assertFalse(
            assessment.warnings.any { it.code == RiskRuleCode.CONCENTRATION_BREACH },
            "CASH and INDEX positions must not inflate Other-sector concentration warnings"
        )
    }

    @Test
    fun `V1-9-1 HIGH-2 zero or negative limitPrice falls back to positive estimatedMid for outlay and cash checks`() {
        val zeroLimitMarketDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "AAPL",
            orderType = OrderType.MARKET,
            limitPrice = BigDecimal.ZERO,
            legs = listOf(
                OrderLeg(
                    symbol = "AAPL",
                    category = AssetCategory.EQUITY,
                    side = OrderSide.BUY,
                    quantity = 100,
                    estimatedUnitPrice = BigDecimal("-5.00")
                )
            ),
            estimatedMid = 200.0
        )
        val snapshot = sampleSnapshot(
            netLiq = 40_000.0,
            settledCash = 10_000.0,
            groups = emptyList()
        )

        val assessment = useCase.evaluate(zeroLimitMarketDraft, snapshot, emptyList(), today = today)
        val codes = assessment.warnings.map { it.code }.toSet()
        assertTrue(RiskRuleCode.MARGIN_BORROW_WARNING in codes)
        assertTrue(RiskRuleCode.CONCENTRATION_BREACH in codes)
        assertTrue(RiskRuleCode.LOW_CASH_RESERVE in codes)
    }

    @Test
    fun `LOW-1 staging a new 2-leg PMCC on an underlying holding an active PMCC pair emits zero UNCOVERED_SHORT_CALL warnings`() {
        val heldLeaps = Position(
            symbol = "AAPL  271224C00190000",
            underlyingSymbol = "AAPL",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("1"),
            averageCost = BigDecimal("42.00"),
            markPrice = BigDecimal("44.00"),
            marketValue = BigDecimal("4400.00"),
            unrealizedPnl = BigDecimal("200.00"),
            unrealizedPnlPercent = 4.76,
            delta = 0.82,
            isCall = true,
            strike = 190.0,
            expirationDate = today.plusDays(400).toString(),
            daysToExpiration = 400
        )
        val heldShort = Position(
            symbol = "AAPL  261218C00235000",
            underlyingSymbol = "AAPL",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("-1"),
            averageCost = BigDecimal("4.00"),
            markPrice = BigDecimal("3.50"),
            marketValue = BigDecimal("-350.00"),
            unrealizedPnl = BigDecimal("50.00"),
            unrealizedPnlPercent = 12.5,
            delta = -0.28,
            isCall = true,
            strike = 235.0,
            expirationDate = today.plusDays(30).toString(),
            daysToExpiration = 30
        )
        val snapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(heldLeaps, heldShort)
        )

        val secondPmccDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.DIAGONAL,
            underlyingSymbol = "AAPL",
            orderType = OrderType.NET_DEBIT,
            limitPrice = BigDecimal("35.00"),
            legs = listOf(
                OrderLeg(
                    symbol = "AAPL  271224C00195000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL",
                    estimatedUnitPrice = BigDecimal("38.00"),
                    strike = 195.0,
                    expirationIsoDate = today.plusDays(400).toString(),
                    dte = 400,
                    isCall = true,
                    delta = 0.80
                ),
                OrderLeg(
                    symbol = "AAPL  261224C00240000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL",
                    estimatedUnitPrice = BigDecimal("3.00"),
                    strike = 240.0,
                    expirationIsoDate = today.plusDays(35).toString(),
                    dte = 35,
                    isCall = true,
                    delta = 0.30
                )
            )
        )

        val assessment = useCase.evaluate(secondPmccDraft, snapshot, emptyList(), today = today)
        assertFalse(
            assessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK ||
                    it.plainEnglishImpact.contains("UNCOVERED_SHORT_CALL", ignoreCase = true)
            },
            "Scaling into a second 2-leg PMCC must not emit false UNCOVERED_SHORT_CALL or PMCC_ROLL_STRUCTURE_RISK warnings: ${assessment.warnings}"
        )
    }

    @Test
    fun `LOW-1 staging a Bear Call Vertical on an underlying holding an active PMCC or unhedged LEAPS emits zero false PMCC warnings`() {
        val bearCallVerticalDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.VERTICAL,
            underlyingSymbol = "AAPL",
            orderType = OrderType.NET_CREDIT,
            limitPrice = BigDecimal("1.00"),
            legs = listOf(
                OrderLeg(
                    symbol = "AAPL  261218C00240000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL",
                    estimatedUnitPrice = BigDecimal("2.50"),
                    strike = 240.0,
                    expirationIsoDate = today.plusDays(30).toString(),
                    dte = 30,
                    isCall = true,
                    delta = 0.30
                ),
                OrderLeg(
                    symbol = "AAPL  261218C00245000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL",
                    estimatedUnitPrice = BigDecimal("1.50"),
                    strike = 245.0,
                    expirationIsoDate = today.plusDays(30).toString(),
                    dte = 30,
                    isCall = true,
                    delta = 0.20
                )
            )
        )

        val heldLeaps = Position(
            symbol = "AAPL  271224C00190000",
            underlyingSymbol = "AAPL",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("1"),
            averageCost = BigDecimal("55.00"),
            markPrice = BigDecimal("56.00"),
            marketValue = BigDecimal("5600.00"),
            unrealizedPnl = BigDecimal("100.00"),
            unrealizedPnlPercent = 1.8,
            delta = 0.85,
            isCall = true,
            strike = 190.0,
            expirationDate = today.plusDays(400).toString(),
            daysToExpiration = 400
        )
        val heldShort = Position(
            symbol = "AAPL  261218C00235000",
            underlyingSymbol = "AAPL",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("-1"),
            averageCost = BigDecimal("4.00"),
            markPrice = BigDecimal("3.50"),
            marketValue = BigDecimal("-350.00"),
            unrealizedPnl = BigDecimal("50.00"),
            unrealizedPnlPercent = 12.5,
            delta = -0.28,
            isCall = true,
            strike = 235.0,
            expirationDate = today.plusDays(30).toString(),
            daysToExpiration = 30
        )

        // Case 1: Holding an active PMCC pair
        val activePairSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(heldLeaps, heldShort)
        )
        val activePairAssessment = useCase.evaluate(bearCallVerticalDraft, activePairSnapshot, emptyList(), today = today)
        assertFalse(
            activePairAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK ||
                    it.plainEnglishImpact.contains("UNCOVERED_SHORT_CALL", ignoreCase = true)
            },
            "Bear Call Vertical alongside active PMCC pair must not trigger PMCC_ROLL_STRUCTURE_RISK: ${activePairAssessment.warnings}"
        )

        // Case 2: Holding an unhedged LEAPS (with $55 cost that would fail width-to-debit if mis-paired against 240C)
        val unhedgedLeapsSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(heldLeaps)
        )
        val unhedgedLeapsAssessment = useCase.evaluate(bearCallVerticalDraft, unhedgedLeapsSnapshot, emptyList(), today = today)
        assertFalse(
            unhedgedLeapsAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK ||
                    it.plainEnglishImpact.contains("UNCOVERED_SHORT_CALL", ignoreCase = true)
            },
            "Bear Call Vertical alongside unhedged LEAPS must not mis-pair or trigger PMCC_ROLL_STRUCTURE_RISK: ${unhedgedLeapsAssessment.warnings}"
        )
    }

    @Test
    fun `HIGH-1 blocks phantom buffer on negative prior closed roll P&L and clears on positive prior roll credits`() {
        val occ = com.schwabquant.app.core.quant.OccSymbolFormatter()
        val testToday = LocalDate.of(2026, 4, 15)
        val leapsSym = occ.format("XYZ", testToday.plusDays(400), true, BigDecimal("100"))
        val oldShortSym = occ.format("XYZ", testToday.plusDays(7), true, BigDecimal("125"))
        val rollTo130Sym = occ.format("XYZ", testToday.plusDays(35), true, BigDecimal("130"))
        val rollTo125Sym = occ.format("XYZ", testToday.plusDays(35), true, BigDecimal("125"))

        val leapsPos = Position(
            symbol = leapsSym,
            underlyingSymbol = "XYZ",
            category = AssetCategory.OPTION,
            quantity = BigDecimal.ONE,
            averageCost = BigDecimal("30.00"),
            markPrice = BigDecimal("32.00"),
            marketValue = BigDecimal("3200.00"),
            unrealizedPnl = BigDecimal("200.00"),
            unrealizedPnlPercent = 6.67,
            delta = 0.85,
            isCall = true,
            strike = 100.0,
            expirationDate = testToday.plusDays(400).toString(),
            daysToExpiration = 400
        )
        val oldShortPos = Position(
            symbol = oldShortSym,
            underlyingSymbol = "XYZ",
            category = AssetCategory.OPTION,
            quantity = BigDecimal("-1"),
            averageCost = BigDecimal("3.00"),
            markPrice = BigDecimal("1.50"),
            marketValue = BigDecimal("-150.00"),
            unrealizedPnl = BigDecimal("150.00"),
            unrealizedPnlPercent = 50.0,
            delta = -0.35,
            isCall = true,
            strike = 125.0,
            expirationDate = testToday.plusDays(7).toString(),
            daysToExpiration = 7
        )

        val rollTo130Draft = OrderDraft(
            strategyCategory = OrderStrategyCategory.DIAGONAL,
            underlyingSymbol = "XYZ",
            orderType = OrderType.NET_CREDIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("0.50"),
            legs = listOf(
                OrderLeg(
                    symbol = oldShortSym,
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_CLOSE,
                    quantity = 1,
                    underlyingSymbol = "XYZ",
                    estimatedUnitPrice = BigDecimal("1.50"),
                    strike = 125.0,
                    dte = 7,
                    isCall = true,
                    expirationIsoDate = testToday.plusDays(7).toString()
                ),
                OrderLeg(
                    symbol = rollTo130Sym,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "XYZ",
                    estimatedUnitPrice = BigDecimal("2.00"),
                    strike = 130.0,
                    dte = 35,
                    isCall = true,
                    expirationIsoDate = testToday.plusDays(35).toString(),
                    delta = 0.28
                )
            ),
            estimatedMid = 0.50
        )

        // Scenario 1: Negative prior closed roll P&L (-$5.00/sh) -> LEDGER_ADJUSTED basis = 30 - 3 - (-5) = $32.00.
        // Rolling for $0.50 credit leaves $31.50 basis > $30.00 width -> MUST emit WIDTH_TO_DEBIT_BREACH.
        val negativeLedgerCredits = mapOf(leapsSym to -5.00)
        val negativeLedgerReport = ValidatePmccStructureUseCase().validatePortfolio(
            positions = listOf(leapsPos, oldShortPos),
            rollCreditsByLongSymbol = negativeLedgerCredits
        )
        val negSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(leapsPos, oldShortPos),
            pmccReport = negativeLedgerReport,
            closedRollCreditsByLongSymbol = negativeLedgerCredits
        )
        val negAssessment = useCase.evaluate(rollTo130Draft, negSnapshot, emptyList(), today = testToday)
        assertTrue(
            negAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK &&
                    it.plainEnglishImpact.contains("UNWIND_BASIS_BREACH")
            },
            "Negative closed roll P&L must block phantom buffer and emit UNWIND_BASIS_BREACH: ${negAssessment.warnings}"
        )

        // Also verify when snapshot.pmccReport is null, closedRollCreditsByLongSymbol alone still propagates!
        val negSnapshotNoCachedReport = negSnapshot.copy(pmccReport = null)
        val negFallbackAssessment = useCase.evaluate(rollTo130Draft, negSnapshotNoCachedReport, emptyList(), today = testToday)
        assertTrue(
            negFallbackAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK &&
                    it.plainEnglishImpact.contains("UNWIND_BASIS_BREACH")
            },
            "Even with null pmccReport, closedRollCreditsByLongSymbol must preserve LEDGER_ADJUSTED basis"
        )

        // Scenario 2: Positive prior closed roll credits (+$6.00/sh) -> LEDGER_ADJUSTED basis = 30 - 3 - 6 = $21.00.
        // Rolling out to 125C ($25.00 width) for $0.50 credit yields $20.50 basis (well under $25.00 width; buffer +$4.50) -> clears UNWIND_BASIS_BREACH.
        val positiveLedgerCredits = mapOf(leapsSym to 6.00)
        val positiveReport = ValidatePmccStructureUseCase().validatePortfolio(
            positions = listOf(leapsPos, oldShortPos),
            rollCreditsByLongSymbol = positiveLedgerCredits
        )
        val rollTo125Draft = rollTo130Draft.copy(
            legs = listOf(
                rollTo130Draft.legs[0],
                rollTo130Draft.legs[1].copy(symbol = rollTo125Sym, strike = 125.0)
            )
        )
        val posSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(leapsPos, oldShortPos),
            pmccReport = positiveReport,
            closedRollCreditsByLongSymbol = positiveLedgerCredits
        )
        val posAssessment = useCase.evaluate(rollTo125Draft, posSnapshot, emptyList(), today = testToday)
        assertFalse(
            posAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK &&
                    (it.plainEnglishImpact.contains("UNWIND_BASIS_BREACH") ||
                        it.plainEnglishImpact.contains("WIDTH_TO_DEBIT_BREACH"))
            },
            "Positive closed roll credits (+$6.00/sh) must prevent false UNWIND_BASIS_BREACH: ${posAssessment.warnings}"
        )

        // Scenario 3: Unhedged LEAPS with +$6.00/sh prior closed roll credits; staging 125C ($25 width) short @ $3.00:
        // Unadjusted basis = 30 - 3 = $27.00 > $25 width (would breach), LEDGER_ADJUSTED = 27 - 6 = $21.00 < $25 (buffer +$4.00 -> clears!).
        val unhedgedShortWriteDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "XYZ",
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("3.00"),
            legs = listOf(
                OrderLeg(
                    symbol = rollTo125Sym,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "XYZ",
                    estimatedUnitPrice = BigDecimal("3.00"),
                    strike = 125.0,
                    dte = 35,
                    isCall = true,
                    expirationIsoDate = testToday.plusDays(35).toString(),
                    delta = 0.28
                )
            ),
            estimatedMid = 3.00
        )
        val unhedgedReport = ValidatePmccStructureUseCase().validatePortfolio(
            positions = listOf(leapsPos),
            rollCreditsByLongSymbol = positiveLedgerCredits
        )
        val unhedgedSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(leapsPos),
            pmccReport = unhedgedReport,
            closedRollCreditsByLongSymbol = positiveLedgerCredits
        )
        val unhedgedAssessment = useCase.evaluate(unhedgedShortWriteDraft, unhedgedSnapshot, emptyList(), today = testToday)
        assertFalse(
            unhedgedAssessment.warnings.any {
                it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK &&
                    (it.plainEnglishImpact.contains("UNWIND_BASIS_BREACH") ||
                        it.plainEnglishImpact.contains("WIDTH_TO_DEBIT_BREACH"))
            },
            "Unhedged LEAPS write must preserve prior closedRollCreditsByLongSymbol (+$6.00/sh): ${unhedgedAssessment.warnings}"
        )
    }

    @Test
    fun `V2-2 STC_UNWIND clears NVDA 165C plus 190C short with spot telemetry while inverted still flags PMCC_ROLL_STRUCTURE_RISK`() {
        val occ = com.schwabquant.app.core.quant.OccSymbolFormatter()
        val testToday = LocalDate.of(2026, 11, 25)
        val leapsSym = occ.format("NVDA", testToday.plusDays(422), true, BigDecimal("165"))
        val short190Sym = occ.format("NVDA", testToday.plusDays(51), true, BigDecimal("190"))
        val inverted155Sym = occ.format("NVDA", testToday.plusDays(51), true, BigDecimal("155"))

        val leapsPos = Position(
            symbol = leapsSym,
            underlyingSymbol = "NVDA",
            category = AssetCategory.OPTION,
            quantity = BigDecimal.ONE,
            averageCost = BigDecimal("37.63"),
            markPrice = BigDecimal("24.15"),
            marketValue = BigDecimal("2415.00"),
            unrealizedPnl = BigDecimal("-1348.00"),
            unrealizedPnlPercent = -35.8,
            delta = 0.78,
            isCall = true,
            strike = 165.0,
            expirationDate = testToday.plusDays(422).toString(),
            daysToExpiration = 422,
            underlyingSpot = 144.94
        )
        val snapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = listOf(
                group("NVDA", 2415.0).copy(underlyingSpot = 144.94, legs = listOf(leapsPos))
            ),
            positions = listOf(leapsPos)
        )

        val valid190Draft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "NVDA",
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("2.57"),
            legs = listOf(
                OrderLeg(
                    symbol = short190Sym,
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "NVDA",
                    estimatedUnitPrice = BigDecimal("2.57"),
                    strike = 190.0,
                    dte = 51,
                    isCall = true,
                    expirationIsoDate = testToday.plusDays(51).toString(),
                    delta = 0.20
                )
            ),
            estimatedMid = 2.57
        )
        val validAssessment = useCase.evaluate(valid190Draft, snapshot, emptyList(), today = testToday)
        assertFalse(
            validAssessment.warnings.any { it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK },
            "NVDA 165C + 190C under STC_UNWIND with spot=144.94 should clear PMCC_ROLL_STRUCTURE_RISK (INFO parity note must not trigger Soft-Gate): ${validAssessment.warnings}"
        )

        val invertedDraft = valid190Draft.copy(
            legs = listOf(
                valid190Draft.legs.single().copy(
                    symbol = inverted155Sym,
                    strike = 155.0
                )
            )
        )
        val invertedAssessment = useCase.evaluate(invertedDraft, snapshot, emptyList(), today = testToday)
        val riskWarning = invertedAssessment.warnings.firstOrNull { it.code == RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK }
        assertTrue(riskWarning != null, "Inverted 155C < 165C must still trigger PMCC_ROLL_STRUCTURE_RISK")
        org.junit.jupiter.api.Assertions.assertEquals(
            com.schwabquant.app.domain.model.RiskSeverity.CRITICAL,
            riskWarning!!.severity
        )
        assertTrue(riskWarning.plainEnglishImpact.contains("INVERTED_DIAGONAL"))
    }

    @Test
    fun `V2-1-1 HIGH-3 flags naked SELL_TO_OPEN call as CRITICAL and allows 100-share covered call`() {
        val localToday = java.time.LocalDate.of(2026, 11, 25)
        val nakedDraft = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
            underlyingSymbol = "AAPL",
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = BigDecimal("2.50"),
            legs = listOf(
                OrderLeg(
                    symbol = "AAPL  261218C00240000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL",
                    estimatedUnitPrice = BigDecimal("2.50"),
                    strike = 240.0,
                    dte = 30,
                    isCall = true,
                    expirationIsoDate = localToday.plusDays(30).toString()
                )
            ),
            estimatedMid = 2.50
        )

        val underCoveredSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 50_000.0,
            groups = emptyList(),
            positions = listOf(
                Position(
                    symbol = "AAPL",
                    underlyingSymbol = "AAPL",
                    category = AssetCategory.EQUITY,
                    quantity = BigDecimal("50"),
                    averageCost = BigDecimal("210.00"),
                    markPrice = BigDecimal("225.00"),
                    marketValue = BigDecimal("11250.00"),
                    unrealizedPnl = BigDecimal("750.00"),
                    unrealizedPnlPercent = 7.1
                )
            )
        )

        val nakedAssessment = useCase.evaluate(nakedDraft, underCoveredSnapshot, emptyList(), today = localToday)
        val nakedWarning = nakedAssessment.warnings.firstOrNull { it.code == RiskRuleCode.NAKED_SHORT_CALL }
        assertTrue(nakedWarning != null, "Expected CRITICAL NAKED_SHORT_CALL warning: ${nakedAssessment.warnings}")
        org.junit.jupiter.api.Assertions.assertEquals(
            com.schwabquant.app.domain.model.RiskSeverity.CRITICAL,
            nakedWarning!!.severity
        )

        val coveredSnapshot = underCoveredSnapshot.copy(
            positions = listOf(underCoveredSnapshot.positions.first().copy(quantity = BigDecimal("100")))
        )
        val coveredAssessment = useCase.evaluate(nakedDraft, coveredSnapshot, emptyList(), today = localToday)
        assertFalse(
            coveredAssessment.warnings.any { it.code == RiskRuleCode.NAKED_SHORT_CALL },
            "100 equity shares must cover 1 SELL_TO_OPEN call without NAKED_SHORT_CALL: ${coveredAssessment.warnings}"
        )
    }

    @Test
    fun `enforces canonical PortfolioHealthThresholds for concentration and cash reserve warning vs critical`() {
        val baseSnapshot = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = 20_000.0,
            groups = emptyList()
        )
        fun equityDraft(symbol: String, dollars: Double) = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = symbol,
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("100.00"),
            legs = listOf(OrderLeg(symbol, AssetCategory.EQUITY, OrderSide.BUY, (dollars / 100.0).toInt())),
            estimatedBpr = dollars
        )

        // Ticker concentration: 25.0% OK, 26.0% WARNING, 36.0% CRITICAL
        val ticker25 = useCase.evaluate(equityDraft("JPM", 25_000.0), baseSnapshot.copy(
            accountSummary = baseSnapshot.accountSummary.copy(settledCash = BigDecimal("50000.00"))
        ), emptyList(), today = today)
        assertFalse(ticker25.warnings.any { it.code == RiskRuleCode.CONCENTRATION_BREACH })

        val ticker26 = useCase.evaluate(equityDraft("JPM", 26_000.0), baseSnapshot.copy(
            accountSummary = baseSnapshot.accountSummary.copy(settledCash = BigDecimal("50000.00"))
        ), emptyList(), today = today)
        assertEquals(
            RiskSeverity.WARNING,
            ticker26.warnings.first { it.code == RiskRuleCode.CONCENTRATION_BREACH }.severity
        )

        val ticker36 = useCase.evaluate(equityDraft("JPM", 36_000.0), baseSnapshot.copy(
            accountSummary = baseSnapshot.accountSummary.copy(settledCash = BigDecimal("50000.00"))
        ), emptyList(), today = today)
        assertEquals(
            RiskSeverity.CRITICAL,
            ticker36.warnings.first { it.code == RiskRuleCode.CONCENTRATION_BREACH }.severity
        )

        // Cash reserve: postCash 12.0% OK, 11.9% WARNING, 4.9% CRITICAL (draft price 0/small exposure via cashOutlay)
        fun cashOnlySnapshot(cash: Double) = sampleSnapshot(
            netLiq = 100_000.0,
            settledCash = cash,
            groups = emptyList()
        )
        val cashOutlay8k = OrderDraft(
            strategyCategory = OrderStrategyCategory.SINGLE_EQUITY,
            underlyingSymbol = "XOM",
            orderType = OrderType.LIMIT,
            limitPrice = BigDecimal("100.00"),
            legs = listOf(OrderLeg("XOM", AssetCategory.EQUITY, OrderSide.BUY, 80)),
            estimatedBpr = 8_000.0
        )
        val post12 = useCase.evaluate(cashOutlay8k, cashOnlySnapshot(20_000.0), emptyList(), today = today)
        assertFalse(post12.warnings.any { it.code == RiskRuleCode.LOW_CASH_RESERVE })

        val post11_9 = useCase.evaluate(cashOutlay8k, cashOnlySnapshot(19_900.0), emptyList(), today = today)
        assertEquals(
            RiskSeverity.WARNING,
            post11_9.warnings.first { it.code == RiskRuleCode.LOW_CASH_RESERVE }.severity
        )

        val post4_9 = useCase.evaluate(cashOutlay8k, cashOnlySnapshot(12_900.0), emptyList(), today = today)
        assertEquals(
            RiskSeverity.CRITICAL,
            post4_9.warnings.first { it.code == RiskRuleCode.LOW_CASH_RESERVE }.severity
        )
    }

    private fun group(sym: String, value: Double) = UnderlyingPositionGroup(
        underlyingSymbol = sym,
        underlyingSpot = 100.0,
        betaToSpy = 1.0,
        totalMarketValue = BigDecimal.valueOf(value),
        weightPercent = (value / 10_000.0) * 100.0,
        combinedOpenPnl = BigDecimal.ZERO,
        combinedDayPnl = BigDecimal.ZERO,
        groupNetDelta = 0.0,
        groupNetTheta = 0.0,
        legs = emptyList()
    )

    private fun sampleSnapshot(
        netLiq: Double,
        settledCash: Double,
        groups: List<UnderlyingPositionGroup>,
        positions: List<Position> = emptyList(),
        pmccReport: com.schwabquant.app.domain.model.PmccValidationReport? = null,
        closedRollCreditsByLongSymbol: Map<String, Double> = emptyMap()
    ) = PortfolioSnapshot(
        dataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
        accountSummary = AccountSummary(
            accountHash = "SHADOW",
            maskedAccountNumber = "PAPER",
            executionMode = ExecutionMode.SHADOW,
            netLiquidationValue = BigDecimal.valueOf(netLiq),
            cashBalance = BigDecimal.valueOf(settledCash),
            settledCash = BigDecimal.valueOf(settledCash),
            cashBufferPercent = (settledCash / netLiq) * 100.0,
            buyingPower = BigDecimal.valueOf(settledCash),
            optionBuyingPower = BigDecimal.valueOf(settledCash),
            dayPnl = BigDecimal.ZERO,
            dayPnlPercent = 0.0,
            portfolioSpyBetaWeightedDelta = 0.0,
            updatedAtEpochMs = 1L
        ),
        positions = positions,
        groups = groups,
        aggregatedGreeks = AggregatedGreeks(),
        spySpot = 585.0,
        pmccReport = pmccReport,
        closedRollCreditsByLongSymbol = closedRollCreditsByLongSymbol
    )
}
