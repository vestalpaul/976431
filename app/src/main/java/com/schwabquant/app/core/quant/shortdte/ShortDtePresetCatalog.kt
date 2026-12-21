package com.schwabquant.app.core.quant.shortdte

object ShortDtePresetCatalog {

    const val CONFIG9_TIER13_ID: String = "config9_tier13"
    const val CONFIG9_TIER13_NAME: String = "Config 9 — Tier 1/3 Production (1-2 DTE)"
    const val BASELINE_DEFAULT_ID: String = "baseline_default"
    const val BASELINE_DEFAULT_NAME: String = "Baseline Institutional Default"

    val BASELINE_DEFAULT: InstitutionalShortDteConfig = InstitutionalShortDteConfig()

    val CONFIG9_TIER13: InstitutionalShortDteConfig = InstitutionalShortDteConfig(
        accountEquity = 50_000.0,
        dailyTrendBias = DailyTrendBias.BEARISH,
        primarySymbols = listOf("SPY", "QQQ"),
        anchorPivots = linkedMapOf(
            "SPY" to SymbolAnchors(
                macroHighA = AnchorPivot(date = "2026-06-01", price = 715.0),
                climaxLowB = AnchorPivot(date = "2026-06-01", price = 700.0),
                lowerHighC = AnchorPivot(date = "2026-06-01", price = 710.0)
            ),
            "QQQ" to SymbolAnchors(
                macroHighA = AnchorPivot(date = "2026-06-01", price = 640.0),
                climaxLowB = AnchorPivot(date = "2026-06-01", price = 620.0),
                lowerHighC = AnchorPivot(date = "2026-06-01", price = 635.0)
            )
        ),
        layer1 = Layer1Config(
            blockPositiveGexEntries = false,
            minVixEntry = 16.0,
            maxVixEntry = 25.0,
            minVixEntryCall = 13.5,
            requirePositiveGexPinAlignment = true
        ),
        layer2 = Layer2Config(
            putSetupAMinRvol = 1.0,
            deferVwapPullbackLatchUntilAccepted = true,
            rollingAnchorLookbackSessions = 30,
            wireProfileAndReclaimContext = true
        ),
        layer3 = Layer3Config(
            allowHighIvPutDebitSpread = true,
            defaultDteTier = DteTierName.TIER_1_2_DTE,
            frontRunIntradayWallsT1 = true,
            tagWallMagnetDriver = true,
            maxImpliedChartStopPct = 0.28
        ),
        risk = RiskLimitsConfig(
            putAllocPct = 0.02,
            callAllocPct = 0.0125,
            allowSelectiveTrendWindow = false,
            selectiveTrendStartEt = "10:20:00",
            singleContractT1TrailBe = true,
            deadZonePutSizingMult = 0.65,
            intrabarBreakevenStop = true,
            breakevenBufferDollars = 0.03,
            singleContractRatchetArmPct = 0.40,
            singleContractRatchetFloorPct = 0.20,
            eodUnlockedFlattenMode = EodUnlockedFlattenMode.SELECTIVE,
            eodUnlockedFlattenEt = "15:45:00"
        )
    )

    fun defaultSeededProfiles(nowEpochMillis: Long = 0L): List<ShortDteStrategyProfile> = listOf(
        ShortDteStrategyProfile(
            id = CONFIG9_TIER13_ID,
            name = CONFIG9_TIER13_NAME,
            isBuiltIn = true,
            updatedAtEpochMillis = nowEpochMillis,
            config = CONFIG9_TIER13
        ),
        ShortDteStrategyProfile(
            id = BASELINE_DEFAULT_ID,
            name = BASELINE_DEFAULT_NAME,
            isBuiltIn = true,
            updatedAtEpochMillis = nowEpochMillis,
            config = BASELINE_DEFAULT
        )
    )
}
