package com.schwabquant.app.core.quant

import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.data.remote.dto.TransactionDto
import com.schwabquant.app.data.remote.dto.TransferItemDto
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.AttributionMethod
import com.schwabquant.app.domain.model.ExecutionClassification
import com.schwabquant.app.domain.model.NormalizedBrokerExecution
import com.schwabquant.app.domain.model.PmccLeapsLot
import com.schwabquant.app.domain.model.PmccLedgerReplayResult
import com.schwabquant.app.domain.model.PmccRollLink
import com.schwabquant.app.domain.model.PmccShortCycle
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ShortCycleStatus
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField
import java.time.temporal.ChronoUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Pure-JVM deterministic Schwab `/transactions` normalizer and PMCC roll replay / attribution engine.
 */
@Singleton
class PmccRollAttributionEngine @Inject constructor(
    private val occSymbolFormatter: OccSymbolFormatter
) {

    fun normalizeTransactions(
        accountHash: String,
        transactions: List<TransactionDto>
    ): List<NormalizedBrokerExecution> {
        if (transactions.isEmpty()) return emptyList()

        val uniqueTransactions = transactions.distinctBy { accountHash to it.activityId }
        val parsedTxs = uniqueTransactions.mapNotNull { tx ->
            val txType = tx.type.trim().uppercase()
            if (txType != TX_TYPE_TRADE && txType != TX_TYPE_RECEIVE_AND_DELIVER) {
                return@mapNotNull null
            }
            val status = tx.status?.trim()?.uppercase()
            if (status != null && status in IGNORED_STATUSES) {
                return@mapNotNull null
            }
            val tradeTimeMs = parseSchwabTimestampMs(tx.time) ?: return@mapNotNull null
            ParsedTransaction(tx = tx, txType = txType, tradeTimeMs = tradeTimeMs)
        }

        // Collect all RECEIVE_AND_DELIVER equity legs so option expirations/assignments
        // can detect matching underlying share delivery/receipt across the same tx, orderId, or timestamp+underlying.
        val equityRdLegs = mutableListOf<EquityRdLeg>()
        parsedTxs.forEach { parsed ->
            if (parsed.txType != TX_TYPE_RECEIVE_AND_DELIVER) return@forEach
            parsed.tx.transferItems.forEach { item ->
                if (isFeeItem(item) || isCurrencyItem(item)) return@forEach
                val inst = item.instrument ?: return@forEach
                val assetType = inst.assetType?.trim()?.uppercase().orEmpty()
                if (assetType != ASSET_EQUITY) return@forEach
                val symbol = inst.symbol?.trim().orEmpty()
                if (symbol.isEmpty()) return@forEach
                val rawUnderlying = inst.underlyingSymbol?.trim()?.takeIf { it.isNotEmpty() } ?: symbol
                val underlying = SchwabSymbolNormalizer.toDisplaySymbol(rawUnderlying)
                val qty = item.amount ?: return@forEach
                if (!qty.isFinite() || abs(qty) <= EPSILON) return@forEach
                equityRdLegs += EquityRdLeg(
                    activityId = parsed.tx.activityId,
                    orderId = parsed.tx.orderId,
                    tradeTimeMs = parsed.tradeTimeMs,
                    underlyingSymbol = underlying,
                    absShares = abs(qty)
                )
            }
        }

        val seenKeys = HashSet<Triple<String, Long, Int>>()
        val normalized = mutableListOf<NormalizedBrokerExecution>()

        parsedTxs.forEach { parsed ->
            val tx = parsed.tx
            val feeItems = mutableListOf<TransferItemDto>()
            val tradeLegs = mutableListOf<IndexedValue<TransferItemDto>>()

            tx.transferItems.forEachIndexed { itemIdx, item ->
                when {
                    isFeeItem(item) -> feeItems += item
                    isCurrencyItem(item) -> Unit
                    !item.instrument?.symbol.isNullOrBlank() -> tradeLegs += IndexedValue(itemIdx, item)
                }
            }

            if (tradeLegs.isEmpty()) return@forEach

            val totalFeeDollars = feeItems.sumOf { abs(it.cost ?: 0.0) }
            val totalLegAbsAmount = tradeLegs.sumOf { abs(it.value.amount ?: 0.0) }

            tradeLegs.forEach { (itemIdx, item) ->
                val dedupeKey = Triple(accountHash, tx.activityId, itemIdx)
                if (!seenKeys.add(dedupeKey)) return@forEach

                val inst = item.instrument ?: return@forEach
                val rawSymbol = inst.symbol?.takeIf { it.isNotBlank() } ?: return@forEach
                val assetType = inst.assetType?.trim()?.uppercase()
                    ?: if (occSymbolFormatter.parse(rawSymbol) != null) ASSET_OPTION else ASSET_EQUITY
                val isOption = assetType == ASSET_OPTION
                val symbol = if (isOption && rawSymbol.length == OccSymbolFormatter.OCC_TOTAL_LENGTH) {
                    rawSymbol
                } else {
                    rawSymbol.trim()
                }
                val parsedOcc = if (isOption) occSymbolFormatter.parse(symbol) else null

                val rawQty = item.amount ?: 0.0
                val absQty = abs(rawQty)
                if (!absQty.isFinite() || absQty <= EPSILON) return@forEach

                val multiplier = if (isOption) {
                    inst.optionMultiplier?.takeIf { it.isFinite() && it > 0.0 } ?: DEFAULT_OPTION_MULTIPLIER
                } else {
                    1.0
                }

                val allocatedFeeDollars = if (totalFeeDollars <= 0.0) {
                    0.0
                } else if (totalLegAbsAmount > EPSILON) {
                    totalFeeDollars * (absQty / totalLegAbsAmount)
                } else {
                    totalFeeDollars / tradeLegs.size.toDouble()
                }
                val allocatedFeePerShare = allocatedFeeDollars / (absQty * multiplier)

                val rawUnderlying = inst.underlyingSymbol?.trim()?.takeIf { it.isNotEmpty() }
                    ?: parsedOcc?.root
                    ?: symbol.trim()
                val underlyingSymbol = SchwabSymbolNormalizer.toDisplaySymbol(rawUnderlying)

                val putCall = if (isOption) {
                    inst.putCall?.trim()?.uppercase()?.takeIf { it == PUT_CALL_CALL || it == PUT_CALL_PUT }
                        ?: parsedOcc?.let { if (it.isCall) PUT_CALL_CALL else PUT_CALL_PUT }
                } else {
                    null
                }

                val strike = if (isOption) {
                    inst.strikePrice?.takeIf { it.isFinite() && it > 0.0 } ?: parsedOcc?.strike?.toDouble()
                } else {
                    null
                }

                val expirationIsoDate = if (isOption) {
                    parseIsoDate(inst.expirationDate) ?: parsedOcc?.expiration?.toString()
                } else {
                    null
                }

                val positionEffect = item.positionEffect?.trim()?.uppercase()?.takeIf { it.isNotEmpty() }

                val classification: ExecutionClassification
                val executionPrice: Double
                val normalizedQuantity: Double

                if (parsed.txType == TX_TYPE_RECEIVE_AND_DELIVER) {
                    if (isOption) {
                        if (positionEffect == EFFECT_OPENING) {
                            classification = ExecutionClassification.TRADE_OPEN
                            executionPrice = item.price?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                            normalizedQuantity = rawQty
                        } else {
                            val expectedShares = absQty * multiplier
                            val hasMatchingAssignmentEquity = equityRdLegs.any { eq ->
                                val sameLink = eq.activityId == tx.activityId ||
                                    (tx.orderId != null && eq.orderId == tx.orderId) ||
                                    (eq.tradeTimeMs == parsed.tradeTimeMs && eq.underlyingSymbol == underlyingSymbol)
                                sameLink &&
                                    eq.underlyingSymbol == underlyingSymbol &&
                                    abs(eq.absShares - expectedShares) <= SHARE_MATCH_TOLERANCE
                            }
                            classification = if (hasMatchingAssignmentEquity) {
                                ExecutionClassification.ASSIGNED
                            } else {
                                ExecutionClassification.EXPIRED_WORTHLESS
                            }
                            executionPrice = 0.0
                            normalizedQuantity = rawQty
                        }
                    } else {
                        classification = when (positionEffect) {
                            EFFECT_OPENING -> ExecutionClassification.TRADE_OPEN
                            EFFECT_CLOSING -> ExecutionClassification.TRADE_CLOSE
                            else -> ExecutionClassification.ASSIGNED
                        }
                        executionPrice = item.price?.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
                        normalizedQuantity = rawQty
                    }
                } else {
                    classification = when (positionEffect) {
                        EFFECT_CLOSING -> ExecutionClassification.TRADE_CLOSE
                        else -> ExecutionClassification.TRADE_OPEN
                    }
                    executionPrice = item.price?.takeIf { it.isFinite() && it >= 0.0 }
                        ?: (abs(item.cost ?: 0.0) / (absQty * multiplier))
                    normalizedQuantity = rawQty
                }

                normalized += NormalizedBrokerExecution(
                    accountHash = accountHash,
                    activityId = tx.activityId,
                    itemIdx = itemIdx,
                    tradeTimeMs = parsed.tradeTimeMs,
                    txType = parsed.txType,
                    classification = classification,
                    orderId = tx.orderId,
                    underlyingSymbol = underlyingSymbol,
                    symbol = symbol,
                    assetType = assetType,
                    putCall = putCall,
                    strike = strike,
                    expirationIsoDate = expirationIsoDate,
                    quantity = normalizedQuantity,
                    price = executionPrice,
                    allocatedFeeDollars = allocatedFeeDollars,
                    allocatedFeePerShare = allocatedFeePerShare,
                    positionEffect = positionEffect
                )
            }
        }

        return normalized.sortedWith(EXECUTION_COMPARATOR)
    }

    fun replay(
        accountHash: String,
        executions: List<NormalizedBrokerExecution>,
        livePositions: List<Position> = emptyList(),
        existingManualOverrides: Map<String, String> = emptyMap(),
        nowEpochMs: Long = System.currentTimeMillis()
    ): PmccLedgerReplayResult {
        val sortedExecutions = executions
            .filter { it.accountHash == accountHash }
            .map { exec ->
                val displayUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(exec.underlyingSymbol)
                if (displayUnderlying == exec.underlyingSymbol) exec else exec.copy(underlyingSymbol = displayUnderlying)
            }
            .sortedWith(EXECUTION_COMPARATOR)

        val underlyingsWithShortCalls = HashSet<String>()
        sortedExecutions.forEach { exec ->
            if (isCallOptionExecution(exec) &&
                exec.classification == ExecutionClassification.TRADE_OPEN &&
                exec.quantity < 0.0
            ) {
                underlyingsWithShortCalls += exec.underlyingSymbol
            }
        }
        livePositions.forEach { pos ->
            if (pos.category == AssetCategory.OPTION &&
                pos.quantity < BigDecimal.ZERO &&
                isCallOptionPosition(pos)
            ) {
                val parsedOcc = occSymbolFormatter.parse(pos.symbol)
                val rawUnderlying = pos.underlyingSymbol.trim().takeIf { it.isNotEmpty() }
                    ?: parsedOcc?.root
                val underlying = rawUnderlying?.let { SchwabSymbolNormalizer.toDisplaySymbol(it) }
                if (underlying != null) {
                    underlyingsWithShortCalls += underlying
                }
            }
        }

        val leapsLots = mutableListOf<MutableLeapsLot>()
        val shortCycles = mutableListOf<MutableShortCycle>()

        sortedExecutions.forEach { exec ->
            if (!isCallOptionExecution(exec)) return@forEach

            val count = abs(exec.quantity).roundToInt()
            if (count <= 0) return@forEach

            val parsedOcc = occSymbolFormatter.parse(exec.symbol)
            val strike = exec.strike ?: parsedOcc?.strike?.toDouble() ?: 0.0
            val expirationIsoDate = exec.expirationIsoDate ?: parsedOcc?.expiration?.toString().orEmpty()

            when (exec.classification) {
                ExecutionClassification.TRADE_OPEN -> {
                    if (exec.quantity > 0.0) {
                        val tradeDate = Instant.ofEpochMilli(exec.tradeTimeMs).atZone(NY_ZONE).toLocalDate()
                        val expDate = parseLocalDate(expirationIsoDate)
                        val dteAtTrade = expDate?.let { ChronoUnit.DAYS.between(tradeDate, it) }
                        val isLeaps = (dteAtTrade != null && dteAtTrade >= MIN_LEAPS_DTE) ||
                            exec.underlyingSymbol in underlyingsWithShortCalls
                        if (isLeaps) {
                            for (lotIndex in 0 until count) {
                                leapsLots += MutableLeapsLot(
                                    lotId = "${accountHash}_${exec.activityId}_${exec.itemIdx}_${lotIndex}",
                                    accountHash = accountHash,
                                    underlyingSymbol = exec.underlyingSymbol,
                                    optionSymbol = exec.symbol,
                                    strike = strike,
                                    expirationIsoDate = expirationIsoDate,
                                    openTimeMs = exec.tradeTimeMs,
                                    openPrice = exec.price,
                                    openFeePerShare = exec.allocatedFeePerShare,
                                    effectiveEntryDebit = exec.price + exec.allocatedFeePerShare,
                                    isOpen = true,
                                    isPositionSeed = false
                                )
                            }
                        }
                    } else if (exec.quantity < 0.0) {
                        val openNetCredit = exec.price - exec.allocatedFeePerShare
                        for (lotIndex in 0 until count) {
                            shortCycles += MutableShortCycle(
                                cycleId = "${accountHash}_${exec.activityId}_${exec.itemIdx}_${lotIndex}",
                                accountHash = accountHash,
                                underlyingSymbol = exec.underlyingSymbol,
                                optionSymbol = exec.symbol,
                                strike = strike,
                                expirationIsoDate = expirationIsoDate,
                                openTimeMs = exec.tradeTimeMs,
                                openOrderId = exec.orderId,
                                openActivityId = exec.activityId,
                                openPrice = exec.price,
                                openFeePerShare = exec.allocatedFeePerShare,
                                openNetCredit = openNetCredit,
                                status = ShortCycleStatus.OPEN
                            )
                        }
                    }
                }

                ExecutionClassification.TRADE_CLOSE -> {
                    if (exec.quantity > 0.0) {
                        closeOldestOpenShortCycles(
                            shortCycles = shortCycles,
                            optionSymbol = exec.symbol,
                            count = count,
                            targetStatus = ShortCycleStatus.CLOSED,
                            closeTimeMs = exec.tradeTimeMs,
                            closeOrderId = exec.orderId,
                            closeActivityId = exec.activityId,
                            closePrice = exec.price,
                            closeFeePerShare = exec.allocatedFeePerShare
                        )
                    } else if (exec.quantity < 0.0) {
                        closeOldestOpenLeapsLots(
                            leapsLots = leapsLots,
                            optionSymbol = exec.symbol,
                            count = count,
                            closeTimeMs = exec.tradeTimeMs,
                            closePrice = exec.price
                        )
                    }
                }

                ExecutionClassification.EXPIRED_WORTHLESS,
                ExecutionClassification.ASSIGNED -> {
                    val targetShortStatus = if (exec.classification == ExecutionClassification.ASSIGNED) {
                        ShortCycleStatus.ASSIGNED
                    } else {
                        ShortCycleStatus.EXPIRED_WORTHLESS
                    }
                    val hasOpenShort = shortCycles.any {
                        it.status == ShortCycleStatus.OPEN && it.optionSymbol == exec.symbol
                    }
                    val hasOpenLong = leapsLots.any {
                        it.isOpen && it.optionSymbol == exec.symbol
                    }
                    // Closing a short option is normally positive (+1), while closing a long option is negative (-1).
                    // If a broker payload emitted a negative closing amount for a short option with no open long lot,
                    // still close the open short cycle cleanly.
                    val closeShort = if (exec.quantity > 0.0) {
                        hasOpenShort || !hasOpenLong
                    } else {
                        !hasOpenLong && hasOpenShort
                    }

                    if (closeShort) {
                        closeOldestOpenShortCycles(
                            shortCycles = shortCycles,
                            optionSymbol = exec.symbol,
                            count = count,
                            targetStatus = targetShortStatus,
                            closeTimeMs = exec.tradeTimeMs,
                            closeOrderId = exec.orderId,
                            closeActivityId = exec.activityId,
                            closePrice = 0.0,
                            closeFeePerShare = exec.allocatedFeePerShare
                        )
                    } else {
                        closeOldestOpenLeapsLots(
                            leapsLots = leapsLots,
                            optionSymbol = exec.symbol,
                            count = count,
                            closeTimeMs = exec.tradeTimeMs,
                            closePrice = 0.0
                        )
                    }
                }

                ExecutionClassification.POSITION_SEED -> Unit
            }
        }

        // Pre-history LEAPS seeding before short-cycle attribution
        val seededPreHistorySymbols = LinkedHashSet<String>()
        val nowDate = Instant.ofEpochMilli(nowEpochMs).atZone(NY_ZONE).toLocalDate()
        livePositions.forEach { pos ->
            if (pos.category != AssetCategory.OPTION) return@forEach
            if (pos.quantity <= BigDecimal.ZERO) return@forEach
            if (!isCallOptionPosition(pos)) return@forEach

            val liveCount = pos.quantity.toDouble().roundToInt()
            if (liveCount <= 0) return@forEach

            val parsedOcc = occSymbolFormatter.parse(pos.symbol)
            val rawUnderlying = pos.underlyingSymbol.trim().takeIf { it.isNotEmpty() }
                ?: parsedOcc?.root
                ?: pos.symbol.trim()
            val underlyingSymbol = SchwabSymbolNormalizer.toDisplaySymbol(rawUnderlying)
            val strike = pos.strike?.takeIf { it.isFinite() && it > 0.0 }
                ?: parsedOcc?.strike?.toDouble()
                ?: 0.0
            val expirationIsoDate = parseIsoDate(pos.expirationDate)
                ?: parsedOcc?.expiration?.toString()
                ?: ""
            val expDate = parseLocalDate(expirationIsoDate)
            val dteFromNow = pos.daysToExpiration?.toLong()
                ?: expDate?.let { ChronoUnit.DAYS.between(nowDate, it) }

            val isLeapsCandidate = (dteFromNow != null && dteFromNow >= MIN_LEAPS_DTE) ||
                underlyingSymbol in underlyingsWithShortCalls ||
                shortCycles.any { it.underlyingSymbol == underlyingSymbol }
            if (!isLeapsCandidate) return@forEach

            val openSyncedCount = leapsLots.count { it.isOpen && it.optionSymbol == pos.symbol }
            val missingCount = (liveCount - openSyncedCount).coerceAtLeast(0)
            if (missingCount > 0) {
                val avgCost = pos.averageCost.toDouble().takeIf { it.isFinite() } ?: 0.0
                for (idx in 0 until missingCount) {
                    leapsLots += MutableLeapsLot(
                        lotId = "SEED_${accountHash}_${pos.symbol}_${idx}",
                        accountHash = accountHash,
                        underlyingSymbol = underlyingSymbol,
                        optionSymbol = pos.symbol,
                        strike = strike,
                        expirationIsoDate = expirationIsoDate,
                        openTimeMs = 0L,
                        openPrice = avgCost,
                        openFeePerShare = 0.0,
                        effectiveEntryDebit = avgCost,
                        isOpen = true,
                        isPositionSeed = true
                    )
                }
                seededPreHistorySymbols += underlyingSymbol
            }
        }

        val immutableLeapsLots = leapsLots
            .sortedWith(compareBy<MutableLeapsLot>({ it.openTimeMs }, { it.lotId }))
            .map { it.toImmutable() }
        val immutableShortCycles = shortCycles
            .sortedWith(compareBy<MutableShortCycle>({ it.openTimeMs }, { it.openActivityId }, { it.cycleId }))
            .map { it.toImmutable() }

        val leapsById = immutableLeapsLots.associateBy { it.lotId }
        val rollLinks = mutableListOf<PmccRollLink>()
        val linkedLotByCycleId = HashMap<String, String>()
        val boundCyclesByLotId = HashMap<String, MutableList<PmccShortCycle>>()
        val consumedRollSourceCycleIds = HashSet<String>()

        fun bindCycle(cycle: PmccShortCycle, lotId: String, method: AttributionMethod) {
            rollLinks += PmccRollLink(
                accountHash = accountHash,
                shortCycleId = cycle.cycleId,
                leapsLotId = lotId,
                method = method,
                updatedAtEpochMs = nowEpochMs
            )
            linkedLotByCycleId[cycle.cycleId] = lotId
            boundCyclesByLotId.getOrPut(lotId) { mutableListOf() }.add(cycle)
        }

        immutableShortCycles.forEach { cycle ->
            // Tier 1: MANUAL_OVERRIDE
            val manualLotId = existingManualOverrides[cycle.cycleId]
            if (manualLotId != null && manualLotId in leapsById) {
                bindCycle(cycle, manualLotId, AttributionMethod.MANUAL_OVERRIDE)
                return@forEach
            }

            // Tier 2: AUTO_ORDER_LINK (roll transaction closing a prior linked short cycle on same underlying)
            val rollSourceCandidates = immutableShortCycles.filter { prev ->
                prev.cycleId != cycle.cycleId &&
                    prev.underlyingSymbol == cycle.underlyingSymbol &&
                    prev.status != ShortCycleStatus.OPEN &&
                    prev.cycleId in linkedLotByCycleId &&
                    ((cycle.openOrderId != null && prev.closeOrderId == cycle.openOrderId) ||
                        prev.closeActivityId == cycle.openActivityId)
            }
            if (rollSourceCandidates.isNotEmpty()) {
                val chosenSource = rollSourceCandidates.firstOrNull { prev ->
                    val targetLotId = linkedLotByCycleId[prev.cycleId] ?: return@firstOrNull false
                    prev.cycleId !in consumedRollSourceCycleIds &&
                        boundCyclesByLotId[targetLotId].orEmpty().none { cyclesOverlap(it, cycle) }
                } ?: rollSourceCandidates.firstOrNull { it.cycleId !in consumedRollSourceCycleIds }
                    ?: rollSourceCandidates.first()

                val inheritedLotId = linkedLotByCycleId[chosenSource.cycleId]
                if (inheritedLotId != null && inheritedLotId in leapsById) {
                    consumedRollSourceCycleIds += chosenSource.cycleId
                    bindCycle(cycle, inheritedLotId, AttributionMethod.AUTO_ORDER_LINK)
                    return@forEach
                }
            }

            // Tier 3: AUTO_MONOTONIC
            val eligibleLots = immutableLeapsLots.filter { lot ->
                lot.underlyingSymbol == cycle.underlyingSymbol &&
                    lot.expirationIsoDate.isNotEmpty() &&
                    cycle.expirationIsoDate.isNotEmpty() &&
                    lot.expirationIsoDate > cycle.expirationIsoDate &&
                    lot.openTimeMs <= cycle.openTimeMs &&
                    (lot.closeTimeMs == null || lot.closeTimeMs >= cycle.openTimeMs) &&
                    boundCyclesByLotId[lot.lotId].orEmpty().none { cyclesOverlap(it, cycle) }
            }

            val bestLot = eligibleLots.minWithOrNull(
                compareBy<PmccLeapsLot>(
                    { if (it.strike <= cycle.strike) 0 else 1 },
                    { if (it.isOpen) 0 else 1 },
                    { it.openTimeMs },
                    { it.lotId }
                )
            )

            if (bestLot != null) {
                bindCycle(cycle, bestLot.lotId, AttributionMethod.AUTO_MONOTONIC)
            }
        }

        val linkedCycleIds = linkedLotByCycleId.keys
        val unlinkedShortCycles = immutableShortCycles.filter { it.cycleId !in linkedCycleIds }

        val cyclesById = immutableShortCycles.associateBy { it.cycleId }
        val closedRollCreditsByLongSymbol = LinkedHashMap<String, Double>()
        immutableLeapsLots
            .filter { it.isOpen }
            .groupBy { it.optionSymbol }
            .forEach { (optionSymbol, openLots) ->
                val openLeapsCount = openLots.size
                if (openLeapsCount <= 0) return@forEach
                val openLotIds = openLots.mapTo(HashSet()) { it.lotId }
                val linkedClosedCycles = rollLinks.mapNotNull { link ->
                    if (link.leapsLotId !in openLotIds) return@mapNotNull null
                    val cycle = cyclesById[link.shortCycleId] ?: return@mapNotNull null
                    if (cycle.status == ShortCycleStatus.OPEN) return@mapNotNull null
                    cycle
                }
                if (linkedClosedCycles.isEmpty()) return@forEach

                val totalClosedPnl = linkedClosedCycles.sumOf { it.realizedCyclePnl }
                val perContractCredit = totalClosedPnl / openLeapsCount.toDouble()
                if (perContractCredit.isFinite()) {
                    closedRollCreditsByLongSymbol[optionSymbol] = perContractCredit
                }
            }

        return PmccLedgerReplayResult(
            leapsLots = immutableLeapsLots,
            shortCycles = immutableShortCycles,
            rollLinks = rollLinks,
            closedRollCreditsByLongSymbol = closedRollCreditsByLongSymbol,
            unlinkedShortCycles = unlinkedShortCycles,
            seededPreHistorySymbols = seededPreHistorySymbols
        )
    }

    private fun closeOldestOpenShortCycles(
        shortCycles: List<MutableShortCycle>,
        optionSymbol: String,
        count: Int,
        targetStatus: ShortCycleStatus,
        closeTimeMs: Long,
        closeOrderId: Long?,
        closeActivityId: Long,
        closePrice: Double,
        closeFeePerShare: Double
    ) {
        var remaining = count
        for (cycle in shortCycles) {
            if (remaining <= 0) break
            if (cycle.status == ShortCycleStatus.OPEN && cycle.optionSymbol == optionSymbol) {
                cycle.status = targetStatus
                cycle.closeTimeMs = closeTimeMs
                cycle.closeOrderId = closeOrderId
                cycle.closeActivityId = closeActivityId
                cycle.closePrice = closePrice
                cycle.closeFeePerShare = closeFeePerShare
                cycle.realizedCyclePnl = cycle.openNetCredit - closePrice - closeFeePerShare
                remaining--
            }
        }
    }

    private fun closeOldestOpenLeapsLots(
        leapsLots: List<MutableLeapsLot>,
        optionSymbol: String,
        count: Int,
        closeTimeMs: Long,
        closePrice: Double
    ) {
        var remaining = count
        for (lot in leapsLots) {
            if (remaining <= 0) break
            if (lot.isOpen && lot.optionSymbol == optionSymbol) {
                lot.isOpen = false
                lot.closeTimeMs = closeTimeMs
                lot.closePrice = closePrice
                remaining--
            }
        }
    }

    private fun cyclesOverlap(a: PmccShortCycle, b: PmccShortCycle): Boolean {
        if (a.closeTimeMs != null && a.closeTimeMs <= b.openTimeMs) return false
        if (b.closeTimeMs != null && b.closeTimeMs <= a.openTimeMs) return false
        return true
    }

    private fun isFeeItem(item: TransferItemDto): Boolean =
        !item.feeType.isNullOrBlank()

    private fun isCurrencyItem(item: TransferItemDto): Boolean =
        item.instrument?.assetType?.trim()?.uppercase() == ASSET_CURRENCY

    private fun isCallOptionExecution(exec: NormalizedBrokerExecution): Boolean {
        if (!exec.assetType.equals(ASSET_OPTION, ignoreCase = true)) return false
        return exec.putCall?.equals(PUT_CALL_CALL, ignoreCase = true) == true ||
            occSymbolFormatter.parse(exec.symbol)?.isCall == true
    }

    private fun isCallOptionPosition(pos: Position): Boolean {
        if (pos.category != AssetCategory.OPTION) return false
        return pos.isCall == true || occSymbolFormatter.parse(pos.symbol)?.isCall == true
    }

    private fun parseSchwabTimestampMs(raw: String?): Long? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return runCatching { Instant.parse(text).toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text).toInstant().toEpochMilli() }.getOrNull()
            ?: runCatching { OffsetDateTime.parse(text, SCHWAB_FLEX_OFFSET_FORMATTER).toInstant().toEpochMilli() }.getOrNull()
    }

    private fun parseIsoDate(raw: String?): String? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length < 10) return null
        val prefix = trimmed.substring(0, 10)
        return runCatching { LocalDate.parse(prefix).toString() }.getOrNull()
    }

    private fun parseLocalDate(raw: String?): LocalDate? {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.length < 10) return null
        return runCatching { LocalDate.parse(trimmed.substring(0, 10)) }.getOrNull()
    }

    private data class ParsedTransaction(
        val tx: TransactionDto,
        val txType: String,
        val tradeTimeMs: Long
    )

    private data class EquityRdLeg(
        val activityId: Long,
        val orderId: Long?,
        val tradeTimeMs: Long,
        val underlyingSymbol: String,
        val absShares: Double
    )

    private data class MutableLeapsLot(
        val lotId: String,
        val accountHash: String,
        val underlyingSymbol: String,
        val optionSymbol: String,
        val strike: Double,
        val expirationIsoDate: String,
        val openTimeMs: Long,
        val openPrice: Double,
        val openFeePerShare: Double,
        val effectiveEntryDebit: Double,
        var isOpen: Boolean,
        var closeTimeMs: Long? = null,
        var closePrice: Double? = null,
        val isPositionSeed: Boolean = false
    ) {
        fun toImmutable(): PmccLeapsLot = PmccLeapsLot(
            lotId = lotId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            effectiveEntryDebit = effectiveEntryDebit,
            isOpen = isOpen,
            closeTimeMs = closeTimeMs,
            closePrice = closePrice,
            isPositionSeed = isPositionSeed
        )
    }

    private data class MutableShortCycle(
        val cycleId: String,
        val accountHash: String,
        val underlyingSymbol: String,
        val optionSymbol: String,
        val strike: Double,
        val expirationIsoDate: String,
        val openTimeMs: Long,
        val openOrderId: Long?,
        val openActivityId: Long,
        val openPrice: Double,
        val openFeePerShare: Double,
        val openNetCredit: Double,
        var status: ShortCycleStatus,
        var closeTimeMs: Long? = null,
        var closeOrderId: Long? = null,
        var closeActivityId: Long? = null,
        var closePrice: Double? = null,
        var closeFeePerShare: Double = 0.0,
        var realizedCyclePnl: Double = 0.0
    ) {
        fun toImmutable(): PmccShortCycle = PmccShortCycle(
            cycleId = cycleId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openOrderId = openOrderId,
            openActivityId = openActivityId,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            openNetCredit = openNetCredit,
            status = status,
            closeTimeMs = closeTimeMs,
            closeOrderId = closeOrderId,
            closeActivityId = closeActivityId,
            closePrice = closePrice,
            closeFeePerShare = closeFeePerShare,
            realizedCyclePnl = realizedCyclePnl
        )
    }

    companion object {
        private const val TX_TYPE_TRADE = "TRADE"
        private const val TX_TYPE_RECEIVE_AND_DELIVER = "RECEIVE_AND_DELIVER"
        private const val ASSET_OPTION = "OPTION"
        private const val ASSET_EQUITY = "EQUITY"
        private const val ASSET_CURRENCY = "CURRENCY"
        private const val PUT_CALL_CALL = "CALL"
        private const val PUT_CALL_PUT = "PUT"
        private const val EFFECT_OPENING = "OPENING"
        private const val EFFECT_CLOSING = "CLOSING"
        private const val DEFAULT_OPTION_MULTIPLIER = 100.0
        private const val MIN_LEAPS_DTE = 90L
        private const val EPSILON = 1e-9
        private const val SHARE_MATCH_TOLERANCE = 1e-3

        private val IGNORED_STATUSES = setOf("CANCELED", "CANCELLED", "REJECTED", "VOID")
        private val NY_ZONE: ZoneId = ZoneId.of("America/New_York")

        private val EXECUTION_COMPARATOR = compareBy<NormalizedBrokerExecution>(
            { it.tradeTimeMs },
            { it.activityId },
            { it.itemIdx }
        )

        private val SCHWAB_FLEX_OFFSET_FORMATTER: DateTimeFormatter = DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .optionalStart()
            .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
            .optionalEnd()
            .appendOffset("+HHMM", "Z")
            .toFormatter()
    }
}
