package com.schwabquant.app.core.quant.analyzer

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class LadderOddsRow(
    val spyRegime: String,
    val sectorLadderRegime: String,
    val sampleCount0of4: Int,
    val holdRate0of4Pct: Double,
    val medianReturn21d0of4Pct: Double,
    val sampleCount2of4: Int,
    val holdRate2of4Pct: Double,
    val medianReturn21d2of4Pct: Double
) {
    fun holdRateDeltaPct(): Double {
        val delta = holdRate2of4Pct - holdRate0of4Pct
        return if (delta.isFinite()) delta else 0.0
    }
}

@Serializable
data class SectorOddsGroup(
    val groupId: String,
    val displayName: String,
    val sectorEtf: String? = null,
    val rows: List<LadderOddsRow>
)

@Serializable
data class LadderOddsTable(
    val schemaVersion: Int = 1,
    val methodology: String = "",
    val groups: List<SectorOddsGroup>
) {
    fun findGroup(groupIdOrName: String): SectorOddsGroup? {
        return groups.firstOrNull {
            it.groupId.equals(groupIdOrName, ignoreCase = true) ||
                it.displayName.equals(groupIdOrName, ignoreCase = true)
        }
    }

    fun lookupRow(
        groupIdOrName: String,
        spyAbove200Dma: Boolean,
        sectorLadderRegime: String
    ): LadderOddsRow? {
        val targetSpy = if (spyAbove200Dma) SPY_ABOVE_200DMA else SPY_BELOW_200DMA
        val group = findGroup(groupIdOrName) ?: return null
        return group.rows.firstOrNull {
            it.spyRegime == targetSpy &&
                it.sectorLadderRegime.equals(sectorLadderRegime, ignoreCase = true)
        }
    }

    companion object {
        const val SPY_ABOVE_200DMA = "SPY > 200DMA"
        const val SPY_BELOW_200DMA = "SPY < 200DMA"

        val SECTOR_LADDER_REGIMES: List<String> = listOf(
            "Sector Bottom 2+/4",
            "Sector Bottom 0-1/4",
            "No Sector Ladder",
            "Sector Top 0-1/4",
            "Sector Top 2+/4"
        )

        val REQUIRED_GROUPS: List<String> = listOf(
            "ALL_STOCKS",
            "Semiconductors",
            "Technology",
            "Utilities",
            "Financials",
            "Healthcare",
            "Energy"
        )
    }
}

private val ladderOddsJson: Json = Json {
    ignoreUnknownKeys = true
    isLenient = true
}

/**
 * Parses the bundled empirical Bottom Ladder odds matrix JSON using Kotlinx Serialization
 * with `ignoreUnknownKeys = true` and `isLenient = true`.
 */
fun parseLadderOddsJson(rawJson: String): LadderOddsTable {
    return ladderOddsJson.decodeFromString<LadderOddsTable>(rawJson)
}
