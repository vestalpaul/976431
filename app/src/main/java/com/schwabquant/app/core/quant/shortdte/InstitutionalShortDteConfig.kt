package com.schwabquant.app.core.quant.shortdte

import java.time.LocalDate
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class DailyTrendBias {
    @SerialName("BEARISH")
    BEARISH,

    @SerialName("BULLISH")
    BULLISH,

    @SerialName("NEUTRAL")
    NEUTRAL
}

@Serializable
enum class ExecutionVehicle {
    @SerialName("ETF")
    ETF,

    @SerialName("INDEX_CASH_SETTLED")
    INDEX_CASH_SETTLED
}

@Serializable
enum class DteTierName(val serialKey: String) {
    @SerialName("0_DTE")
    TIER_0_DTE("0_DTE"),

    @SerialName("1_2_DTE")
    TIER_1_2_DTE("1_2_DTE"),

    @SerialName("3_5_DTE")
    TIER_3_5_DTE("3_5_DTE")
}

@Serializable
enum class EodUnlockedFlattenMode {
    @SerialName("OFF")
    OFF,

    @SerialName("SELECTIVE")
    SELECTIVE,

    @SerialName("ALL")
    ALL
}

@Serializable
enum class ShortDteSizingMode {
    @SerialName("MAX_TRADE_DOLLARS")
    MAX_TRADE_DOLLARS,

    @SerialName("LIVE_BROKERAGE_NLV")
    LIVE_BROKERAGE_NLV
}

@Serializable
data class AnchorPivot(
    @SerialName("date")
    val date: String,
    @SerialName("price")
    val price: Double
) {
    fun validate(prefix: String = "AnchorPivot"): List<String> {
        val errors = mutableListOf<String>()
        if (date.isBlank()) {
            errors.add("$prefix.date must be non-empty")
        } else if (runCatching { LocalDate.parse(date.trim().take(10)) }.isFailure) {
            errors.add("$prefix.date must be ISO YYYY-MM-DD, got '$date'")
        }
        if (!price.isFinite() || price <= 0.0) {
            errors.add("$prefix.price must be finite and > 0, got $price")
        }
        return errors
    }
}

@Serializable
data class SymbolAnchors(
    @SerialName("macro_high_A")
    val macroHighA: AnchorPivot,
    @SerialName("climax_low_B")
    val climaxLowB: AnchorPivot,
    @SerialName("lower_high_C")
    val lowerHighC: AnchorPivot
) {
    fun validate(symbol: String): List<String> = buildList {
        addAll(macroHighA.validate("anchor_pivots.$symbol.macro_high_A"))
        addAll(climaxLowB.validate("anchor_pivots.$symbol.climax_low_B"))
        addAll(lowerHighC.validate("anchor_pivots.$symbol.lower_high_C"))
    }
}

@Serializable
data class MacroCatalyst(
    @SerialName("timestamp_et")
    val timestampEt: String,
    @SerialName("name")
    val name: String,
    @SerialName("block_overnight_holds")
    val blockOvernightHolds: Boolean = true
) {
    fun validate(index: Int): List<String> {
        val errors = mutableListOf<String>()
        if (name.isBlank()) {
            errors.add("macro_catalysts_et[$index].name must be non-empty")
        }
        if (timestampEt.isBlank() || !isValidEtTimestamp(timestampEt)) {
            errors.add("macro_catalysts_et[$index].timestamp_et is invalid: '$timestampEt'")
        }
        return errors
    }
}

@Serializable
data class DeltaTierConfig(
    @SerialName("name")
    val name: DteTierName,
    @SerialName("dte_min")
    val dteMin: Int,
    @SerialName("dte_max")
    val dteMax: Int,
    @SerialName("put_delta_min")
    val putDeltaMin: Double,
    @SerialName("put_delta_max")
    val putDeltaMax: Double,
    @SerialName("call_delta_min")
    val callDeltaMin: Double,
    @SerialName("call_delta_max")
    val callDeltaMax: Double,
    @SerialName("max_hold_minutes_put")
    val maxHoldMinutesPut: Int,
    @SerialName("max_hold_minutes_call")
    val maxHoldMinutesCall: Int
) {
    fun validate(key: String): List<String> {
        val errors = mutableListOf<String>()
        if (dteMin < 0 || dteMax < dteMin) {
            errors.add("contract_tiers[$key] invalid DTE bounds: [$dteMin, $dteMax]")
        }
        if (!putDeltaMin.isFinite() || !putDeltaMax.isFinite() ||
            !(putDeltaMin > 0.0 && putDeltaMin <= putDeltaMax && putDeltaMax < 1.0)
        ) {
            errors.add("contract_tiers[$key] invalid put delta range: [$putDeltaMin, $putDeltaMax]")
        }
        if (!callDeltaMin.isFinite() || !callDeltaMax.isFinite() ||
            !(callDeltaMin > 0.0 && callDeltaMin <= callDeltaMax && callDeltaMax < 1.0)
        ) {
            errors.add("contract_tiers[$key] invalid call delta range: [$callDeltaMin, $callDeltaMax]")
        }
        if (maxHoldMinutesPut <= 0) {
            errors.add("contract_tiers[$key].max_hold_minutes_put must be > 0, got $maxHoldMinutesPut")
        }
        if (maxHoldMinutesCall <= 0) {
            errors.add("contract_tiers[$key].max_hold_minutes_call must be > 0, got $maxHoldMinutesCall")
        }
        return errors
    }
}

@Serializable
data class Layer1Config(
    @SerialName("gex_dte_min")
    val gexDteMin: Int = 0,
    @SerialName("gex_dte_max")
    val gexDteMax: Int = 7,
    @SerialName("gex_intraday_dte_max")
    val gexIntradayDteMax: Int = 2,
    @SerialName("dealer_sign_convention")
    val dealerSignConvention: Double = 1.0,
    @SerialName("gamma_flip_span_pct")
    val gammaFlipSpanPct: Double = 0.05,
    @SerialName("gamma_flip_grid_step")
    val gammaFlipGridStep: Double = 0.50,
    @SerialName("risk_free_rate")
    val riskFreeRate: Double = 0.045,
    @SerialName("dividend_yield")
    val dividendYield: Double = 0.0,
    @SerialName("historical_dividend_yield")
    val historicalDividendYield: Double = 0.013,
    @SerialName("positive_gex_sizing_mult")
    val positiveGexSizingMult: Double = 0.65,
    @SerialName("vix_negative_gex_threshold")
    val vixNegativeGexThreshold: Double = 20.0,
    @SerialName("vix_positive_gex_threshold")
    val vixPositiveGexThreshold: Double = 16.0,
    @SerialName("straddle_em_factor")
    val straddleEmFactor: Double = 0.85,
    @SerialName("em_horizons_days")
    val emHorizonsDays: List<Double> = listOf(0.5, 1.0, 2.0, 3.0, 5.0),
    @SerialName("em_sigma_multipliers")
    val emSigmaMultipliers: List<Double> = listOf(0.5, 1.0, 1.5),
    @SerialName("z_high_prob_max")
    val zHighProbMax: Double = 0.50,
    @SerialName("z_standard_max")
    val zStandardMax: Double = 1.00,
    @SerialName("z_stretch_max")
    val zStretchMax: Double = 1.50,
    @SerialName("pre_catalyst_cutoff_et")
    val preCatalystCutoffEt: String = "15:45:00",
    @SerialName("pre_catalyst_max_dte")
    val preCatalystMaxDte: Int = 2,
    @SerialName("post_catalyst_observe_end_et")
    val postCatalystObserveEndEt: String = "09:44:59",
    @SerialName("opex_thursday_cutoff_et")
    val opexThursdayCutoffEt: String = "12:00:00",
    @SerialName("block_positive_gex_entries")
    val blockPositiveGexEntries: Boolean = false,
    @SerialName("min_vix_entry")
    val minVixEntry: Double? = null,
    @SerialName("max_vix_entry")
    val maxVixEntry: Double? = null,
    @SerialName("require_positive_gex_pin_alignment")
    val requirePositiveGexPinAlignment: Boolean = false,
    @SerialName("pin_alignment_deadband_dollars")
    val pinAlignmentDeadbandDollars: Double = 0.25,
    @SerialName("min_vix_entry_call")
    val minVixEntryCall: Double? = null,
    @SerialName("counter_trend_sizing_mult")
    val counterTrendSizingMult: Double = 1.0
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (gexDteMin < 0 || gexDteMax < gexDteMin) {
            errors.add("layer1 invalid GEX DTE range: [$gexDteMin, $gexDteMax]")
        }
        if (gexIntradayDteMax < 0) {
            errors.add("layer1.gex_intraday_dte_max must be >= 0, got $gexIntradayDteMax")
        }
        if (!gammaFlipSpanPct.isFinite() || gammaFlipSpanPct <= 0.0) {
            errors.add("layer1.gamma_flip_span_pct must be finite and > 0, got $gammaFlipSpanPct")
        }
        if (!gammaFlipGridStep.isFinite() || gammaFlipGridStep <= 0.0) {
            errors.add("layer1.gamma_flip_grid_step must be finite and > 0, got $gammaFlipGridStep")
        }
        if (!positiveGexSizingMult.isFinite() || positiveGexSizingMult <= 0.0) {
            errors.add("layer1.positive_gex_sizing_mult must be finite and > 0, got $positiveGexSizingMult")
        }
        if (!straddleEmFactor.isFinite() || straddleEmFactor <= 0.0) {
            errors.add("layer1.straddle_em_factor must be finite and > 0, got $straddleEmFactor")
        }
        if (minVixEntry != null && (!minVixEntry.isFinite() || minVixEntry < 0.0)) {
            errors.add("layer1.min_vix_entry must be finite and >= 0, got $minVixEntry")
        }
        if (maxVixEntry != null && (!maxVixEntry.isFinite() || maxVixEntry < 0.0)) {
            errors.add("layer1.max_vix_entry must be finite and >= 0, got $maxVixEntry")
        }
        if (minVixEntry != null && maxVixEntry != null && minVixEntry > maxVixEntry) {
            errors.add("layer1.min_vix_entry ($minVixEntry) must be <= max_vix_entry ($maxVixEntry)")
        }
        if (!pinAlignmentDeadbandDollars.isFinite() || pinAlignmentDeadbandDollars < 0.0) {
            errors.add(
                "layer1.pin_alignment_deadband_dollars must be finite and >= 0, got $pinAlignmentDeadbandDollars"
            )
        }
        if (minVixEntryCall != null && (!minVixEntryCall.isFinite() || minVixEntryCall < 0.0)) {
            errors.add("layer1.min_vix_entry_call must be finite and >= 0, got $minVixEntryCall")
        }
        if (!counterTrendSizingMult.isFinite() || counterTrendSizingMult <= 0.0) {
            errors.add(
                "layer1.counter_trend_sizing_mult must be finite and > 0, got $counterTrendSizingMult"
            )
        }
        if (!isValidHhMmSs(preCatalystCutoffEt)) {
            errors.add("layer1.pre_catalyst_cutoff_et invalid time: '$preCatalystCutoffEt'")
        }
        if (!isValidHhMmSs(postCatalystObserveEndEt)) {
            errors.add("layer1.post_catalyst_observe_end_et invalid time: '$postCatalystObserveEndEt'")
        }
        if (!isValidHhMmSs(opexThursdayCutoffEt)) {
            errors.add("layer1.opex_thursday_cutoff_et invalid time: '$opexThursdayCutoffEt'")
        }
        return errors
    }
}

@Serializable
data class Layer2Config(
    @SerialName("rvol_lookback_sessions")
    val rvolLookbackSessions: Int = 20,
    @SerialName("rvol_min_periods")
    val rvolMinPeriods: Int = 5,
    @SerialName("rvol_breakout_min")
    val rvolBreakoutMin: Double = 1.25,
    @SerialName("rvol_reclaim_min")
    val rvolReclaimMin: Double = 1.20,
    @SerialName("call_tick_min")
    val callTickMin: Double = 400.0,
    @SerialName("call_tick_window_bars")
    val callTickWindowBars: Int = 3,
    @SerialName("gap_min_pct")
    val gapMinPct: Double = 0.0025,
    @SerialName("resistance_tolerance_pct")
    val resistanceTolerancePct: Double = 0.0015,
    @SerialName("retest_tolerance_pct")
    val retestTolerancePct: Double = 0.0015,
    @SerialName("retest_max_bars")
    val retestMaxBars: Int = 6,
    @SerialName("sweep_reclaim_max_bars")
    val sweepReclaimMaxBars: Int = 6,
    @SerialName("vwap_pullback_tolerance_pct")
    val vwapPullbackTolerancePct: Double = 0.0010,
    @SerialName("chart_stop_buffer_pct")
    val chartStopBufferPct: Double = 0.0005,
    @SerialName("macro_pivot_stop_buffer_dollars")
    val macroPivotStopBufferDollars: Double = 1.00,
    @SerialName("vix_rising_lookback_bars")
    val vixRisingLookbackBars: Int = 2,
    @SerialName("put_setup_a_min_rvol")
    val putSetupAMinRvol: Double = 0.0,
    @SerialName("defer_vwap_pullback_latch_until_accepted")
    val deferVwapPullbackLatchUntilAccepted: Boolean = false,
    @SerialName("rolling_anchor_lookback_sessions")
    val rollingAnchorLookbackSessions: Int? = null,
    @SerialName("wire_profile_and_reclaim_context")
    val wireProfileAndReclaimContext: Boolean = false
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (rvolLookbackSessions < 1) {
            errors.add("layer2.rvol_lookback_sessions must be >= 1, got $rvolLookbackSessions")
        }
        if (rvolMinPeriods < 1 || rvolMinPeriods > rvolLookbackSessions) {
            errors.add("layer2.rvol_min_periods ($rvolMinPeriods) must be in [1, $rvolLookbackSessions]")
        }
        if (!putSetupAMinRvol.isFinite() || putSetupAMinRvol < 0.0) {
            errors.add("layer2.put_setup_a_min_rvol must be finite and >= 0, got $putSetupAMinRvol")
        }
        if (rollingAnchorLookbackSessions != null && rollingAnchorLookbackSessions < 5) {
            errors.add(
                "layer2.rolling_anchor_lookback_sessions must be >= 5 when set, got $rollingAnchorLookbackSessions"
            )
        }
        if (callTickWindowBars < 1) {
            errors.add("layer2.call_tick_window_bars must be >= 1, got $callTickWindowBars")
        }
        if (retestMaxBars < 1) {
            errors.add("layer2.retest_max_bars must be >= 1, got $retestMaxBars")
        }
        if (sweepReclaimMaxBars < 1) {
            errors.add("layer2.sweep_reclaim_max_bars must be >= 1, got $sweepReclaimMaxBars")
        }
        if (vixRisingLookbackBars < 1) {
            errors.add("layer2.vix_rising_lookback_bars must be >= 1, got $vixRisingLookbackBars")
        }
        return errors
    }
}

@Serializable
data class Layer3Config(
    @SerialName("vp_bucket_size")
    val vpBucketSize: Double = 0.25,
    @SerialName("vp_value_area_pct")
    val vpValueAreaPct: Double = 0.70,
    @SerialName("vp_hvn_std_mult")
    val vpHvnStdMult: Double = 1.0,
    @SerialName("vp_lvn_std_mult")
    val vpLvnStdMult: Double = 0.5,
    @SerialName("vp_lvn_percentile")
    val vpLvnPercentile: Double = 25.0,
    @SerialName("vp_inside_hvn_tolerance_pct")
    val vpInsideHvnTolerancePct: Double = 0.0015,
    @SerialName("vp_front_run_dollars")
    val vpFrontRunDollars: Double = 0.35,
    @SerialName("vp_use_proportional_distribution")
    val vpUseProportionalDistribution: Boolean = true,
    @SerialName("fib_ratios")
    val fibRatios: List<Double> = listOf(0.382, 0.50, 0.618, 0.786, 1.00),
    @SerialName("fib_confluence_tolerance_pct")
    val fibConfluenceTolerancePct: Double = 0.0015,
    @SerialName("max_option_spread_dollars")
    val maxOptionSpreadDollars: Double = 0.05,
    @SerialName("max_option_spread_pct_of_mid")
    val maxOptionSpreadPctOfMid: Double = 0.02,
    @SerialName("min_option_open_interest")
    val minOptionOpenInterest: Int = 500,
    @SerialName("high_iv_rank_threshold")
    val highIvRankThreshold: Double = 60.0,
    @SerialName("high_vix_spread_threshold")
    val highVixSpreadThreshold: Double = 25.0,
    @SerialName("spread_width_min_dollars")
    val spreadWidthMinDollars: Double = 5.0,
    @SerialName("spread_width_max_dollars")
    val spreadWidthMaxDollars: Double = 10.0,
    @SerialName("debit_spread_call_long_delta")
    val debitSpreadCallLongDelta: List<Double> = listOf(0.60, 0.65),
    @SerialName("debit_spread_call_short_delta")
    val debitSpreadCallShortDelta: List<Double> = listOf(0.25, 0.35),
    @SerialName("debit_spread_put_long_delta")
    val debitSpreadPutLongDelta: List<Double> = listOf(0.55, 0.65),
    @SerialName("debit_spread_put_short_delta")
    val debitSpreadPutShortDelta: List<Double> = listOf(0.25, 0.35),
    @SerialName("allow_high_iv_put_debit_spread")
    val allowHighIvPutDebitSpread: Boolean = false,
    @SerialName("large_account_spx_threshold")
    val largeAccountSpxThreshold: Double = 250_000.0,
    @SerialName("contract_tiers")
    val contractTiers: Map<String, DeltaTierConfig> = defaultContractTiers(),
    @SerialName("default_dte_tier")
    val defaultDteTier: DteTierName = DteTierName.TIER_1_2_DTE,
    @SerialName("front_run_intraday_walls_t1")
    val frontRunIntradayWallsT1: Boolean = false,
    @SerialName("min_wall_t1_room_em_mult")
    val minWallT1RoomEmMult: Double = 0.15,
    @SerialName("wall_break_proximity_dollars")
    val wallBreakProximityDollars: Double = 1.50,
    @SerialName("tag_wall_magnet_driver")
    val tagWallMagnetDriver: Boolean = false,
    @SerialName("require_put_gex_wall_magnet")
    val requirePutGexWallMagnet: Boolean = false,
    @SerialName("high_atm_iv_spread_threshold")
    val highAtmIvSpreadThreshold: Double? = null,
    @SerialName("iv_rank_lookback_sessions")
    val ivRankLookbackSessions: Int = 60,
    @SerialName("iv_rank_min_periods")
    val ivRankMinPeriods: Int = 20,
    @SerialName("max_implied_chart_stop_pct")
    val maxImpliedChartStopPct: Double? = null,
    @SerialName("always_use_debit_spread")
    val alwaysUseDebitSpread: Boolean = false
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!vpBucketSize.isFinite() || vpBucketSize <= 0.0) {
            errors.add("layer3.vp_bucket_size must be finite and > 0, got $vpBucketSize")
        }
        if (!vpValueAreaPct.isFinite() || vpValueAreaPct <= 0.0 || vpValueAreaPct > 1.0) {
            errors.add("layer3.vp_value_area_pct must be in (0, 1], got $vpValueAreaPct")
        }
        if (!minWallT1RoomEmMult.isFinite() || minWallT1RoomEmMult < 0.0) {
            errors.add("layer3.min_wall_t1_room_em_mult must be finite and >= 0, got $minWallT1RoomEmMult")
        }
        if (!wallBreakProximityDollars.isFinite() || wallBreakProximityDollars < 0.0) {
            errors.add(
                "layer3.wall_break_proximity_dollars must be finite and >= 0, got $wallBreakProximityDollars"
            )
        }
        if (highAtmIvSpreadThreshold != null &&
            (!highAtmIvSpreadThreshold.isFinite() || highAtmIvSpreadThreshold <= 0.0)
        ) {
            errors.add(
                "layer3.high_atm_iv_spread_threshold must be finite and > 0, got $highAtmIvSpreadThreshold"
            )
        }
        if (ivRankLookbackSessions < 5) {
            errors.add("layer3.iv_rank_lookback_sessions must be >= 5, got $ivRankLookbackSessions")
        }
        if (ivRankMinPeriods < 1 || ivRankMinPeriods > ivRankLookbackSessions) {
            errors.add("layer3.iv_rank_min_periods ($ivRankMinPeriods) must be in [1, $ivRankLookbackSessions]")
        }
        if (maxImpliedChartStopPct != null &&
            (!maxImpliedChartStopPct.isFinite() || maxImpliedChartStopPct <= 0.0)
        ) {
            errors.add(
                "layer3.max_implied_chart_stop_pct must be finite and > 0, got $maxImpliedChartStopPct"
            )
        }
        if (!spreadWidthMinDollars.isFinite() || !spreadWidthMaxDollars.isFinite() ||
            spreadWidthMinDollars <= 0.0 || spreadWidthMaxDollars < spreadWidthMinDollars
        ) {
            errors.add(
                "layer3 invalid spread width bounds: [$spreadWidthMinDollars, $spreadWidthMaxDollars]"
            )
        }
        validateDeltaPair("layer3.debit_spread_call_long_delta", debitSpreadCallLongDelta, errors)
        validateDeltaPair("layer3.debit_spread_call_short_delta", debitSpreadCallShortDelta, errors)
        validateDeltaPair("layer3.debit_spread_put_long_delta", debitSpreadPutLongDelta, errors)
        validateDeltaPair("layer3.debit_spread_put_short_delta", debitSpreadPutShortDelta, errors)
        if (!contractTiers.containsKey(defaultDteTier.serialKey)) {
            errors.add("layer3.contract_tiers missing default_dte_tier '${defaultDteTier.serialKey}'")
        }
        contractTiers.forEach { (key, tier) ->
            errors.addAll(tier.validate(key))
        }
        return errors
    }

    private fun validateDeltaPair(name: String, pair: List<Double>, errors: MutableList<String>) {
        if (pair.size != 2 ||
            !pair[0].isFinite() ||
            !pair[1].isFinite() ||
            pair[0] <= 0.0 ||
            pair[1] >= 1.0 ||
            pair[0] > pair[1]
        ) {
            errors.add("$name must be a 2-element [min, max] delta pair in (0, 1) with min <= max, got $pair")
        }
    }
}

@Serializable
data class RiskLimitsConfig(
    @SerialName("put_alloc_pct")
    val putAllocPct: Double = 0.015,
    @SerialName("put_alloc_min_pct")
    val putAllocMinPct: Double = 0.010,
    @SerialName("put_alloc_max_pct")
    val putAllocMaxPct: Double = 0.020,
    @SerialName("call_alloc_pct")
    val callAllocPct: Double = 0.0075,
    @SerialName("call_alloc_min_pct")
    val callAllocMinPct: Double = 0.005,
    @SerialName("call_alloc_max_pct")
    val callAllocMaxPct: Double = 0.0125,
    @SerialName("entry_limit_mid_offset")
    val entryLimitMidOffset: Double = 0.01,
    @SerialName("entry_limit_max_inside_ask")
    val entryLimitMaxInsideAsk: Double = 0.02,
    @SerialName("option_tick_size")
    val optionTickSize: Double = 0.01,
    @SerialName("anti_chase_max_1m_move_pct")
    val antiChaseMax1mMovePct: Double = 0.0015,
    @SerialName("anti_chase_timeout_seconds")
    val antiChaseTimeoutSeconds: Int = 90,
    @SerialName("global_max_consecutive_stops")
    val globalMaxConsecutiveStops: Int = 2,
    @SerialName("global_daily_drawdown_pct")
    val globalDailyDrawdownPct: Double = 0.015,
    @SerialName("call_max_stops_per_day")
    val callMaxStopsPerDay: Int = 2,
    @SerialName("put_hard_premium_stop_pct")
    val putHardPremiumStopPct: Double = -0.25,
    @SerialName("put_hard_premium_ceiling_pct")
    val putHardPremiumCeilingPct: Double = -0.30,
    @SerialName("call_hard_premium_stop_pct")
    val callHardPremiumStopPct: Double = -0.20,
    @SerialName("call_hard_premium_ceiling_pct")
    val callHardPremiumCeilingPct: Double = -0.25,
    @SerialName("put_time_stop_minutes")
    val putTimeStopMinutes: Double = 35.0,
    @SerialName("put_time_stop_mfe_min_pct")
    val putTimeStopMfeMinPct: Double = 0.12,
    @SerialName("call_time_stop_minutes")
    val callTimeStopMinutes: Double = 25.0,
    @SerialName("call_time_stop_mfe_min_pct")
    val callTimeStopMfeMinPct: Double = 0.10,
    @SerialName("time_stop_max_dte")
    val timeStopMaxDte: Int = 1,
    @SerialName("pre_catalyst_max_dte")
    val preCatalystMaxDte: Int = 2,
    @SerialName("stop_marketable_limit_offset")
    val stopMarketableLimitOffset: Double = 0.02,
    @SerialName("t1_scale_pct")
    val t1ScalePct: Double = 0.50,
    @SerialName("t2_scale_pct")
    val t2ScalePct: Double = 0.35,
    @SerialName("put_t1_gain_pct")
    val putT1GainPct: Double = 0.25,
    @SerialName("put_t2_gain_pct")
    val putT2GainPct: Double = 0.60,
    @SerialName("call_t1_gain_pct")
    val callT1GainPct: Double = 0.20,
    @SerialName("call_t2_gain_pct")
    val callT2GainPct: Double = 0.45,
    @SerialName("runner_lock_put_gain_pct")
    val runnerLockPutGainPct: Double = 0.60,
    @SerialName("runner_lock_call_gain_pct")
    val runnerLockCallGainPct: Double = 0.45,
    @SerialName("runner_lock_min_width")
    val runnerLockMinWidth: Double = 3.0,
    @SerialName("runner_lock_max_width")
    val runnerLockMaxWidth: Double = 5.0,
    @SerialName("commission_per_contract")
    val commissionPerContract: Double = 0.65,
    @SerialName("contract_multiplier")
    val contractMultiplier: Int = 100,
    @SerialName("observe_only_start_et")
    val observeOnlyStartEt: String = "09:30:00",
    @SerialName("prime_window_1_start_et")
    val primeWindow1StartEt: String = "09:45:00",
    @SerialName("selective_trend_start_et")
    val selectiveTrendStartEt: String = "10:45:00",
    @SerialName("midday_chop_start_et")
    val middayChopStartEt: String = "11:30:00",
    @SerialName("pre_afternoon_wait_start_et")
    val preAfternoonWaitStartEt: String = "13:30:00",
    @SerialName("prime_window_2_start_et")
    val primeWindow2StartEt: String = "14:00:00",
    @SerialName("exits_only_start_et")
    val exitsOnlyStartEt: String = "15:15:00",
    @SerialName("hard_0dte_flatten_et")
    val hard0dteFlattenEt: String = "15:30:00",
    @SerialName("allow_selective_trend_window")
    val allowSelectiveTrendWindow: Boolean = true,
    @SerialName("single_contract_t1_trail_be")
    val singleContractT1TrailBe: Boolean = false,
    @SerialName("historical_intrabar_bs_reprice")
    val historicalIntrabarBsReprice: Boolean = true,
    @SerialName("runner_lock_min_open_interest")
    val runnerLockMinOpenInterest: Int = 500,
    @SerialName("runner_lock_max_spread_dollars")
    val runnerLockMaxSpreadDollars: Double = 0.15,
    @SerialName("runner_lock_max_spread_pct_of_mid")
    val runnerLockMaxSpreadPctOfMid: Double = 0.02,
    @SerialName("dead_zone_put_sizing_mult")
    val deadZonePutSizingMult: Double = 1.0,
    @SerialName("debit_spread_hard_stop_pct")
    val debitSpreadHardStopPct: Double? = null,
    @SerialName("intrabar_breakeven_stop")
    val intrabarBreakevenStop: Boolean = false,
    @SerialName("breakeven_buffer_dollars")
    val breakevenBufferDollars: Double = 0.0,
    @SerialName("single_contract_ratchet_arm_pct")
    val singleContractRatchetArmPct: Double? = null,
    @SerialName("single_contract_ratchet_floor_pct")
    val singleContractRatchetFloorPct: Double = 0.20,
    @SerialName("eod_unlocked_flatten_mode")
    val eodUnlockedFlattenMode: EodUnlockedFlattenMode = EodUnlockedFlattenMode.OFF,
    @SerialName("eod_unlocked_flatten_et")
    val eodUnlockedFlattenEt: String = "15:45:00",
    @SerialName("eod_unlocked_flatten_max_dte")
    val eodUnlockedFlattenMaxDte: Int = 2,
    @SerialName("eod_unlocked_morning_hold_min")
    val eodUnlockedMorningHoldMin: Double = 180.0,
    @SerialName("selective_trend_require_wall_magnet")
    val selectiveTrendRequireWallMagnet: Boolean = false,
    @SerialName("sizing_mode")
    val sizingMode: ShortDteSizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
    @SerialName("max_base_trade_dollars")
    val maxBaseTradeDollars: Double? = null
) {
    fun effectiveMaxBaseTradeDollars(accountEquity: Double): Double =
        maxBaseTradeDollars ?: (accountEquity * maxOf(putAllocPct, callAllocPct))

    fun impliedStrategyEquity(accountEquity: Double): Double =
        effectiveMaxBaseTradeDollars(accountEquity) / maxOf(1e-9, maxOf(putAllocPct, callAllocPct))

    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!putAllocPct.isFinite() || !putAllocMinPct.isFinite() || !putAllocMaxPct.isFinite() ||
            putAllocPct !in putAllocMinPct..putAllocMaxPct
        ) {
            errors.add("risk.put_alloc_pct=$putAllocPct outside [$putAllocMinPct, $putAllocMaxPct]")
        }
        if (!callAllocPct.isFinite() || !callAllocMinPct.isFinite() || !callAllocMaxPct.isFinite() ||
            callAllocPct !in callAllocMinPct..callAllocMaxPct
        ) {
            errors.add("risk.call_alloc_pct=$callAllocPct outside [$callAllocMinPct, $callAllocMaxPct]")
        }
        if (contractMultiplier <= 0) {
            errors.add("risk.contract_multiplier must be positive, got $contractMultiplier")
        }
        if (!commissionPerContract.isFinite() || commissionPerContract < 0.0) {
            errors.add("risk.commission_per_contract must be non-negative, got $commissionPerContract")
        }
        if (runnerLockMinOpenInterest < 0) {
            errors.add("risk.runner_lock_min_open_interest must be non-negative, got $runnerLockMinOpenInterest")
        }
        if (!runnerLockMaxSpreadDollars.isFinite() || runnerLockMaxSpreadDollars < 0.0) {
            errors.add("risk.runner_lock_max_spread_dollars must be non-negative, got $runnerLockMaxSpreadDollars")
        }
        if (!runnerLockMaxSpreadPctOfMid.isFinite() || runnerLockMaxSpreadPctOfMid < 0.0) {
            errors.add(
                "risk.runner_lock_max_spread_pct_of_mid must be non-negative, got $runnerLockMaxSpreadPctOfMid"
            )
        }
        if (!deadZonePutSizingMult.isFinite() || deadZonePutSizingMult <= 0.0) {
            errors.add("risk.dead_zone_put_sizing_mult must be finite and > 0, got $deadZonePutSizingMult")
        }
        if (debitSpreadHardStopPct != null &&
            (!debitSpreadHardStopPct.isFinite() || debitSpreadHardStopPct >= 0.0)
        ) {
            errors.add("risk.debit_spread_hard_stop_pct must be finite and < 0, got $debitSpreadHardStopPct")
        }
        if (!breakevenBufferDollars.isFinite() || breakevenBufferDollars < 0.0) {
            errors.add("risk.breakeven_buffer_dollars must be finite and >= 0, got $breakevenBufferDollars")
        }
        if (singleContractRatchetArmPct != null &&
            (!singleContractRatchetArmPct.isFinite() || singleContractRatchetArmPct <= 0.0)
        ) {
            errors.add(
                "risk.single_contract_ratchet_arm_pct must be finite and > 0, got $singleContractRatchetArmPct"
            )
        }
        if (!singleContractRatchetFloorPct.isFinite() || singleContractRatchetFloorPct < 0.0) {
            errors.add(
                "risk.single_contract_ratchet_floor_pct must be finite and >= 0, got $singleContractRatchetFloorPct"
            )
        }
        if (singleContractRatchetArmPct != null &&
            singleContractRatchetFloorPct >= singleContractRatchetArmPct
        ) {
            errors.add(
                "risk.single_contract_ratchet_floor_pct ($singleContractRatchetFloorPct) must be < " +
                    "single_contract_ratchet_arm_pct ($singleContractRatchetArmPct)"
            )
        }
        if (eodUnlockedFlattenMaxDte < 0) {
            errors.add("risk.eod_unlocked_flatten_max_dte must be >= 0, got $eodUnlockedFlattenMaxDte")
        }
        if (!eodUnlockedMorningHoldMin.isFinite() || eodUnlockedMorningHoldMin < 0.0) {
            errors.add(
                "risk.eod_unlocked_morning_hold_min must be finite and >= 0, got $eodUnlockedMorningHoldMin"
            )
        }
        if (maxBaseTradeDollars != null && (!maxBaseTradeDollars.isFinite() || maxBaseTradeDollars <= 0.0)) {
            errors.add(
                "risk.max_base_trade_dollars must be finite and > 0 when set, got $maxBaseTradeDollars"
            )
        }
        val timeFields = listOf(
            "observe_only_start_et" to observeOnlyStartEt,
            "prime_window_1_start_et" to primeWindow1StartEt,
            "selective_trend_start_et" to selectiveTrendStartEt,
            "midday_chop_start_et" to middayChopStartEt,
            "pre_afternoon_wait_start_et" to preAfternoonWaitStartEt,
            "prime_window_2_start_et" to primeWindow2StartEt,
            "exits_only_start_et" to exitsOnlyStartEt,
            "hard_0dte_flatten_et" to hard0dteFlattenEt,
            "eod_unlocked_flatten_et" to eodUnlockedFlattenEt
        )
        timeFields.forEach { (fieldName, rawVal) ->
            if (!isValidHhMmSs(rawVal)) {
                errors.add("risk.$fieldName invalid time: '$rawVal'")
            }
        }
        return errors
    }
}

@Serializable
data class TelemetryConfig(
    @SerialName("vega_theta_efficiency_alert_threshold")
    val vegaThetaEfficiencyAlertThreshold: Double = 0.80,
    @SerialName("vega_theta_rolling_window")
    val vegaThetaRollingWindow: Int = 10,
    @SerialName("min_ab_sample_trades")
    val minAbSampleTrades: Int = 25
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!vegaThetaEfficiencyAlertThreshold.isFinite() || vegaThetaEfficiencyAlertThreshold <= 0.0) {
            errors.add(
                "telemetry.vega_theta_efficiency_alert_threshold must be finite and > 0, got $vegaThetaEfficiencyAlertThreshold"
            )
        }
        if (vegaThetaRollingWindow < 1) {
            errors.add("telemetry.vega_theta_rolling_window must be >= 1, got $vegaThetaRollingWindow")
        }
        if (minAbSampleTrades < 1) {
            errors.add("telemetry.min_ab_sample_trades must be >= 1, got $minAbSampleTrades")
        }
        return errors
    }
}

@Serializable
data class InstitutionalShortDteConfig(
    @SerialName("account_equity")
    val accountEquity: Double = 50_000.0,
    @SerialName("daily_trend_bias")
    val dailyTrendBias: DailyTrendBias = DailyTrendBias.BEARISH,
    @SerialName("execution_vehicle")
    val executionVehicle: ExecutionVehicle = ExecutionVehicle.ETF,
    @SerialName("primary_symbols")
    val primarySymbols: List<String> = listOf("SPY", "QQQ"),
    @SerialName("anchor_pivots")
    val anchorPivots: Map<String, SymbolAnchors> = defaultAnchorPivots(),
    @SerialName("macro_catalysts_et")
    val macroCatalystsEt: List<MacroCatalyst> = defaultMacroCatalysts(),
    @SerialName("opex_dates")
    val opexDates: List<String> = listOf("2026-12-18"),
    @SerialName("optional_fib_tiebreaker_enabled")
    val optionalFibTiebreakerEnabled: Boolean = false,
    @SerialName("shadow_mode_log_inside_hvn")
    val shadowModeLogInsideHvn: Boolean = false,
    @SerialName("layer1")
    val layer1: Layer1Config = Layer1Config(),
    @SerialName("layer2")
    val layer2: Layer2Config = Layer2Config(),
    @SerialName("layer3")
    val layer3: Layer3Config = Layer3Config(),
    @SerialName("risk")
    val risk: RiskLimitsConfig = RiskLimitsConfig(),
    @SerialName("telemetry")
    val telemetry: TelemetryConfig = TelemetryConfig()
) {
    fun validate(): List<String> {
        val errors = mutableListOf<String>()
        if (!accountEquity.isFinite() || accountEquity <= 0.0) {
            errors.add("account_equity must be finite and > 0, got $accountEquity")
        }
        if (primarySymbols.isEmpty() || primarySymbols.any { it.isBlank() }) {
            errors.add("primary_symbols must contain at least one non-blank ticker")
        }
        anchorPivots.forEach { (symbol, anchors) ->
            if (symbol.isBlank()) {
                errors.add("anchor_pivots contains a blank symbol key")
            } else {
                errors.addAll(anchors.validate(symbol))
            }
        }
        macroCatalystsEt.forEachIndexed { idx, catalyst ->
            errors.addAll(catalyst.validate(idx))
        }
        opexDates.forEachIndexed { idx, rawDate ->
            if (runCatching { LocalDate.parse(rawDate.trim()) }.isFailure) {
                errors.add("opex_dates[$idx] must be ISO YYYY-MM-DD, got '$rawDate'")
            }
        }
        errors.addAll(layer1.validate())
        errors.addAll(layer2.validate())
        errors.addAll(layer3.validate())
        errors.addAll(risk.validate())
        errors.addAll(telemetry.validate())
        return errors
    }

    fun requireValid(): InstitutionalShortDteConfig {
        val errors = validate()
        require(errors.isEmpty()) {
            "Invalid InstitutionalShortDteConfig: ${errors.joinToString("; ")}"
        }
        return this
    }
}

@Serializable
data class ShortDteStrategyProfile(
    val id: String,
    val name: String,
    val isBuiltIn: Boolean = false,
    val updatedAtEpochMillis: Long = 0L,
    val config: InstitutionalShortDteConfig
)

@Serializable
data class ShortDteProfileStorePayload(
    val schemaVersion: Int = 1,
    val activeProfileId: String = ShortDtePresetCatalog.CONFIG9_TIER13_ID,
    val profiles: List<ShortDteStrategyProfile> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
object ShortDteJsonCodec {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
        prettyPrint = true
        coerceInputValues = false
    }

    fun encodeConfig(config: InstitutionalShortDteConfig): String =
        json.encodeToString(InstitutionalShortDteConfig.serializer(), config)

    fun decodeConfig(rawJson: String): InstitutionalShortDteConfig {
        val decoded = json.decodeFromString(InstitutionalShortDteConfig.serializer(), rawJson)
        val normalized = decoded.copy(
            primarySymbols = decoded.primarySymbols.map { it.trim().uppercase() }.filter { it.isNotEmpty() },
            anchorPivots = decoded.anchorPivots.entries.associate { (k, v) -> k.trim().uppercase() to v }
        )
        return normalized.requireValid()
    }

    fun encodeStorePayload(payload: ShortDteProfileStorePayload): String =
        json.encodeToString(ShortDteProfileStorePayload.serializer(), payload)

    fun decodeStorePayload(rawJson: String): ShortDteProfileStorePayload =
        json.decodeFromString(ShortDteProfileStorePayload.serializer(), rawJson)
}

fun defaultContractTiers(): Map<String, DeltaTierConfig> = linkedMapOf(
    DteTierName.TIER_0_DTE.serialKey to DeltaTierConfig(
        name = DteTierName.TIER_0_DTE,
        dteMin = 0,
        dteMax = 0,
        putDeltaMin = 0.40,
        putDeltaMax = 0.55,
        callDeltaMin = 0.50,
        callDeltaMax = 0.65,
        maxHoldMinutesPut = 60,
        maxHoldMinutesCall = 45
    ),
    DteTierName.TIER_1_2_DTE.serialKey to DeltaTierConfig(
        name = DteTierName.TIER_1_2_DTE,
        dteMin = 1,
        dteMax = 2,
        putDeltaMin = 0.45,
        putDeltaMax = 0.60,
        callDeltaMin = 0.55,
        callDeltaMax = 0.65,
        maxHoldMinutesPut = 360,
        maxHoldMinutesCall = 240
    ),
    DteTierName.TIER_3_5_DTE.serialKey to DeltaTierConfig(
        name = DteTierName.TIER_3_5_DTE,
        dteMin = 3,
        dteMax = 5,
        putDeltaMin = 0.50,
        putDeltaMax = 0.65,
        callDeltaMin = 0.60,
        callDeltaMax = 0.70,
        maxHoldMinutesPut = 1170,
        maxHoldMinutesCall = 780
    )
)

fun defaultAnchorPivots(): Map<String, SymbolAnchors> = linkedMapOf(
    "SPY" to SymbolAnchors(
        macroHighA = AnchorPivot(date = "2026-10-06", price = 781.62),
        climaxLowB = AnchorPivot(date = "2026-11-20", price = 686.75),
        lowerHighC = AnchorPivot(date = "2026-12-02", price = 741.32)
    ),
    "QQQ" to SymbolAnchors(
        macroHighA = AnchorPivot(date = "2026-10-06", price = 762.86),
        climaxLowB = AnchorPivot(date = "2026-11-20", price = 606.23),
        lowerHighC = AnchorPivot(date = "2026-12-03", price = 675.47)
    )
)

fun defaultMacroCatalysts(): List<MacroCatalyst> = listOf(
    MacroCatalyst(
        timestampEt = "2026-12-16T08:30:00-05:00",
        name = "Advance Retail Sales",
        blockOvernightHolds = true
    ),
    MacroCatalyst(
        timestampEt = "2026-12-17T08:30:00-05:00",
        name = "Jobless Claims / Housing Starts / Philly Fed",
        blockOvernightHolds = true
    ),
    // 2027 BLS Employment Situation (NFP) & CPI (08:30:00 ET) + FOMC (14:00:00 ET)
    MacroCatalyst("2027-01-08T08:30:00-05:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-01-13T08:30:00-05:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-01-27T14:00:00-05:00", "FOMC Rate Decision", true),
    MacroCatalyst("2027-02-05T08:30:00-05:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-02-11T08:30:00-05:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-03-05T08:30:00-05:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-03-10T08:30:00-05:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-03-17T14:00:00-04:00", "FOMC Rate Decision & SEP", true),
    MacroCatalyst("2027-04-02T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-04-13T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-04-28T14:00:00-04:00", "FOMC Rate Decision", true),
    MacroCatalyst("2027-05-07T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-05-12T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-06-04T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-06-09T14:00:00-04:00", "FOMC Rate Decision & SEP", true),
    MacroCatalyst("2027-06-10T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-07-02T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-07-14T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-07-28T14:00:00-04:00", "FOMC Rate Decision", true),
    MacroCatalyst("2027-08-06T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-08-11T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-09-03T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-09-14T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-09-15T14:00:00-04:00", "FOMC Rate Decision & SEP", true),
    MacroCatalyst("2027-10-08T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-10-14T08:30:00-04:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-10-27T14:00:00-04:00", "FOMC Policy Statement", true),
    MacroCatalyst("2027-11-05T08:30:00-04:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-11-10T08:30:00-05:00", "BLS Consumer Price Index (CPI)", true),
    MacroCatalyst("2027-11-17T14:00:00-05:00", "FOMC Rate Decision & SEP", true),
    MacroCatalyst("2027-12-03T08:30:00-05:00", "BLS Employment Situation (NFP)", true),
    MacroCatalyst("2027-12-10T08:30:00-05:00", "BLS Consumer Price Index (CPI)", true)
)

private fun isValidHhMmSs(raw: String): Boolean {
    val trimmed = raw.trim()
    val parts = trimmed.split(":")
    if (parts.size !in 2..3) return false
    return runCatching {
        val h = parts[0].toInt()
        val m = parts[1].toInt()
        val s = if (parts.size == 3) parts[2].toInt() else 0
        LocalTime.of(h, m, s)
        true
    }.getOrDefault(false)
}

private fun isValidEtTimestamp(raw: String): Boolean {
    val trimmed = raw.trim()
    return runCatching { OffsetDateTime.parse(trimmed) }.isSuccess ||
        runCatching { ZonedDateTime.parse(trimmed) }.isSuccess ||
        runCatching { java.time.LocalDateTime.parse(trimmed.replace(' ', 'T')) }.isSuccess
}
