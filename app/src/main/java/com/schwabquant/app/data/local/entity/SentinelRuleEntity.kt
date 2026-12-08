package com.schwabquant.app.data.local.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "sentinel_rules",
    indices = [
        Index(value = ["symbol"]),
        Index(value = ["status"])
    ]
)
data class SentinelRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val symbol: String,
    val assetType: String,
    val ruleType: String,
    val triggerPrice: String,
    val limitOffsetCents: Int = 0,
    val quantity: Int,
    val session: String,
    @ColumnInfo(name = "antiStopHuntSeconds")
    val holdSeconds: Int = 15,
    val status: String,
    val isShadowMode: Boolean = true,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    @ColumnInfo(defaultValue = "0.35")
    val slippageCollarPct: Double = 0.35,
    @ColumnInfo(defaultValue = "3")
    val minConsecutiveTicks: Int = 3,
    @ColumnInfo(defaultValue = "1.5")
    val maxSpreadPct: Double = 1.5,
    @ColumnInfo(defaultValue = "0.0")
    val sweepBufferPct: Double = 0.0,
    @ColumnInfo(defaultValue = "10")
    val antiKnifeLookbackMinutes: Int = 10,
    @ColumnInfo(defaultValue = "0.25")
    val antiKnifeBouncePct: Double = 0.25,
    @ColumnInfo(defaultValue = "0")
    val isShortPosition: Boolean = false,
    val lastTriggerNote: String? = null,
    val lastSubmittedOrderId: String? = null,
    @ColumnInfo(defaultValue = "NONE")
    val trailingMode: String = "NONE",
    @ColumnInfo(defaultValue = "NULL")
    val chandelierTimeframe: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierConfigJson: String? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierEntryPrice: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierInitialStop: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierEntryEpochSeconds: Long? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierAtr: Double? = null,
    @ColumnInfo(defaultValue = "0")
    val chandelierAtrReady: Boolean = false,
    @ColumnInfo(defaultValue = "0")
    val chandelierTrWarmupCount: Int = 0,
    @ColumnInfo(defaultValue = "0.0")
    val chandelierTrWarmupSum: Double = 0.0,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierPrevSettledClose: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierEmaRef: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierAnchorExtreme: Double? = null,
    @ColumnInfo(defaultValue = "0.0")
    val chandelierPeakR: Double = 0.0,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierActiveK: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierRawCandidateStop: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierActiveStop: Double? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierPhase: String? = null,
    @ColumnInfo(defaultValue = "0")
    val chandelierBarsProcessed: Int = 0,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierLastProcessedBarEpochSeconds: Long? = null,
    @ColumnInfo(defaultValue = "NULL")
    val chandelierLastSyncedTriggerPrice: Double? = null
)
