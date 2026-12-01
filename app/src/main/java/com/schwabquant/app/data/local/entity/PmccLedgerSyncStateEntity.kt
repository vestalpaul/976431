package com.schwabquant.app.data.local.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "pmcc_ledger_sync_state")
data class PmccLedgerSyncStateEntity(
    @PrimaryKey val accountHash: String,
    val lastSyncEpochMs: Long? = null,
    val lastSuccessEpochMs: Long? = null,
    val lastStatus: String,
    val lastError: String? = null,
    val seededPreHistorySymbolsCsv: String = ""
)
