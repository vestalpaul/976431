package com.schwabquant.app.domain.model

enum class ExecutionClassification {
    TRADE_OPEN,
    TRADE_CLOSE,
    EXPIRED_WORTHLESS,
    ASSIGNED,
    POSITION_SEED
}

enum class ShortCycleStatus {
    OPEN,
    CLOSED,
    EXPIRED_WORTHLESS,
    ASSIGNED
}

enum class AttributionMethod {
    MANUAL_OVERRIDE,
    AUTO_ORDER_LINK,
    AUTO_MONOTONIC
}

data class NormalizedBrokerExecution(
    val accountHash: String,
    val activityId: Long,
    val itemIdx: Int,
    val tradeTimeMs: Long,
    val txType: String,
    val classification: ExecutionClassification,
    val orderId: Long?,
    val underlyingSymbol: String,
    val symbol: String,
    val assetType: String,
    val putCall: String?,
    val strike: Double?,
    val expirationIsoDate: String?,
    val quantity: Double,
    val price: Double,
    val allocatedFeeDollars: Double,
    val allocatedFeePerShare: Double,
    val positionEffect: String?
)

data class PmccLeapsLot(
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
    val isOpen: Boolean,
    val closeTimeMs: Long? = null,
    val closePrice: Double? = null,
    val isPositionSeed: Boolean = false
)

data class PmccShortCycle(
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
    val status: ShortCycleStatus,
    val closeTimeMs: Long? = null,
    val closeOrderId: Long? = null,
    val closeActivityId: Long? = null,
    val closePrice: Double? = null,
    val closeFeePerShare: Double = 0.0,
    val realizedCyclePnl: Double = 0.0
)

data class PmccRollLink(
    val accountHash: String,
    val shortCycleId: String,
    val leapsLotId: String,
    val method: AttributionMethod,
    val updatedAtEpochMs: Long
)

data class PmccLedgerReplayResult(
    val leapsLots: List<PmccLeapsLot>,
    val shortCycles: List<PmccShortCycle>,
    val rollLinks: List<PmccRollLink>,
    val closedRollCreditsByLongSymbol: Map<String, Double>,
    val unlinkedShortCycles: List<PmccShortCycle>,
    val seededPreHistorySymbols: Set<String>
)

data class PmccLedgerSummary(
    val accountHash: String,
    val lastSyncEpochMs: Long?,
    val lastStatus: String,
    val leapsLots: List<PmccLeapsLot>,
    val shortCycles: List<PmccShortCycle>,
    val rollLinks: List<PmccRollLink>,
    val closedRollCreditsByLongSymbol: Map<String, Double>,
    val seededPreHistorySymbols: Set<String>
)
