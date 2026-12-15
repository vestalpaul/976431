package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.PmccRollAttributionEngine
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.local.dao.PmccLedgerDao
import com.schwabquant.app.data.local.entity.PmccBrokerExecutionEntity
import com.schwabquant.app.data.local.entity.PmccLeapsLotEntity
import com.schwabquant.app.data.local.entity.PmccLedgerSyncStateEntity
import com.schwabquant.app.data.local.entity.PmccRollLinkEntity
import com.schwabquant.app.data.local.entity.PmccShortCycleEntity
import com.schwabquant.app.data.local.prefs.AppPreferencesDataStore
import com.schwabquant.app.data.remote.api.SchwabTraderApi
import com.schwabquant.app.data.remote.dto.TransactionDto
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.AttributionMethod
import com.schwabquant.app.domain.model.ExecutionClassification
import com.schwabquant.app.domain.model.NormalizedBrokerExecution
import com.schwabquant.app.domain.model.PmccLeapsLot
import com.schwabquant.app.domain.model.PmccLedgerSummary
import com.schwabquant.app.domain.model.PmccRollLink
import com.schwabquant.app.domain.model.PmccShortCycle
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ShortCycleStatus
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

@Singleton
class PmccLedgerRepositoryImpl(
    private val traderApi: SchwabTraderApi,
    private val pmccLedgerDao: PmccLedgerDao,
    private val rollAttributionEngine: PmccRollAttributionEngine,
    private val credentialVault: CredentialVault,
    private val preferences: AppPreferencesDataStore,
    private val nowProvider: () -> Long = System::currentTimeMillis
) : PmccLedgerRepository {

    @Inject
    constructor(
        traderApi: SchwabTraderApi,
        pmccLedgerDao: PmccLedgerDao,
        rollAttributionEngine: PmccRollAttributionEngine,
        credentialVault: CredentialVault,
        preferences: AppPreferencesDataStore
    ) : this(
        traderApi = traderApi,
        pmccLedgerDao = pmccLedgerDao,
        rollAttributionEngine = rollAttributionEngine,
        credentialVault = credentialVault,
        preferences = preferences,
        nowProvider = System::currentTimeMillis
    )

    override fun observeLedgerSummary(accountHash: String): Flow<PmccLedgerSummary> {
        val cleanHash = accountHash.trim()
        return combine(
            pmccLedgerDao.observeLeapsLots(cleanHash),
            pmccLedgerDao.observeShortCycles(cleanHash),
            pmccLedgerDao.observeRollLinks(cleanHash),
            pmccLedgerDao.observeSyncState(cleanHash)
        ) { lotEntities, cycleEntities, linkEntities, syncState ->
            assembleSummary(
                accountHash = cleanHash,
                lotEntities = lotEntities,
                cycleEntities = cycleEntities,
                linkEntities = linkEntities,
                syncState = syncState
            )
        }
    }

    override suspend fun getClosedRollCreditsByLongSymbol(accountHash: String): Map<String, Double> {
        val cleanHash = accountHash.trim()
        if (cleanHash.isEmpty() || ExecutionDomainFirewall.isShadowAccountHash(cleanHash)) return emptyMap()
        return getLedgerSummarySnapshot(cleanHash).closedRollCreditsByLongSymbol
    }

    override suspend fun getLedgerSummarySnapshot(accountHash: String): PmccLedgerSummary {
        val cleanHash = accountHash.trim()
        if (cleanHash.isEmpty() || ExecutionDomainFirewall.isShadowAccountHash(cleanHash)) {
            return emptySummary(cleanHash)
        }
        return assembleSummary(
            accountHash = cleanHash,
            lotEntities = pmccLedgerDao.getLeapsLotsSnapshot(cleanHash),
            cycleEntities = pmccLedgerDao.getShortCyclesSnapshot(cleanHash),
            linkEntities = pmccLedgerDao.getRollLinksSnapshot(cleanHash),
            syncState = pmccLedgerDao.getSyncState(cleanHash)
        )
    }

    override suspend fun syncFromSchwab(
        accountHash: String,
        livePositions: List<Position>,
        forceBackfill: Boolean
    ): Result<PmccLedgerSummary> = runCatching {
        val resolvedHash = accountHash.trim()
        val isLive = preferences.isLiveMode.first()
        if (!isLive || resolvedHash.isEmpty() || ExecutionDomainFirewall.isShadowAccountHash(resolvedHash)) {
            return@runCatching emptySummary(resolvedHash)
        }
        if (credentialVault.getAccessToken().isNullOrBlank()) {
            error("Schwab OAuth access token unavailable; authenticate before syncing transactions.")
        }

        val now = nowProvider()
        val existingState = pmccLedgerDao.getSyncState(resolvedHash)
        val isBackfill = forceBackfill || existingState?.lastSuccessEpochMs == null
        val windowStartMs = if (isBackfill) {
            now - BACKFILL_DAYS * DAY_MS
        } else {
            val lastOk = existingState?.lastSuccessEpochMs ?: now
            (lastOk - INCREMENTAL_OVERLAP_DAYS * DAY_MS).coerceAtLeast(now - BACKFILL_DAYS * DAY_MS)
        }

        val fetchedDtos = mutableListOf<TransactionDto>()
        var cursorMs = windowStartMs
        while (cursorMs < now) {
            val chunkEndMs = minOf(now, cursorMs + MAX_CHUNK_DAYS * DAY_MS)
            val startIso = SCHWAB_UTC_FORMATTER.format(Instant.ofEpochMilli(cursorMs))
            val endIso = SCHWAB_UTC_FORMATTER.format(Instant.ofEpochMilli(chunkEndMs))

            val tradeResp = traderApi.getTransactions(
                accountHash = resolvedHash,
                startDate = startIso,
                endDate = endIso,
                types = TX_TYPE_TRADE
            )
            if (!tradeResp.isSuccessful) {
                val msg = "Schwab TRADE transactions sync failed: HTTP ${tradeResp.code()}"
                recordSyncError(resolvedHash, existingState, now, msg)
                error(msg)
            }
            fetchedDtos += tradeResp.body().orEmpty()

            val rdResp = traderApi.getTransactions(
                accountHash = resolvedHash,
                startDate = startIso,
                endDate = endIso,
                types = TX_TYPE_RECEIVE_AND_DELIVER
            )
            if (!rdResp.isSuccessful) {
                val msg = "Schwab RECEIVE_AND_DELIVER sync failed: HTTP ${rdResp.code()}"
                recordSyncError(resolvedHash, existingState, now, msg)
                error(msg)
            }
            fetchedDtos += rdResp.body().orEmpty()

            if (chunkEndMs >= now) break
            cursorMs = chunkEndMs
        }

        val hasLiveOptions = livePositions.any {
            it.category == AssetCategory.OPTION && abs(it.quantity.toDouble()) > 1e-6
        }
        val existingExecutions = pmccLedgerDao.getExecutionsForAccount(resolvedHash)
        if (fetchedDtos.isEmpty() && hasLiveOptions && (isBackfill || existingExecutions.isEmpty())) {
            pmccLedgerDao.upsertSyncState(
                PmccLedgerSyncStateEntity(
                    accountHash = resolvedHash,
                    lastSyncEpochMs = now,
                    lastSuccessEpochMs = existingState?.lastSuccessEpochMs,
                    lastStatus = STATUS_EMPTY_ANOMALY,
                    lastError = "Schwab /transactions returned 0 items while live account holds active options.",
                    seededPreHistorySymbolsCsv = existingState?.seededPreHistorySymbolsCsv.orEmpty()
                )
            )
            return@runCatching getLedgerSummarySnapshot(resolvedHash)
        }

        val normalized = rollAttributionEngine.normalizeTransactions(resolvedHash, fetchedDtos)
        if (normalized.isNotEmpty()) {
            pmccLedgerDao.insertExecutionsIgnore(normalized.map { it.toEntity() })
        }

        replayAndPersist(
            accountHash = resolvedHash,
            livePositions = livePositions,
            now = now,
            markSyncSuccess = true
        )
    }

    override suspend fun rebuildLedgerFromRaw(
        accountHash: String,
        livePositions: List<Position>
    ): Result<PmccLedgerSummary> = runCatching {
        val resolvedHash = accountHash.trim()
        if (resolvedHash.isEmpty() || ExecutionDomainFirewall.isShadowAccountHash(resolvedHash)) {
            return@runCatching emptySummary(resolvedHash)
        }
        replayAndPersist(
            accountHash = resolvedHash,
            livePositions = livePositions,
            now = nowProvider(),
            markSyncSuccess = false
        )
    }

    override suspend fun assignManualRollLink(
        accountHash: String,
        shortCycleId: String,
        leapsLotId: String,
        livePositions: List<Position>
    ): Result<PmccLedgerSummary> = runCatching {
        val resolvedHash = accountHash.trim()
        if (resolvedHash.isEmpty() || ExecutionDomainFirewall.isShadowAccountHash(resolvedHash)) {
            return@runCatching emptySummary(resolvedHash)
        }
        val now = nowProvider()
        pmccLedgerDao.upsertRollLink(
            PmccRollLinkEntity(
                shortCycleId = shortCycleId,
                accountHash = resolvedHash,
                leapsLotId = leapsLotId,
                method = AttributionMethod.MANUAL_OVERRIDE.name,
                updatedAtEpochMs = now
            )
        )
        replayAndPersist(
            accountHash = resolvedHash,
            livePositions = livePositions,
            now = now,
            markSyncSuccess = false
        )
    }

    private suspend fun replayAndPersist(
        accountHash: String,
        livePositions: List<Position>,
        now: Long,
        markSyncSuccess: Boolean
    ): PmccLedgerSummary {
        val rawExecutions = pmccLedgerDao.getExecutionsForAccount(accountHash).map { it.toDomain() }
        val manualOverrides = pmccLedgerDao.getManualOverrideLinks(accountHash)
            .associate { it.shortCycleId to it.leapsLotId }

        val replayResult = rollAttributionEngine.replay(
            accountHash = accountHash,
            executions = rawExecutions,
            livePositions = livePositions,
            existingManualOverrides = manualOverrides,
            nowEpochMs = now
        )

        val autoOrResolvedLinks = replayResult.rollLinks
            .filter { it.method != AttributionMethod.MANUAL_OVERRIDE }
            .map { it.toEntity() }

        pmccLedgerDao.replaceDerivedLedgerPreservingOverrides(
            accountHash = accountHash,
            leapsLots = replayResult.leapsLots.map { it.toEntity() },
            shortCycles = replayResult.shortCycles.map { it.toEntity() },
            rollLinks = autoOrResolvedLinks
        )

        val priorState = pmccLedgerDao.getSyncState(accountHash)
        val seededCsv = replayResult.seededPreHistorySymbols.sorted().joinToString(",")
        val nextState = if (markSyncSuccess) {
            PmccLedgerSyncStateEntity(
                accountHash = accountHash,
                lastSyncEpochMs = now,
                lastSuccessEpochMs = now,
                lastStatus = STATUS_OK,
                lastError = null,
                seededPreHistorySymbolsCsv = seededCsv
            )
        } else {
            PmccLedgerSyncStateEntity(
                accountHash = accountHash,
                lastSyncEpochMs = priorState?.lastSyncEpochMs ?: now,
                lastSuccessEpochMs = priorState?.lastSuccessEpochMs,
                lastStatus = priorState?.lastStatus ?: STATUS_OK,
                lastError = priorState?.lastError,
                seededPreHistorySymbolsCsv = seededCsv
            )
        }
        pmccLedgerDao.upsertSyncState(nextState)

        return getLedgerSummarySnapshot(accountHash)
    }

    private suspend fun recordSyncError(
        accountHash: String,
        priorState: PmccLedgerSyncStateEntity?,
        now: Long,
        errorMessage: String
    ) {
        pmccLedgerDao.upsertSyncState(
            PmccLedgerSyncStateEntity(
                accountHash = accountHash,
                lastSyncEpochMs = now,
                lastSuccessEpochMs = priorState?.lastSuccessEpochMs,
                lastStatus = STATUS_ERROR,
                lastError = errorMessage,
                seededPreHistorySymbolsCsv = priorState?.seededPreHistorySymbolsCsv.orEmpty()
            )
        )
    }

    private fun assembleSummary(
        accountHash: String,
        lotEntities: List<PmccLeapsLotEntity>,
        cycleEntities: List<PmccShortCycleEntity>,
        linkEntities: List<PmccRollLinkEntity>,
        syncState: PmccLedgerSyncStateEntity?
    ): PmccLedgerSummary {
        val lots = lotEntities.map { it.toDomain() }
        val cycles = cycleEntities.map { it.toDomain() }
        val links = linkEntities.map { it.toDomain() }
        val credits = computeClosedRollCreditsByLongSymbol(lots, cycles, links)
        val seededSymbols = syncState?.seededPreHistorySymbolsCsv
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?.toSet()
            ?: emptySet()
        return PmccLedgerSummary(
            accountHash = accountHash,
            lastSyncEpochMs = syncState?.lastSyncEpochMs,
            lastStatus = syncState?.lastStatus ?: STATUS_NEVER_SYNCED,
            leapsLots = lots,
            shortCycles = cycles,
            rollLinks = links,
            closedRollCreditsByLongSymbol = credits,
            seededPreHistorySymbols = seededSymbols
        )
    }

    private fun computeClosedRollCreditsByLongSymbol(
        leapsLots: List<PmccLeapsLot>,
        shortCycles: List<PmccShortCycle>,
        rollLinks: List<PmccRollLink>
    ): Map<String, Double> {
        if (leapsLots.isEmpty() || shortCycles.isEmpty() || rollLinks.isEmpty()) return emptyMap()
        val cyclesById = shortCycles.associateBy { it.cycleId }
        val result = LinkedHashMap<String, Double>()
        leapsLots
            .filter { it.isOpen }
            .groupBy { it.optionSymbol }
            .forEach { (optionSymbol, openLots) ->
                val openCount = openLots.size
                if (openCount <= 0) return@forEach
                val openLotIds = openLots.mapTo(HashSet()) { it.lotId }
                val linkedClosedCycles = rollLinks.mapNotNull { link ->
                    if (link.leapsLotId !in openLotIds) return@mapNotNull null
                    val cycle = cyclesById[link.shortCycleId] ?: return@mapNotNull null
                    if (cycle.status == ShortCycleStatus.OPEN) return@mapNotNull null
                    cycle
                }
                if (linkedClosedCycles.isEmpty()) return@forEach
                val perContract = linkedClosedCycles.sumOf { it.realizedCyclePnl } / openCount.toDouble()
                if (perContract.isFinite()) {
                    result[optionSymbol] = perContract
                }
            }
        return result
    }

    private fun emptySummary(accountHash: String): PmccLedgerSummary = PmccLedgerSummary(
        accountHash = accountHash,
        lastSyncEpochMs = null,
        lastStatus = STATUS_NEVER_SYNCED,
        leapsLots = emptyList(),
        shortCycles = emptyList(),
        rollLinks = emptyList(),
        closedRollCreditsByLongSymbol = emptyMap(),
        seededPreHistorySymbols = emptySet()
    )

    private fun NormalizedBrokerExecution.toEntity(): PmccBrokerExecutionEntity =
        PmccBrokerExecutionEntity(
            accountHash = accountHash,
            activityId = activityId,
            itemIdx = itemIdx,
            tradeTimeMs = tradeTimeMs,
            txType = txType,
            classification = classification.name,
            orderId = orderId,
            underlyingSymbol = underlyingSymbol,
            symbol = symbol,
            assetType = assetType,
            putCall = putCall,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            quantity = quantity,
            price = price,
            allocatedFeeDollars = allocatedFeeDollars,
            allocatedFeePerShare = allocatedFeePerShare,
            positionEffect = positionEffect
        )

    private fun PmccBrokerExecutionEntity.toDomain(): NormalizedBrokerExecution =
        NormalizedBrokerExecution(
            accountHash = accountHash,
            activityId = activityId,
            itemIdx = itemIdx,
            tradeTimeMs = tradeTimeMs,
            txType = txType,
            classification = runCatching { ExecutionClassification.valueOf(classification) }
                .getOrDefault(ExecutionClassification.TRADE_OPEN),
            orderId = orderId,
            underlyingSymbol = underlyingSymbol,
            symbol = symbol,
            assetType = assetType,
            putCall = putCall,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            quantity = quantity,
            price = price,
            allocatedFeeDollars = allocatedFeeDollars,
            allocatedFeePerShare = allocatedFeePerShare,
            positionEffect = positionEffect
        )

    private fun PmccLeapsLot.toEntity(): PmccLeapsLotEntity =
        PmccLeapsLotEntity(
            lotId = lotId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            effectiveEntryDebit = effectiveEntryDebit,
            isOpen = isOpen,
            closeTimeMs = closeTimeMs,
            closePrice = closePrice,
            isPositionSeed = isPositionSeed
        )

    private fun PmccLeapsLotEntity.toDomain(): PmccLeapsLot =
        PmccLeapsLot(
            lotId = lotId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            effectiveEntryDebit = effectiveEntryDebit,
            isOpen = isOpen,
            closeTimeMs = closeTimeMs,
            closePrice = closePrice,
            isPositionSeed = isPositionSeed
        )

    private fun PmccShortCycle.toEntity(): PmccShortCycleEntity =
        PmccShortCycleEntity(
            cycleId = cycleId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openOrderId = openOrderId,
            openActivityId = openActivityId,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            openNetCredit = openNetCredit,
            status = status.name,
            closeTimeMs = closeTimeMs,
            closeOrderId = closeOrderId,
            closeActivityId = closeActivityId,
            closePrice = closePrice,
            closeFeePerShare = closeFeePerShare,
            realizedCyclePnl = realizedCyclePnl
        )

    private fun PmccShortCycleEntity.toDomain(): PmccShortCycle =
        PmccShortCycle(
            cycleId = cycleId,
            accountHash = accountHash,
            underlyingSymbol = underlyingSymbol,
            optionSymbol = optionSymbol,
            strike = strike,
            expirationIsoDate = expirationIsoDate,
            openTimeMs = openTimeMs,
            openOrderId = openOrderId,
            openActivityId = openActivityId,
            openPrice = openPrice,
            openFeePerShare = openFeePerShare,
            openNetCredit = openNetCredit,
            status = runCatching { ShortCycleStatus.valueOf(status) }
                .getOrDefault(ShortCycleStatus.OPEN),
            closeTimeMs = closeTimeMs,
            closeOrderId = closeOrderId,
            closeActivityId = closeActivityId,
            closePrice = closePrice,
            closeFeePerShare = closeFeePerShare,
            realizedCyclePnl = realizedCyclePnl
        )

    private fun PmccRollLink.toEntity(): PmccRollLinkEntity =
        PmccRollLinkEntity(
            shortCycleId = shortCycleId,
            accountHash = accountHash,
            leapsLotId = leapsLotId,
            method = method.name,
            updatedAtEpochMs = updatedAtEpochMs
        )

    private fun PmccRollLinkEntity.toDomain(): PmccRollLink =
        PmccRollLink(
            accountHash = accountHash,
            shortCycleId = shortCycleId,
            leapsLotId = leapsLotId,
            method = runCatching { AttributionMethod.valueOf(method) }
                .getOrDefault(AttributionMethod.AUTO_MONOTONIC),
            updatedAtEpochMs = updatedAtEpochMs
        )

    companion object {
        const val STATUS_NEVER_SYNCED = "NEVER_SYNCED"
        const val STATUS_OK = "OK"
        const val STATUS_EMPTY_ANOMALY = "EMPTY_ANOMALY"
        const val STATUS_ERROR = "ERROR"

        private const val TX_TYPE_TRADE = "TRADE"
        private const val TX_TYPE_RECEIVE_AND_DELIVER = "RECEIVE_AND_DELIVER"
        private const val BACKFILL_DAYS = 360L
        private const val INCREMENTAL_OVERLAP_DAYS = 5L
        private const val MAX_CHUNK_DAYS = 59L
        private const val DAY_MS = 24L * 60L * 60L * 1_000L

        private val SCHWAB_UTC_FORMATTER: DateTimeFormatter =
            DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.000'Z'")
                .withZone(ZoneOffset.UTC)
    }
}
