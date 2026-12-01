package com.schwabquant.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pmcc_leaps_lots",
    indices = [
        Index(value = ["accountHash"]),
        Index(value = ["optionSymbol"])
    ]
)
data class PmccLeapsLotEntity(
    @PrimaryKey val lotId: String,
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
