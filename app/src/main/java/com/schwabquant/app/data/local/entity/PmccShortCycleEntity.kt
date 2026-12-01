package com.schwabquant.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pmcc_short_cycles",
    indices = [
        Index(value = ["accountHash"]),
        Index(value = ["underlyingSymbol"])
    ]
)
data class PmccShortCycleEntity(
    @PrimaryKey val cycleId: String,
    val accountHash: String,
    val underlyingSymbol: String,
    val optionSymbol: String,
    val strike: Double,
    val expirationIsoDate: String,
    val openTimeMs: Long,
    val openOrderId: Long? = null,
    val openActivityId: Long,
    val openPrice: Double,
    val openFeePerShare: Double,
    val openNetCredit: Double,
    val status: String,
    val closeTimeMs: Long? = null,
    val closeOrderId: Long? = null,
    val closeActivityId: Long? = null,
    val closePrice: Double? = null,
    val closeFeePerShare: Double = 0.0,
    val realizedCyclePnl: Double = 0.0
)
