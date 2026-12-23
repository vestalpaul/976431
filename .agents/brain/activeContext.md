# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (`V2.18` / `Build 51`, tag `v2.18.0` — Milestone 3 `V2.17` + Milestone 4 `V2.18` on top of `4c843e6` `V2.16` / `Build 49`, `8649a77` `V2.15` / `Build 48`, `2078066` `V2.14.1` / `Build 47`, `1e6138c` `V2.14` / `Build 46`, and tag `v2.13.0` / `Build 45`)
- **Version (`version.properties`):** `V2.18` (`VERSION_MAJOR=2`, `VERSION_MINOR=18`, `VERSION_PATCH=0`, `VERSION_CODE=51`, `versionName=2.18`)
- **Gate Verification (`V2.18` / `Build 51` — Milestone 4: `Config 9` Parity `D-1..D-8` + `M-1` Closure):**
  - **Gate A:** `PASS` (`:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug`, `BUILD SUCCESSFUL in 3m 23s`, 0 errors; `106 suites / 754 tests / 0 failures / 0 errors / 0 skipped`; Hygiene `232 .kt files | LogHits=0 | TzHits=6`, 0 in M4 files).
  - **Gate B:** `PASS` (`schwab-safety-auditor` Pass 1 Mode A flagged `M-1` -> remediated across `ShortDteSentinelCoordinator.kt`, `ShortDteDeskViewModel.kt`, `ShortDteDeskScreen.kt` + 2 JUnit 5 regression suites -> Pass 2 Mode B Fast Micro-Audit `PASS`; `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`; open non-blocking `LOW` backlog: `L-1..L-7`).
  - **Gate C:** `PASS` (`bumpVersion -Pbump=minor` `V2.17` `code 50` -> `V2.18` `code 51`; `printVersion :app:assembleDebug :app:assembleRelease` succeeded in `4m 14s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `releases/debug/SchwabQuant-V2.18-debug.apk` `79.72 MB` / `83,591,915` bytes, `releases/release/SchwabQuant-V2.18-release.apk` `9.42 MB` / `9,872,955` bytes — release-signed).
  - **Gate D:** `PASS` (`adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp` via Wireless ADB mDNS: `adb install -r` of release-signed `SchwabQuant-V2.18-release.apk` upgraded `V2.17` `code 50` -> `V2.18` `code 51` preserving Room DB & Tink vault; cold-start PID `8276`, `0 fatal crashes`).
- **`V2.18` Scope (Milestone 4 — `Config 9` Parity `D-1..D-8`):**
  - Configurable `MAX_TRADE_DOLLARS` / `LIVE_BROKERAGE_NLV` sizing + `optionBuyingPower` clamping, `always_use_debit_spread`, 60-session ATM IV persistence + `$VXN`/`$VIX` bootstrap, dynamic holiday-adjusted OpEx + 2027 macro catalysts + `< 14d` staleness banner.
  - `M-1` fail-closed `LIVE_BROKERAGE_NLV` remediation: Day-2 risk tracker, automated fill handlers, manual fill/reset overrides, and Desk/Arming UI never fall back to `config.accountEquity` when live NLV is absent (`UNAVAILABLE (fail-closed)`).
- **Prior Baselines:** `V2.17` (`Build 50` — Milestone 3 Short-DTE 24/5 Daemon & RAM-Only Live Lease); `V2.16` (`Build 49` — Milestone 2 Short-DTE Strategy Desk UI); `V2.15` (`Build 48` — Milestone 1 pure-JVM 3-Layer Short-DTE Engine); `V2.14.1` (`Build 47` — `L-1` optimizer runner-up staging); `V2.14` (`1e6138c` — Precision Quant Terminal UI).
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Complete 3-point manual `SHADOW`-safe phone check on `V2.18` (`code 51`).
