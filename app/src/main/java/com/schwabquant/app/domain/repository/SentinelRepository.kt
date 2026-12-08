package com.schwabquant.app.domain.repository

import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierState
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import kotlinx.coroutines.flow.Flow
import java.math.BigDecimal

interface SentinelRepository {
    fun observeRules(): Flow<List<SentinelRule>>
    fun observeArmedRules(): Flow<List<SentinelRule>>
    fun observeActiveRules(): Flow<List<SentinelRule>> = observeArmedRules()
    suspend fun getRuleById(ruleId: Long): SentinelRule?
    suspend fun getArmedRulesOnce(): List<SentinelRule>
    suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule>
    suspend fun upsertRule(rule: SentinelRule): Long
    suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus)
    suspend fun updateRuleStatusWithNote(
        ruleId: Long,
        status: SentinelRuleStatus,
        note: String?,
        lastSubmittedOrderId: String? = null
    )
    suspend fun updateChandelierStateAndTrigger(
        ruleId: Long,
        state: ChandelierState,
        lastProcessedBarEpochSeconds: Long?,
        lastSyncedTriggerPrice: Double?,
        newTriggerPrice: BigDecimal?
    ): Int = 0
    suspend fun rearmChandelierRule(
        ruleId: Long,
        restoredPhase: ChandelierPhase
    ): Int = 0
    suspend fun disarmAllRules(
        executionMode: ExecutionMode,
        note: String = "Disarmed by user"
    )
    suspend fun deleteRule(ruleId: Long)
    suspend fun recordAuditEvent(
        category: String,
        severity: String,
        symbol: String?,
        executionMode: String,
        message: String,
        metadataJson: String? = null
    )
}
