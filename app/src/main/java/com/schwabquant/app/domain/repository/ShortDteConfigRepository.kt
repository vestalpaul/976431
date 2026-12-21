package com.schwabquant.app.domain.repository

import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import kotlinx.coroutines.flow.StateFlow

interface ShortDteConfigRepository {
    val profiles: StateFlow<List<ShortDteStrategyProfile>>

    val activeProfile: StateFlow<ShortDteStrategyProfile>

    suspend fun setActiveProfile(id: String): Result<ShortDteStrategyProfile>

    suspend fun upsertCustomProfile(profile: ShortDteStrategyProfile): Result<ShortDteStrategyProfile>

    suspend fun importProfileJson(
        name: String,
        rawConfigJson: String,
        id: String? = null
    ): Result<ShortDteStrategyProfile>

    suspend fun exportProfileJson(id: String): Result<String>

    suspend fun resetBuiltInPresets(): Result<Unit>

    suspend fun deleteCustomProfile(id: String): Result<Unit>
}
