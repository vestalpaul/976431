package com.schwabquant.app.core.quant.studies

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToSStudyCatalogTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Test
    fun `catalog registers all 38 study types with valid bounds and unique plot keys`() {
        assertEquals(38, StudyType.entries.size)
        val allMeta = ToSStudyCatalog.allMetadata()
        assertEquals(38, allMeta.size)
        assertEquals(StudyType.entries.toSet(), allMeta.map { it.type }.toSet())

        val hexPattern = Regex("^#[0-9A-Fa-f]{6}$")
        for (meta in allMeta) {
            assertEquals(meta, ToSStudyCatalog.metadataFor(meta.type))
            assertTrue(meta.displayName.isNotBlank(), "displayName blank for ${meta.type}")
            assertTrue(meta.shortName.isNotBlank(), "shortName blank for ${meta.type}")
            assertTrue(meta.defaultPlotStyles.isNotEmpty(), "defaultPlotStyles empty for ${meta.type}")

            val plotKeys = meta.defaultPlotStyles.map { it.plotKey }
            assertEquals(plotKeys.size, plotKeys.toSet().size, "duplicate plotKey in ${meta.type}")
            for (plot in meta.defaultPlotStyles) {
                assertTrue(hexPattern.matches(plot.colorHex), "invalid hex ${plot.colorHex} in ${meta.type}")
            }

            for (spec in meta.intParams) {
                assertTrue(spec.minValue >= 1, "minValue < 1 for ${meta.type}.${spec.key}")
                assertTrue(spec.defaultValue in spec.minValue..spec.maxValue, "default out of range for ${meta.type}.${spec.key}")
                assertTrue(spec.step > 0, "non-positive step for ${meta.type}.${spec.key}")
            }
            for (spec in meta.doubleParams) {
                assertTrue(spec.minValue > 0.0, "minValue <= 0 for ${meta.type}.${spec.key}")
                assertTrue(spec.defaultValue in spec.minValue..spec.maxValue, "default out of range for ${meta.type}.${spec.key}")
                assertTrue(spec.step > 0.0, "non-positive step for ${meta.type}.${spec.key}")
            }
        }
    }

    @Test
    fun `yAxisFormat matches percent volume and price conventions`() {
        val percentTypes = setOf(
            StudyType.RSI,
            StudyType.STOCHASTIC_FULL,
            StudyType.STOCHASTIC_SLOW,
            StudyType.STOCH_RSI,
            StudyType.WILLIAMS_PERCENT_R,
            StudyType.MFI,
            StudyType.ROC,
            StudyType.ADX_DMI,
            StudyType.CMF
        )
        val volumeTypes = setOf(
            StudyType.OBV,
            StudyType.ACCUM_DIST,
            StudyType.VOLUME_PROFILE
        )
        for (meta in ToSStudyCatalog.allMetadata()) {
            val expected = when (meta.type) {
                in percentTypes -> "percent"
                in volumeTypes -> "volume"
                else -> "price"
            }
            assertEquals(expected, meta.yAxisFormat, "unexpected yAxisFormat for ${meta.type}")
        }
    }

    @Test
    fun `builtInStudySets serialize cleanly and respect lower pane cap`() {
        val sets = ToSStudyCatalog.builtInStudySets()
        assertEquals(4, sets.size)
        assertEquals(
            setOf(
                ToSStudyCatalog.DEFAULT_SWING_SET_ID,
                ToSStudyCatalog.INTRADAY_SCALPER_SET_ID,
                ToSStudyCatalog.MEAN_REVERSION_SET_ID,
                ToSStudyCatalog.TREND_STRUCTURE_SET_ID
            ),
            sets.map { it.id }.toSet()
        )

        for (studySet in sets) {
            assertTrue(studySet.isBuiltIn)
            val enabledLower = studySet.studies.count { it.enabled && it.pane == StudyPane.LOWER }
            assertTrue(enabledLower <= 3, "${studySet.id} has $enabledLower lower panes")
            val encoded = json.encodeToString(studySet)
            val decoded = json.decodeFromString<StudySet>(encoded)
            assertEquals(studySet, decoded)
        }

        val defaultSwing = ToSStudyCatalog.defaultSwingStudies()
        assertEquals(5, defaultSwing.size)
        assertEquals(9, defaultSwing[0].intParams["period"])
        assertEquals(21, defaultSwing[1].intParams["period"])
        assertEquals(StudyType.BOLLINGER_BANDS, defaultSwing[2].type)
        assertEquals(StudyType.RSI, defaultSwing[3].type)
        assertEquals(StudyType.MACD, defaultSwing[4].type)
    }

    @Test
    fun `enforceLowerPaneCap disables fourth and later enabled lower studies while keeping upper studies`() {
        val input = listOf(
            ToSStudyCatalog.createDefaultInstance(StudyType.EMA, "u1"),
            ToSStudyCatalog.createDefaultInstance(StudyType.RSI, "l1"),
            ToSStudyCatalog.createDefaultInstance(StudyType.ATR, "l_disabled").copy(enabled = false),
            ToSStudyCatalog.createDefaultInstance(StudyType.MACD, "l2"),
            ToSStudyCatalog.createDefaultInstance(StudyType.SMA, "u2"),
            ToSStudyCatalog.createDefaultInstance(StudyType.OBV, "l3"),
            ToSStudyCatalog.createDefaultInstance(StudyType.CMF, "l4"),
            ToSStudyCatalog.createDefaultInstance(StudyType.RVOL, "l5")
        )

        val capped = ToSStudyCatalog.enforceLowerPaneCap(input, maxLowerPanes = 3)
        assertEquals(8, capped.size)
        assertTrue(capped.first { it.instanceId == "u1" }.enabled)
        assertTrue(capped.first { it.instanceId == "u2" }.enabled)
        assertTrue(capped.first { it.instanceId == "l1" }.enabled)
        assertFalse(capped.first { it.instanceId == "l_disabled" }.enabled)
        assertTrue(capped.first { it.instanceId == "l2" }.enabled)
        assertTrue(capped.first { it.instanceId == "l3" }.enabled)
        assertFalse(capped.first { it.instanceId == "l4" }.enabled)
        assertFalse(capped.first { it.instanceId == "l5" }.enabled)
    }
}
