# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (`V2.14.1` / `Build 47` on top of `1e6138c` `V2.14` / `Build 46` and local tag `v2.13.0` / `Build 45`)
- **Version (`version.properties`):** `V2.14.1` (`VERSION_MAJOR=2`, `VERSION_MINOR=14`, `VERSION_PATCH=1`, `VERSION_CODE=47`, `versionName=2.14.1`)
- **Gate Verification (`V2.14.1` / `Build 47` — `L-1` Optimizer Runner-Up Staging & Comprehensive `README.md`):**
  - **Gate A:** `PASS` (`:app:compileDebugKotlin`, `:app:testDebugUnitTest` 93 suites / 666 tests / 0 failures / 0 skipped, `:app:lintDebug` PASS; hygiene scan 211 `.kt` files, 0 logging violations).
  - **Gate B:** `PASS` (`schwab-safety-auditor` Mode B Fast Micro-Audit; `L-1` `CLOSED`, `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`).
  - **Gate C:** `PASS` (`bumpVersion -Pbump=patch` `V2.14` `code 46` -> `V2.14.1` `code 47`; `:app:assembleDebug` + `:app:assembleRelease` succeeded in `3m 53s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `releases/debug/SchwabQuant-V2.14.1-debug.apk` `78.06 MB` / `81,855,215` bytes, `releases/release/SchwabQuant-V2.14.1-release-unsigned.apk` `8.67 MB` / `9,090,567` bytes).
  - **Gate D:** Pending Wireless ADB device connection (`smoke-test.ps1` reported no authorized device; run `.\scripts\smoke-test.ps1` once Wireless Debugging is enabled).
- **`V2.14.1` Scope:**
  - Closed Gate B `L-1`: added `StrategyOptimizationResult.allCandidates` (`StrategyOptimizerModels.kt`), updated `MarketDetailViewModel.stageOptimizerCandidate` to validate `candidate in it.allCandidates` (preserving symbol, active-chain OCC, and Live/Shadow firewall guards), synced `RankedStrategyCard` `FilterChip` variant selection & score pill color (`StrategyOptimizerTabContent.kt`), and added `SHADOW`/`LIVE` + fail-closed runner-up JUnit 5 coverage (`MarketDetailViewModelTest.kt`, `AnalyzeSingleTickerStrategiesUseCaseTest.kt`).
  - Added full-fledged user guide & project overview in `README.md`.
- **V2.14 Baseline (`1e6138c`):** Precision Quant Terminal UI redesign (`Shape.kt`, `Type.kt`, `Theme.kt`, `TerminalPrimitives.kt`, `QuantGlossary.kt`, `MainScaffold.kt`, `NavRoutes.kt`, all 5 bottom-nav screens + `MarketDetailScreen.kt`).
- **Phase 4A & 4B Baseline (`V2.13`):** `ThinkScriptEngine`, `ThinkScriptConstantFolder`, `SecondaryBarSource`, `SentinelSessionController`, `SentinelPlatformAdapter`, `ShadowReplaySimulator`.
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Enable Wireless Debugging on phone and run `.\scripts\smoke-test.ps1` to complete Gate D for `V2.14.1` (`code 47`).
