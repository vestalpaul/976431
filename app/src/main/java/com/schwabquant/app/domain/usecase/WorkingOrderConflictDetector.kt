package com.schwabquant.app.domain.usecase

import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.SchwabOrderStatuses
import com.schwabquant.app.domain.model.WorkingOrder

/**
 * Pure-JVM working-order conflict detector shared by `SentinelExecutionStateMachine`,
 * `OrderSubmissionCoordinator`, and `OrderRepositoryImpl`.
 *
 * Preserves exact C-3 equity + OCO conflict detection (leaving open option / multi-leg option
 * orders on the same underlying untouched during automated equity exits) while additionally
 * detecting single-leg and multi-leg option conflicts on full order tickets.
 */
object WorkingOrderConflictDetector {

    val MULTI_LEG_OPTION_STRATEGIES: Set<String> = setOf(
        "DIAGONAL",
        "VERTICAL",
        "CALENDAR",
        "IRON_CONDOR",
        "STRANGLE",
        "STRADDLE",
        "BUTTERFLY",
        "CONDOR",
        "CUSTOM"
    )

    private val OCC_SYMBOL_REGEX = Regex("""^([A-Z0-9./]{1,6})\s*([0-9]{6})([CP])([0-9]{8})$""")
    private val MULTI_SPACE_REGEX = Regex("""\s+""")

    fun isOccOptionSymbol(symbol: String): Boolean {
        val trimmed = symbol.trim().uppercase()
        if (trimmed.isEmpty()) return false
        return OCC_SYMBOL_REGEX.matches(trimmed)
    }

    fun isEquityOrOcoWorkingOrder(order: WorkingOrder): Boolean {
        val normalizedAssetType = order.assetType.trim()
        val normalizedStrategy = order.strategyType.trim().uppercase()
        val isEquityOrOcoAsset =
            normalizedAssetType.equals(AssetCategory.EQUITY.name, ignoreCase = true) ||
                normalizedAssetType.equals("OCO", ignoreCase = true)
        return !order.hasOptionLegs &&
            order.hasEquityLegs &&
            isEquityOrOcoAsset &&
            normalizedStrategy !in MULTI_LEG_OPTION_STRATEGIES &&
            !isOccOptionSymbol(order.symbol) &&
            order.legSymbols.none { isOccOptionSymbol(it) }
    }

    /**
     * Exact C-3 equity + OCO conflict detection preserving open OPTION / multi-leg option orders
     * on the same underlying.
     */
    fun findConflictingEquityOrders(
        workingOrders: List<WorkingOrder>,
        targetEquitySymbols: Set<String>,
        excludedOrderId: String? = null
    ): List<WorkingOrder> {
        val normalizedTargets = targetEquitySymbols
            .map { SchwabSymbolNormalizer.toDisplaySymbol(it) }
            .filter { it.isNotBlank() }
            .toSet()
        if (normalizedTargets.isEmpty()) return emptyList()

        val cleanExcludedId = excludedOrderId?.trim()?.takeIf { it.isNotEmpty() }
        val matched = LinkedHashMap<String, WorkingOrder>()
        for (order in workingOrders) {
            val cleanOrderId = order.orderId.trim()
            if (cleanExcludedId != null && cleanOrderId == cleanExcludedId) continue
            if (order.status.trim().uppercase() !in SchwabOrderStatuses.ACTIVE_WORKING_STATUSES) continue
            if (!isEquityOrOcoWorkingOrder(order)) continue

            val orderSymbols = order.legSymbols.ifEmpty { setOf(order.symbol) }
            val matchesTarget = orderSymbols.any { sym ->
                SchwabSymbolNormalizer.toDisplaySymbol(sym) in normalizedTargets
            }
            if (matchesTarget) {
                matched.putIfAbsent(cleanOrderId.ifEmpty { order.toString() }, order)
            }
        }
        return matched.values.toList()
    }

    /**
     * Full ticket conflict detector for `OrderSubmissionCoordinator` / `OrderTicketViewModel`:
     * - Inspects all legs across `ticket.legs + ticket.childOrders.flatMap { it.legs }`.
     * - Equity legs match active EQUITY/OCO working orders via `findConflictingEquityOrders`.
     * - Option legs (single-leg or multi-leg) match active option working orders whose normalized
     *   option leg symbols overlap any target option leg symbol.
     * - Deduplicates results by `orderId` preserving input order.
     */
    fun findConflictsForTicket(
        workingOrders: List<WorkingOrder>,
        ticket: OrderTicket,
        excludedOrderId: String? = null
    ): List<WorkingOrder> {
        if (workingOrders.isEmpty()) return emptyList()
        val allLegs = ticket.legs + ticket.childOrders.flatMap { it.legs }
        if (allLegs.isEmpty()) return emptyList()

        val targetEquitySymbols = LinkedHashSet<String>()
        val targetOptionSymbols = LinkedHashSet<String>()
        for (leg in allLegs) {
            val isOptionLeg = leg.category == AssetCategory.OPTION || isOccOptionSymbol(leg.symbol)
            if (isOptionLeg) {
                val normalizedOpt = normalizeOptionSymbol(leg.symbol)
                if (normalizedOpt.isNotEmpty()) {
                    targetOptionSymbols += normalizedOpt
                }
            } else if (leg.category == AssetCategory.EQUITY) {
                val normalizedEq = SchwabSymbolNormalizer.toDisplaySymbol(leg.symbol)
                if (normalizedEq.isNotBlank()) {
                    targetEquitySymbols += normalizedEq
                }
            }
        }

        val equityConflicts = findConflictingEquityOrders(
            workingOrders = workingOrders,
            targetEquitySymbols = targetEquitySymbols,
            excludedOrderId = excludedOrderId
        )
        val optionConflicts = findConflictingOptionOrders(
            workingOrders = workingOrders,
            targetOptionSymbols = targetOptionSymbols,
            excludedOrderId = excludedOrderId
        )

        if (optionConflicts.isEmpty()) return equityConflicts
        if (equityConflicts.isEmpty()) return optionConflicts

        val equitySet = equityConflicts.toHashSet()
        val optionSet = optionConflicts.toHashSet()
        val merged = LinkedHashMap<String, WorkingOrder>()
        for (order in workingOrders) {
            if (order in equitySet || order in optionSet) {
                val key = order.orderId.trim().ifEmpty { order.toString() }
                merged.putIfAbsent(key, order)
            }
        }
        return merged.values.toList()
    }

    private fun findConflictingOptionOrders(
        workingOrders: List<WorkingOrder>,
        targetOptionSymbols: Set<String>,
        excludedOrderId: String?
    ): List<WorkingOrder> {
        if (targetOptionSymbols.isEmpty()) return emptyList()
        val cleanExcludedId = excludedOrderId?.trim()?.takeIf { it.isNotEmpty() }
        val matched = LinkedHashMap<String, WorkingOrder>()
        for (order in workingOrders) {
            val cleanOrderId = order.orderId.trim()
            if (cleanExcludedId != null && cleanOrderId == cleanExcludedId) continue
            if (order.status.trim().uppercase() !in SchwabOrderStatuses.ACTIVE_WORKING_STATUSES) continue
            if (!isOptionWorkingOrder(order)) continue

            val candidateSymbols = buildSet {
                addAll(order.legSymbols)
                if (order.legSymbols.isEmpty() || isOccOptionSymbol(order.symbol)) {
                    add(order.symbol)
                }
            }
            val matchesTarget = candidateSymbols.any { sym ->
                val normalized = normalizeOptionSymbol(sym)
                normalized.isNotEmpty() && normalized in targetOptionSymbols
            }
            if (matchesTarget) {
                matched.putIfAbsent(cleanOrderId.ifEmpty { order.toString() }, order)
            }
        }
        return matched.values.toList()
    }

    private fun isOptionWorkingOrder(order: WorkingOrder): Boolean {
        val normalizedAssetType = order.assetType.trim()
        val normalizedStrategy = order.strategyType.trim().uppercase()
        return order.hasOptionLegs ||
            normalizedAssetType.equals(AssetCategory.OPTION.name, ignoreCase = true) ||
            normalizedStrategy in MULTI_LEG_OPTION_STRATEGIES ||
            isOccOptionSymbol(order.symbol) ||
            order.legSymbols.any { isOccOptionSymbol(it) }
    }

    internal fun normalizeOptionSymbol(symbol: String): String {
        val trimmed = symbol.trim().uppercase()
        if (trimmed.isEmpty()) return ""
        val match = OCC_SYMBOL_REGEX.matchEntire(trimmed)
        if (match != null) {
            val root = SchwabSymbolNormalizer.toDisplaySymbol(match.groupValues[1])
            val expiry = match.groupValues[2]
            val right = match.groupValues[3]
            val strike = match.groupValues[4]
            return "${root.padEnd(6, ' ')}$expiry$right$strike"
        }
        return trimmed.replace(MULTI_SPACE_REGEX, " ")
    }
}
