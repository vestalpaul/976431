package com.schwabquant.app.core.quant.shortdte.guide

internal object ShortDteGuideGlossaryData {
    val entries: List<ShortDteGlossaryEntry> = listOf(
        ShortDteGlossaryEntry(
            id = "gl_dealer_gex",
            term = "Dealer GEX (Positive vs Negative)",
            shortTag = "LAYER 1",
            definition = "Net Gamma Exposure estimates how option dealers must hedge delta as spot moves. Positive GEX means dealers sell rallies and buy dips (mean-reverting pin). Negative GEX means dealers chase price (amplified momentum and wider intraday ranges).",
            formulaOrRule = "Strike GEX = dealer_sign × (Call_OI × Call_γ − Put_OI × Put_γ) × 100 × S² × 0.01; summed across 0–7 DTE (total) and 0–2 DTE (intraday).",
            deskImpact = "Positive GEX applies positive_gex_sizing_mult (0.65x) to both Put and Call entries (or blocks entries if enabled) and can enforce pin alignment. Negative GEX permits full risk sizing.",
            relatedSettingIds = listOf("layer1_gex_calculation_scope", "layer1_sizing_and_vix_thresholds", "layer1_block_positive_gex_entries")
        ),
        ShortDteGlossaryEntry(
            id = "gl_gamma_flip",
            term = "Gamma Flip (Zero-Gamma Level)",
            shortTag = "LAYER 1",
            definition = "The interpolated underlying price where total net dealer gamma crosses from negative to positive across a Black-Scholes spot grid centered around current price.",
            formulaOrRule = "Spot grid spans ±gamma_flip_span_pct (5%) at gamma_flip_grid_step ($0.50); root found by sign-change linear interpolation.",
            deskImpact = "Spot trading below Gamma Flip generally sits in a destabilized negative-gamma trend regime; trading above flips toward dealer-dampened chop.",
            relatedSettingIds = listOf("layer1_bs_gamma_flip_params", "layer1_gex_calculation_scope")
        ),
        ShortDteGlossaryEntry(
            id = "gl_gex_walls_max_pain",
            term = "Intraday Put/Call Walls & Max Pain",
            shortTag = "LAYER 1",
            definition = "Call Wall is the strike with largest positive net/call gamma exposure acting as overhead resistance. Put Wall is the largest put gamma strike acting as support. Max Pain is the strike minimizing aggregate option buyer intrinsic payout at expiry.",
            formulaOrRule = "Computed separately on the 0–2 DTE intraday slice (gex_intraday_dte_max = 2) for short-DTE magnet and wall-break precision.",
            deskImpact = "Layer 3 can front-run intraday walls at T1 by $0.35 and tag targets with AVWAP_LIQ_LVN_WALL_MAGNET.",
            relatedSettingIds = listOf("layer1_gex_calculation_scope", "layer3_wall_front_run_and_magnet")
        ),
        ShortDteGlossaryEntry(
            id = "gl_em_zscore",
            term = "1D Expected Move & Z-Score Reachability",
            shortTag = "LAYER 1",
            definition = "Measures the market-implied 1-sigma price move over a given horizon (0.5, 1, 2, 3, 5 days) using ATM straddles (×0.85) or parametric IV. Z-score expresses target distance as multiples of 1D EM.",
            formulaOrRule = "1D EM = ATM_Straddle(tradingDte >= 1) × 0.85 (fallback: S × IV × √(h/252)); z = |Target − Spot| / EM_1d.",
            deskImpact = "Targets with z <= 0.50 are High Probability, <= 1.00 Standard, <= 1.50 Stretch, and > 1.50 rejected as Tail Traps. 0DTE contracts are excluded from 1D EM.",
            relatedSettingIds = listOf("layer1_em_and_zscore_bands")
        ),
        ShortDteGlossaryEntry(
            id = "gl_opex_catalyst_gates",
            term = "Monthly OpEx Pin & Pre-Catalyst Gates",
            shortTag = "CALENDAR",
            definition = "Event-risk circuit breakers protecting short-DTE premium from scheduled macro gaps (CPI/NFP/FOMC) and monthly options-expiration pinning distortion.",
            formulaOrRule = "Pre-catalyst: blocks overnight 0–2 trading DTE after 15:45 ET before a macro release. Post-catalyst: observe-only until 09:44:59 ET. OpEx Thu: restricts short-dated pins after 12:00 ET.",
            deskImpact = "Prevents holding decaying options into binary 08:30 ET macro prints and forces PRE_CATALYST_FLATTEN (Priority #2) if an open position remains.",
            relatedSettingIds = listOf("macro_catalysts_et", "opex_dates", "layer1_calendar_gate_cutoffs")
        ),
        ShortDteGlossaryEntry(
            id = "gl_rolling_avwap",
            term = "Rolling 30d Multi-Anchor AVWAPs (A/B/C)",
            shortTag = "LAYER 2",
            definition = "Volume-weighted average prices anchored to three structural pivots: macro_high_A (major swing high), climax_low_B (capitulation low), and lower_high_C (secondary supply pivot).",
            formulaOrRule = "When rolling_anchor_lookback_sessions = 30 (Config 9), pivots update causally from the trailing 30 completed RTH sessions instead of static hardcoded dates.",
            deskImpact = "Provides institutional cost-basis magnets for breakdown/reclaim triggers and keeps backtests free from static future-date lookahead.",
            relatedSettingIds = listOf("anchor_pivots", "layer2_rolling_anchor_lookback")
        ),
        ShortDteGlossaryEntry(
            id = "gl_intraday_vwap_bands",
            term = "Intraday VWAP ±1σ / ±2σ Overextension",
            shortTag = "LAYER 2",
            definition = "Session-anchored Volume-Weighted Average Price surrounded by volume-weighted standard deviation bands quantifying intraday statistical stretch.",
            formulaOrRule = "Bands = Intraday_VWAP ± k × σ_vwap (k = 1, 2), reset cleanly at 09:30 ET every session.",
            deskImpact = "Filters out chasing entries already extended past ±2σ while identifying pullback retests near VWAP within vwap_pullback_tolerance_pct (0.10%).",
            relatedSettingIds = listOf("layer2_microstructure_tolerances", "layer2_context_and_latch_flags")
        ),
        ShortDteGlossaryEntry(
            id = "gl_session_liquidity",
            term = "Session Liquidity (PDH/PDL/PDC/ONH/ONL/OR15/Gap)",
            shortTag = "LAYER 2",
            definition = "Key reference prices where resting stops and institutional orders cluster: Prior Day High/Low/Close, Overnight High/Low (reset at 18:00 ET / new session), 15m Opening Range (OR15), 60m Initial Balance (IB60), and unfilled gaps >= 0.25%.",
            formulaOrRule = "ONH/ONL tracks extended-hours bars from 18:00 ET prior evening through 09:29 ET; OR15 locks at 09:45 ET.",
            deskImpact = "Break/retest and sweep/reclaim signals require closed 5m bars interacting with these exact levels within tolerance percentages.",
            relatedSettingIds = listOf("layer2_microstructure_tolerances", "risk_session_window_boundaries")
        ),
        ShortDteGlossaryEntry(
            id = "gl_rvol_5m",
            term = "Time-of-Day RVOL_5m",
            shortTag = "LAYER 2",
            definition = "Relative Volume comparing the current closed 5-minute bar's volume against the historical average volume of that exact same 5-minute ET clock slot over the prior 20 sessions.",
            formulaOrRule = "RVOL_5m(t) = V_today(t) / Mean(V_prior_N(t)), requiring at least rvol_min_periods (5) historical observations.",
            deskImpact = "Eliminates U-shaped intraday volume distortion. Breakouts require >= 1.25x, reclaims >= 1.20x, and Config 9 Put Setup A requires >= 1.00x.",
            relatedSettingIds = listOf("layer2_put_setup_a_min_rvol", "layer2_rvol_lookback_and_thresholds")
        ),
        ShortDteGlossaryEntry(
            id = "gl_tick_vix_twap",
            term = "NYSE \$TICK & \$VIX TWAP_FALLBACK",
            shortTag = "INTERNALS",
            definition = "NYSE \$TICK counts upticking minus downticking stocks for real-time breadth thrust. \$VIX VWAP tracks intraday volatility direction; since index feeds often report 0 volume, TWAP_FALLBACK uses equal-weighted time average price.",
            formulaOrRule = "Call entries check current 5m \$TICK close >= call_tick_min (400) OR rolling mean(\$TICK) over call_tick_window_bars (3 bars) >= call_tick_min; \$VIX rising compares against vix_rising_lookback_bars (2).",
            deskImpact = "Prevents buying calls into weak market breadth (\$TICK < +400) or fading puts while implied volatility is actively accelerating.",
            relatedSettingIds = listOf("layer2_call_tick_min", "layer2_vix_and_tick_windows")
        ),
        ShortDteGlossaryEntry(
            id = "gl_four_setups",
            term = "The 4 Closed-5m Setups (PUT_A, PUT_B, CALL_A, CALL_B)",
            shortTag = "LAYER 2",
            definition = "Four deterministic state-machine entry setups evaluated strictly on closed 5-minute bars: failed relief-bounce resistance-rejection puts (PUT_A) and two-phase support breakdown-retest puts (PUT_B), plus liquidity-sweep reclaim calls (CALL_A) and VWAP pullback / ORH_15 breakout calls (CALL_B).",
            formulaOrRule = "PUT_A (PUT_SETUP_A): Failed relief bounce / bearish engulfing or rejection wick at overhead resistance (Intraday_VWAP, AVWAP_lower_high_C, PDH, ONH, Upper_HVN) on RVOL_5m >= put_setup_a_min_rvol (1.00x in Config 9). PUT_B (PUT_SETUP_B): Confirmed support breakdown (RVOL_5m >= rvol_breakout_min, 1.25x) + two-phase failed retest (1..6 bars) below PDL, ONL, ORL_15, climax_low_B, or AVWAP_climax_low_B. CALL_A (CALL_SETUP_A): Liquidity sweep flush below PDL, ONL, or climax_low_B followed within 1..6 bars by a reclaim close above both the swept level and Intraday_VWAP on RVOL_5m >= rvol_reclaim_min (1.20x) with \$TICK & \$VIX alignment. CALL_B (CALL_SETUP_B): Once-per-session bullish Intraday_VWAP pullback hold (defer_vwap_pullback_latch_until_accepted = true in Config 9) or ORH_15 opening-range breakout on RVOL_5m >= rvol_breakout_min (1.25x).",
            deskImpact = "defer_vwap_pullback_latch_until_accepted (Config 9 = true) prevents unaccepted wicks from latching pullback setups prematurely.",
            relatedSettingIds = listOf("layer2_put_setup_a_min_rvol", "layer2_context_and_latch_flags", "layer2_microstructure_tolerances")
        ),
        ShortDteGlossaryEntry(
            id = "gl_amt_volume_profile",
            term = "AMT Volume Profile (POC, VAH, VAL)",
            shortTag = "LAYER 3",
            definition = "Auction Market Theory volume-by-price histogram divided into $0.25 buckets. POC is the Point of Control (highest-volume fair value); VAH/VAL bound the 70% Value Area around POC.",
            formulaOrRule = "Proportional distribution allocates each 5m bar's volume evenly across buckets touched between Low and High.",
            deskImpact = "Defines objective auction targets and distinguishes balanced chop (inside value) from imbalanced discovery moves (outside value).",
            relatedSettingIds = listOf("layer3_volume_profile_params")
        ),
        ShortDteGlossaryEntry(
            id = "gl_hvn_lvn_80_rule",
            term = "HVN Chop vs LVN Air Pockets & 80% Rule",
            shortTag = "LAYER 3",
            definition = "High Volume Nodes (HVNs) represent heavy consensus where price tends to stall. Low Volume Nodes (LVNs) are thin liquidity air pockets price traverses rapidly. The 80% rule expects full Value Area traversal after opening outside and accepting back inside.",
            formulaOrRule = "HVN >= mean + 1.0σ; LVN <= max(mean − 0.5σ, 25th percentile). Inside-HVN setups flagged/skipped within 0.15% tolerance.",
            deskImpact = "Prioritizes trades aiming across LVN air pockets and blocks low-edge entries launched directly into congested HVN shelves.",
            relatedSettingIds = listOf("layer3_volume_profile_params", "shadow_mode_log_inside_hvn")
        ),
        ShortDteGlossaryEntry(
            id = "gl_front_running_walls",
            term = "\$0.35 Target & Gamma-Wall Front-Running",
            shortTag = "LAYER 3",
            definition = "Pulls profit targets slightly inside major Volume Profile nodes and intraday GEX Put/Call Walls so orders fill ahead of resting dealer hedging liquidity.",
            formulaOrRule = "Target pulled back by vp_front_run_dollars ($0.35) inside the opposing level; wall-front-run T1 requires room >= 0.15 × 1D EM.",
            deskImpact = "Improves T1 fill rates and eliminates frustrating near-misses where spot reverses pennies shy of a major wall.",
            relatedSettingIds = listOf("layer3_volume_profile_params", "layer3_wall_front_run_and_magnet")
        ),
        ShortDteGlossaryEntry(
            id = "gl_iv_rank_bootstrap",
            term = "60-Session IV Rank (\$VXN/\$VIX Bootstrap)",
            shortTag = "LAYER 3",
            definition = "Ranks current implied volatility relative to its trailing 60-session range (0–100). Until 20 live CHAIN_ATM_IV sessions are recorded on disk, QQQ bootstraps apples-to-apples against \$VXN and SPY against \$VIX.",
            formulaOrRule = "IVR = 100 × (IV_now − min_60) / (max_60 − min_60). Live ATM IV uses strictly tradingDte >= 1 contracts.",
            deskImpact = "Drives automatic high-IV debit spread substitution (>= 60 IVR) without comparing QQQ equity IV apples-to-oranges against \$VIX.",
            relatedSettingIds = listOf("layer3_iv_rank_and_spread_triggers")
        ),
        ShortDteGlossaryEntry(
            id = "gl_debit_spread_vs_single",
            term = "High-IV Debit Spreads vs Single-Leg Options",
            shortTag = "LAYER 3",
            definition = "A long vertical debit spread buys a higher-delta leg (0.55–0.65) and sells a further OTM leg (0.25–0.35) $5–$10 wide to offset elevated vega and theta decay.",
            formulaOrRule = "Auto-triggered when IV Rank >= 60, \$VIX >= 25.0, or chain ATM IV >= override; forced globally if always_use_debit_spread = true.",
            deskImpact = "Reduces cost basis and IV-crush risk while capping upside at spread width and disabling separate runner-lock shorting.",
            relatedSettingIds = listOf("layer3_allow_high_iv_put_debit_spread", "layer3_always_use_debit_spread", "layer3_debit_spread_geometry")
        ),
        ShortDteGlossaryEntry(
            id = "gl_chart_stop_geometry",
            term = "28% Implied Chart-Stop Geometry Guard",
            shortTag = "LAYER 3",
            definition = "Estimates how much option premium would be lost if spot moved straight from entry to the closed-5m chart invalidation level using entry delta (plus buffer).",
            formulaOrRule = "impliedPct ≈ (|Spot − Invalidation| × |Δ|) / Option_Entry_Price. Config 9 rejects setups where impliedPct > 0.28 (28%).",
            deskImpact = "Prevents entering wide chart stops where the option would hit its -25%/-20% hard premium stop before the chart thesis is even invalidated.",
            relatedSettingIds = listOf("layer3_max_implied_chart_stop_pct", "risk_put_hard_premium_stop_pct", "risk_call_hard_premium_stop_pct")
        ),
        ShortDteGlossaryEntry(
            id = "gl_trading_dte_0dte_floor",
            term = "Trading-Session DTE vs Calendar DTE & 0DTE BS Floor",
            shortTag = "CALENDAR",
            definition = "Calendar DTE counts weekend/holiday nights; trading-session DTE counts actual NYSE RTH sessions left. When repricing 0DTE contracts via Black-Scholes, a minimum floor avoids division-by-zero Greeks.",
            formulaOrRule = "0DTE BS timeYears floor = (1 / 390) / 252 (~1 RTH minute). 1D EM straddles strictly exclude tradingDte == 0.",
            deskImpact = "Keeps Day-2 runner marks alive on expiration day while ensuring Friday-to-Monday theta and pre-catalyst gates measure real trading sessions.",
            relatedSettingIds = listOf("layer3_default_dte_tier", "layer3_contract_tiers", "risk_time_stops_and_catalyst_dte")
        ),
        ShortDteGlossaryEntry(
            id = "gl_sizing_cap_vs_nlv",
            term = "Proportional Max Trade Cap vs Fail-Closed Live NLV",
            shortTag = "RISK",
            definition = "MAX_TRADE_DOLLARS derives an implied strategy equity from max_base_trade_dollars so Put/Call allocations, GEX haircuts, and daily DD limits scale proportionally. LIVE_BROKERAGE_NLV uses live brokerage NLV strictly and fails closed if missing.",
            formulaOrRule = "impliedEquity = maxBaseTrade / max(put_alloc_pct, call_alloc_pct); final contracts clamped by available optionBuyingPower.",
            deskImpact = "Protects account sizing consistency across large/small accounts and guarantees live trades never fall back to a stale $50k preset value.",
            relatedSettingIds = listOf("risk_sizing_mode", "risk_max_base_trade_dollars", "account_equity")
        ),
        ShortDteGlossaryEntry(
            id = "gl_anti_chase",
            term = "90s / 0.15% Anti-Chase Guard",
            shortTag = "EXECUTION",
            definition = "Cancels unfilled working entry limit orders if the underlying runs too far away too fast or if the entry rests unfilled beyond the momentum window.",
            formulaOrRule = "Cancel when elapsed > anti_chase_timeout_seconds (90s) OR 1m underlying move > anti_chase_max_1m_move_pct (0.0015 = 0.15%).",
            deskImpact = "Avoids chasing missed breakouts or getting filled on the subsequent mean-reversion pullback after momentum fades.",
            relatedSettingIds = listOf("risk_entry_limit_and_anti_chase")
        ),
        ShortDteGlossaryEntry(
            id = "gl_stop_hierarchy",
            term = "9-Priority Stop Hierarchy",
            shortTag = "LIFECYCLE",
            definition = "Deterministic stop evaluation precedence checked in exact order on every cycle — first triggered layer wins: (1) 0DTE 15:30 ET Flatten, (2) Pre-Catalyst 15:45 ET, (3) 1-Lot Profit Ratchet, (4) Post-T1 BE, (5) Hard Premium Stop, (6) Closed-5m Chart Stop, (7) EOD Unlocked Flatten, (8) Time Stop, (9) Max Hold Flatten.",
            formulaOrRule = "Only HARD_PREMIUM_STOP (always) and pre-T1 CHART_STOP increment consecutive full-stop counters.",
            deskImpact = "Guarantees time/EOD protections and locked profits take precedence over lagging indicators while ignoring noisy unclosed bar wicks for chart stops.",
            relatedSettingIds = listOf("risk_put_hard_premium_stop_pct", "risk_call_hard_premium_stop_pct", "risk_eod_unlocked_flatten_mode", "risk_time_stops_and_catalyst_dte")
        ),
        ShortDteGlossaryEntry(
            id = "gl_t1_be_ratchet",
            term = "1-Lot T1 BE & +40% / +20% Profit Ratchet",
            shortTag = "LIFECYCLE",
            definition = "Single-contract trades cannot split off 50% at T1. Config 9 arms a breakeven trail at T1 (+$0.03 buffer) and a secondary profit ratchet after a closed 5m bar finishes >= +40%, locking a +20% exit floor.",
            formulaOrRule = "Ratchet arms on closed 5m bar >= single_contract_ratchet_arm_pct (+40%); exits continuously if effective gain <= single_contract_ratchet_floor_pct (+20%).",
            deskImpact = "Turns single-lot winners into protected trades without sacrificing runner capture during fast trend continuations.",
            relatedSettingIds = listOf("risk_single_contract_t1_trail_be", "risk_intrabar_breakeven_stop", "risk_single_contract_ratchet")
        ),
        ShortDteGlossaryEntry(
            id = "gl_runner_lock",
            term = "Free-Spread Runner Lock (SELL_TO_OPEN)",
            shortTag = "LIFECYCLE",
            definition = "Once an unlocked single-leg runner hits runner_lock_put/call_gain_pct (+60%/+45%), sells a $3–$5 wide further OTM option leg against it when the short bid covers the original entry debit, creating a zero-risk free spread.",
            formulaOrRule = "Net locked basis = entryFillPrice − shortLegBid <= 0. Checks short OI >= 500 and spread <= min($0.15, 2% of mid). Credit preserved at MTM/settlement.",
            deskImpact = "Removes downside loss risk on extended winners so the remaining spread can ride without triggering time, chart, or EOD unlocked flattens.",
            relatedSettingIds = listOf("risk_runner_lock_params")
        ),
        ShortDteGlossaryEntry(
            id = "gl_mfe_mae_vega_theta",
            term = "MFE / MAE & Vega-Theta Efficiency",
            shortTag = "TELEMETRY",
            definition = "Maximum Favorable Excursion (MFE) tracks peak unrealized % gain; Maximum Adverse Excursion (MAE) tracks deepest unrealized % drawdown. Vega-Theta Efficiency monitors whether volatility expansion compensates for time decay.",
            formulaOrRule = "Time stops check elapsed RTH minutes against MFE (Put 35m / 12%, Call 25m / 10%). Alert fires if rolling efficiency < 0.80 over 10 trades.",
            deskImpact = "Surfaces sluggish option selection early and quantifies whether strategy changes exceed the 25-trade minimum A/B sample size.",
            relatedSettingIds = listOf("risk_time_stops_and_catalyst_dte", "telemetry_settings")
        ),
        ShortDteGlossaryEntry(
            id = "gl_synthetic_vs_shards",
            term = "Causal Synthetic vs Historical Chain Shards",
            shortTag = "BACKTEST",
            definition = "On-device backtesting supports either causal Black-Scholes synthetic option chains derived strictly from 5m closes + \$VIX/\$VXN, or imported CSV/JSON historical chain shards matched causally within <= 600s on the same ET session.",
            formulaOrRule = "Importers enforce 150 MB streaming cap, 8M-char single-shard cap, normalized sandbox containment, OCC validation, and >= 50% valid quote ratio.",
            deskImpact = "Enables immediate offline A/B testing vs Config 9 while allowing higher-fidelity historical chain validation whenever real archives are imported.",
            relatedSettingIds = listOf("risk_historical_intrabar_bs_reprice", "telemetry_settings")
        ),
        ShortDteGlossaryEntry(
            id = "gl_shadow_vs_biometric_lease",
            term = "SHADOW Mode vs RAM Biometric Live Lease",
            shortTag = "SAFETY",
            definition = "SHADOW mode runs paper simulations with zero brokerage routing. LIVE auto-execution requires an explicit Soft-Gate risk dialog plus BiometricPrompt granting a RAM-only lease bound to account hash, profile ID, config SHA-256, and 16:15:00 ET.",
            formulaOrRule = "Lease never touches disk/DataStore/Room. Verified with constant-time MessageDigest.isEqual on every LIVE order check.",
            deskImpact = "Guarantees hands-free LIVE execution automatically disarms on Disarm, mode flip, config edit, OAuth rotation, process death, or market close.",
            relatedSettingIds = listOf("shadow_mode_log_inside_hvn", "risk_sizing_mode")
        )
    )
}
