# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (`V2.15` / `Build 48` uncommitted on top of `V2.14.1` / `Build 47`, `1e6138c` `V2.14` / `Build 46`, and local tag `v2.13.0` / `Build 45`)
- **Version (`version.properties`):** `V2.15` (`VERSION_MAJOR=2`, `VERSION_MINOR=15`, `VERSION_PATCH=0`, `VERSION_CODE=48`, `versionName=2.15`)
- **Gate Verification (`V2.15` / `Build 48` — Milestone 1: 3-Layer Institutional Short-DTE Options Engine):**
  - **Gate A:** `PASS` (`:app:compileDebugKotlin`, `:app:testDebugUnitTest` 101 suites / 703 tests / 0 failures / 0 errors / 0 skipped [8 new suites, 37 tests], `:app:lintDebug` PASS; 221 `.kt` files scanned / 0 logging violations; 0 Android/AndroidX/`ZoneId.systemDefault()` matches in `core/quant/shortdte`).
  - **Gate B:** `PASS` (`schwab-safety-auditor` Mode A -> `H-1`, `M-1`, `L-1` closed -> Mode B Fast Micro-Audit `PASS`; `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`; non-blocking `LOW` backlog: `L-2`, `L-3`).
  - **Gate C:** `PASS` (`bumpVersion` `V2.14.1` `code 47` -> `V2.15` `code 48`; `:app:assembleDebug` + `:app:assembleRelease` succeeded in `4m 2s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `releases/debug/SchwabQuant-V2.15-debug.apk` `78.7 MB` / `82,526,955` bytes, `releases/release/SchwabQuant-V2.15-release-unsigned.apk` `9.08 MB` / `9,516,603` bytes).
  - **Gate D:** `PASS` (`192.168.0.136:33945`: `adb install -r` upgraded `V2.14.1` `code 47` -> `V2.15` `code 48`; cold-start PID `7224`, `0 fatal crashes`).
- **`V2.15` Scope (Milestone 1):**
  - Added pure-JVM 3-Layer Institutional Short-DTE Options Engine (`core/quant/shortdte/`: `InstitutionalShortDteConfig`, `ShortDtePresetCatalog` w/ 1:1 `CONFIG9_TIER13` & `BASELINE_DEFAULT`, NYSE holiday-aware `ShortDteTradingCalendar`, `ShortDteLayer1RegimeEngine`, `ShortDteLayer2SignalEngine` + `ShortDteSetupStateMachine`, `ShortDteLayer3ExecutionEngine` + `IncrementalVolumeProfile`, `ShortDtePositionLifecycleEngine` + `ShortDteSessionRiskTracker` + `ShortDteOccRootValidator` + `ShortDteOrderDraftBuilder`, `ShortDteStrategyEvaluator`), hardened with 3-layer OCC/vehicle firewall (`H-1`), post-fill scale-out/runner-lock transitions (`M-1`), and vertical symmetry check (`L-1`).
  - Added signed market-internals (`$TICK`, `$TICK/Q`, `$ADD`, `$VOLD`, `NYSE_TICK`) & zero-volume `$VIX` candle support (`SchwabSymbolNormalizer`, `ChartTimeframeMapper.normalizeCandles(allowSignedPrices)`, `MarketDataRepositoryImpl.getChartCandles` w/ strict `LIVE` fail-closed isolation, `DemoChartCandleProvider`).
  - Added atomic `Mutex`-guarded `ShortDteConfigRepository` / `ShortDteConfigRepositoryImpl` (`filesDir/short_dte_strategy_profiles.json`, 2 MB cap, `.tmp` + `fd.sync()` + `ATOMIC_MOVE`), Hilt binding (`RepositoryModule`), and R8 keep rule (`app/proguard-rules.pro:95-96`).
- **Prior Baselines:** `V2.14.1` (`Build 47` — `L-1` optimizer runner-up staging & `README.md`); `V2.14` (`1e6138c` — Precision Quant Terminal UI redesign); `V2.13` (Phase 4A/4B `ThinkScriptEngine` & `SentinelSessionController`).
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Complete 3-point manual `SHADOW`-only phone check on `V2.15` (`code 48`); `git commit`/`git tag`/`git push` remain held pending explicit `"yes"`.
