package com.schwabquant.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pmcc_broker_executions",
    indices = [
        Index(value = ["accountHash", "activityId", "itemIdx"], unique = true),
        Index(value = ["accountHash"])
    ]
)
data class PmccBrokerExecutionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val accountHash: String,
    val activityId: Long,
    val itemIdx: Int,
    val tradeTimeMs: Long,
    val txType: String,
    val classification: String,
    val orderId: Long? = null,
    val underlyingSymbol: String,
    val symbol: String,
    val assetType: String,
    val putCall: String? = null,
    val strike: Double? = null,
    val expirationIsoDate: String? = null,
    val quantity: Double,
    val price: Double,
    val allocatedFeeDollars: Double,
    val allocatedFeePerShare: Double,
    val positionEffect: String? = null
)
