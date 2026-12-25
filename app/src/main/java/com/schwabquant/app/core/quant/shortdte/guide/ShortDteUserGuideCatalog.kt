package com.schwabquant.app.core.quant.shortdte.guide

import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog

enum class ShortDteGuideCategory(val label: String) {
    ALL("All"),
    WALKTHROUGH("Walkthrough"),
    UNIVERSE_AND_SIZING("Universe & Sizing"),
    LAYER1_REGIME_GEX("Layer 1: GEX & Regime"),
    LAYER2_AVWAP_SETUPS("Layer 2: AVWAP & Setups"),
    LAYER3_AMT_CONTRACTS("Layer 3: AMT & Contracts"),
    WINDOWS_STOPS_LIFECYCLE("Windows, Stops & Lifecycle"),
    GLOSSARY("Glossary")
}

enum class ShortDteEditSurface(val label: String) {
    GUIDED_FORM_AND_JSON("Guided Form + JSON"),
    RAW_JSON_LAB_ONLY("Raw JSON Lab")
}

enum class ShortDteGuidedFieldId {
    ACCOUNT_EQUITY,
    PRIMARY_SYMBOLS,
    DAILY_TREND_BIAS,
    EXECUTION_VEHICLE,
    DEFAULT_DTE_TIER,
    ALLOW_HIGH_IV_PUT_DEBIT_SPREAD,
    ALWAYS_USE_DEBIT_SPREAD,
    MAX_IMPLIED_CHART_STOP_PCT,
    BLOCK_POSITIVE_GEX_ENTRIES,
    REQUIRE_POSITIVE_GEX_PIN_ALIGNMENT,
    MIN_VIX_ENTRY,
    MAX_VIX_ENTRY,
    MIN_VIX_ENTRY_CALL,
    PUT_SETUP_A_MIN_RVOL,
    CALL_TICK_MIN,
    SIZING_MODE,
    MAX_BASE_TRADE_DOLLARS,
    PUT_ALLOC_PCT,
    CALL_ALLOC_PCT,
    GLOBAL_MAX_CONSECUTIVE_STOPS,
    GLOBAL_DAILY_DRAWDOWN_PCT,
    PUT_HARD_PREMIUM_STOP_PCT,
    CALL_HARD_PREMIUM_STOP_PCT,
    ALLOW_SELECTIVE_TREND_WINDOW,
    SINGLE_CONTRACT_T1_TRAIL_BE,
    INTRABAR_BREAKEVEN_STOP,
    EOD_UNLOCKED_FLATTEN_MODE,
    EOD_UNLOCKED_FLATTEN_ET
}

data class ShortDteWalkthroughChapter(
    val id: String,
    val chapterNumber: Int,
    val title: String,
    val subtitle: String,
    val summary: String,
    val bulletPoints: List<String>,
    val keyTakeaway: String,
    val relatedSettingIds: List<String>,
    val relatedGlossaryIds: List<String>
)

data class ShortDteSettingGuideEntry(
    val id: String,
    val title: String,
    val category: ShortDteGuideCategory,
    val surface: ShortDteEditSurface,
    val jsonPath: String,
    val coveredJsonKeys: Set<String>,
    val guidedFieldId: ShortDteGuidedFieldId?,
    val whatItMeans: String,
    val pipelineRole: String,
    val howAndWhyToRaise: String,
    val howAndWhyToLower: String,
    val practicalTipOrCaution: String,
    val relatedGlossaryIds: List<String>,
    val valueExtractor: (InstitutionalShortDteConfig) -> String
) {
    fun config9Value(): String = valueExtractor(ShortDtePresetCatalog.CONFIG9_TIER13)
    fun baselineDefaultValue(): String = valueExtractor(ShortDtePresetCatalog.BASELINE_DEFAULT)
}

data class ShortDteGlossaryEntry(
    val id: String,
    val term: String,
    val shortTag: String,
    val definition: String,
    val formulaOrRule: String,
    val deskImpact: String,
    val relatedSettingIds: List<String>
)

data class ShortDteGuideSearchResults(
    val walkthroughs: List<ShortDteWalkthroughChapter>,
    val settings: List<ShortDteSettingGuideEntry>,
    val glossary: List<ShortDteGlossaryEntry>
) {
    val totalMatches: Int
        get() = walkthroughs.size + settings.size + glossary.size
}

object ShortDteUserGuideCatalog {

    val walkthroughChapters: List<ShortDteWalkthroughChapter> = listOf(
        ShortDteWalkthroughChapter(
            id = "wt_pipeline_3layer",
            chapterNumber = 1,
            title = "3-Layer Closed-5m Pipeline (09:30–16:00 ET)",
            subtitle = "Strictly causal evaluation from regime gates to validated OrderDraft",
            summary = "Every cycle processes only fully closed 5-minute RTH bars (epochSeconds + 300s <= asOfEpochSeconds) to prevent intrabar wick chasing and lookahead bias. All timestamps are pinned to America/New_York.",
            bulletPoints = listOf(
                "Layer 1 — Regime & Range Gates: Computes Dealer GEX profile (0–7 DTE & 0–2 DTE intraday walls), Black-Scholes zero-gamma flip, 1D Expected Move straddles (restricting to tradingDte >= 1), calendar/OpEx/pre-catalyst blocks, and \$VIX / pin-alignment entry gates.",
                "Layer 2 — Structural Setups & Internals: Tracks rolling 30d multi-anchor AVWAPs (A/B/C), intraday VWAP ±1σ/±2σ bands, session liquidity (PDH/PDL/PDC/ONH/ONL/OR15/IB60/Gaps), time-of-day RVOL_5m, NYSE \$TICK, and \$VIX VWAP (TWAP_FALLBACK when volume is 0).",
                "Layer 3 — AMT Volume Profile & Execution: Builds proportional-volume POC/VAH/VAL/HVN/LVN profile, checks the 80% rule and target z-score reachability, front-runs liquidity/walls by $0.35, verifies implied chart-stop geometry, selects single-leg or debit-spread contracts, sizes under optionBuyingPower, and emits a validated OrderDraft."
            ),
            keyTakeaway = "Entries and chart stops strictly wait for closed 5m bars; hard premium stops, profit ratchets, anti-chase, and time/EOD flattens evaluate continuously.",
            relatedSettingIds = listOf(
                "layer1_gex_calculation_scope",
                "layer2_rvol_lookback_and_thresholds",
                "layer3_volume_profile_params"
            ),
            relatedGlossaryIds = listOf(
                "gl_dealer_gex",
                "gl_four_setups",
                "gl_amt_volume_profile"
            )
        ),
        ShortDteWalkthroughChapter(
            id = "wt_config9_windows",
            chapterNumber = 2,
            title = "Config 9 Active Windows (09:45–10:20 & 14:00–15:15 ET)",
            subtitle = "How selective_trend_start_et and allow_selective_trend_window trim chop",
            summary = "Baseline institutional defaults permit entries from 09:45 to 11:30 ET (with a selective band starting at 10:45 ET). Config 9 tightens morning exposure to high-conviction opening discovery and afternoon trend resolution.",
            bulletPoints = listOf(
                "09:30–09:44:59 ET (OBSERVE_ONLY): Opening auction discovery and OR15 establishment; zero new entries.",
                "09:45–10:19:59 ET (PRIME_WINDOW_1): Active in Config 9 because risk.selective_trend_start_et = \"10:20:00\" ends Prime Window 1 after 35 minutes.",
                "10:20–13:59:59 ET (SELECTIVE_TREND / MIDDAY_CHOP_BAN / PRE_AFTERNOON_WAIT): Blocked in Config 9 because risk.allow_selective_trend_window = false silences the selective band before midday chop.",
                "14:00–15:14:59 ET (PRIME_WINDOW_2): Re-opens for institutional afternoon positioning and closing imbalance setups.",
                "15:15–16:00 ET (EXITS_ONLY & flattens): New entries locked out; 0DTE ETF hard flatten triggers at 15:30 ET, pre-catalyst and unlocked EOD flattens at 15:45 ET."
            ),
            keyTakeaway = "To reopen 10:20–11:30 ET entries without editing time stamps, toggle Allow Selective Trend Window ON in Guided Form.",
            relatedSettingIds = listOf(
                "risk_allow_selective_trend_window",
                "risk_selective_trend_start_et",
                "risk_session_window_boundaries"
            ),
            relatedGlossaryIds = listOf(
                "gl_session_liquidity",
                "gl_stop_hierarchy"
            )
        ),
        ShortDteWalkthroughChapter(
            id = "wt_single_vs_spreads",
            chapterNumber = 3,
            title = "Single-Leg Options vs High-IV Vertical Debit Spreads",
            subtitle = "Wave 3 volatility attribution and forced vertical substitution",
            summary = "Long single-leg options maximize delta acceleration and runner upside in controlled volatility, while vertical debit spreads cap vega/theta crush when implied volatility spikes or under defined-risk mandates.",
            bulletPoints = listOf(
                "Automatic High-IV Substitution: Triggers when 60-session IV Rank >= high_iv_rank_threshold (60.0), \$VIX >= high_vix_spread_threshold (25.0), or chain ATM IV >= high_atm_iv_spread_threshold (when set).",
                "Symmetric vs Put-Only Guard: Calls substitute to verticals automatically in high IV; puts require layer3.allow_high_iv_put_debit_spread = true (enabled in Config 9).",
                "Always-Spread Mode: Enabling layer3.always_use_debit_spread forces every new entry into a vertical debit spread regardless of IV Rank or \$VIX.",
                "Spread Exit Accounting: Verticals mark net of long mid minus short mid (falling back conservatively to entry price if the short quote is missing) and flatten via VERTICAL NET_CREDIT orders."
            ),
            keyTakeaway = "Debit spreads shrink theta bleed and max risk per contract, but cap maximum gain at (spread width − debit paid) and prevent separate runner-lock shorting.",
            relatedSettingIds = listOf(
                "layer3_allow_high_iv_put_debit_spread",
                "layer3_always_use_debit_spread",
                "layer3_iv_rank_and_spread_triggers",
                "layer3_debit_spread_geometry"
            ),
            relatedGlossaryIds = listOf(
                "gl_debit_spread_vs_single",
                "gl_iv_rank_bootstrap"
            )
        ),
        ShortDteWalkthroughChapter(
            id = "wt_sizing_nlv",
            chapterNumber = 4,
            title = "MAX_TRADE_DOLLARS Sizing vs Fail-Closed LIVE_BROKERAGE_NLV",
            subtitle = "Preserving asymmetric risk haircuts and option buying power clamps",
            summary = "Two sizing modes control how dollar risk caps, daily drawdown circuit breakers, and index thresholds scale on your account.",
            bulletPoints = listOf(
                "MAX_TRADE_DOLLARS (Default): Uses max_base_trade_dollars (or account_equity × max(put_alloc_pct, call_alloc_pct) when null) to compute an implied strategy equity = maxBaseTrade / max(put_alloc_pct, call_alloc_pct).",
                "Haircut Parity: Because implied strategy equity preserves ratios, Put (2.0%), Call (1.25%), Positive-GEX Put (0.65x), dead-zone multiplier (0.65x), daily drawdown (-1.5%), and SPX/XSP threshold ($250k) all scale proportionally.",
                "LIVE_BROKERAGE_NLV (Fail-Closed): In LIVE mode, requires a mode-matched positive AccountSummary.netLiquidationValue. If NLV is null, zero, or negative, entry sizing, risk tracking, manual resets, and live lease arming fail closed as UNAVAILABLE (fail-closed) — never falling back to config.account_equity.",
                "Buying Power Clamp: Both modes clamp final contract count by available optionBuyingPower so oversized orders are reduced or rejected before OrderDraft staging."
            ),
            keyTakeaway = "Use MAX_TRADE_DOLLARS to cap dollar risk on a larger account without flattening asymmetric Put/Call haircuts; use LIVE_BROKERAGE_NLV for strict live-equity compounding.",
            relatedSettingIds = listOf(
                "risk_sizing_mode",
                "risk_max_base_trade_dollars",
                "account_equity",
                "risk_put_alloc_pct",
                "risk_call_alloc_pct"
            ),
            relatedGlossaryIds = listOf(
                "gl_sizing_cap_vs_nlv",
                "gl_shadow_vs_biometric_lease"
            )
        ),
        ShortDteWalkthroughChapter(
            id = "wt_stops_lifecycle",
            chapterNumber = 5,
            title = "9-Priority Stop Hierarchy, Ratchet & Free-Spread Runner Lock",
            subtitle = "Exact exit precedence evaluated from ShortDtePositionLifecycleEngine",
            summary = "On every evaluation tick, ShortDtePositionLifecycleEngine checks nine ordered stop layers (first trigger wins), while independent T1/T2 scaling and runner-lock checks manage winning runners.",
            bulletPoints = listOf(
                "1. EOD_0DTE_FLATTEN: 0DTE physical/ETF hard flatten at >= 15:30:00 ET (independent of active config vehicle; cash-settled index roots exempt).",
                "2. PRE_CATALYST_FLATTEN: Blocks overnight holds on 0–2 trading-session DTE at >= 15:45:00 ET prior to CPI/NFP/FOMC catalysts.",
                "3. PROFIT_RATCHET_STOP: For 1-lot positions, once armed at >= +40% on a closed 5m bar, exits continuously if gain drops to <= +20% floor.",
                "4. BREAKEVEN_STOP: Post-T1 protection exiting when effective mark <= entry + breakeven_buffer_dollars ($0.03 in Config 9). Uses marketable limit offset if intrabar_breakeven_stop = true.",
                "5. HARD_PREMIUM_STOP: Continuous loss cap (-25% Put, -20% Call, or debit_spread_hard_stop_pct override for unlocked debit spreads). Counts as a full stop.",
                "6. CHART_STOP: Closed-5m bar breach past chartInvalidationLevel (strictly ignores unclosed intrabar wicks). Full stop only if T1 not done and not zero-risk locked.",
                "7. EOD_UNLOCKED_FLATTEN: At >= 15:45:00 ET for unlocked single-leg positions (0–2 trading DTE). SELECTIVE flattens Fridays, T1-done, or positions held >= 180m RTH.",
                "8. TIME_STOP: On 0–1 trading DTE, exits stagnant trades past Put 35m (MFE < 12%) or Call 25m (MFE < 10%) RTH elapsed.",
                "9. MAX_HOLD_FLATTEN: Enforces tier max_hold_minutes (0DTE: 60m/45m, 1–2DTE: 360m/240m, 3–5DTE: 1170m/780m) for unlocked positions."
            ),
            keyTakeaway = "Multi-lot winners scale out at T1 (50%) and T2 (35%) and can SELL_TO_OPEN a free-spread runner lock when short-leg bid >= original entry fill price.",
            relatedSettingIds = listOf(
                "risk_put_hard_premium_stop_pct",
                "risk_call_hard_premium_stop_pct",
                "risk_single_contract_t1_trail_be",
                "risk_single_contract_ratchet",
                "risk_eod_unlocked_flatten_mode",
                "risk_runner_lock_params"
            ),
            relatedGlossaryIds = listOf(
                "gl_stop_hierarchy",
                "gl_t1_be_ratchet",
                "gl_runner_lock",
                "gl_mfe_mae_vega_theta"
            )
        ),
        ShortDteWalkthroughChapter(
            id = "wt_shadow_backtest_lease",
            chapterNumber = 6,
            title = "SHADOW Mode, A/B Backtesting & RAM-Only 16:15 ET Live Lease",
            subtitle = "Fail-closed domain isolation from historical research to live execution",
            summary = "The desk separates paper research, historical simulation, and live Schwab routing with hard memory and mode firewalls so synthetic data or stale configs can never silently fire real orders.",
            bulletPoints = listOf(
                "SHADOW Mode Default: Evaluates cycles and simulates orders strictly on-device with mode-partitioned runtime state. Flipping SHADOW <-> LIVE purges cached snapshots, cancels in-flight jobs, and disarms auto-execution.",
                "On-Device A/B Backtester: Replays closed 5m RTH bars chronologically with zero order-submission capability. Supports causal synthetic Black-Scholes chains or imported CSV/JSON historical shards (150 MB streaming / 8M-char shard caps, sandbox-contained) with optional A/B comparison against Config 9.",
                "Causal EOD MTM & Zero-Order Firewall: Backtest equity curves mark open positions to market at each prior RTH close and never touch OrderRepository or Sentinel.",
                "RAM-Only 16:15 ET Biometric Live Lease: Auto-executing LIVE orders requires a Soft-Gate risk dialog + BiometricPrompt granting an in-memory lease bound to (accountHash, profileId, configSha256, 16:15:00 ET). Never written to disk — immediately revoked on Disarm, mode flip, profile/config edit, OAuth reset, or process death."
            ),
            keyTakeaway = "Validate every config change in the Backtest tab and SHADOW auto-exec before authorizing a fresh single-session LIVE biometric lease.",
            relatedSettingIds = listOf(
                "shadow_mode_log_inside_hvn",
                "telemetry_settings",
                "risk_historical_intrabar_bs_reprice"
            ),
            relatedGlossaryIds = listOf(
                "gl_shadow_vs_biometric_lease",
                "gl_synthetic_vs_shards"
            )
        )
    )

    val settingEntries: List<ShortDteSettingGuideEntry> by lazy {
        ShortDteGuideSettingsData.coreSettings + ShortDteGuideRiskSettingsData.executionAndRiskSettings
    }

    val glossaryEntries: List<ShortDteGlossaryEntry> by lazy {
        ShortDteGuideGlossaryData.entries
    }

    private val settingsById: Map<String, ShortDteSettingGuideEntry> by lazy {
        settingEntries.associateBy { it.id }
    }

    private val settingsByGuidedField: Map<ShortDteGuidedFieldId, ShortDteSettingGuideEntry> by lazy {
        settingEntries.mapNotNull { entry ->
            entry.guidedFieldId?.let { fieldId -> fieldId to entry }
        }.toMap()
    }

    private val glossaryMap: Map<String, ShortDteGlossaryEntry> by lazy {
        glossaryEntries.associateBy { it.id }
    }

    fun settingByGuidedField(fieldId: ShortDteGuidedFieldId): ShortDteSettingGuideEntry =
        settingsByGuidedField[fieldId]
            ?: error("Missing ShortDteSettingGuideEntry for guided field $fieldId")

    fun settingById(id: String): ShortDteSettingGuideEntry? = settingsById[id]

    fun glossaryById(id: String): ShortDteGlossaryEntry? = glossaryMap[id]

    fun allCoveredJsonKeys(): Set<String> = buildSet {
        settingEntries.forEach { addAll(it.coveredJsonKeys) }
    }

    fun search(
        query: String,
        category: ShortDteGuideCategory = ShortDteGuideCategory.ALL
    ): ShortDteGuideSearchResults {
        val tokens = query.trim().lowercase()
            .split(Regex("\\s+"))
            .filter { it.isNotEmpty() }

        val walkthroughMatches = if (category == ShortDteGuideCategory.ALL || category == ShortDteGuideCategory.WALKTHROUGH) {
            walkthroughChapters.filter { chapter ->
                if (tokens.isEmpty()) return@filter true
                val haystack = buildString {
                    append(chapter.id).append(' ')
                    append(chapter.title).append(' ')
                    append(chapter.subtitle).append(' ')
                    append(chapter.summary).append(' ')
                    append(chapter.bulletPoints.joinToString(" ")).append(' ')
                    append(chapter.keyTakeaway).append(' ')
                    chapter.relatedGlossaryIds.forEach { id ->
                        glossaryMap[id]?.let { append(it.term).append(' ') }
                    }
                }.lowercase()
                tokens.all { haystack.contains(it) }
            }
        } else {
            emptyList()
        }

        val settingMatches = if (
            category == ShortDteGuideCategory.WALKTHROUGH || category == ShortDteGuideCategory.GLOSSARY
        ) {
            emptyList()
        } else {
            settingEntries.filter { entry ->
                val catOk = category == ShortDteGuideCategory.ALL || entry.category == category
                if (!catOk) return@filter false
                if (tokens.isEmpty()) return@filter true
                val haystack = buildString {
                    append(entry.id).append(' ')
                    append(entry.title).append(' ')
                    append(entry.jsonPath).append(' ')
                    append(entry.coveredJsonKeys.joinToString(" ")).append(' ')
                    append(entry.surface.label).append(' ')
                    append(entry.whatItMeans).append(' ')
                    append(entry.pipelineRole).append(' ')
                    append(entry.howAndWhyToRaise).append(' ')
                    append(entry.howAndWhyToLower).append(' ')
                    append(entry.practicalTipOrCaution).append(' ')
                    append(entry.config9Value()).append(' ')
                    append(entry.baselineDefaultValue()).append(' ')
                    entry.relatedGlossaryIds.forEach { id ->
                        glossaryMap[id]?.let {
                            append(it.term).append(' ').append(it.shortTag).append(' ')
                        }
                    }
                }.lowercase()
                tokens.all { haystack.contains(it) }
            }
        }

        val glossaryMatches = if (category == ShortDteGuideCategory.ALL || category == ShortDteGuideCategory.GLOSSARY) {
            glossaryEntries.filter { item ->
                if (tokens.isEmpty()) return@filter true
                val haystack = buildString {
                    append(item.id).append(' ')
                    append(item.term).append(' ')
                    append(item.shortTag).append(' ')
                    append(item.definition).append(' ')
                    append(item.formulaOrRule).append(' ')
                    append(item.deskImpact)
                }.lowercase()
                tokens.all { haystack.contains(it) }
            }
        } else {
            emptyList()
        }

        return ShortDteGuideSearchResults(
            walkthroughs = walkthroughMatches,
            settings = settingMatches,
            glossary = glossaryMatches
        )
    }
}
