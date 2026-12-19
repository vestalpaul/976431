# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (uncommitted `V2.14` / `Build 46` UI Redesign on top of local tag `v2.13.0` / `Build 45`)
- **Version (`version.properties`):** `V2.14` (`VERSION_MAJOR=2`, `VERSION_MINOR=14`, `VERSION_PATCH=0`, `VERSION_CODE=46`, `versionName=2.14`)
- **Gate Verification (`V2.14` / `Build 46` — Precision Quant Terminal UI Redesign):**
  - **Gate A & Gate B:** `PASS` (`:app:compileDebugKotlin`, `:app:lintDebug` 0 errors, `:app:testDebugUnitTest --max-workers=1` passed 663 tests; `schwab-safety-auditor` Gate B Micro-Audit `PASS`, `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`).
  - **Gate C:** `PASS` (`:app:assembleDebug` + `:app:assembleRelease` succeeded in `5m 2s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `releases/debug/SchwabQuant-V2.14-debug.apk` `78.13 MB` / `81,920,747` bytes, `releases/release/SchwabQuant-V2.14-release-unsigned.apk` `8.67 MB` / `9,090,571` bytes).
  - **Gate D:** `PASS` (Wireless ADB `adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp`; `adb install -r` updated `V2.13` `code 45` -> `V2.14` `code 46`, PID `1898` alive after 5s settle, `logcat -b crash` clean with `0` fatal crashes).
- **UI Redesign Scope (`V2.14` + `MarketDetailScreen` Extension):**
  - Precision Quant Terminal design system (`Shape.kt`, `Type.kt` `sectionTag`, `Theme.kt`), `TerminalPrimitives.kt`, `QuantGlossary.kt` (`QuantHelpButton` `?` + `QuantExplainerSheet` incl. `OPTIONS_CHAIN_GREEKS`, `SIGNALS_ANALYZER`, `STRATEGY_OPTIMIZER`), streamlined `MainScaffold.kt` & `NavRoutes.kt`, and terminal cards/headers across `DashboardScreen.kt`, `ScannerScreen.kt`, `RegimeChecklistScreen.kt`, `SentinelScreen.kt`, `SettingsScreen.kt`, plus `MarketDetailScreen.kt` (Chart, Options Chain, Signals, Optimizer).
  - **Latest Gate A (Post-`MarketDetailScreen` Polish):** `:app:compileDebugKotlin` `PASS`, `:app:lintDebug` `PASS` (0 errors), 662/663 unit tests passed in full suite + `SentinelSessionControllerTest` `PASS` standalone (`10s`).
- **Phase 4A & 4B Baseline (`V2.13`):** `ThinkScriptEngine`, `ThinkScriptConstantFolder`, `SecondaryBarSource`, `SentinelSessionController`, `SentinelPlatformAdapter`, `ShadowReplaySimulator`.
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Gate B / Gate C / Gate D (`bumpVersion` + APK + `smoke-test.ps1`) or `git commit` / `git push` upon explicit `"yes"` confirmation.
