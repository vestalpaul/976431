package com.schwabquant.app.core.quant.shortdte.guide

import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import java.util.Locale

internal object ShortDteGuideRiskSettingsData {
    private fun f1(v: Double): String = String.format(Locale.US, "%.1f", v)
    private fun f2(v: Double): String = String.format(Locale.US, "%.2f", v)
    private fun fPct(v: Double): String {
        val pct = v * 100.0
        return if (kotlin.math.abs(pct - kotlin.math.round(pct)) < 1e-9) {
            String.format(Locale.US, "%.0f%%", pct)
        } else {
            String.format(Locale.US, "%.2f%%", pct)
        }
    }

    val executionAndRiskSettings: List<ShortDteSettingGuideEntry> = listOf(
        // === SIZING & ALLOCATION ===
        ShortDteSettingGuideEntry(
            id = "risk_sizing_mode",
            title = "Sizing Mode",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.sizing_mode",
            coveredJsonKeys = setOf("risk", "sizing_mode"),
            guidedFieldId = ShortDteGuidedFieldId.SIZING_MODE,
            whatItMeans = "Chooses between MAX_TRADE_DOLLARS (proportional cap via max_base_trade_dollars) and LIVE_BROKERAGE_NLV (scales off live Schwab netLiquidationValue).",
            pipelineRole = "Root sizing basis for entry risk caps, GEX/dead-zone haircuts, daily drawdown stops, manual risk resets, and SPX/XSP threshold checks.",
            howAndWhyToRaise = "Select LIVE_BROKERAGE_NLV to compound automatically with verified live brokerage equity (fails closed when NLV is unavailable).",
            howAndWhyToLower = "Select MAX_TRADE_DOLLARS (default) to cap absolute risk per trade on a large account while preserving asymmetric Put/Call haircuts.",
            practicalTipOrCaution = "Both modes clamp final contract count by available optionBuyingPower so margin limits are never exceeded.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv"),
            valueExtractor = {
                if (it.risk.sizingMode == ShortDteSizingMode.MAX_TRADE_DOLLARS) "MAX_TRADE_DOLLARS" else "LIVE_BROKERAGE_NLV"
            }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_max_base_trade_dollars",
            title = "Max Base Trade Dollars",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.max_base_trade_dollars",
            coveredJsonKeys = setOf("max_base_trade_dollars"),
            guidedFieldId = ShortDteGuidedFieldId.MAX_BASE_TRADE_DOLLARS,
            whatItMeans = "Optional USD dollar cap ($) on the largest base single-trade allocation (blank/null = account_equity × max(put_alloc_pct, call_alloc_pct)).",
            pipelineRole = "Under MAX_TRADE_DOLLARS, computes impliedStrategyEquity = cap / max(put_alloc_pct, call_alloc_pct) so all haircuts scale proportionally.",
            howAndWhyToRaise = "Raise cautiously only after 25+ live/shadow trades verify expectancy and slippage stay inside projections.",
            howAndWhyToLower = "Lower (e.g., \$1,000 -> \$600) to throttle absolute dollar risk during drawdowns or initial live ramp-up without editing % ratios.",
            practicalTipOrCaution = "Must be finite and > 0 when set; ignored when sizing_mode = LIVE_BROKERAGE_NLV.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv"),
            valueExtractor = {
                it.risk.maxBaseTradeDollars?.let { v -> "\$${String.format(Locale.US, "%,.0f", v)}" } ?: "Auto (null)"
            }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_put_alloc_pct",
            title = "Put Allocation %",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.put_alloc_pct",
            coveredJsonKeys = setOf("put_alloc_pct"),
            guidedFieldId = ShortDteGuidedFieldId.PUT_ALLOC_PCT,
            whatItMeans = "Decimal fraction of strategy equity risked per Put entry before GEX/dead-zone haircuts (0.02 = 2.0%).",
            pipelineRole = "Layer 3 entry sizing cap for TradeDirection.PUT trades; multiplied by positive_gex_sizing_mult (0.65x) in Positive GEX.",
            howAndWhyToRaise = "Raise (up to Guided Form max 10%, recommended <= 2.5%) only on proven high-PF setups with tight stops.",
            howAndWhyToLower = "Lower (e.g., 0.02 -> 0.0125) to equalize risk with Calls or reduce single-trade variance in choppy tape.",
            practicalTipOrCaution = "Guided Form auto-widens put_alloc_min/max bounds when saving custom values; raw JSON rejects values outside [min, max].",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv", "gl_dealer_gex"),
            valueExtractor = { fPct(it.risk.putAllocPct) }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_call_alloc_pct",
            title = "Call Allocation %",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.call_alloc_pct",
            coveredJsonKeys = setOf("call_alloc_pct"),
            guidedFieldId = ShortDteGuidedFieldId.CALL_ALLOC_PCT,
            whatItMeans = "Decimal fraction of strategy equity risked per Call entry (0.0125 = 1.25%). Intentionally smaller than Put allocation.",
            pipelineRole = "Layer 3 entry sizing cap for TradeDirection.CALL trades reflecting slower upside drift vs sharper downside repricing.",
            howAndWhyToRaise = "Raise toward put_alloc_pct during confirmed sustained bull regimes above rising macro averages.",
            howAndWhyToLower = "Lower (e.g., 0.0125 -> 0.0075) during bear/distribution regimes to keep counter-trend bounce calls small.",
            practicalTipOrCaution = "Input as decimal (0.0125 = 1.25%), not whole percent.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv"),
            valueExtractor = { fPct(it.risk.callAllocPct) }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_alloc_bounds_and_dead_zone",
            title = "Allocation Guardrails & Dead-Zone Multiplier",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{put_alloc_min_pct, put_alloc_max_pct, call_alloc_min_pct, call_alloc_max_pct, dead_zone_put_sizing_mult}",
            coveredJsonKeys = setOf("put_alloc_min_pct", "put_alloc_max_pct", "call_alloc_min_pct", "call_alloc_max_pct", "dead_zone_put_sizing_mult"),
            guidedFieldId = null,
            whatItMeans = "Validation bounds ([min, max] decimals) around Put/Call allocations plus dead_zone_put_sizing_mult (Config 9 = 0.65x), a GEX dead-zone Put sizing haircut applied to every Put entry lacking a nearby Negative-GEX Put Wall magnet (!hasGexWallMagnet).",
            pipelineRole = "Prevents accidental fat-finger allocation edits in Raw JSON and scales down Put sizing when neither spot nor T1 is within wall_break_proximity_dollars (\$1.50) of a Negative-GEX Put Wall; in Positive GEX, caps non-compoundingly at min(positive_gex_sizing_mult, dead_zone_put_sizing_mult).",
            howAndWhyToRaise = "Raise dead_zone_put_sizing_mult toward 1.0 only if Put entries without a nearby GEX Put Wall magnet match wall-magnet expectancy.",
            howAndWhyToLower = "Lower dead_zone_put_sizing_mult (e.g., 0.50) to further reduce Put sizing when no Negative-GEX Put Wall magnet sits within \$1.50 of spot or T1.",
            practicalTipOrCaution = "NOT a midday time-window setting: remains active during Prime Windows 1 & 2 (09:45–10:20 and 14:00–15:15 ET) under Config 9, trimming Put base allocation from 2.0% to 1.3% whenever no GEX Put Wall magnet is nearby.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv"),
            valueExtractor = { "DeadZone ${f2(it.risk.deadZonePutSizingMult)}x" }
        ),

        // === ENTRY EXECUTION & ANTI-CHASE ===
        ShortDteSettingGuideEntry(
            id = "risk_entry_limit_and_anti_chase",
            title = "Entry Limit Pricing & 90s Anti-Chase",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{entry_limit_mid_offset, entry_limit_max_inside_ask, option_tick_size, anti_chase_max_1m_move_pct, anti_chase_timeout_seconds}",
            coveredJsonKeys = setOf("entry_limit_mid_offset", "entry_limit_max_inside_ask", "option_tick_size", "anti_chase_max_1m_move_pct", "anti_chase_timeout_seconds"),
            guidedFieldId = null,
            whatItMeans = "Controls initial entry limit offset above mid (\$0.01), max peg inside ask (\$0.02), tick increment (\$0.01), and anti-chase cancellation rules (0.15% 1m move / 90s timeout).",
            pipelineRole = "Prices OrderDraft limit entries conservatively and instructs the 24/5 Sentinel daemon when to cancel stale unfilled working entries.",
            howAndWhyToRaise = "Raise timeout slightly (120s) on slower ETFs; raise option_tick_size to \$0.05 for non-penny \$SPX/\$XND series.",
            howAndWhyToLower = "Tighten anti_chase_max_1m_move_pct (0.0010) to cancel faster when price blasts away before fill.",
            practicalTipOrCaution = "Never use market orders on options; keep entry limits anchored inside the bid-ask spread.",
            relatedGlossaryIds = listOf("gl_anti_chase"),
            valueExtractor = { "Mid+\$${f2(it.risk.entryLimitMidOffset)} / ${it.risk.antiChaseTimeoutSeconds}s / ${fPct(it.risk.antiChaseMax1mMovePct)}" }
        ),

        // === CIRCUIT BREAKERS & HARD STOPS ===
        ShortDteSettingGuideEntry(
            id = "risk_global_max_consecutive_stops",
            title = "Global Max Consecutive Full Stops",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.global_max_consecutive_stops",
            coveredJsonKeys = setOf("global_max_consecutive_stops"),
            guidedFieldId = ShortDteGuidedFieldId.GLOBAL_MAX_CONSECUTIVE_STOPS,
            whatItMeans = "Integer count of back-to-back full stops (HARD_PREMIUM_STOP or pre-T1 CHART_STOP) that halts all new entries for the rest of the ET session.",
            pipelineRole = "Enforced by ShortDteSessionRiskTracker before every new entry cycle in both Desk and Sentinel daemon.",
            howAndWhyToRaise = "Raise (2 -> 3) only if trading tiny size and expecting occasional multi-stop whipsaws before a major trend leg.",
            howAndWhyToLower = "Lower to 1 for ultra-defensive 'one strike and out' capital preservation on chop days.",
            practicalTipOrCaution = "Partial/T1-protected stops, time stops, and EOD flattens do NOT count as full stops.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy"),
            valueExtractor = { "${it.risk.globalMaxConsecutiveStops} stops" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_global_daily_drawdown_pct",
            title = "Global Daily Drawdown Halt %",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.global_daily_drawdown_pct",
            coveredJsonKeys = setOf("global_daily_drawdown_pct"),
            guidedFieldId = ShortDteGuidedFieldId.GLOBAL_DAILY_DRAWDOWN_PCT,
            whatItMeans = "Decimal daily realized loss limit relative to start-of-day strategy equity (0.015 = -1.5% halt).",
            pipelineRole = "Trips the session circuit breaker when dailyRealizedPnlUsd <= -globalDailyDrawdownPct × startOfDayEquity.",
            howAndWhyToRaise = "Raise (e.g., 0.015 -> 0.025) only if higher per-trade allocations would otherwise halt the day after a single stop.",
            howAndWhyToLower = "Lower (e.g., 0.010 = -1.0%) to clamp max daily pain tightly; works proportionally under MAX_TRADE_DOLLARS.",
            practicalTipOrCaution = "Input as positive decimal (0.015 means -1.5% daily halt); never exceed what you can recover calmly.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv", "gl_stop_hierarchy"),
            valueExtractor = { "-${fPct(it.risk.globalDailyDrawdownPct)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_call_max_stops_per_day",
            title = "Call Max Stops Per Day",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.call_max_stops_per_day",
            coveredJsonKeys = setOf("call_max_stops_per_day"),
            guidedFieldId = null,
            whatItMeans = "Call-specific daily full-stop limit halting additional Call entries while still allowing Puts if global lockout has not tripped.",
            pipelineRole = "Asymmetric risk guard inside ShortDteSessionRiskTracker protecting against repeated failed bounce attempts during liquidation days.",
            howAndWhyToRaise = "Raise to 3 in strong bull markets where failed morning dips frequently reclaim on a later attempt.",
            howAndWhyToLower = "Lower to 1 during heavy bear trends to stop fighting falling knives.",
            practicalTipOrCaution = "Global consecutive stops still override this limit if reached first.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy"),
            valueExtractor = { "${it.risk.callMaxStopsPerDay} call stops" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_put_hard_premium_stop_pct",
            title = "Put Hard Premium Stop %",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.put_hard_premium_stop_pct",
            coveredJsonKeys = setOf("put_hard_premium_stop_pct"),
            guidedFieldId = ShortDteGuidedFieldId.PUT_HARD_PREMIUM_STOP_PCT,
            whatItMeans = "Negative decimal loss cap triggering continuous HARD_PREMIUM_STOP (Priority #5) on open Put positions (-0.25 = -25% loss).",
            pipelineRole = "Evaluated continuously without waiting for a 5m bar close; marks isFullStop = true and increments consecutive stop counters.",
            howAndWhyToRaise = "Move closer to zero (e.g., -0.20) to cut losers faster and save capital on choppy breakdowns.",
            howAndWhyToLower = "Widen (e.g., -0.30) only when gamma swings regularly shake out good entries; never drop below -0.30 ceiling.",
            practicalTipOrCaution = "Must be strictly negative in (-1.0, 0.0) — entering positive 0.25 fails validation.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy", "gl_chart_stop_geometry"),
            valueExtractor = { "${fPct(it.risk.putHardPremiumStopPct)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_call_hard_premium_stop_pct",
            title = "Call Hard Premium Stop %",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.call_hard_premium_stop_pct",
            coveredJsonKeys = setOf("call_hard_premium_stop_pct"),
            guidedFieldId = ShortDteGuidedFieldId.CALL_HARD_PREMIUM_STOP_PCT,
            whatItMeans = "Negative decimal loss cap triggering continuous HARD_PREMIUM_STOP (Priority #5) on open Call positions (-0.20 = -20% loss).",
            pipelineRole = "Continuous downside loss cap for Call options; tighter than puts to reflect faster IV crush during failed upside pops.",
            howAndWhyToRaise = "Tighten (e.g., -0.15) to reduce bleed on low-conviction rally attempts.",
            howAndWhyToLower = "Widen (e.g., -0.25) only if high-VIX squeeze volatility triggers premature shakeouts.",
            practicalTipOrCaution = "Must be strictly negative in (-1.0, 0.0); counts as a full stop and increments call_full_stops_today.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy", "gl_chart_stop_geometry"),
            valueExtractor = { "${fPct(it.risk.callHardPremiumStopPct)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_hard_stop_ceilings_and_spread",
            title = "Hard-Stop Ceilings, Spread Stop & Limit Offset",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{put_hard_premium_ceiling_pct, call_hard_premium_ceiling_pct, debit_spread_hard_stop_pct, stop_marketable_limit_offset}",
            coveredJsonKeys = setOf("put_hard_premium_ceiling_pct", "call_hard_premium_ceiling_pct", "debit_spread_hard_stop_pct", "stop_marketable_limit_offset"),
            guidedFieldId = null,
            whatItMeans = "Policy ceilings (-30% Put / -25% Call), optional unlocked debit-spread hard stop override (negative decimal, null uses leg stop), and marketable limit offset below bid (\$0.02) on triggered exits.",
            pipelineRole = "Caps maximum acceptable stop slippage and ensures triggered exits fill quickly as marketable limits rather than resting unfilled.",
            howAndWhyToRaise = "Increase stop_marketable_limit_offset (e.g., \$0.04) on wider index chains (\$SPX/\$XSP) for guaranteed exit fills.",
            howAndWhyToLower = "Set debit_spread_hard_stop_pct (e.g., -0.35) only if verticals need extra breathing room compared to single-leg stops.",
            practicalTipOrCaution = "debit_spread_hard_stop_pct must be strictly < 0 when non-null.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy", "gl_debit_spread_vs_single"),
            valueExtractor = { "Ceil ${fPct(it.risk.putHardPremiumCeilingPct)}/${fPct(it.risk.callHardPremiumCeilingPct)} · Off \$${f2(it.risk.stopMarketableLimitOffset)}" }
        ),

        // === TIME STOPS & SCALING ===
        ShortDteSettingGuideEntry(
            id = "risk_time_stops_and_catalyst_dte",
            title = "Time Stops & Pre-Catalyst DTE",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{put_time_stop_minutes, put_time_stop_mfe_min_pct, call_time_stop_minutes, call_time_stop_mfe_min_pct, time_stop_max_dte, pre_catalyst_max_dte}",
            coveredJsonKeys = setOf("put_time_stop_minutes", "put_time_stop_mfe_min_pct", "call_time_stop_minutes", "call_time_stop_mfe_min_pct", "time_stop_max_dte", "pre_catalyst_max_dte"),
            guidedFieldId = null,
            whatItMeans = "Stagnation exits (Stop Priority #8) using strictly RTH elapsed minutes for 0–1 trading DTE (Put 35m if MFE < 12%, Call 25m if MFE < 10%) plus risk-side pre_catalyst_max_dte (2 trading DTE).",
            pipelineRole = "Prevents theta bleed on dead setups that fail to follow through quickly while keeping overnight macro gaps flat.",
            howAndWhyToRaise = "Raise minutes (e.g., 45m/35m) on slow grinding days so valid trades aren't closed seconds before breaking.",
            howAndWhyToLower = "Lower minutes on 0DTE trades where afternoon theta accelerates rapidly after 15–20 minutes of chop.",
            practicalTipOrCaution = "Keep risk.pre_catalyst_max_dte aligned with layer1.pre_catalyst_max_dte.",
            relatedGlossaryIds = listOf("gl_mfe_mae_vega_theta", "gl_trading_dte_0dte_floor", "gl_stop_hierarchy"),
            valueExtractor = { "P ${f1(it.risk.putTimeStopMinutes)}m/${fPct(it.risk.putTimeStopMfeMinPct)} · C ${f1(it.risk.callTimeStopMinutes)}m/${fPct(it.risk.callTimeStopMfeMinPct)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_scaling_t1_t2",
            title = "Profit Scaling (T1 / T2 Tranches)",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{t1_scale_pct, t2_scale_pct, put_t1_gain_pct, put_t2_gain_pct, call_t1_gain_pct, call_t2_gain_pct}",
            coveredJsonKeys = setOf("t1_scale_pct", "t2_scale_pct", "put_t1_gain_pct", "put_t2_gain_pct", "call_t1_gain_pct", "call_t2_gain_pct"),
            guidedFieldId = null,
            whatItMeans = "Multi-lot scale-out fractions (T1 closes 50%, T2 closes 35%, leaving 15% runner) and option gain triggers (Put +25%/+60%, Call +20%/+45%).",
            pipelineRole = "Locks realized gains at either target price OR option gain % (whichever hits first) and moves remaining contracts to breakeven.",
            howAndWhyToRaise = "Raise T2 gain % (e.g., +75%) in high-VIX trending regimes to capture bigger extension swings.",
            howAndWhyToLower = "Lower T1 gain % (e.g., +18%) in choppy Positive-GEX tape to bank profits quicker and arm breakeven stops.",
            practicalTipOrCaution = "For 1-contract positions, T1 scaling delegates to single_contract_t1_trail_be instead of closing 0 contracts.",
            relatedGlossaryIds = listOf("gl_t1_be_ratchet", "gl_front_running_walls"),
            valueExtractor = { "${fPct(it.risk.t1ScalePct)}/${fPct(it.risk.t2ScalePct)} · P +${fPct(it.risk.putT1GainPct)}/+${fPct(it.risk.putT2GainPct)} · C +${fPct(it.risk.callT1GainPct)}/+${fPct(it.risk.callT2GainPct)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_runner_lock_params",
            title = "Free-Spread Runner Lock Rules",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{runner_lock_put_gain_pct, runner_lock_call_gain_pct, runner_lock_min_width, runner_lock_max_width, runner_lock_min_open_interest, runner_lock_max_spread_dollars, runner_lock_max_spread_pct_of_mid}",
            coveredJsonKeys = setOf("runner_lock_put_gain_pct", "runner_lock_call_gain_pct", "runner_lock_min_width", "runner_lock_max_width", "runner_lock_min_open_interest", "runner_lock_max_spread_dollars", "runner_lock_max_spread_pct_of_mid"),
            guidedFieldId = null,
            whatItMeans = "Triggers SELL_TO_OPEN against an unlocked single-leg winner at +60% (Put) / +45% (Call) using a \$3–\$5 wide short leg with OI >= 500 and spread <= min(\$0.15, 2% mid).",
            pipelineRole = "Converts winning runners into zero-risk free spreads once short-leg bid >= original entry debit; locked credit is preserved at MTM and expiry.",
            howAndWhyToRaise = "Raise runner_lock_max_width (e.g., \$7) for greater upside ceiling on strong trend days.",
            howAndWhyToLower = "Lower gain trigger slightly (e.g., +50%) to lock in free spreads sooner during volatile mean-reverting markets.",
            practicalTipOrCaution = "Not eligible on debit spreads that already carry a short leg.",
            relatedGlossaryIds = listOf("gl_runner_lock"),
            valueExtractor = { "P +${fPct(it.risk.runnerLockPutGainPct)} / C +${fPct(it.risk.runnerLockCallGainPct)} · \$${f1(it.risk.runnerLockMinWidth)}–\$${f1(it.risk.runnerLockMaxWidth)}" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_commission_and_multiplier",
            title = "Commission & Contract Multiplier",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{commission_per_contract, contract_multiplier}",
            coveredJsonKeys = setOf("commission_per_contract", "contract_multiplier"),
            guidedFieldId = null,
            whatItMeans = "Brokerage fee per contract per leg (\$0.65 Schwab standard) and standard equity/index option multiplier (100 shares per contract).",
            pipelineRole = "Deducted on every realized leg close, scale-out, expiration settlement, and backtest equity mark for realistic net P&L.",
            howAndWhyToRaise = "Match your exact negotiated Schwab fee tier (plus exchange/ORF fees if desired for ultra-conservative backtesting).",
            howAndWhyToLower = "Lower only if you hold a discounted per-contract commission schedule.",
            practicalTipOrCaution = "Never change contract_multiplier from 100 for standard US equity/index options.",
            relatedGlossaryIds = listOf("gl_sizing_cap_vs_nlv"),
            valueExtractor = { "\$${f2(it.risk.commissionPerContract)}/leg · ×${it.risk.contractMultiplier}" }
        ),

        // === SESSION WINDOWS ===
        ShortDteSettingGuideEntry(
            id = "risk_allow_selective_trend_window",
            title = "Allow Selective Trend Window",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.allow_selective_trend_window",
            coveredJsonKeys = setOf("allow_selective_trend_window"),
            guidedFieldId = ShortDteGuidedFieldId.ALLOW_SELECTIVE_TREND_WINDOW,
            whatItMeans = "Boolean enabling entries during the SELECTIVE_TREND window between selective_trend_start_et and midday_chop_start_et (11:30:00 ET).",
            pipelineRole = "Controls whether the late-morning window accepts new entries; Config 9 sets false, cutting entries off at 10:20:00 ET until 14:00:00 ET.",
            howAndWhyToRaise = "Enable (true) during high-VIX trend mornings where follow-through extends past 10:20 ET.",
            howAndWhyToLower = "Disable (false, Config 9) to avoid late-morning reversal traps and lunch-drift chop.",
            practicalTipOrCaution = "Pair with selective_trend_require_wall_magnet = true if reopening this window conservatively.",
            relatedGlossaryIds = listOf("gl_session_liquidity"),
            valueExtractor = { if (it.risk.allowSelectiveTrendWindow) "Enabled" else "Disabled" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_selective_trend_start_et",
            title = "Selective Trend Start (ET)",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.selective_trend_start_et",
            coveredJsonKeys = setOf("selective_trend_start_et"),
            guidedFieldId = null,
            whatItMeans = "ET HH:MM:SS timestamp marking the end of PRIME_WINDOW_1 and the start of SELECTIVE_TREND.",
            pipelineRole = "Together with allow_selective_trend_window = false, Config 9 sets 10:20:00 to limit morning entries to 09:45–10:20 ET (35 minutes).",
            howAndWhyToRaise = "Move later (e.g., 10:45:00 baseline) to extend Prime Window 1 deeper into late-morning price discovery.",
            howAndWhyToLower = "Move earlier (10:15:00–10:20:00) to capture only the cleanest initial opening-range break/retest impulses.",
            practicalTipOrCaution = "Must be valid HH:MM:SS pinned to America/New_York ET.",
            relatedGlossaryIds = listOf("gl_session_liquidity"),
            valueExtractor = { "${it.risk.selectiveTrendStartEt} ET" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_session_window_boundaries",
            title = "RTH Session Window Boundaries (ET)",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{observe_only_start_et, prime_window_1_start_et, midday_chop_start_et, pre_afternoon_wait_start_et, prime_window_2_start_et, exits_only_start_et, hard_0dte_flatten_et}",
            coveredJsonKeys = setOf("observe_only_start_et", "prime_window_1_start_et", "midday_chop_start_et", "pre_afternoon_wait_start_et", "prime_window_2_start_et", "exits_only_start_et", "hard_0dte_flatten_et"),
            guidedFieldId = null,
            whatItMeans = "ET HH:MM:SS timestamps defining the intraday state schedule: observe (09:30), Prime 1 (09:45), midday ban (11:30), pre-afternoon wait (13:30), Prime 2 (14:00), exits-only (15:15), and 0DTE ETF hard flatten (15:30).",
            pipelineRole = "Governs Layer 3 TimeGateDecision for new entries and Stop Priority #1 (EOD_0DTE_FLATTEN).",
            howAndWhyToRaise = "Keep standard institutional boundaries; shifting prime_window_2_start_et earlier (13:45) catches pre-bond-close positioning.",
            howAndWhyToLower = "Do not delay hard_0dte_flatten_et past 15:45 ET on ETFs to avoid broker auto-liquidation desks.",
            practicalTipOrCaution = "Always use 24-hour ET HH:MM:SS format; validation rejects malformed clock strings.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy"),
            valueExtractor = { "P1 ${it.risk.primeWindow1StartEt.take(5)} / P2 ${it.risk.primeWindow2StartEt.take(5)} / 0DTE ${it.risk.hard0dteFlattenEt.take(5)}" }
        ),

        // === 1-LOT PROTECTION & EOD FLATTENS ===
        ShortDteSettingGuideEntry(
            id = "risk_single_contract_t1_trail_be",
            title = "Single-Contract T1 Trail Breakeven",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.single_contract_t1_trail_be",
            coveredJsonKeys = setOf("single_contract_t1_trail_be"),
            guidedFieldId = ShortDteGuidedFieldId.SINGLE_CONTRACT_T1_TRAIL_BE,
            whatItMeans = "For 1-lot positions (which cannot scale out 50%), marks T1 done and arms a breakeven stop (+breakeven_buffer_dollars) instead of closing the lone contract.",
            pipelineRole = "Evaluated in evaluateProfitScaling; enables Stop Priority #4 (BREAKEVEN_STOP) after hitting T1 target or gain %.",
            howAndWhyToRaise = "Enable (true, Config 9) so 1-lot accounts can still ride winners to T2/runner-lock without giving back a winning trade.",
            howAndWhyToLower = "Disable (false) only if you prefer banking 100% of a 1-lot position immediately at T1.",
            practicalTipOrCaution = "Pair with intrabar_breakeven_stop = true and breakeven_buffer_dollars = \$0.03 to cover commissions/slippage.",
            relatedGlossaryIds = listOf("gl_t1_be_ratchet"),
            valueExtractor = { if (it.risk.singleContractT1TrailBe) "Enabled" else "Disabled" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_intrabar_breakeven_stop",
            title = "Intrabar Breakeven Stop",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.{intrabar_breakeven_stop, breakeven_buffer_dollars}",
            coveredJsonKeys = setOf("intrabar_breakeven_stop", "breakeven_buffer_dollars"),
            guidedFieldId = ShortDteGuidedFieldId.INTRABAR_BREAKEVEN_STOP,
            whatItMeans = "Triggers post-T1 breakeven exits continuously using a marketable limit offset (\$0.02 below bid) once effective mark falls to entry + breakeven_buffer_dollars (\$0.03 in Config 9).",
            pipelineRole = "Controls Stop Priority #4 aggressiveness so fast reversals back through entry don't overshoot below breakeven waiting for a 5m bar close.",
            howAndWhyToRaise = "Enable (true, Config 9) and set breakeven_buffer_dollars >= \$0.02–\$0.03 to clear round-trip commissions.",
            howAndWhyToLower = "Disable (false) to exit strictly at passive currentBid when trying to avoid stop-outs on momentary spread widening.",
            practicalTipOrCaution = "breakeven_buffer_dollars must be >= 0 (edited in Raw JSON Lab).",
            relatedGlossaryIds = listOf("gl_t1_be_ratchet", "gl_stop_hierarchy"),
            valueExtractor = { "${if (it.risk.intrabarBreakevenStop) "Enabled" else "Disabled"} (+\$${f2(it.risk.breakevenBufferDollars)})" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_single_contract_ratchet",
            title = "1-Contract Profit Ratchet (Arm / Floor)",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{single_contract_ratchet_arm_pct, single_contract_ratchet_floor_pct}",
            coveredJsonKeys = setOf("single_contract_ratchet_arm_pct", "single_contract_ratchet_floor_pct"),
            guidedFieldId = null,
            whatItMeans = "Two-stage profit lock for 1-lot positions: once a closed 5m bar reaches >= arm_pct (0.40 = +40%), a continuous exit locks in >= floor_pct (0.20 = +20%). Null disables arming.",
            pipelineRole = "Drives Stop Priority #3 (PROFIT_RATCHET_STOP) preventing +40% single-lot winners from giving back gains to breakeven.",
            howAndWhyToRaise = "Raise arm_pct (e.g., 0.50) to give runners wider breathing room before tightening the profit floor.",
            howAndWhyToLower = "Lower floor_pct (e.g., 0.15) to reduce shakeouts, ensuring floor_pct stays strictly < arm_pct.",
            practicalTipOrCaution = "Arming waits strictly for a closed 5m bar, while the floor stop monitors continuously.",
            relatedGlossaryIds = listOf("gl_t1_be_ratchet", "gl_stop_hierarchy"),
            valueExtractor = {
                val arm = it.risk.singleContractRatchetArmPct?.let { v -> fPct(v) } ?: "Disabled (null)"
                "Arm $arm / Floor ${fPct(it.risk.singleContractRatchetFloorPct)}"
            }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_eod_unlocked_flatten_mode",
            title = "EOD Unlocked Flatten Mode",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.eod_unlocked_flatten_mode",
            coveredJsonKeys = setOf("eod_unlocked_flatten_mode"),
            guidedFieldId = ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_MODE,
            whatItMeans = "Controls end-of-day flattening (Stop Priority #7) for unlocked single-leg positions (0–2 trading DTE): OFF, SELECTIVE (Config 9), or ALL.",
            pipelineRole = "SELECTIVE flattens Fridays, T1-done positions, or morning entries held >= 180m RTH; ALL flattens every unlocked single-leg; OFF permits overnight holds.",
            howAndWhyToRaise = "Set ALL for strict intraday-only flat books with zero overnight gap exposure.",
            howAndWhyToLower = "Set OFF only if intentionally swinging unlocked 1–2 DTE single-leg positions through overnight sessions.",
            practicalTipOrCaution = "Never shadows 0DTE 15:30 ET flatten (Priority #1) or pre-catalyst 15:45 ET flatten (Priority #2).",
            relatedGlossaryIds = listOf("gl_stop_hierarchy"),
            valueExtractor = { it.risk.eodUnlockedFlattenMode.name }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_eod_unlocked_flatten_et",
            title = "EOD Unlocked Flatten Time (ET)",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.GUIDED_FORM_AND_JSON,
            jsonPath = "risk.eod_unlocked_flatten_et",
            coveredJsonKeys = setOf("eod_unlocked_flatten_et"),
            guidedFieldId = ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_ET,
            whatItMeans = "ET HH:MM:SS clock time when EOD_UNLOCKED_FLATTEN (Stop Priority #7) begins triggering (default 15:45:00).",
            pipelineRole = "Gives 15 minutes of liquid continuous trading before the 16:00 ET equity close to exit unlocked single-leg risk.",
            howAndWhyToRaise = "Move closer to 15:55:00 only on liquid SPY ETFs to capture late closing-imbalance rallies.",
            howAndWhyToLower = "Move earlier (15:30:00) to avoid closing-bell volatility spikes and wide spreads.",
            practicalTipOrCaution = "Must be valid 24-hour ET HH:MM:SS format.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy"),
            valueExtractor = { "${it.risk.eodUnlockedFlattenEt} ET" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_eod_unlocked_flatten_rules",
            title = "EOD Unlocked DTE & Morning Hold Rule",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.{eod_unlocked_flatten_max_dte, eod_unlocked_morning_hold_min}",
            coveredJsonKeys = setOf("eod_unlocked_flatten_max_dte", "eod_unlocked_morning_hold_min"),
            guidedFieldId = null,
            whatItMeans = "Applies EOD_UNLOCKED_FLATTEN to positions with remaining trading DTE in [0, 2] and defines the SELECTIVE morning-hold threshold (180.0 RTH minutes).",
            pipelineRole = "Allows fresh late-afternoon 1–2 DTE entries (< 180m held, not Friday, not T1-done) to carry overnight while clearing stale morning trades.",
            howAndWhyToRaise = "Raise max_dte to 5 to prevent any short-week option from sleeping overnight unlocked.",
            howAndWhyToLower = "Lower morning_hold_min (e.g., 120m) to flatten more daytime trades before the close.",
            practicalTipOrCaution = "Zero-risk runner-locked spreads are always exempt from EOD_UNLOCKED_FLATTEN.",
            relatedGlossaryIds = listOf("gl_stop_hierarchy", "gl_runner_lock"),
            valueExtractor = { "≤${it.risk.eodUnlockedFlattenMaxDte}d / Hold≥${f1(it.risk.eodUnlockedMorningHoldMin)}m" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_historical_intrabar_bs_reprice",
            title = "Historical Intrabar BS Reprice",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.historical_intrabar_bs_reprice",
            coveredJsonKeys = setOf("historical_intrabar_bs_reprice"),
            guidedFieldId = null,
            whatItMeans = "Enables causal Black-Scholes intrabar adverse-excursion repricing during backtests when real tick option quotes aren't present.",
            pipelineRole = "Ensures backtest HARD_PREMIUM_STOP checks simulate intrabar high/low wicks conservatively rather than only 5m closes.",
            howAndWhyToRaise = "Keep true (default) for realistic drawdown and stop-out fidelity in historical backtests.",
            howAndWhyToLower = "Set false only to compare close-only stop sensitivity during diagnostic research.",
            practicalTipOrCaution = "Does not affect live market quotes, which always use real Schwab bid/ask/mid.",
            relatedGlossaryIds = listOf("gl_synthetic_vs_shards"),
            valueExtractor = { if (it.risk.historicalIntrabarBsReprice) "Enabled" else "Disabled" }
        ),
        ShortDteSettingGuideEntry(
            id = "risk_selective_trend_require_wall_magnet",
            title = "Selective Trend Wall-Magnet Filter",
            category = ShortDteGuideCategory.WINDOWS_STOPS_LIFECYCLE,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "risk.selective_trend_require_wall_magnet",
            coveredJsonKeys = setOf("selective_trend_require_wall_magnet"),
            guidedFieldId = null,
            whatItMeans = "When allow_selective_trend_window = true, restricts late-morning entries strictly to setups pulling toward an intraday GEX Put/Call Wall magnet.",
            pipelineRole = "Adds structural dealer-flow confirmation to the lower-conviction late-morning window.",
            howAndWhyToRaise = "Enable (true) whenever reopening the 10:20–11:30 ET selective window in choppy markets.",
            howAndWhyToLower = "Irrelevant while Config 9 keeps allow_selective_trend_window = false.",
            practicalTipOrCaution = "Requires Layer 1 intraday GEX walls from a live or imported option chain.",
            relatedGlossaryIds = listOf("gl_gex_walls_max_pain"),
            valueExtractor = { if (it.risk.selectiveTrendRequireWallMagnet) "Enabled" else "Disabled" }
        ),

        // === TELEMETRY ===
        ShortDteSettingGuideEntry(
            id = "telemetry_settings",
            title = "Vega-Theta Efficiency & A/B Sample Gate",
            category = ShortDteGuideCategory.UNIVERSE_AND_SIZING,
            surface = ShortDteEditSurface.RAW_JSON_LAB_ONLY,
            jsonPath = "telemetry.{vega_theta_efficiency_alert_threshold, vega_theta_rolling_window, min_ab_sample_trades}",
            coveredJsonKeys = setOf("telemetry", "vega_theta_efficiency_alert_threshold", "vega_theta_rolling_window", "min_ab_sample_trades"),
            guidedFieldId = null,
            whatItMeans = "Controls rolling telemetry warning when Vega/Theta efficiency drops below 0.80 over 10 trades, and minimum sample count (25 trades) before trusting A/B backtest deltas.",
            pipelineRole = "Guides evaluation discipline in Backtest A/B comparisons and live post-trade review; never alters order execution.",
            howAndWhyToRaise = "Raise min_ab_sample_trades (e.g., 50) for stronger statistical confidence before promoting a custom preset over Config 9.",
            howAndWhyToLower = "Lower alert threshold only if intentionally testing shorter-duration theta-heavy scalps.",
            practicalTipOrCaution = "Treat A/B backtest outperformance under 25 trades as noisy and unverified.",
            relatedGlossaryIds = listOf("gl_mfe_mae_vega_theta", "gl_synthetic_vs_shards"),
            valueExtractor = { "V/Θ ${f2(it.telemetry.vegaThetaEfficiencyAlertThreshold)} (${it.telemetry.vegaThetaRollingWindow}t) / A/B≥${it.telemetry.minAbSampleTrades}" }
        )
    )
}
