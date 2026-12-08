package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierState
import com.schwabquant.app.core.quant.chandelier.ChandelierStateSerializer
import com.schwabquant.app.core.quant.chandelier.ExtensionGuardMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.data.local.dao.AuditLogDao
import com.schwabquant.app.data.local.dao.SentinelRuleDao
import com.schwabquant.app.data.local.entity.AuditLogEntity
import com.schwabquant.app.data.local.entity.SentinelRuleEntity
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.SentinelTrailingMode
import com.schwabquant.app.domain.model.TradingSession
import com.schwabquant.app.domain.repository.SentinelRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class SentinelRepositoryImpl @Inject constructor(
    private val sentinelRuleDao: SentinelRuleDao,
    private val auditLogDao: AuditLogDao
) : SentinelRepository {

    override fun observeRules(): Flow<List<SentinelRule>> =
        sentinelRuleDao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override fun observeArmedRules(): Flow<List<SentinelRule>> =
        sentinelRuleDao.observeArmed().map { rows -> rows.map { it.toDomain() } }

    override fun observeActiveRules(): Flow<List<SentinelRule>> =
        sentinelRuleDao.observeActive().map { rows -> rows.map { it.toDomain() } }

    override suspend fun getRuleById(ruleId: Long): SentinelRule? =
        sentinelRuleDao.getById(ruleId)?.toDomain()

    override suspend fun getArmedRulesOnce(): List<SentinelRule> =
        sentinelRuleDao.getArmedOnce().map { it.toDomain() }

    override suspend fun getRulesByStatus(status: SentinelRuleStatus): List<SentinelRule> =
        sentinelRuleDao.getByStatus(status.name).map { it.toDomain() }

    override suspend fun upsertRule(rule: SentinelRule): Long {
        val now = System.currentTimeMillis()
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(rule.symbol)
        val safeSlippageCollarPct = rule.slippageCollarPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.35
        val safeMaxSpreadPct = rule.maxSpreadPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 1.5
        val safeSweepBufferPct = rule.sweepBufferPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0
        val safeAntiKnifeBouncePct = rule.antiKnifeBouncePct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.25
        val chState = rule.chandelierState
        val chTf = rule.chandelierTimeframe
        val isChandelier = rule.trailingMode == SentinelTrailingMode.CHANDELIER &&
            chState != null &&
            chTf != null
        val safeAtr = if (isChandelier && chState!!.atrReady) {
            chState.atr?.takeIf { it.isFinite() && it >= 0.0 }
        } else {
            null
        }
        val safeAtrReady = isChandelier && chState!!.atrReady && safeAtr != null
        val entity = SentinelRuleEntity(
            id = rule.id,
            symbol = displaySym,
            assetType = rule.category.name,
            ruleType = rule.ruleType.name,
            triggerPrice = rule.triggerPrice.toPlainString(),
            limitOffsetCents = 0,
            quantity = rule.quantity.coerceAtLeast(1),
            session = rule.session.apiValue,
            holdSeconds = rule.holdSeconds.coerceAtLeast(0),
            status = rule.status.name,
            isShadowMode = rule.executionMode == ExecutionMode.SHADOW,
            createdAtEpochMs = if (rule.createdAtEpochMs == 0L) now else rule.createdAtEpochMs,
            updatedAtEpochMs = now,
            slippageCollarPct = safeSlippageCollarPct,
            minConsecutiveTicks = rule.minConsecutiveTicks.coerceAtLeast(1),
            maxSpreadPct = safeMaxSpreadPct,
            sweepBufferPct = safeSweepBufferPct,
            antiKnifeLookbackMinutes = rule.antiKnifeLookbackMinutes.coerceAtLeast(1),
            antiKnifeBouncePct = safeAntiKnifeBouncePct,
            isShortPosition = rule.isShortPosition || rule.ruleType == SentinelRuleType.SHORT_STOP_LOSS,
            lastTriggerNote = rule.lastTriggerNote,
            lastSubmittedOrderId = rule.lastSubmittedOrderId,
            trailingMode = if (isChandelier) SentinelTrailingMode.CHANDELIER.dbValue else SentinelTrailingMode.NONE.dbValue,
            chandelierTimeframe = if (isChandelier) chTf!!.dbValue else null,
            chandelierConfigJson = if (isChandelier) ChandelierStateSerializer.encodeConfig(chState!!.config) else null,
            chandelierEntryPrice = if (isChandelier) chState!!.entryPrice.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierInitialStop = if (isChandelier) chState!!.initialStop.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierEntryEpochSeconds = if (isChandelier) chState!!.entryEpochSeconds else null,
            chandelierAtr = safeAtr,
            chandelierAtrReady = safeAtrReady,
            chandelierTrWarmupCount = if (isChandelier) chState!!.trWarmupCount.coerceAtLeast(0) else 0,
            chandelierTrWarmupSum = if (isChandelier) chState!!.trWarmupSum.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0 else 0.0,
            chandelierPrevSettledClose = if (isChandelier) chState!!.prevSettledClose?.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierEmaRef = if (isChandelier) chState!!.emaRef?.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierAnchorExtreme = if (isChandelier) chState!!.anchorExtreme.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierPeakR = if (isChandelier) chState!!.peakR.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0 else 0.0,
            chandelierActiveK = if (isChandelier) chState!!.activeK.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierRawCandidateStop = if (isChandelier) chState!!.rawCandidateStop?.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierActiveStop = if (isChandelier) chState!!.activeStop.takeIf { it.isFinite() && it > 0.0 } else null,
            chandelierPhase = if (isChandelier) chState!!.phase.name else null,
            chandelierBarsProcessed = if (isChandelier) chState!!.barsProcessed.coerceAtLeast(0) else 0,
            chandelierLastProcessedBarEpochSeconds = if (isChandelier) rule.chandelierLastProcessedBarEpochSeconds else null,
            chandelierLastSyncedTriggerPrice = if (isChandelier) rule.chandelierLastSyncedTriggerPrice?.takeIf { it.isFinite() && it > 0.0 } else null
        )
        return sentinelRuleDao.upsert(entity)
    }

    override suspend fun updateRuleStatus(ruleId: Long, status: SentinelRuleStatus) {
        sentinelRuleDao.updateStatus(
            ruleId = ruleId,
            status = status.name,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    override suspend fun updateRuleStatusWithNote(
        ruleId: Long,
        status: SentinelRuleStatus,
        note: String?,
        lastSubmittedOrderId: String?
    ) {
        sentinelRuleDao.updateStatusWithNote(
            ruleId = ruleId,
            status = status.name,
            note = note,
            updatedAtEpochMs = System.currentTimeMillis(),
            lastSubmittedOrderId = lastSubmittedOrderId
        )
    }

    override suspend fun updateChandelierStateAndTrigger(
        ruleId: Long,
        state: ChandelierState,
        lastProcessedBarEpochSeconds: Long?,
        lastSyncedTriggerPrice: Double?,
        newTriggerPrice: BigDecimal?
    ): Int {
        val safeAtr = if (state.atrReady) {
            state.atr?.takeIf { it.isFinite() && it >= 0.0 } ?: return 0
        } else {
            null
        }
        val safeWarmupSum = state.trWarmupSum.takeIf { it.isFinite() && it >= 0.0 } ?: return 0
        val safeAnchor = state.anchorExtreme.takeIf { it.isFinite() && it > 0.0 } ?: return 0
        val safePeakR = state.peakR.takeIf { it.isFinite() && it >= 0.0 } ?: return 0
        val safeActiveK = state.activeK.takeIf { it.isFinite() && it > 0.0 } ?: return 0
        val safeActiveStop = state.activeStop.takeIf { it.isFinite() && it > 0.0 } ?: return 0
        if (state.trWarmupCount < 0 || state.barsProcessed < 0) return 0

        val safePrevClose = state.prevSettledClose?.let {
            if (!it.isFinite() || it <= 0.0) return 0
            it
        }
        val safeEmaRef = state.emaRef?.let {
            if (!it.isFinite() || it <= 0.0) return 0
            it
        }
        val safeRawCandidate = state.rawCandidateStop?.let {
            if (!it.isFinite() || it <= 0.0) return 0
            it
        }
        val safeSyncedTrigger = lastSyncedTriggerPrice?.takeIf { it.isFinite() && it > 0.0 }

        return sentinelRuleDao.updateChandelierStateAndTrigger(
            ruleId = ruleId,
            chandelierAtr = safeAtr,
            chandelierAtrReady = state.atrReady,
            chandelierTrWarmupCount = state.trWarmupCount,
            chandelierTrWarmupSum = safeWarmupSum,
            chandelierPrevSettledClose = safePrevClose,
            chandelierEmaRef = safeEmaRef,
            chandelierAnchorExtreme = safeAnchor,
            chandelierPeakR = safePeakR,
            chandelierActiveK = safeActiveK,
            chandelierRawCandidateStop = safeRawCandidate,
            chandelierActiveStop = safeActiveStop,
            chandelierPhase = state.phase.name,
            chandelierBarsProcessed = state.barsProcessed,
            lastProcessedBarEpochSeconds = lastProcessedBarEpochSeconds,
            lastSyncedTriggerPrice = safeSyncedTrigger,
            newTriggerPrice = newTriggerPrice?.toPlainString(),
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    override suspend fun rearmChandelierRule(
        ruleId: Long,
        restoredPhase: ChandelierPhase
    ): Int {
        if (restoredPhase == ChandelierPhase.TRIGGERED) return 0
        return sentinelRuleDao.rearmChandelierRule(
            ruleId = ruleId,
            restoredPhase = restoredPhase.name,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    override suspend fun disarmAllRules(executionMode: ExecutionMode, note: String) {
        sentinelRuleDao.disarmAllForMode(
            isShadowMode = (executionMode == ExecutionMode.SHADOW),
            note = note,
            updatedAtEpochMs = System.currentTimeMillis()
        )
    }

    override suspend fun deleteRule(ruleId: Long) {
        sentinelRuleDao.deleteById(ruleId)
    }

    override suspend fun recordAuditEvent(
        category: String,
        severity: String,
        symbol: String?,
        executionMode: String,
        message: String,
        metadataJson: String?
    ) {
        auditLogDao.insert(
            AuditLogEntity(
                timestampEpochMs = System.currentTimeMillis(),
                category = category,
                severity = severity,
                symbol = symbol,
                executionMode = executionMode,
                message = message,
                metadataJson = metadataJson
            )
        )
    }

    private fun SentinelRuleEntity.toDomain(): SentinelRule {
        val parsedRuleType = when (ruleType) {
            "SYNTHETIC_STOP_LOSS" -> SentinelRuleType.LONG_STOP_LOSS
            "SYNTHETIC_TAKE_PROFIT" -> SentinelRuleType.TAKE_PROFIT
            "PRICE_ALERT" -> SentinelRuleType.OVERNIGHT_PRICE_ALERT
            else -> runCatching { SentinelRuleType.valueOf(ruleType) }
                .getOrDefault(SentinelRuleType.LONG_STOP_LOSS)
        }
        val parsedStatus = when (status) {
            "TRIGGERED" -> SentinelRuleStatus.TRIGGERED_FILLED
            else -> runCatching { SentinelRuleStatus.valueOf(status) }
                .getOrDefault(SentinelRuleStatus.ARMED)
        }
        val parsedTrailingMode = SentinelTrailingMode.fromDbValue(trailingMode)
        val parsedChandelierTimeframe = ChandelierBarTimeframe.fromDbValue(chandelierTimeframe)
        val parsedChandelierState = if (
            parsedTrailingMode == SentinelTrailingMode.CHANDELIER &&
            parsedChandelierTimeframe != null
        ) {
            toChandelierStateOrNull()
        } else {
            null
        }
        return SentinelRule(
            id = id,
            symbol = SchwabSymbolNormalizer.toDisplaySymbol(symbol),
            category = runCatching { AssetCategory.valueOf(assetType) }.getOrDefault(AssetCategory.EQUITY),
            ruleType = parsedRuleType,
            triggerPrice = triggerPrice.toBigDecimalOrNull() ?: BigDecimal.ZERO,
            quantity = quantity.coerceAtLeast(1),
            slippageCollarPct = slippageCollarPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.35,
            holdSeconds = holdSeconds,
            minConsecutiveTicks = minConsecutiveTicks,
            maxSpreadPct = maxSpreadPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 1.5,
            sweepBufferPct = sweepBufferPct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.0,
            antiKnifeLookbackMinutes = antiKnifeLookbackMinutes,
            antiKnifeBouncePct = antiKnifeBouncePct.takeIf { it.isFinite() }?.coerceAtLeast(0.0) ?: 0.25,
            isShortPosition = isShortPosition || parsedRuleType == SentinelRuleType.SHORT_STOP_LOSS,
            session = runCatching { TradingSession.valueOf(session) }.getOrDefault(TradingSession.SEAMLESS),
            status = parsedStatus,
            executionMode = if (isShadowMode) ExecutionMode.SHADOW else ExecutionMode.LIVE,
            lastTriggerNote = lastTriggerNote,
            lastSubmittedOrderId = lastSubmittedOrderId,
            createdAtEpochMs = createdAtEpochMs,
            updatedAtEpochMs = updatedAtEpochMs,
            trailingMode = parsedTrailingMode,
            chandelierTimeframe = parsedChandelierTimeframe,
            chandelierState = parsedChandelierState,
            chandelierLastProcessedBarEpochSeconds = chandelierLastProcessedBarEpochSeconds,
            chandelierLastSyncedTriggerPrice = chandelierLastSyncedTriggerPrice?.takeIf { it.isFinite() && it > 0.0 }
        )
    }

    private fun SentinelRuleEntity.toChandelierStateOrNull(): ChandelierState? {
        if (!trailingMode.equals(SentinelTrailingMode.CHANDELIER.dbValue, ignoreCase = true)) return null
        val config = ChandelierStateSerializer.decodeConfig(chandelierConfigJson) ?: return null
        val entryPrice = chandelierEntryPrice?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val initialStop = chandelierInitialStop?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        when (config.side) {
            PositionSide.LONG -> if (initialStop >= entryPrice) return null
            PositionSide.SHORT -> if (initialStop <= entryPrice) return null
        }
        val riskUnitR = abs(entryPrice - initialStop).takeIf { it.isFinite() && it > 0.0 } ?: return null
        val entryEpoch = chandelierEntryEpochSeconds ?: return null
        val atrReady = chandelierAtrReady
        val atr = if (atrReady) {
            chandelierAtr?.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        } else {
            null
        }
        if (chandelierTrWarmupCount < 0) return null
        val trWarmupSum = chandelierTrWarmupSum.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        val prevSettledClose = chandelierPrevSettledClose?.let {
            if (!it.isFinite() || it <= 0.0) return null
            it
        }
        val emaRef = chandelierEmaRef?.let {
            if (!it.isFinite() || it <= 0.0) return null
            it
        }
        val anchorExtreme = chandelierAnchorExtreme?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val peakR = chandelierPeakR.takeIf { it.isFinite() && it >= 0.0 } ?: return null
        val activeK = chandelierActiveK?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val rawCandidateStop = chandelierRawCandidateStop?.let {
            if (!it.isFinite() || it <= 0.0) return null
            it
        }
        val activeStop = chandelierActiveStop?.takeIf { it.isFinite() && it > 0.0 } ?: return null
        val phase = chandelierPhase?.let { raw ->
            runCatching { ChandelierPhase.valueOf(raw) }.getOrNull()
        } ?: return null
        if (chandelierBarsProcessed < 0) return null

        val tierK = config.kTiers.last { it.minPeakR <= peakR }.kMultiplier
        val latchedKCap = if (
            config.extensionGuardEnabled &&
            config.extensionGuardMode == ExtensionGuardMode.LATCHED &&
            activeK < tierK
        ) {
            activeK
        } else {
            null
        }

        return ChandelierState(
            config = config,
            entryPrice = entryPrice,
            initialStop = initialStop,
            riskUnitR = riskUnitR,
            entryEpochSeconds = entryEpoch,
            atr = atr,
            atrReady = atrReady,
            trWarmupCount = chandelierTrWarmupCount,
            trWarmupSum = trWarmupSum,
            prevSettledClose = prevSettledClose,
            emaRef = emaRef,
            anchorExtreme = anchorExtreme,
            peakR = peakR,
            activeK = activeK,
            latchedKCap = latchedKCap,
            rawCandidateStop = rawCandidateStop,
            activeStop = activeStop,
            phase = phase,
            barsProcessed = chandelierBarsProcessed
        )
    }
}
