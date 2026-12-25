package com.schwabquant.app.core.quant.shortdte.guide

import com.schwabquant.app.core.quant.shortdte.AnchorPivot
import com.schwabquant.app.core.quant.shortdte.DeltaTierConfig
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.Layer1Config
import com.schwabquant.app.core.quant.shortdte.Layer2Config
import com.schwabquant.app.core.quant.shortdte.Layer3Config
import com.schwabquant.app.core.quant.shortdte.MacroCatalyst
import com.schwabquant.app.core.quant.shortdte.RiskLimitsConfig
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.SymbolAnchors
import com.schwabquant.app.core.quant.shortdte.TelemetryConfig
import kotlinx.serialization.descriptors.SerialDescriptor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortDteUserGuideCatalogTest {

    private fun SerialDescriptor.elementNames(): Set<String> =
        (0 until elementsCount).map { getElementName(it) }.toSet()

    @Test
    fun `covers 100 percent of SerialName keys across all 10 config classes including duplicate contextual keys`() {
        val descriptors = mapOf(
            "InstitutionalShortDteConfig" to InstitutionalShortDteConfig.serializer().descriptor,
            "Layer1Config" to Layer1Config.serializer().descriptor,
            "Layer2Config" to Layer2Config.serializer().descriptor,
            "Layer3Config" to Layer3Config.serializer().descriptor,
            "DeltaTierConfig" to DeltaTierConfig.serializer().descriptor,
            "RiskLimitsConfig" to RiskLimitsConfig.serializer().descriptor,
            "TelemetryConfig" to TelemetryConfig.serializer().descriptor,
            "SymbolAnchors" to SymbolAnchors.serializer().descriptor,
            "AnchorPivot" to AnchorPivot.serializer().descriptor,
            "MacroCatalyst" to MacroCatalyst.serializer().descriptor
        )

        val expectedAllKeys = descriptors.values.flatMap { it.elementNames() }.toSet()
        val coveredKeys = ShortDteUserGuideCatalog.allCoveredJsonKeys()
        val missingKeys = expectedAllKeys - coveredKeys

        assertEquals(emptySet<String>(), missingKeys, "Uncovered @SerialName keys: $missingKeys")

        // Verify duplicate key names are explicitly documented in BOTH parent contexts
        val layer1CatEntries = ShortDteUserGuideCatalog.settingEntries
            .filter { it.category == ShortDteGuideCategory.LAYER1_REGIME_GEX }
        val riskCatEntries = ShortDteUserGuideCatalog.settingEntries
            .filter { it.category == ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE }
        assertTrue(
            layer1CatEntries.any { "pre_catalyst_max_dte" in it.coveredJsonKeys },
            "layer1.pre_catalyst_max_dte must be covered in Layer 1"
        )
        assertTrue(
            riskCatEntries.any { "pre_catalyst_max_dte" in it.coveredJsonKeys },
            "risk.pre_catalyst_max_dte must be covered in Risk/Lifecycle"
        )
        assertTrue(
            layer1CatEntries.any { "name" in it.coveredJsonKeys && it.jsonPath.contains("macro_catalysts_et") },
            "MacroCatalyst.name must be covered under macro_catalysts_et"
        )
        assertTrue(
            ShortDteUserGuideCatalog.settingEntries.any {
                "name" in it.coveredJsonKeys && it.jsonPath.contains("contract_tiers")
            },
            "DeltaTierConfig.name must be covered under contract_tiers"
        )
    }

    @Test
    fun `all 28 guided fields resolve to complete unique setting entries with valid glossary references`() {
        assertEquals(28, ShortDteGuidedFieldId.entries.size)
        val seenIds = mutableSetOf<String>()

        ShortDteGuidedFieldId.entries.forEach { fieldId ->
            val entry = ShortDteUserGuideCatalog.settingByGuidedField(fieldId)
            assertTrue(seenIds.add(entry.id), "Duplicate setting ID ${entry.id} for $fieldId")
            assertEquals(ShortDteEditSurface.GUIDED_FORM_AND_JSON, entry.surface)
            assertTrue(entry.whatItMeans.isNotBlank(), "Blank whatItMeans on ${entry.id}")
            assertTrue(entry.pipelineRole.isNotBlank(), "Blank pipelineRole on ${entry.id}")
            assertTrue(entry.howAndWhyToRaise.isNotBlank(), "Blank howAndWhyToRaise on ${entry.id}")
            assertTrue(entry.howAndWhyToLower.isNotBlank(), "Blank howAndWhyToLower on ${entry.id}")
            assertTrue(entry.practicalTipOrCaution.isNotBlank(), "Blank practicalTipOrCaution on ${entry.id}")
            assertTrue(entry.relatedGlossaryIds.isNotEmpty(), "Missing relatedGlossaryIds on ${entry.id}")
            entry.relatedGlossaryIds.forEach { glId ->
                assertNotNull(
                    ShortDteUserGuideCatalog.glossaryById(glId),
                    "Setting ${entry.id} references unknown glossary ID $glId"
                )
            }
        }
    }

    @Test
    fun `walkthrough has 6 chapters, glossary has 26 entries, and all cross references resolve`() {
        assertEquals(6, ShortDteUserGuideCatalog.walkthroughChapters.size)
        assertEquals(26, ShortDteUserGuideCatalog.glossaryEntries.size)

        val settingIds = ShortDteUserGuideCatalog.settingEntries.map { it.id }
        assertEquals(settingIds.size, settingIds.toSet().size, "Duplicate setting entry IDs found")

        val glossaryIds = ShortDteUserGuideCatalog.glossaryEntries.map { it.id }
        assertEquals(glossaryIds.size, glossaryIds.toSet().size, "Duplicate glossary entry IDs found")

        ShortDteUserGuideCatalog.walkthroughChapters.forEach { chapter ->
            assertTrue(chapter.bulletPoints.isNotEmpty())
            chapter.relatedSettingIds.forEach { sid ->
                assertNotNull(
                    ShortDteUserGuideCatalog.settingById(sid),
                    "Walkthrough ${chapter.id} references unknown setting ID $sid"
                )
            }
            chapter.relatedGlossaryIds.forEach { gid ->
                assertNotNull(
                    ShortDteUserGuideCatalog.glossaryById(gid),
                    "Walkthrough ${chapter.id} references unknown glossary ID $gid"
                )
            }
        }

        ShortDteUserGuideCatalog.settingEntries.forEach { entry ->
            entry.relatedGlossaryIds.forEach { gid ->
                assertNotNull(
                    ShortDteUserGuideCatalog.glossaryById(gid),
                    "Setting ${entry.id} references unknown glossary ID $gid"
                )
            }
        }

        ShortDteUserGuideCatalog.glossaryEntries.forEach { gl ->
            gl.relatedSettingIds.forEach { sid ->
                assertNotNull(
                    ShortDteUserGuideCatalog.settingById(sid),
                    "Glossary ${gl.id} references unknown setting ID $sid"
                )
            }
        }
    }

    @Test
    fun `ground truth valueExtractor matches Config 9 overrides vs baseline default`() {
        val c9 = ShortDtePresetCatalog.CONFIG9_TIER13
        val base = ShortDtePresetCatalog.BASELINE_DEFAULT

        fun pair(id: String): Pair<String, String> {
            val e = ShortDteUserGuideCatalog.settingById(id)!!
            return e.valueExtractor(c9) to e.valueExtractor(base)
        }

        assertEquals("16.0" to "Disabled (null)", pair("layer1_min_vix_entry"))
        assertEquals("13.5" to "Disabled (null)", pair("layer1_min_vix_entry_call"))
        assertEquals("25.0" to "Disabled (null)", pair("layer1_max_vix_entry"))

        val (selC9, selBase) = pair("risk_selective_trend_start_et")
        assertTrue(selC9.contains("10:20:00"), "Expected 10:20:00 in '$selC9'")
        assertTrue(selBase.contains("10:45:00"), "Expected 10:45:00 in '$selBase'")

        val (stopC9, stopBase) = pair("layer3_max_implied_chart_stop_pct")
        assertTrue(stopC9.contains("28%"), "Expected 28% in '$stopC9'")
        assertEquals("Disabled (null)", stopBase)

        assertEquals("SELECTIVE" to "OFF", pair("risk_eod_unlocked_flatten_mode"))

        val (rollC9, rollBase) = pair("layer2_rolling_anchor_lookback")
        assertTrue(rollC9.contains("30"), "Expected 30 in '$rollC9'")
        assertEquals("Static Pivots (null)", rollBase)

        assertEquals("2%" to "1.50%", pair("risk_put_alloc_pct"))

        val customScaling = c9.copy(risk = c9.risk.copy(t1ScalePct = 0.40, t2ScalePct = 0.45))
        val scalingEntry = ShortDteUserGuideCatalog.settingById("risk_scaling_t1_t2")!!
        val scalingText = scalingEntry.valueExtractor(customScaling)
        assertTrue(scalingText.startsWith("40%/45%"), "Expected dynamic 40%/45% prefix in '$scalingText'")

        val (ratchetC9, ratchetBase) = pair("risk_single_contract_ratchet")
        assertTrue(ratchetC9.contains("40%"), "Expected 40% in '$ratchetC9'")
        assertTrue(ratchetBase.contains("Disabled (null)"), "Expected Disabled (null) in '$ratchetBase'")
    }

    @Test
    fun `multi-token search and category filtering match exact terms and isolate categories`() {
        val tenTwenty = ShortDteUserGuideCatalog.search("10:20")
        assertTrue(tenTwenty.walkthroughs.any { it.id == "wt_config9_windows" })
        assertTrue(tenTwenty.settings.any { it.id == "risk_selective_trend_start_et" })

        val impliedStop = ShortDteUserGuideCatalog.search("max_implied_chart_stop_pct")
        assertTrue(impliedStop.settings.any { it.id == "layer3_max_implied_chart_stop_pct" })

        val tick = ShortDteUserGuideCatalog.search("\$TICK")
        assertTrue(tick.settings.any { it.id == "layer2_call_tick_min" })
        assertTrue(tick.glossary.any { it.id == "gl_tick_vix_twap" })

        val debitSpread = ShortDteUserGuideCatalog.search("debit spread")
        assertTrue(debitSpread.walkthroughs.any { it.id == "wt_single_vs_spreads" })
        assertTrue(debitSpread.settings.any { it.id == "layer3_always_use_debit_spread" })
        assertTrue(debitSpread.glossary.any { it.id == "gl_debit_spread_vs_single" })

        val gammaFlip = ShortDteUserGuideCatalog.search("gamma flip", ShortDteGuideCategory.GLOSSARY)
        assertTrue(gammaFlip.walkthroughs.isEmpty())
        assertTrue(gammaFlip.settings.isEmpty())
        assertTrue(gammaFlip.glossary.any { it.id == "gl_gamma_flip" })

        val runnerLock = ShortDteUserGuideCatalog.search("runner lock", ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE)
        assertTrue(runnerLock.walkthroughs.isEmpty())
        assertTrue(runnerLock.glossary.isEmpty())
        assertTrue(runnerLock.settings.any { it.id == "risk_runner_lock_params" })

        val wtOnly = ShortDteUserGuideCatalog.search("", ShortDteGuideCategory.WALKTHROUGH)
        assertEquals(6, wtOnly.walkthroughs.size)
        assertTrue(wtOnly.settings.isEmpty())
        assertTrue(wtOnly.glossary.isEmpty())
    }

    @Test
    fun `M-1, M-2, and M-3 guide entries match engine ground-truth semantics`() {
        // M-1: shadow_mode_log_inside_hvn bypasses INSIDE_HVN in both SHADOW and LIVE
        val hvnSetting = ShortDteUserGuideCatalog.settingById("shadow_mode_log_inside_hvn")!!
        val hvnText = listOf(
            hvnSetting.whatItMeans,
            hvnSetting.pipelineRole,
            hvnSetting.howAndWhyToRaise,
            hvnSetting.howAndWhyToLower,
            hvnSetting.practicalTipOrCaution
        ).joinToString(" ")
        assertTrue(hvnText.contains("INSIDE_HVN"), "Expected INSIDE_HVN reference")
        assertTrue(hvnText.contains("LIVE"), "Expected explicit LIVE profile warning")
        assertTrue(hvnText.contains("bypass", ignoreCase = true), "Expected bypass warning")
        assertFalse(hvnText.contains("never bypasses", ignoreCase = true))
        assertFalse(hvnText.contains("strictly observational", ignoreCase = true))

        // M-2: dead_zone_put_sizing_mult is a GEX Put Wall magnet haircut active in Prime Windows
        val deadZoneSetting = ShortDteUserGuideCatalog.settingById("risk_alloc_bounds_and_dead_zone")!!
        val deadZoneText = listOf(
            deadZoneSetting.whatItMeans,
            deadZoneSetting.pipelineRole,
            deadZoneSetting.howAndWhyToRaise,
            deadZoneSetting.howAndWhyToLower,
            deadZoneSetting.practicalTipOrCaution
        ).joinToString(" ")
        assertTrue(deadZoneText.contains("!hasGexWallMagnet") || deadZoneText.contains("Put Wall"))
        assertTrue(deadZoneText.contains("Prime Windows", ignoreCase = true))
        assertTrue(deadZoneText.contains("Config 9"))
        assertFalse(deadZoneText.contains("already suppressed", ignoreCase = true))

        // M-3: PUT_SETUP_A = resistance / relief-bounce rejection; PUT_SETUP_B = breakdown + retest
        val putASetting = ShortDteUserGuideCatalog.settingById("layer2_put_setup_a_min_rvol")!!
        assertTrue(
            putASetting.whatItMeans.contains("relief-bounce", ignoreCase = true) ||
                putASetting.whatItMeans.contains("resistance", ignoreCase = true),
            "Expected resistance/relief-bounce description in put_setup_a_min_rvol"
        )
        assertFalse(putASetting.whatItMeans.contains("breakdown-retest", ignoreCase = true))

        val setupsGlossary = ShortDteUserGuideCatalog.glossaryById("gl_four_setups")!!
        val rule = setupsGlossary.formulaOrRule
        val putAIdx = rule.indexOf("PUT_A")
        val putBIdx = rule.indexOf("PUT_B")
        assertTrue(putAIdx >= 0 && putBIdx > putAIdx)
        val putASection = rule.substring(putAIdx, putBIdx)
        val putBSection = rule.substring(putBIdx)
        assertTrue(putASection.contains("resistance", ignoreCase = true) && putASection.contains("relief bounce", ignoreCase = true))
        assertTrue(putBSection.contains("breakdown", ignoreCase = true) && putBSection.contains("retest", ignoreCase = true))
    }
}
