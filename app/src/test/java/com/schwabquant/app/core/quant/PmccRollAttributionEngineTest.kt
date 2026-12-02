package com.schwabquant.app.core.quant

import com.schwabquant.app.data.remote.dto.TransactionDto
import com.schwabquant.app.data.remote.dto.TransactionInstrumentDto
import com.schwabquant.app.data.remote.dto.TransferItemDto
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.AttributionMethod
import com.schwabquant.app.domain.model.ExecutionClassification
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ShortCycleStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal

class PmccRollAttributionEngineTest {

    private val occFormatter = OccSymbolFormatter()
    private val engine = PmccRollAttributionEngine(occFormatter)

    private val accountHash = "ACCT_HASH_001"
    private val leapsSymbol = "IWM   280121C00220000"
    private val shortSym1 = "IWM   260320C00260000"
    private val shortSym2 = "IWM   260417C00265000"
    private val shortSym3 = "IWM   260515C00270000"

    @Test
    fun feeAllocationUnitPrecision() {
        val tx = TransactionDto(
            activityId = 1001L,
            time = "2026-02-01T15:00:00+0000",
            type = "TRADE",
            orderId = 5001L,
            netAmount = 174.33,
            transferItems = listOf(
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "OPTION",
                        symbol = shortSym1,
                        underlyingSymbol = "IWM",
                        putCall = "CALL",
                        strikePrice = 260.0,
                        expirationDate = "2026-03-20T04:00:00+0000",
                        optionMultiplier = 100.0
                    ),
                    amount = -1.0,
                    cost = 175.0,
                    price = 1.75,
                    positionEffect = "OPENING"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "CURRENCY",
                        symbol = "CURRENCY_USD"
                    ),
                    amount = -0.65,
                    cost = -0.65,
                    feeType = "COMMISSION"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "CURRENCY",
                        symbol = "CURRENCY_USD"
                    ),
                    amount = -0.02,
                    cost = -0.02,
                    feeType = "OPT_REG_FEE"
                )
            )
        )

        // Duplicate activityId must be deduplicated cleanly
        val normalized = engine.normalizeTransactions(accountHash, listOf(tx, tx))
        assertEquals(1, normalized.size)

        val exec = normalized.single()
        assertEquals(ExecutionClassification.TRADE_OPEN, exec.classification)
        assertEquals(0.67, exec.allocatedFeeDollars, 1e-9)
        assertEquals(0.0067, exec.allocatedFeePerShare, 1e-9)
        assertEquals(1.75, exec.price, 1e-9)
        assertEquals(-1.0, exec.quantity, 1e-9)

        // Proportional split across a 2-contract leg and 1-contract leg
        val multiLegTx = TransactionDto(
            activityId = 1002L,
            time = "2026-02-10T15:00:00-0500",
            type = "TRADE",
            orderId = 5002L,
            transferItems = listOf(
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "OPTION",
                        symbol = shortSym1,
                        putCall = "CALL",
                        optionMultiplier = 100.0
                    ),
                    amount = 2.0,
                    cost = -80.0,
                    price = 0.40,
                    positionEffect = "CLOSING"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "OPTION",
                        symbol = shortSym2,
                        putCall = "CALL",
                        optionMultiplier = 100.0
                    ),
                    amount = -1.0,
                    cost = 150.0,
                    price = 1.50,
                    positionEffect = "OPENING"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "CURRENCY",
                        symbol = "CURRENCY_USD"
                    ),
                    amount = -2.01,
                    cost = -2.01,
                    feeType = "COMMISSION"
                )
            )
        )

        val multiNormalized = engine.normalizeTransactions(accountHash, listOf(multiLegTx))
        assertEquals(2, multiNormalized.size)
        // 2/3 of $2.01 = $1.34 across 200 shares = $0.0067/share
        assertEquals(1.34, multiNormalized[0].allocatedFeeDollars, 1e-9)
        assertEquals(0.0067, multiNormalized[0].allocatedFeePerShare, 1e-9)
        // 1/3 of $2.01 = $0.67 across 100 shares = $0.0067/share
        assertEquals(0.67, multiNormalized[1].allocatedFeeDollars, 1e-9)
        assertEquals(0.0067, multiNormalized[1].allocatedFeePerShare, 1e-9)
    }

    @Test
    fun chronologicalReplayProfitAndLossRolls() {
        val transactions = listOf(
            // Open 1 LEAPS @ $46.50 + $0.67 fee
            tradeOptionTx(
                activityId = 101L,
                time = "2026-01-10T15:00:00Z",
                orderId = 2001L,
                symbol = leapsSymbol,
                amount = 1.0,
                price = 46.50,
                positionEffect = "OPENING",
                feeDollars = 0.67
            ),
            // Open Short #1 @ $1.80 credit + $0.67 fee -> openNetCredit = 1.7933
            tradeOptionTx(
                activityId = 102L,
                time = "2026-02-01T15:00:00Z",
                orderId = 2002L,
                symbol = shortSym1,
                amount = -1.0,
                price = 1.80,
                positionEffect = "OPENING",
                feeDollars = 0.67
            ),
            // Roll #1 (profit): Close Short #1 @ $0.40 debit + Open Short #2 @ $1.50 credit (total fee $1.34 -> $0.67 each)
            // Short #1 realizedCyclePnl = 1.7933 - 0.40 - 0.0067 = +1.3866
            // Short #2 openNetCredit = 1.50 - 0.0067 = 1.4933
            rollOptionTx(
                activityId = 103L,
                time = "2026-03-10T15:00:00Z",
                orderId = 2003L,
                closeSymbol = shortSym1,
                closePrice = 0.40,
                openSymbol = shortSym2,
                openPrice = 1.50,
                totalFeeDollars = 1.34
            ),
            // Roll #2 (loss): Close Short #2 @ $2.90 debit + Open Short #3 @ $3.10 credit (total fee $1.34 -> $0.67 each)
            // Short #2 realizedCyclePnl = 1.4933 - 2.90 - 0.0067 = -1.4134
            // Short #3 stays OPEN and must be EXCLUDED from closedRollCreditsByLongSymbol
            rollOptionTx(
                activityId = 104L,
                time = "2026-04-10T15:00:00Z",
                orderId = 2004L,
                closeSymbol = shortSym2,
                closePrice = 2.90,
                openSymbol = shortSym3,
                openPrice = 3.10,
                totalFeeDollars = 1.34
            )
        )

        val executions = engine.normalizeTransactions(accountHash, transactions)
        val result = engine.replay(accountHash, executions)

        assertEquals(1, result.leapsLots.size)
        val leaps = result.leapsLots.single()
        assertTrue(leaps.isOpen)
        assertEquals(46.5067, leaps.effectiveEntryDebit, 1e-6)

        assertEquals(3, result.shortCycles.size)
        val c1 = result.shortCycles[0]
        val c2 = result.shortCycles[1]
        val c3 = result.shortCycles[2]

        assertEquals(ShortCycleStatus.CLOSED, c1.status)
        assertEquals(1.3866, c1.realizedCyclePnl, 1e-6)

        assertEquals(ShortCycleStatus.CLOSED, c2.status)
        assertEquals(-1.4134, c2.realizedCyclePnl, 1e-6)

        assertEquals(ShortCycleStatus.OPEN, c3.status)
        assertEquals(0.0, c3.realizedCyclePnl, 1e-9)

        assertTrue(result.unlinkedShortCycles.isEmpty())
        assertEquals(3, result.rollLinks.size)

        // Only Short #1 and Short #2 are closed; Short #3 is OPEN and excluded
        val expectedPerContractCredit = 1.3866 + (-1.4134)
        assertEquals(expectedPerContractCredit, result.closedRollCreditsByLongSymbol[leapsSymbol]!!, 1e-6)
    }

    @Test
    fun threeTierAttributionAndOverridePreservation() {
        // Two LEAPS lots on IWM: Lot A ($220 strike) and Lot B ($230 strike)
        val leapsLotBId = "${accountHash}_202_0_0"
        val shortCycle1Id = "${accountHash}_203_0_0"
        val shortCycle2Id = "${accountHash}_204_1_0"

        val transactions = listOf(
            tradeOptionTx(
                activityId = 201L,
                time = "2026-01-05T15:00:00Z",
                orderId = 3001L,
                symbol = "IWM   280121C00220000",
                amount = 1.0,
                price = 48.0,
                positionEffect = "OPENING"
            ),
            tradeOptionTx(
                activityId = 202L,
                time = "2026-01-06T15:00:00Z",
                orderId = 3002L,
                symbol = "IWM   280121C00230000",
                amount = 1.0,
                price = 40.0,
                positionEffect = "OPENING"
            ),
            // Short #1 opened on 2026-02-01 (AUTO_MONOTONIC would pick Lot A, but MANUAL_OVERRIDE binds it to Lot B)
            tradeOptionTx(
                activityId = 203L,
                time = "2026-02-01T15:00:00Z",
                orderId = 3003L,
                symbol = shortSym1,
                amount = -1.0,
                price = 1.80,
                positionEffect = "OPENING"
            ),
            // Roll Short #1 -> Short #2 via orderId = 3004 (AUTO_ORDER_LINK must inherit Lot B from Short #1!)
            rollOptionTx(
                activityId = 204L,
                time = "2026-03-01T15:00:00Z",
                orderId = 3004L,
                closeSymbol = shortSym1,
                closePrice = 0.50,
                openSymbol = shortSym2,
                openPrice = 1.60,
                totalFeeDollars = 0.0
            ),
            // Simultaneous overlapping Short #3 on another strike (AUTO_MONOTONIC must NOT double-bind Lot B, picks Lot A)
            tradeOptionTx(
                activityId = 205L,
                time = "2026-03-05T15:00:00Z",
                orderId = 3005L,
                symbol = shortSym3,
                amount = -1.0,
                price = 1.20,
                positionEffect = "OPENING"
            )
        )

        val executions = engine.normalizeTransactions(accountHash, transactions)
        val result = engine.replay(
            accountHash = accountHash,
            executions = executions,
            existingManualOverrides = mapOf(shortCycle1Id to leapsLotBId)
        )

        val linksByCycle = result.rollLinks.associateBy { it.shortCycleId }
        assertEquals(3, linksByCycle.size)

        // Tier 1: MANUAL_OVERRIDE survived rebuild and beat AUTO_MONOTONIC
        assertEquals(leapsLotBId, linksByCycle[shortCycle1Id]?.leapsLotId)
        assertEquals(AttributionMethod.MANUAL_OVERRIDE, linksByCycle[shortCycle1Id]?.method)

        // Tier 2: AUTO_ORDER_LINK inherited Lot B via roll orderId 3004
        assertEquals(leapsLotBId, linksByCycle[shortCycle2Id]?.leapsLotId)
        assertEquals(AttributionMethod.AUTO_ORDER_LINK, linksByCycle[shortCycle2Id]?.method)

        // Tier 3: AUTO_MONOTONIC avoided double-binding Lot B (occupied by open Short #2) and chose Lot A
        val shortCycle3Id = "${accountHash}_205_0_0"
        val leapsLotAId = "${accountHash}_201_0_0"
        assertEquals(leapsLotAId, linksByCycle[shortCycle3Id]?.leapsLotId)
        assertEquals(AttributionMethod.AUTO_MONOTONIC, linksByCycle[shortCycle3Id]?.method)
    }

    @Test
    fun expiredWorthlessAndAssignmentClassification() {
        val transactions = listOf(
            tradeOptionTx(
                activityId = 301L,
                time = "2026-01-10T15:00:00Z",
                orderId = 4001L,
                symbol = leapsSymbol,
                amount = 2.0,
                price = 45.0,
                positionEffect = "OPENING"
            ),
            // Short #1: expires worthless
            tradeOptionTx(
                activityId = 302L,
                time = "2026-02-01T15:00:00Z",
                orderId = 4002L,
                symbol = shortSym1,
                amount = -1.0,
                price = 1.40,
                positionEffect = "OPENING",
                feeDollars = 0.67
            ),
            TransactionDto(
                activityId = 303L,
                time = "2026-03-20T21:00:00Z",
                type = "RECEIVE_AND_DELIVER",
                transferItems = listOf(
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "OPTION",
                            symbol = shortSym1,
                            underlyingSymbol = "IWM",
                            putCall = "CALL",
                            strikePrice = 260.0,
                            expirationDate = "2026-03-20T04:00:00+0000"
                        ),
                        amount = 1.0,
                        cost = 0.0,
                        price = 0.0,
                        positionEffect = "CLOSING"
                    )
                )
            ),
            // Short #2: assigned with matching 100-share equity delivery on same timestamp+underlying
            tradeOptionTx(
                activityId = 304L,
                time = "2026-03-25T15:00:00Z",
                orderId = 4003L,
                symbol = shortSym2,
                amount = -1.0,
                price = 2.10,
                positionEffect = "OPENING",
                feeDollars = 0.67
            ),
            TransactionDto(
                activityId = 305L,
                time = "2026-04-17T21:00:00Z",
                type = "RECEIVE_AND_DELIVER",
                transferItems = listOf(
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "OPTION",
                            symbol = shortSym2,
                            underlyingSymbol = "IWM",
                            putCall = "CALL",
                            strikePrice = 265.0,
                            expirationDate = "2026-04-17T04:00:00+0000"
                        ),
                        amount = 1.0,
                        cost = 0.0,
                        price = 999.0,
                        positionEffect = "CLOSING"
                    )
                )
            ),
            TransactionDto(
                activityId = 306L,
                time = "2026-04-17T21:00:00Z",
                type = "RECEIVE_AND_DELIVER",
                transferItems = listOf(
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "EQUITY",
                            symbol = "IWM",
                            underlyingSymbol = "IWM"
                        ),
                        amount = -100.0,
                        cost = 26500.0,
                        price = 265.0,
                        positionEffect = "CLOSING"
                    )
                )
            )
        )

        val executions = engine.normalizeTransactions(accountHash, transactions)
        val expExec = executions.first { it.activityId == 303L }
        assertEquals(ExecutionClassification.EXPIRED_WORTHLESS, expExec.classification)
        assertEquals(0.0, expExec.price, 1e-9)

        val assignExec = executions.first { it.activityId == 305L }
        assertEquals(ExecutionClassification.ASSIGNED, assignExec.classification)
        assertEquals(0.0, assignExec.price, 1e-9)

        val replay = engine.replay(accountHash, executions)
        assertEquals(2, replay.shortCycles.size)

        val c1 = replay.shortCycles[0]
        assertEquals(ShortCycleStatus.EXPIRED_WORTHLESS, c1.status)
        assertEquals(0.0, c1.closePrice!!, 1e-9)
        assertEquals(1.40 - 0.0067, c1.realizedCyclePnl, 1e-6)

        val c2 = replay.shortCycles[1]
        assertEquals(ShortCycleStatus.ASSIGNED, c2.status)
        assertEquals(0.0, c2.closePrice!!, 1e-9)
        assertEquals(2.10 - 0.0067, c2.realizedCyclePnl, 1e-6)

        // 2 open LEAPS lots divide the total closed roll P/L equally
        val expectedCreditPerContract = ((1.40 - 0.0067) + (2.10 - 0.0067)) / 2.0
        assertEquals(expectedCreditPerContract, replay.closedRollCreditsByLongSymbol[leapsSymbol]!!, 1e-6)
    }

    @Test
    fun preHistoryLeapsSeeding() {
        // Historical short call transactions exist, while the LEAPS was bought prior to the sync window
        val transactions = listOf(
            tradeOptionTx(
                activityId = 401L,
                time = "2026-02-01T15:00:00Z",
                orderId = 6001L,
                symbol = shortSym1,
                amount = -1.0,
                price = 1.60,
                positionEffect = "OPENING",
                feeDollars = 0.67
            ),
            tradeOptionTx(
                activityId = 402L,
                time = "2026-03-01T15:00:00Z",
                orderId = 6002L,
                symbol = shortSym1,
                amount = 1.0,
                price = 0.50,
                positionEffect = "CLOSING",
                feeDollars = 0.67
            )
        )

        val liveLeapsPosition = Position(
            symbol = leapsSymbol,
            underlyingSymbol = "IWM",
            category = AssetCategory.OPTION,
            quantity = BigDecimal.ONE,
            averageCost = BigDecimal("44.25"),
            markPrice = BigDecimal("52.10"),
            marketValue = BigDecimal("5210.00"),
            unrealizedPnl = BigDecimal("785.00"),
            unrealizedPnlPercent = 17.74,
            isCall = true,
            strike = 220.0,
            expirationDate = "2028-01-21",
            daysToExpiration = 720
        )

        val executions = engine.normalizeTransactions(accountHash, transactions)
        val result = engine.replay(
            accountHash = accountHash,
            executions = executions,
            livePositions = listOf(liveLeapsPosition)
        )

        assertEquals(setOf("IWM"), result.seededPreHistorySymbols)
        assertEquals(1, result.leapsLots.size)
        val seedLot = result.leapsLots.single()
        assertEquals("SEED_${accountHash}_${leapsSymbol}_0", seedLot.lotId)
        assertEquals(0L, seedLot.openTimeMs)
        assertEquals(44.25, seedLot.openPrice, 1e-9)
        assertEquals(44.25, seedLot.effectiveEntryDebit, 1e-9)
        assertTrue(seedLot.isPositionSeed)
        assertTrue(seedLot.isOpen)

        // Historical short cycle must link cleanly to the pre-history seeded LEAPS
        assertTrue(result.unlinkedShortCycles.isEmpty())
        assertEquals(1, result.rollLinks.size)
        assertEquals(seedLot.lotId, result.rollLinks.single().leapsLotId)
        assertEquals(AttributionMethod.AUTO_MONOTONIC, result.rollLinks.single().method)

        val expectedPnl = (1.60 - 0.0067) - 0.50 - 0.0067
        assertEquals(expectedPnl, result.closedRollCreditsByLongSymbol[leapsSymbol]!!, 1e-6)

        // Symbol with an open LEAPS and zero closed short cycles must be omitted from closedRollCreditsByLongSymbol
        val noClosedHistoryResult = engine.replay(
            accountHash = accountHash,
            executions = emptyList(),
            livePositions = listOf(liveLeapsPosition)
        )
        assertFalse(noClosedHistoryResult.closedRollCreditsByLongSymbol.containsKey(leapsSymbol))
        assertNull(noClosedHistoryResult.closedRollCreditsByLongSymbol[leapsSymbol])
    }

    private fun tradeOptionTx(
        activityId: Long,
        time: String,
        orderId: Long?,
        symbol: String,
        amount: Double,
        price: Double,
        positionEffect: String,
        feeDollars: Double = 0.0
    ): TransactionDto {
        val items = mutableListOf(
            TransferItemDto(
                instrument = TransactionInstrumentDto(
                    assetType = "OPTION",
                    symbol = symbol,
                    underlyingSymbol = occFormatter.parse(symbol)?.root ?: "IWM",
                    putCall = "CALL",
                    strikePrice = occFormatter.parse(symbol)?.strike?.toDouble(),
                    expirationDate = occFormatter.parse(symbol)?.expiration?.toString(),
                    optionMultiplier = 100.0
                ),
                amount = amount,
                cost = -amount * price * 100.0,
                price = price,
                positionEffect = positionEffect
            )
        )
        if (feeDollars > 0.0) {
            items += TransferItemDto(
                instrument = TransactionInstrumentDto(
                    assetType = "CURRENCY",
                    symbol = "CURRENCY_USD"
                ),
                amount = -feeDollars,
                cost = -feeDollars,
                feeType = "COMMISSION"
            )
        }
        return TransactionDto(
            activityId = activityId,
            time = time,
            type = "TRADE",
            status = "VALID",
            orderId = orderId,
            transferItems = items
        )
    }

    private fun rollOptionTx(
        activityId: Long,
        time: String,
        orderId: Long?,
        closeSymbol: String,
        closePrice: Double,
        openSymbol: String,
        openPrice: Double,
        totalFeeDollars: Double
    ): TransactionDto {
        val items = mutableListOf(
            TransferItemDto(
                instrument = TransactionInstrumentDto(
                    assetType = "OPTION",
                    symbol = closeSymbol,
                    underlyingSymbol = occFormatter.parse(closeSymbol)?.root ?: "IWM",
                    putCall = "CALL",
                    strikePrice = occFormatter.parse(closeSymbol)?.strike?.toDouble(),
                    expirationDate = occFormatter.parse(closeSymbol)?.expiration?.toString(),
                    optionMultiplier = 100.0
                ),
                amount = 1.0,
                cost = -closePrice * 100.0,
                price = closePrice,
                positionEffect = "CLOSING"
            ),
            TransferItemDto(
                instrument = TransactionInstrumentDto(
                    assetType = "OPTION",
                    symbol = openSymbol,
                    underlyingSymbol = occFormatter.parse(openSymbol)?.root ?: "IWM",
                    putCall = "CALL",
                    strikePrice = occFormatter.parse(openSymbol)?.strike?.toDouble(),
                    expirationDate = occFormatter.parse(openSymbol)?.expiration?.toString(),
                    optionMultiplier = 100.0
                ),
                amount = -1.0,
                cost = openPrice * 100.0,
                price = openPrice,
                positionEffect = "OPENING"
            )
        )
        if (totalFeeDollars > 0.0) {
            items += TransferItemDto(
                instrument = TransactionInstrumentDto(
                    assetType = "CURRENCY",
                    symbol = "CURRENCY_USD"
                ),
                amount = -totalFeeDollars,
                cost = -totalFeeDollars,
                feeType = "COMMISSION"
            )
        }
        return TransactionDto(
            activityId = activityId,
            time = time,
            type = "TRADE",
            status = "VALID",
            orderId = orderId,
            transferItems = items
        )
    }

    @Test
    fun `MEDIUM-2 excludes non-fee CURRENCY settlement items from brokerage fee allocation`() {
        val tx = TransactionDto(
            activityId = 9901L,
            time = "2026-03-10T15:00:00+0000",
            type = "TRADE",
            orderId = 8801L,
            netAmount = -310.67,
            transferItems = listOf(
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "OPTION",
                        symbol = shortSym1,
                        underlyingSymbol = "IWM",
                        putCall = "CALL",
                        strikePrice = 260.0,
                        expirationDate = "2026-03-20T04:00:00+0000",
                        optionMultiplier = 100.0
                    ),
                    amount = -1.0,
                    cost = 190.0,
                    price = 1.90,
                    positionEffect = "OPENING"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "CURRENCY",
                        symbol = "CURRENCY_USD"
                    ),
                    amount = -0.67,
                    cost = -0.67,
                    feeType = "OPT_REG_FEE"
                ),
                TransferItemDto(
                    instrument = TransactionInstrumentDto(
                        assetType = "CURRENCY",
                        symbol = "CURRENCY_USD"
                    ),
                    amount = -500.0,
                    cost = -500.0,
                    feeType = null
                )
            )
        )

        val executions = engine.normalizeTransactions(accountHash, listOf(tx))
        assertEquals(1, executions.size)
        val exec = executions.single()
        assertEquals(shortSym1, exec.symbol)
        assertEquals(0.67, exec.allocatedFeeDollars, 1e-9)
        assertEquals(0.0067, exec.allocatedFeePerShare, 1e-9)
    }

    @Test
    fun `shareClassBrkSlashBTransactionsLinkToSeededBrkDotBPreHistoryLeaps`() {
        val brkLeapsSymbol = "BRKB  280121C00400000"
        val brkShortSymbol = "BRKB  260320C00460000"

        val transactions = listOf(
            TransactionDto(
                activityId = 7101L,
                time = "2026-02-01T15:00:00Z",
                type = "TRADE",
                status = "VALID",
                orderId = 9101L,
                transferItems = listOf(
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "OPTION",
                            symbol = brkShortSymbol,
                            underlyingSymbol = "BRK/B",
                            putCall = "CALL",
                            strikePrice = 460.0,
                            expirationDate = "2026-03-20T04:00:00+0000",
                            optionMultiplier = 100.0
                        ),
                        amount = -1.0,
                        cost = 350.0,
                        price = 3.50,
                        positionEffect = "OPENING"
                    ),
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "CURRENCY",
                            symbol = "CURRENCY_USD"
                        ),
                        amount = -0.67,
                        cost = -0.67,
                        feeType = "COMMISSION"
                    )
                )
            ),
            TransactionDto(
                activityId = 7102L,
                time = "2026-03-01T15:00:00Z",
                type = "TRADE",
                status = "VALID",
                orderId = 9102L,
                transferItems = listOf(
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "OPTION",
                            symbol = brkShortSymbol,
                            underlyingSymbol = "BRK/B",
                            putCall = "CALL",
                            strikePrice = 460.0,
                            expirationDate = "2026-03-20T04:00:00+0000",
                            optionMultiplier = 100.0
                        ),
                        amount = 1.0,
                        cost = -100.0,
                        price = 1.00,
                        positionEffect = "CLOSING"
                    ),
                    TransferItemDto(
                        instrument = TransactionInstrumentDto(
                            assetType = "CURRENCY",
                            symbol = "CURRENCY_USD"
                        ),
                        amount = -0.67,
                        cost = -0.67,
                        feeType = "COMMISSION"
                    )
                )
            )
        )

        val liveBrkLeaps = Position(
            symbol = brkLeapsSymbol,
            underlyingSymbol = "BRK.B",
            category = AssetCategory.OPTION,
            quantity = BigDecimal.ONE,
            averageCost = BigDecimal("95.00"),
            markPrice = BigDecimal("102.00"),
            marketValue = BigDecimal("10200.00"),
            unrealizedPnl = BigDecimal("700.00"),
            unrealizedPnlPercent = 7.37,
            isCall = true,
            strike = 400.0,
            expirationDate = "2028-01-21",
            daysToExpiration = 720
        )

        val executions = engine.normalizeTransactions(accountHash, transactions)
        assertEquals(2, executions.size)
        assertTrue(executions.all { it.underlyingSymbol == "BRK.B" })

        val result = engine.replay(
            accountHash = accountHash,
            executions = executions,
            livePositions = listOf(liveBrkLeaps)
        )

        assertEquals(setOf("BRK.B"), result.seededPreHistorySymbols)
        assertTrue(result.unlinkedShortCycles.isEmpty())
        assertEquals(1, result.rollLinks.size)
        assertEquals(AttributionMethod.AUTO_MONOTONIC, result.rollLinks.single().method)

        val expectedClosedCredit = (3.50 - 0.0067) - 1.00 - 0.0067
        assertEquals(expectedClosedCredit, result.closedRollCreditsByLongSymbol[brkLeapsSymbol]!!, 1e-6)
    }
}
