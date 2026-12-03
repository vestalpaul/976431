package com.schwabquant.app.core.quant.analyzer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class LadderOddsModelsTest {

    @Test
    fun parsesBundledLadderOddsAssetCleanly() {
        val assetFile = listOf(
            File("src/main/assets/analyzer/ladder_odds_v1.json"),
            File("app/src/main/assets/analyzer/ladder_odds_v1.json")
        ).firstOrNull { it.exists() }
            ?: error("Could not locate app/src/main/assets/analyzer/ladder_odds_v1.json from working dir ${File(".").absolutePath}")

        val table = parseLadderOddsJson(assetFile.readText(Charsets.UTF_8))
        assertEquals(1, table.schemaVersion)
        assertEquals(7, table.groups.size)

        val expectedGroups = LadderOddsTable.REQUIRED_GROUPS
        assertEquals(expectedGroups, table.groups.map { it.groupId })

        val expectedSpyRegimes = setOf(
            LadderOddsTable.SPY_ABOVE_200DMA,
            LadderOddsTable.SPY_BELOW_200DMA
        )
        val expectedSectorRegimes = LadderOddsTable.SECTOR_LADDER_REGIMES.toSet()

        for (group in table.groups) {
            assertEquals(10, group.rows.size, "Expected 10 rows for ${group.groupId}")
            val pairs = group.rows.map { it.spyRegime to it.sectorLadderRegime }.toSet()
            assertEquals(10, pairs.size, "Duplicate regime pairs in ${group.groupId}")
            assertEquals(expectedSpyRegimes, group.rows.map { it.spyRegime }.toSet())
            assertEquals(expectedSectorRegimes, group.rows.map { it.sectorLadderRegime }.toSet())

            for (row in group.rows) {
                assertTrue(row.sampleCount0of4 > 0)
                assertTrue(row.sampleCount2of4 > 0)
                assertTrue(row.holdRate0of4Pct.isFinite() && row.holdRate0of4Pct in 0.0..100.0)
                assertTrue(row.holdRate2of4Pct.isFinite() && row.holdRate2of4Pct in 0.0..100.0)
                assertTrue(row.medianReturn21d0of4Pct.isFinite())
                assertTrue(row.medianReturn21d2of4Pct.isFinite())
                assertTrue(
                    row.holdRate2of4Pct >= row.holdRate0of4Pct,
                    "Expected 2/4 hold rate >= 0/4 in ${group.groupId} ${row.spyRegime} ${row.sectorLadderRegime}"
                )
            }

            for (sectorRegime in LadderOddsTable.SECTOR_LADDER_REGIMES) {
                val bullRow = table.lookupRow(group.groupId, spyAbove200Dma = true, sectorRegime)
                val bearRow = table.lookupRow(group.groupId, spyAbove200Dma = false, sectorRegime)
                assertNotNull(bullRow)
                assertNotNull(bearRow)
                assertTrue(bullRow!!.holdRate2of4Pct > bearRow!!.holdRate2of4Pct)
            }
        }
    }

    @Test
    fun parseLadderOddsJsonSupportsUnknownKeysAndLenientSyntax() {
        val raw = """
            {
              schemaVersion: 1,
              extraRootField: "ignored",
              groups: [
                {
                  groupId: "ALL_STOCKS",
                  displayName: "All Stocks",
                  unexpectedGroupField: 42,
                  rows: [
                    {
                      spyRegime: "SPY > 200DMA",
                      sectorLadderRegime: "No Sector Ladder",
                      sampleCount0of4: 100,
                      holdRate0of4Pct: 55.0,
                      medianReturn21d0of4Pct: 1.5,
                      sampleCount2of4: 80,
                      holdRate2of4Pct: 66.0,
                      medianReturn21d2of4Pct: 3.1,
                      futureMetric: 99.9
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val table = parseLadderOddsJson(raw)
        assertEquals(1, table.groups.size)
        val row = table.lookupRow("ALL_STOCKS", spyAbove200Dma = true, "No Sector Ladder")
        assertNotNull(row)
        assertEquals(11.0, row!!.holdRateDeltaPct(), 1e-9)
    }
}
