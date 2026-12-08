package com.schwabquant.app.domain.repository

import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import kotlinx.coroutines.flow.StateFlow

interface CustomThinkScriptRepository {
    val studies: StateFlow<List<CustomThinkScriptStudy>>

    suspend fun upsertStudy(study: CustomThinkScriptStudy): Result<CustomThinkScriptStudy>

    suspend fun setStudyEnabled(id: String, enabled: Boolean): Result<Unit>

    suspend fun updateInputOverrides(id: String, overrides: Map<String, String>): Result<Unit>

    suspend fun deleteStudy(id: String): Result<Unit>
}
