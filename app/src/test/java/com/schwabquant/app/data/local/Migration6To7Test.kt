package com.schwabquant.app.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTriggerMode
import com.schwabquant.app.core.quant.chandelier.ExtensionGuardMode
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.chandelier.WarmedAtrSeed
import com.schwabquant.app.data.local.dao.AuditLogDao
import com.schwabquant.app.data.local.dao.SentinelRuleDao
import com.schwabquant.app.data.local.entity.SentinelRuleEntity
import com.schwabquant.app.data.repository.SentinelRepositoryImpl
import com.schwabquant.app.di.DatabaseModule
import com.schwabquant.app.domain.model.ChandelierBarTimeframe
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.SentinelRule
import com.schwabquant.app.domain.model.SentinelRuleStatus
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.domain.model.SentinelTrailingMode
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigDecimal

class Migration6To7Test {

    private fun resolveSchemaFile(version: Int): File {
        val pkgPath = "com.schwabquant.app.data.local.db.SchwabQuantDatabase/$version.json"
        val fromAppModule = File("schemas/$pkgPath")
        if (fromAppModule.exists()) return fromAppModule
        val fromRoot = File("app/schemas/$pkgPath")
        if (fromRoot.exists()) return fromRoot
        error("Could not locate Room schema $version.json from ${File(".").absolutePath}")
    }

    @Test
    fun `MIGRATION_6_7 adds exact 21 Chandelier columns matching 7_json without altering other tables`() {
        val executedSql = mutableListOf<String>()
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        every { db.execSQL(any<String>()) } answers {
            executedSql += firstArg<String>()
        }

        DatabaseModule.MIGRATION_6_7.migrate(db)

        val v6Json = Json.parseToJsonElement(resolveSchemaFile(6).readText()).jsonObject
        val v7Json = Json.parseToJsonElement(resolveSchemaFile(7).readText()).jsonObject

        val v6Entities = v6Json["database"]!!.jsonObject["entities"]!!.jsonArray
            .associateBy { it.jsonObject["tableName"]!!.jsonPrimitive.content }
        val v7Entities = v7Json["database"]!!.jsonObject["entities"]!!.jsonArray
            .associateBy { it.jsonObject["tableName"]!!.jsonPrimitive.content }

        assertEquals(11, v6Entities.size)
        assertEquals(11, v7Entities.size)
        assertEquals(21, executedSql.size)

        // All tables except sentinel_rules must remain untouched in SQL and schema
        v6Entities.keys.filter { it != "sentinel_rules" }.forEach { otherTable ->
            assertFalse(
                executedSql.any { sql -> sql.contains("`$otherTable`", ignoreCase = true) },
                "MIGRATION_6_7 must not touch table '$otherTable'"
            )
            assertEquals(v6Entities[otherTable], v7Entities[otherTable])
        }

        val v6Fields = v6Entities["sentinel_rules"]!!.jsonObject["fields"]!!.jsonArray
            .map { it.jsonObject["columnName"]!!.jsonPrimitive.content }
        val v7Fields = v7Entities["sentinel_rules"]!!.jsonObject["fields"]!!.jsonArray
            .map { it.jsonObject }

        assertEquals(22, v6Fields.size)
        assertEquals(43, v7Fields.size)

        val addedFields = v7Fields.filter { field ->
            field["columnName"]!!.jsonPrimitive.content !in v6Fields
        }
        assertEquals(21, addedFields.size)

        addedFields.forEach { field ->
            val colName = field["columnName"]!!.jsonPrimitive.content
            val affinity = field["affinity"]!!.jsonPrimitive.content
            val notNull = field["notNull"]?.jsonPrimitive?.boolean ?: false
            val defaultVal = field["defaultValue"]!!.jsonPrimitive.content

            val matchingSql = executedSql.firstOrNull { sql ->
                sql.contains("ADD COLUMN `$colName`")
            }
            assertNotNull(matchingSql, "Missing ALTER TABLE ADD COLUMN for $colName")
            val sql = matchingSql!!
            assertTrue(sql.startsWith("ALTER TABLE `sentinel_rules` ADD COLUMN `$colName` $affinity"))
            if (notNull) {
                assertTrue(sql.contains(" NOT NULL DEFAULT "), "Expected NOT NULL DEFAULT in: $sql")
                if (affinity == "TEXT") {
                    val expectedDefault = if (defaultVal.startsWith("'") && defaultVal.endsWith("'")) {
                        defaultVal
                    } else {
                        "'$defaultVal'"
                    }
                    assertTrue(
                        sql.endsWith("DEFAULT $expectedDefault"),
                        "Expected quoted TEXT default $expectedDefault in: $sql"
                    )
                } else {
                    assertTrue(sql.endsWith("DEFAULT $defaultVal"), "Expected default $defaultVal in: $sql")
                }
            } else {
                assertFalse(sql.contains(" NOT NULL "), "Nullable column $colName must not be NOT NULL: $sql")
                assertTrue(sql.endsWith("DEFAULT NULL"), "Expected DEFAULT NULL in: $sql")
                assertEquals("NULL", defaultVal)
            }
        }
    }

    @Test
    fun `SentinelRepositoryImpl preserves v6 default rows, fails closed on corrupt rows, and round-trips ChandelierState including null ATR`() = runTest {
        val fakeDao = InMemorySentinelRuleDao()
        val auditDao = mockk<AuditLogDao>(relaxed = true)
        val repo = SentinelRepositoryImpl(fakeDao, auditDao)

        // 1. Legacy v6-upgraded row with default columns -> NONE + null ChandelierState
        fakeDao.rows[1L] = SentinelRuleEntity(
            id = 1L,
            symbol = "GOOG",
            assetType = "EQUITY",
            ruleType = "LONG_STOP_LOSS",
            triggerPrice = "270.00",
            quantity = 10,
            session = "SEAMLESS",
            status = "ARMED",
            isShadowMode = true,
            createdAtEpochMs = 100L,
            updatedAtEpochMs = 100L
        )
        val v6Migrated = repo.getRuleById(1L)!!
        assertEquals(SentinelTrailingMode.NONE, v6Migrated.trailingMode)
        assertNull(v6Migrated.chandelierTimeframe)
        assertNull(v6Migrated.chandelierState)

        // 2. Unwarmed Chandelier state (!atrReady) MUST persist chandelierAtr == null (NEVER 0.0)
        val config = ChandelierConfig(
            side = PositionSide.LONG,
            atrPeriod = 14,
            anchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
            triggerMode = ChandelierTriggerMode.BAR_CLOSE,
            extensionGuardEnabled = true,
            extensionGuardMode = ExtensionGuardMode.LATCHED
        )
        val unwarmedState = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = 100.0,
            initialStop = 95.0,
            entryEpochSeconds = 1_000L,
            atrSeed = null
        )
        val unwarmedId = repo.upsertRule(
            SentinelRule(
                symbol = "SPY",
                ruleType = SentinelRuleType.LONG_STOP_LOSS,
                triggerPrice = BigDecimal("95.00"),
                quantity = 5,
                executionMode = ExecutionMode.SHADOW,
                trailingMode = SentinelTrailingMode.CHANDELIER,
                chandelierTimeframe = ChandelierBarTimeframe.M15,
                chandelierState = unwarmedState,
                chandelierLastSyncedTriggerPrice = 95.0
            )
        )
        val rawUnwarmed = fakeDao.rows[unwarmedId]!!
        assertEquals("CHANDELIER", rawUnwarmed.trailingMode)
        assertEquals("15m", rawUnwarmed.chandelierTimeframe)
        assertFalse(rawUnwarmed.chandelierAtrReady)
        assertNull(rawUnwarmed.chandelierAtr)

        val roundTripUnwarmed = repo.getRuleById(unwarmedId)!!
        assertEquals(SentinelTrailingMode.CHANDELIER, roundTripUnwarmed.trailingMode)
        assertEquals(ChandelierBarTimeframe.M15, roundTripUnwarmed.chandelierTimeframe)
        assertNotNull(roundTripUnwarmed.chandelierState)
        assertFalse(roundTripUnwarmed.chandelierState!!.atrReady)
        assertNull(roundTripUnwarmed.chandelierState!!.atr)

        // 3. Atomic updateChandelierStateAndTrigger updates state, ATR, triggerPrice, and bar epoch together
        val warmedState = unwarmedState.copy(
            atr = 2.45,
            atrReady = true,
            trWarmupCount = 14,
            trWarmupSum = 34.3,
            prevSettledClose = 105.0,
            emaRef = 103.5,
            anchorExtreme = 106.0,
            peakR = 1.2,
            activeK = 1.0,
            latchedKCap = 1.0,
            rawCandidateStop = 98.65,
            activeStop = 98.65,
            phase = ChandelierPhase.CHANDELIER_ACTIVE,
            barsProcessed = 4
        )
        val updatedRows = repo.updateChandelierStateAndTrigger(
            ruleId = unwarmedId,
            state = warmedState,
            lastProcessedBarEpochSeconds = 1_900L,
            lastSyncedTriggerPrice = 98.65,
            newTriggerPrice = BigDecimal("98.65")
        )
        assertEquals(1, updatedRows)
        val reloaded = repo.getRuleById(unwarmedId)!!
        assertEquals(BigDecimal("98.65"), reloaded.triggerPrice)
        assertEquals(1_900L, reloaded.chandelierLastProcessedBarEpochSeconds)
        assertEquals(98.65, reloaded.chandelierLastSyncedTriggerPrice!!, 1e-9)
        assertTrue(reloaded.chandelierState!!.atrReady)
        assertEquals(2.45, reloaded.chandelierState!!.atr!!, 1e-9)
        assertEquals(1.0, reloaded.chandelierState!!.latchedKCap!!, 1e-9)
        assertEquals(ChandelierPhase.CHANDELIER_ACTIVE, reloaded.chandelierState!!.phase)

        // 4. Corrupt row (atrReady == true with null ATR) fails closed to chandelierState == null
        fakeDao.rows[unwarmedId] = fakeDao.rows[unwarmedId]!!.copy(chandelierAtr = null, chandelierAtrReady = true)
        val corruptLoaded = repo.getRuleById(unwarmedId)!!
        assertEquals(SentinelTrailingMode.CHANDELIER, corruptLoaded.trailingMode)
        assertNull(corruptLoaded.chandelierState)
    }

    private class InMemorySentinelRuleDao : SentinelRuleDao {
        val rows = linkedMapOf<Long, SentinelRuleEntity>()
        private val flow = MutableStateFlow<List<SentinelRuleEntity>>(emptyList())
        private var nextId = 10L

        override fun observeAll(): Flow<List<SentinelRuleEntity>> = flow
        override fun observeArmed(): Flow<List<SentinelRuleEntity>> = flow
        override fun observeActive(): Flow<List<SentinelRuleEntity>> = flow
        override suspend fun getArmedOnce(): List<SentinelRuleEntity> = rows.values.filter { it.status == "ARMED" }
        override suspend fun getByStatus(status: String): List<SentinelRuleEntity> = rows.values.filter { it.status == status }
        override suspend fun getById(ruleId: Long): SentinelRuleEntity? = rows[ruleId]

        override suspend fun upsert(entity: SentinelRuleEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextId++
            rows[id] = entity.copy(id = id)
            flow.value = rows.values.toList()
            return id
        }

        override suspend fun updateStatus(ruleId: Long, status: String, updatedAtEpochMs: Long) {
            rows[ruleId]?.let { rows[ruleId] = it.copy(status = status, updatedAtEpochMs = updatedAtEpochMs) }
        }

        override suspend fun updateStatusWithNote(
            ruleId: Long,
            status: String,
            note: String?,
            updatedAtEpochMs: Long,
            lastSubmittedOrderId: String?
        ) {
            rows[ruleId]?.let {
                rows[ruleId] = it.copy(
                    status = status,
                    lastTriggerNote = note,
                    lastSubmittedOrderId = if (status == "ARMED") null else (lastSubmittedOrderId ?: it.lastSubmittedOrderId),
                    updatedAtEpochMs = updatedAtEpochMs
                )
            }
        }

        override suspend fun disarmAllForMode(isShadowMode: Boolean, note: String?, updatedAtEpochMs: Long) {}

        override suspend fun updateChandelierStateAndTrigger(
            ruleId: Long,
            chandelierAtr: Double?,
            chandelierAtrReady: Boolean,
            chandelierTrWarmupCount: Int,
            chandelierTrWarmupSum: Double,
            chandelierPrevSettledClose: Double?,
            chandelierEmaRef: Double?,
            chandelierAnchorExtreme: Double,
            chandelierPeakR: Double,
            chandelierActiveK: Double,
            chandelierRawCandidateStop: Double?,
            chandelierActiveStop: Double,
            chandelierPhase: String,
            chandelierBarsProcessed: Int,
            lastProcessedBarEpochSeconds: Long?,
            lastSyncedTriggerPrice: Double?,
            newTriggerPrice: String?,
            updatedAtEpochMs: Long
        ): Int {
            val existing = rows[ruleId] ?: return 0
            if (existing.status != "ARMED") return 0
            rows[ruleId] = existing.copy(
                chandelierAtr = chandelierAtr,
                chandelierAtrReady = chandelierAtrReady,
                chandelierTrWarmupCount = chandelierTrWarmupCount,
                chandelierTrWarmupSum = chandelierTrWarmupSum,
                chandelierPrevSettledClose = chandelierPrevSettledClose,
                chandelierEmaRef = chandelierEmaRef,
                chandelierAnchorExtreme = chandelierAnchorExtreme,
                chandelierPeakR = chandelierPeakR,
                chandelierActiveK = chandelierActiveK,
                chandelierRawCandidateStop = chandelierRawCandidateStop,
                chandelierActiveStop = chandelierActiveStop,
                chandelierPhase = chandelierPhase,
                chandelierBarsProcessed = chandelierBarsProcessed,
                chandelierLastProcessedBarEpochSeconds = lastProcessedBarEpochSeconds,
                chandelierLastSyncedTriggerPrice = lastSyncedTriggerPrice,
                triggerPrice = newTriggerPrice ?: existing.triggerPrice,
                updatedAtEpochMs = updatedAtEpochMs
            )
            return 1
        }

        override suspend fun rearmChandelierRule(
            ruleId: Long,
            restoredPhase: String,
            updatedAtEpochMs: Long
        ): Int {
            val existing = rows[ruleId] ?: return 0
            if (existing.status == "EXECUTING") return 0
            rows[ruleId] = existing.copy(
                status = "ARMED",
                lastTriggerNote = null,
                lastSubmittedOrderId = null,
                chandelierPhase = restoredPhase,
                updatedAtEpochMs = updatedAtEpochMs
            )
            flow.value = rows.values.toList()
            return 1
        }

        override suspend fun deleteById(ruleId: Long) {
            rows.remove(ruleId)
        }
    }
}
