package com.schwabquant.app.data.local.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.schwabquant.app.data.local.entity.PmccBrokerExecutionEntity
import com.schwabquant.app.data.local.entity.PmccLeapsLotEntity
import com.schwabquant.app.data.local.entity.PmccLedgerSyncStateEntity
import com.schwabquant.app.data.local.entity.PmccRollLinkEntity
import com.schwabquant.app.data.local.entity.PmccShortCycleEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PmccLedgerDao {

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertExecutionsIgnore(items: List<PmccBrokerExecutionEntity>): List<Long>

    @Query("SELECT * FROM pmcc_broker_executions WHERE accountHash = :accountHash ORDER BY tradeTimeMs ASC, activityId ASC, itemIdx ASC")
    suspend fun getExecutionsForAccount(accountHash: String): List<PmccBrokerExecutionEntity>

    @Query("SELECT * FROM pmcc_leaps_lots WHERE accountHash = :accountHash ORDER BY openTimeMs ASC, lotId ASC")
    fun observeLeapsLots(accountHash: String): Flow<List<PmccLeapsLotEntity>>

    @Query("SELECT * FROM pmcc_leaps_lots WHERE accountHash = :accountHash ORDER BY openTimeMs ASC, lotId ASC")
    suspend fun getLeapsLotsSnapshot(accountHash: String): List<PmccLeapsLotEntity>

    @Query("SELECT * FROM pmcc_short_cycles WHERE accountHash = :accountHash ORDER BY openTimeMs ASC, openActivityId ASC, cycleId ASC")
    fun observeShortCycles(accountHash: String): Flow<List<PmccShortCycleEntity>>

    @Query("SELECT * FROM pmcc_short_cycles WHERE accountHash = :accountHash ORDER BY openTimeMs ASC, openActivityId ASC, cycleId ASC")
    suspend fun getShortCyclesSnapshot(accountHash: String): List<PmccShortCycleEntity>

    @Query("SELECT * FROM pmcc_roll_links WHERE accountHash = :accountHash")
    fun observeRollLinks(accountHash: String): Flow<List<PmccRollLinkEntity>>

    @Query("SELECT * FROM pmcc_roll_links WHERE accountHash = :accountHash")
    suspend fun getRollLinksSnapshot(accountHash: String): List<PmccRollLinkEntity>

    @Query("SELECT * FROM pmcc_roll_links WHERE accountHash = :accountHash AND method = 'MANUAL_OVERRIDE'")
    suspend fun getManualOverrideLinks(accountHash: String): List<PmccRollLinkEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRollLink(link: PmccRollLinkEntity)

    @Query("DELETE FROM pmcc_roll_links WHERE shortCycleId = :shortCycleId")
    suspend fun deleteRollLink(shortCycleId: String)

    @Query("DELETE FROM pmcc_leaps_lots WHERE accountHash = :accountHash")
    suspend fun deleteLeapsLotsForAccount(accountHash: String)

    @Query("DELETE FROM pmcc_short_cycles WHERE accountHash = :accountHash")
    suspend fun deleteShortCyclesForAccount(accountHash: String)

    @Query("DELETE FROM pmcc_roll_links WHERE accountHash = :accountHash AND method != 'MANUAL_OVERRIDE'")
    suspend fun deleteAutoRollLinksForAccount(accountHash: String)

    @Query("DELETE FROM pmcc_roll_links WHERE accountHash = :accountHash")
    suspend fun deleteAllRollLinksForAccount(accountHash: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertLeapsLots(lots: List<PmccLeapsLotEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertShortCycles(cycles: List<PmccShortCycleEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRollLinks(links: List<PmccRollLinkEntity>)

    @Transaction
    suspend fun replaceDerivedLedgerPreservingOverrides(
        accountHash: String,
        leapsLots: List<PmccLeapsLotEntity>,
        shortCycles: List<PmccShortCycleEntity>,
        rollLinks: List<PmccRollLinkEntity>
    ) {
        deleteLeapsLotsForAccount(accountHash)
        deleteShortCyclesForAccount(accountHash)
        deleteAutoRollLinksForAccount(accountHash)
        if (leapsLots.isNotEmpty()) {
            upsertLeapsLots(leapsLots)
        }
        if (shortCycles.isNotEmpty()) {
            upsertShortCycles(shortCycles)
        }
        if (rollLinks.isNotEmpty()) {
            upsertRollLinks(rollLinks)
        }
    }

    @Query("SELECT * FROM pmcc_ledger_sync_state WHERE accountHash = :accountHash LIMIT 1")
    fun observeSyncState(accountHash: String): Flow<PmccLedgerSyncStateEntity?>

    @Query("SELECT * FROM pmcc_ledger_sync_state WHERE accountHash = :accountHash LIMIT 1")
    suspend fun getSyncState(accountHash: String): PmccLedgerSyncStateEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncState(state: PmccLedgerSyncStateEntity)
}
