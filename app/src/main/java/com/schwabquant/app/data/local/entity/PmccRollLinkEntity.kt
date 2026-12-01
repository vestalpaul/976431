package com.schwabquant.app.data.local.entity

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "pmcc_roll_links",
    indices = [
        Index(value = ["accountHash", "shortCycleId"], unique = true),
        Index(value = ["leapsLotId"])
    ]
)
data class PmccRollLinkEntity(
    @PrimaryKey val shortCycleId: String,
    val accountHash: String,
    val leapsLotId: String,
    val method: String,
    val updatedAtEpochMs: Long
)
