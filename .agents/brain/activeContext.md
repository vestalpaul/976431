# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (tracking `origin/main` at `ead8360` prior to local V2.3 release commit; not pushed)
- **Version (`version.properties`):** `V2.3` (`VERSION_MAJOR=2`, `VERSION_MINOR=3`, `VERSION_PATCH=0`, `VERSION_CODE=32`, tag `v2.3`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`, `55/55` suites / `344/344` tests, `:app:lintDebug` `0` errors); Gate B Mode B (`PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`); Gate C (`bumpVersion -Pbump=minor`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.3-debug.apk` & `SchwabQuant-V2.3-release-unsigned.apk`); Gate D (`smoke-test.ps1` `PASS` on `192.168.0.151:33793`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=32`, PID `22141`, crash buffer clean).
- **Shipped V2.3 Phase 1 Stock Analyzer:** Pure-JVM 2Y S/R bands, 42-session flips, narrowing-range squeeze (`SupportResistanceZoneDetector`), settled-only Bottom/Top Ladder state machine with display-only provisional RTH conflict/readout isolation (`LadderStateMachine`), illustrative baseline matrix (`assets/analyzer/ladder_odds_v1.json`, `AssetLadderOddsProvider`), `StockAnalyzerEngine`, mode-isolated 2Y daily OHLCV + `/instruments` fundamentals (`MarketDataRepositoryImpl`, `LoadStockAnalyzerSignalsUseCase`), `MarketDetailViewModel`, 4-tab `Signals` tab (`MarketDetailScreen`, `SignalsTabContent`), `LadderOddsModal`, `ReminderRulesHelpSheet`, and CSV export (`RawDataCsvFormatter`).
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Agent Harness:** Codified the **Windows PowerShell No-Globstar Rule** in `.agents/brain/runtimeEnv.md` and cross-referenced it in `.agents/agents/schwab-safety-auditor.md` and `.agents/agents/verifier.md`.
- **Next Actions:** Ready for V2.4 Chart S/R overlays (plus backlog items `LOW-1` and `LOW-5`).
