package com.schwabquant.app.domain.repository

import com.schwabquant.app.domain.model.PmccLedgerSummary
import com.schwabquant.app.domain.model.Position
import kotlinx.coroutines.flow.Flow

interface PmccLedgerRepository {
    fun observeLedgerSummary(accountHash: String): Flow<PmccLedgerSummary>

    suspend fun getClosedRollCreditsByLongSymbol(accountHash: String): Map<String, Double>

    suspend fun getLedgerSummarySnapshot(accountHash: String): PmccLedgerSummary

    suspend fun syncFromSchwab(
        accountHash: String,
        livePositions: List<Position> = emptyList(),
        forceBackfill: Boolean = false
    ): Result<PmccLedgerSummary>

    suspend fun rebuildLedgerFromRaw(
        accountHash: String,
        livePositions: List<Position> = emptyList()
    ): Result<PmccLedgerSummary>

    suspend fun assignManualRollLink(
        accountHash: String,
        shortCycleId: String,
        leapsLotId: String,
        livePositions: List<Position> = emptyList()
    ): Result<PmccLedgerSummary>
}
