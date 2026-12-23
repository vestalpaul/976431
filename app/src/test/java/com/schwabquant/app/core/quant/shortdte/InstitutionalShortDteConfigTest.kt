package com.schwabquant.app.core.quant.shortdte

import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class InstitutionalShortDteConfigTest {

    @Test
    fun `decodes verbatim config9_tier13_short_dte json identically to CONFIG9_TIER13 preset`() {
        val rawConfig9Json = """
            {
              "account_equity": 50000.0,
              "daily_trend_bias": "BEARISH",
              "primary_symbols": ["SPY", "QQQ"],
              "anchor_pivots": {
                "SPY": {
                  "macro_high_A": { "date": "2026-06-01", "price": 715.0 },
                  "climax_low_B": { "date": "2026-06-01", "price": 700.0 },
                  "lower_high_C": { "date": "2026-06-01", "price": 710.0 }
                },
                "QQQ": {
                  "macro_high_A": { "date": "2026-06-01", "price": 640.0 },
                  "climax_low_B": { "date": "2026-06-01", "price": 620.0 },
                  "lower_high_C": { "date": "2026-06-01", "price": 635.0 }
                }
              },
              "layer1": {
                "block_positive_gex_entries": false,
                "min_vix_entry": 16.0,
                "max_vix_entry": 25.0,
                "min_vix_entry_call": 13.5,
                "require_positive_gex_pin_alignment": true
              },
              "layer2": {
                "put_setup_a_min_rvol": 1.0,
                "defer_vwap_pullback_latch_until_accepted": true,
                "rolling_anchor_lookback_sessions": 30,
                "wire_profile_and_reclaim_context": true
              },
              "layer3": {
                "allow_high_iv_put_debit_spread": true,
                "default_dte_tier": "1_2_DTE",
                "front_run_intraday_walls_t1": true,
                "tag_wall_magnet_driver": true,
                "max_implied_chart_stop_pct": 0.28
              },
              "risk": {
                "put_alloc_pct": 0.02,
                "call_alloc_pct": 0.0125,
                "allow_selective_trend_window": false,
                "selective_trend_start_et": "10:20:00",
                "single_contract_t1_trail_be": true,
                "dead_zone_put_sizing_mult": 0.65,
                "intrabar_breakeven_stop": true,
                "breakeven_buffer_dollars": 0.03,
                "single_contract_ratchet_arm_pct": 0.40,
                "single_contract_ratchet_floor_pct": 0.20,
                "eod_unlocked_flatten_mode": "SELECTIVE",
                "eod_unlocked_flatten_et": "15:45:00"
              }
            }
        """.trimIndent()

        val decoded = ShortDteJsonCodec.decodeConfig(rawConfig9Json)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, decoded)
        assertTrue(decoded.validate().isEmpty())

        // Verify inherited defaults from BASELINE_DEFAULT remain intact
        assertEquals(ExecutionVehicle.ETF, decoded.executionVehicle)
        assertEquals(listOf("2026-12-18"), decoded.opexDates)
        assertEquals(0.85, decoded.layer1.straddleEmFactor, 1e-12)
        assertEquals(0.65, decoded.layer1.positiveGexSizingMult, 1e-12)
        assertEquals(listOf(0.55, 0.65), decoded.layer3.debitSpreadPutLongDelta)
        assertEquals(3, decoded.layer3.contractTiers.size)
        assertEquals(0.65, decoded.risk.commissionPerContract, 1e-12)
    }

    @Test
    fun `round trips config and profile store payload cleanly with snake_case keys`() {
        val encoded = ShortDteJsonCodec.encodeConfig(ShortDtePresetCatalog.CONFIG9_TIER13)
        assertTrue(encoded.contains("\"default_dte_tier\": \"1_2_DTE\""))
        assertTrue(encoded.contains("\"eod_unlocked_flatten_mode\": \"SELECTIVE\""))
        assertTrue(encoded.contains("\"debit_spread_put_long_delta\""))
        assertFalse(encoded.contains("\"high_atm_iv_spread_threshold\": null"))

        val roundTripped = ShortDteJsonCodec.decodeConfig(encoded)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13, roundTripped)

        val seeded = ShortDtePresetCatalog.defaultSeededProfiles(nowEpochMillis = 1_750_000_000_000L)
        assertEquals(2, seeded.size)
        assertEquals(ShortDtePresetCatalog.CONFIG9_TIER13_ID, seeded[0].id)
        assertEquals(ShortDtePresetCatalog.BASELINE_DEFAULT_ID, seeded[1].id)
        assertTrue(seeded.all { it.isBuiltIn })

        val storePayload = ShortDteProfileStorePayload(
            schemaVersion = 1,
            activeProfileId = ShortDtePresetCatalog.CONFIG9_TIER13_ID,
            profiles = seeded
        )
        val encodedStore = ShortDteJsonCodec.encodeStorePayload(storePayload)
        val decodedStore = ShortDteJsonCodec.decodeStorePayload(encodedStore)
        assertEquals(storePayload, decodedStore)
    }

    @Test
    fun `ignores unknown keys but rejects unknown enum values strictly`() {
        val withUnknown = """
            {
              "account_equity": 75000.0,
              "future_experimental_flag": true,
              "layer1": { "min_vix_entry": 15.0, "unknown_sub_key": 42 }
            }
        """.trimIndent()
        val decoded = ShortDteJsonCodec.decodeConfig(withUnknown)
        assertEquals(75_000.0, decoded.accountEquity, 1e-9)
        assertEquals(15.0, decoded.layer1.minVixEntry)

        val invalidEnumJson = """
            {
              "daily_trend_bias": "SUPER_BULLISH"
            }
        """.trimIndent()
        assertThrows(SerializationException::class.java) {
            ShortDteJsonCodec.decodeConfig(invalidEnumJson)
        }
    }

    @Test
    fun `validate and requireValid catch invalid config invariants across all sections`() {
        val invalid = InstitutionalShortDteConfig(
            accountEquity = -1000.0,
            primarySymbols = emptyList(),
            layer1 = Layer1Config(minVixEntry = 28.0, maxVixEntry = 20.0, counterTrendSizingMult = 0.0),
            layer2 = Layer2Config(putSetupAMinRvol = -0.5, rollingAnchorLookbackSessions = 3),
            layer3 = Layer3Config(
                debitSpreadPutLongDelta = listOf(0.70, 0.50),
                maxImpliedChartStopPct = 0.0
            ),
            risk = RiskLimitsConfig(
                putAllocPct = 0.05,
                debitSpreadHardStopPct = 0.10,
                singleContractRatchetArmPct = 0.25,
                singleContractRatchetFloorPct = 0.30,
                eodUnlockedFlattenEt = "25:99:00"
            )
        )
        val errors = invalid.validate()
        assertTrue(errors.any { it.contains("account_equity") })
        assertTrue(errors.any { it.contains("primary_symbols") })
        assertTrue(errors.any { it.contains("min_vix_entry") })
        assertTrue(errors.any { it.contains("counter_trend_sizing_mult") })
        assertTrue(errors.any { it.contains("put_setup_a_min_rvol") })
        assertTrue(errors.any { it.contains("rolling_anchor_lookback_sessions") })
        assertTrue(errors.any { it.contains("debit_spread_put_long_delta") })
        assertTrue(errors.any { it.contains("max_implied_chart_stop_pct") })
        assertTrue(errors.any { it.contains("put_alloc_pct") })
        assertTrue(errors.any { it.contains("debit_spread_hard_stop_pct") })
        assertTrue(errors.any { it.contains("single_contract_ratchet_floor_pct") })
        assertTrue(errors.any { it.contains("eod_unlocked_flatten_et") })

        assertThrows(IllegalArgumentException::class.java) {
            invalid.requireValid()
        }
    }

    @Test
    fun `D-6 sizing mode, max_base_trade_dollars, and always_use_debit_spread round-trip and scale proportionally`() {
        val cfg9 = ShortDtePresetCatalog.CONFIG9_TIER13
        assertEquals(ShortDteSizingMode.MAX_TRADE_DOLLARS, cfg9.risk.sizingMode)
        assertEquals(null, cfg9.risk.maxBaseTradeDollars)
        assertFalse(cfg9.layer3.alwaysUseDebitSpread)
        assertEquals(1_000.0, cfg9.risk.effectiveMaxBaseTradeDollars(50_000.0), 1e-9)
        assertEquals(50_000.0, cfg9.risk.impliedStrategyEquity(50_000.0), 1e-9)

        val customRisk = cfg9.risk.copy(
            sizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
            maxBaseTradeDollars = 2_000.0
        )
        val implied = customRisk.impliedStrategyEquity(500_000.0)
        assertEquals(100_000.0, implied, 1e-9)
        assertEquals(2_000.0, implied * customRisk.putAllocPct, 1e-9)
        assertEquals(1_250.0, implied * customRisk.callAllocPct, 1e-9)
        assertEquals(1_300.0, implied * customRisk.putAllocPct * cfg9.layer1.positiveGexSizingMult, 1e-9)
        assertEquals(-1_500.0, -implied * customRisk.globalDailyDrawdownPct, 1e-9)

        val badCap = cfg9.copy(risk = cfg9.risk.copy(maxBaseTradeDollars = 0.0))
        assertTrue(badCap.validate().any { it.contains("max_base_trade_dollars") })

        val customCfg = cfg9.copy(
            layer3 = cfg9.layer3.copy(alwaysUseDebitSpread = true),
            risk = customRisk.copy(sizingMode = ShortDteSizingMode.LIVE_BROKERAGE_NLV)
        )
        val encoded = ShortDteJsonCodec.encodeConfig(customCfg)
        assertTrue(encoded.contains("\"always_use_debit_spread\": true"))
        assertTrue(encoded.contains("\"sizing_mode\": \"LIVE_BROKERAGE_NLV\""))
        assertTrue(encoded.contains("\"max_base_trade_dollars\": 2000.0"))
        assertEquals(customCfg, ShortDteJsonCodec.decodeConfig(encoded))
    }
}
