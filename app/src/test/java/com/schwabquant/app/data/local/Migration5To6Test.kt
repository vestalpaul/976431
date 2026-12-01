package com.schwabquant.app.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.schwabquant.app.di.DatabaseModule
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class Migration5To6Test {

    private fun resolveSchemaFile(version: Int): File {
        val pkgPath = "com.schwabquant.app.data.local.db.SchwabQuantDatabase/$version.json"
        val fromAppModule = File("schemas/$pkgPath")
        if (fromAppModule.exists()) return fromAppModule
        val fromRoot = File("app/schemas/$pkgPath")
        if (fromRoot.exists()) return fromRoot
        error("Could not locate Room schema $version.json from ${File(".").absolutePath}")
    }

    @Test
    fun `MIGRATION_5_6 executes cleanly, preserves all v5 tables, and matches exported 6_json schema`() {
        val executedSql = mutableListOf<String>()
        val db = mockk<SupportSQLiteDatabase>(relaxed = true)
        every { db.execSQL(any<String>()) } answers {
            executedSql += firstArg<String>()
        }

        DatabaseModule.MIGRATION_5_6.migrate(db)

        val v5Json = Json.parseToJsonElement(resolveSchemaFile(5).readText()).jsonObject
        val v6Json = Json.parseToJsonElement(resolveSchemaFile(6).readText()).jsonObject

        val v5Tables = v5Json["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject["tableName"]!!.jsonPrimitive.content }
        val v6Entities = v6Json["database"]!!.jsonObject["entities"]!!.jsonArray
            .associateBy { it.jsonObject["tableName"]!!.jsonPrimitive.content }

        assertEquals(6, v5Tables.size)
        assertEquals(11, v6Entities.size)

        // All v5 tables must remain completely untouched (no DROP/ALTER/CREATE in MIGRATION_5_6)
        v5Tables.forEach { legacyTable ->
            assertFalse(
                executedSql.any { sql -> sql.contains("`$legacyTable`", ignoreCase = true) },
                "MIGRATION_5_6 must not alter or drop existing v5 table '$legacyTable'"
            )
            assertTrue(
                v6Entities.containsKey(legacyTable),
                "v6 schema must preserve v5 table '$legacyTable'"
            )
        }

        // All 5 additive v6 tables and their exact indices must match 6.json DDL
        val additiveTables = listOf(
            "pmcc_broker_executions",
            "pmcc_leaps_lots",
            "pmcc_short_cycles",
            "pmcc_roll_links",
            "pmcc_ledger_sync_state"
        )
        additiveTables.forEach { table ->
            val entityObj = v6Entities[table]?.jsonObject
                ?: error("Missing additive table '$table' in 6.json")
            val expectedCreate = entityObj["createSql"]!!.jsonPrimitive.content
                .replace("\${TABLE_NAME}", table)
            assertTrue(
                executedSql.any { normalizeSql(it) == normalizeSql(expectedCreate) },
                "MIGRATION_5_6 missing exact CREATE TABLE DDL for $table.\nExpected: $expectedCreate\nActual SQLs: $executedSql"
            )

            val indices = entityObj["indices"]?.jsonArray.orEmpty()
            indices.forEach { idxElement ->
                val idxObj = idxElement.jsonObject
                val expectedIdxSql = idxObj["createSql"]!!.jsonPrimitive.content
                    .replace("\${TABLE_NAME}", table)
                assertTrue(
                    executedSql.any { normalizeSql(it) == normalizeSql(expectedIdxSql) },
                    "MIGRATION_5_6 missing exact CREATE INDEX DDL for $table: $expectedIdxSql"
                )
            }
        }
    }

    private fun normalizeSql(raw: String): String =
        raw.trim().replace(Regex("\\s+"), " ")
}
