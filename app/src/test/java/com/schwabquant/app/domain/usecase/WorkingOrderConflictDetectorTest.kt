package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.SchwabOrderStatuses
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.model.WorkingOrder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class WorkingOrderConflictDetectorTest {

    private fun equityOrder(
        orderId: String,
        symbol: String = "GOOG",
        status: String = "WORKING",
        assetType: String = "EQUITY",
        strategyType: String = "SINGLE",
        legSymbols: Set<String> = emptySet(),
        hasOptionLegs: Boolean = false,
        hasEquityLegs: Boolean = true
    ): WorkingOrder = WorkingOrder(
        orderId = orderId,
        executionMode = ExecutionMode.LIVE,
        symbol = symbol,
        underlyingSymbol = symbol,
        strategyType = strategyType,
        orderType = "LIMIT",
        session = "NORMAL",
        duration = "GOOD_TILL_CANCEL",
        status = status,
        limitPrice = "280.00",
        stopPrice = null,
        fillPrice = null,
        quantity = 10,
        legsSummary = "SELL 10x $symbol",
        submittedAtEpochMs = 1_000L,
        filledAtEpochMs = null,
        assetType = assetType,
        legSymbols = legSymbols,
        hasOptionLegs = hasOptionLegs,
        hasEquityLegs = hasEquityLegs
    )

    private fun optionOrder(
        orderId: String,
        symbol: String,
        underlying: String = "AAPL",
        status: String = "WORKING",
        assetType: String = "OPTION",
        strategyType: String = "SINGLE",
        legSymbols: Set<String> = emptySet(),
        hasOptionLegs: Boolean = true,
        hasEquityLegs: Boolean = false
    ): WorkingOrder = WorkingOrder(
        orderId = orderId,
        executionMode = ExecutionMode.LIVE,
        symbol = symbol,
        underlyingSymbol = underlying,
        strategyType = strategyType,
        orderType = "LIMIT",
        session = "NORMAL",
        duration = "DAY",
        status = status,
        limitPrice = "5.50",
        stopPrice = null,
        fillPrice = null,
        quantity = 1,
        legsSummary = "SELL_TO_OPEN 1x $symbol",
        submittedAtEpochMs = 1_000L,
        filledAtEpochMs = null,
        assetType = assetType,
        legSymbols = legSymbols,
        hasOptionLegs = hasOptionLegs,
        hasEquityLegs = hasEquityLegs
    )

    @Test
    fun `isOccOptionSymbol distinguishes canonical and collapsed OCC symbols from equity tickers`() {
        assertTrue(WorkingOrderConflictDetector.isOccOptionSymbol("AAPL  260619C00200000"))
        assertTrue(WorkingOrderConflictDetector.isOccOptionSymbol("AAPL 260619C00200000"))
        assertTrue(WorkingOrderConflictDetector.isOccOptionSymbol("aapl  260619p00185000"))
        assertTrue(WorkingOrderConflictDetector.isOccOptionSymbol("IWM   261218C00284000"))
        assertTrue(WorkingOrderConflictDetector.isOccOptionSymbol("SPXW  260619C05800000"))

        assertFalse(WorkingOrderConflictDetector.isOccOptionSymbol("GOOG"))
        assertFalse(WorkingOrderConflictDetector.isOccOptionSymbol("BRK.B"))
        assertFalse(WorkingOrderConflictDetector.isOccOptionSymbol("BRK/B"))
        assertFalse(WorkingOrderConflictDetector.isOccOptionSymbol(""))
        assertFalse(WorkingOrderConflictDetector.isOccOptionSymbol("   "))
    }

    @Test
    fun `findConflictingEquityOrders accepts all 14 ACTIVE_WORKING_STATUSES and excludes terminal statuses`() {
        val expectedActiveStatuses = listOf(
            "AWAITING_STOP_CONDITION",
            "AWAITING_RELEASE_TIME",
            "PENDING_ACKNOWLEDGEMENT",
            "NEW",
            "AWAITING_PARENT_ORDER",
            "AWAITING_CONDITION",
            "AWAITING_MANUAL_REVIEW",
            "ACCEPTED",
            "AWAITING_UR_OUT",
            "PENDING_ACTIVATION",
            "AWAITING_ACTIVATION",
            "QUEUED",
            "WORKING",
            "PARTIALLY_FILLED"
        )
        assertEquals(14, SchwabOrderStatuses.ACTIVE_WORKING_STATUSES.size)
        assertEquals(expectedActiveStatuses.toSet(), SchwabOrderStatuses.ACTIVE_WORKING_STATUSES)

        val terminalStatuses = listOf("FILLED", "CANCELED", "CANCELLED", "EXPIRED", "REJECTED", "REPLACED")

        val allOrders = expectedActiveStatuses.mapIndexed { idx, st ->
            equityOrder(orderId = "ACT-$idx", symbol = "GOOG", status = "  ${st.lowercase()}  ")
        } + terminalStatuses.mapIndexed { idx, st ->
            equityOrder(orderId = "TERM-$idx", symbol = "GOOG", status = st)
        }

        val conflicts = WorkingOrderConflictDetector.findConflictingEquityOrders(
            workingOrders = allOrders,
            targetEquitySymbols = setOf("GOOG")
        )

        assertEquals(14, conflicts.size)
        assertEquals(expectedActiveStatuses.indices.map { "ACT-$it" }, conflicts.map { it.orderId })
    }

    @Test
    fun `findConflictingEquityOrders matches equity and OCO brackets including share-class symbols and honors excludedOrderId`() {
        val eqStandard = equityOrder(orderId = "EQ-1", symbol = "BRK/B")
        val ocoBracket = equityOrder(
            orderId = "OCO-2",
            symbol = "BRK/B",
            assetType = "OCO",
            strategyType = "OCO",
            status = "AWAITING_PARENT_ORDER",
            legSymbols = setOf("BRK/B"),
            hasOptionLegs = false,
            hasEquityLegs = true
        )
        val unrelatedEq = equityOrder(orderId = "EQ-OTHER", symbol = "MSFT")
        val excludedEq = equityOrder(orderId = "EQ-SELF", symbol = "BRK.B")

        val conflicts = WorkingOrderConflictDetector.findConflictingEquityOrders(
            workingOrders = listOf(eqStandard, ocoBracket, unrelatedEq, excludedEq),
            targetEquitySymbols = setOf("BRK.B"),
            excludedOrderId = "  EQ-SELF  "
        )

        assertEquals(listOf("EQ-1", "OCO-2"), conflicts.map { it.orderId })
    }

    @Test
    fun `findConflictingEquityOrders preserves single-leg and all multi-leg option orders on same underlying`() {
        val singleOpt = optionOrder(
            orderId = "OPT-SINGLE",
            symbol = "GOOG  261218C00280000",
            underlying = "GOOG"
        )
        val multiLegOptionOrders = listOf(
            "DIAGONAL",
            "VERTICAL",
            "CALENDAR",
            "IRON_CONDOR",
            "STRANGLE",
            "STRADDLE",
            "BUTTERFLY",
            "CONDOR",
            "CUSTOM"
        ).mapIndexed { idx, strat ->
            // Even if assetType/hasOptionLegs were stale or misreported as EQUITY, strategyType protects it
            equityOrder(
                orderId = "ML-$idx-$strat",
                symbol = "GOOG",
                strategyType = strat,
                assetType = "EQUITY",
                hasOptionLegs = false,
                hasEquityLegs = true
            )
        }
        val optionOco = equityOrder(
            orderId = "OCO-OPT",
            symbol = "GOOG  261218C00280000",
            assetType = "OCO",
            strategyType = "OCO",
            legSymbols = setOf("GOOG  261218C00280000"),
            hasOptionLegs = true,
            hasEquityLegs = false
        )
        val equityConflict = equityOrder(orderId = "EQ-KEEP", symbol = "GOOG")

        val conflicts = WorkingOrderConflictDetector.findConflictingEquityOrders(
            workingOrders = listOf(singleOpt, optionOco) + multiLegOptionOrders + equityConflict,
            targetEquitySymbols = setOf("GOOG")
        )

        assertEquals(listOf("EQ-KEEP"), conflicts.map { it.orderId })
    }

    @Test
    fun `findConflictsForTicket detects single-leg and multi-leg option conflicts without false positives across strikes or expiries`() {
        val workingOrders = listOf(
            optionOrder(
                orderId = "OPT-EXACT-CANONICAL",
                symbol = "AAPL  260619C00200000",
                status = "WORKING"
            ),
            optionOrder(
                orderId = "OPT-COLLAPSED-SPACE",
                symbol = "AAPL 260619C00200000",
                status = "ACCEPTED"
            ),
            optionOrder(
                orderId = "OPT-MULTI-LEG-DIAG",
                symbol = "AAPL",
                strategyType = "DIAGONAL",
                assetType = "OPTION",
                status = "WORKING",
                legSymbols = setOf("AAPL  270115C00170000", "AAPL  260619C00200000")
            ),
            optionOrder(
                orderId = "OPT-DIFF-STRIKE",
                symbol = "AAPL  260619C00205000",
                status = "WORKING"
            ),
            optionOrder(
                orderId = "OPT-DIFF-EXPIRY",
                symbol = "AAPL  260717C00200000",
                status = "WORKING"
            ),
            optionOrder(
                orderId = "OPT-DIFF-PUT",
                symbol = "AAPL  260619P00200000",
                status = "WORKING"
            ),
            optionOrder(
                orderId = "OPT-TERMINAL-FILLED",
                symbol = "AAPL  260619C00200000",
                status = "FILLED"
            ),
            optionOrder(
                orderId = "OPT-EXCLUDED",
                symbol = "AAPL  260619C00200000",
                status = "WORKING"
            ),
            equityOrder(
                orderId = "EQ-SAME-UNDERLYING",
                symbol = "AAPL",
                status = "WORKING"
            )
        )

        val optionTicket = OrderTicket(
            accountHash = "LIVE_HASH_1",
            executionMode = ExecutionMode.LIVE,
            orderType = OrderType.NET_CREDIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            strategyType = "SINGLE",
            complexStrategyType = "VERTICAL",
            limitPrice = BigDecimal("2.10"),
            legs = listOf(
                OrderLeg(
                    symbol = "aapl 260619c00200000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.SELL_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL"
                ),
                OrderLeg(
                    symbol = "AAPL  260619C00210000",
                    category = AssetCategory.OPTION,
                    side = OrderSide.BUY_TO_OPEN,
                    quantity = 1,
                    underlyingSymbol = "AAPL"
                )
            )
        )

        val conflicts = WorkingOrderConflictDetector.findConflictsForTicket(
            workingOrders = workingOrders,
            ticket = optionTicket,
            excludedOrderId = "OPT-EXCLUDED"
        )

        assertEquals(
            listOf("OPT-EXACT-CANONICAL", "OPT-COLLAPSED-SPACE", "OPT-MULTI-LEG-DIAG"),
            conflicts.map { it.orderId }
        )
    }

    @Test
    fun `findConflictsForTicket inspects childOrders and deduplicates by orderId preserving order`() {
        val dupEquity = equityOrder(orderId = "EQ-DUP", symbol = "NVDA")
        val ocoWorking = equityOrder(
            orderId = "OCO-NVDA",
            symbol = "NVDA",
            assetType = "OCO",
            strategyType = "OCO",
            legSymbols = setOf("NVDA"),
            hasOptionLegs = false,
            hasEquityLegs = true
        )
        val workingOrders = listOf(dupEquity, ocoWorking, dupEquity.copy(status = "ACCEPTED"))

        val parentWithChildOrders = OrderTicket(
            accountHash = "LIVE_HASH_1",
            executionMode = ExecutionMode.LIVE,
            orderType = OrderType.LIMIT,
            session = TradingSession.NORMAL,
            duration = OrderDuration.GOOD_TILL_CANCEL,
            strategyType = "OCO",
            legs = emptyList(),
            childOrders = listOf(
                OrderTicket(
                    accountHash = "LIVE_HASH_1",
                    executionMode = ExecutionMode.LIVE,
                    orderType = OrderType.LIMIT,
                    session = TradingSession.NORMAL,
                    duration = OrderDuration.GOOD_TILL_CANCEL,
                    strategyType = "SINGLE",
                    limitPrice = BigDecimal("150.00"),
                    legs = listOf(
                        OrderLeg(
                            symbol = "NVDA",
                            category = AssetCategory.EQUITY,
                            side = OrderSide.SELL,
                            quantity = 10
                        )
                    )
                )
            )
        )

        val conflicts = WorkingOrderConflictDetector.findConflictsForTicket(
            workingOrders = workingOrders,
            ticket = parentWithChildOrders
        )

        assertEquals(listOf("EQ-DUP", "OCO-NVDA"), conflicts.map { it.orderId })
    }
}
