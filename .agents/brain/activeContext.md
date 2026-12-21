# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (`V2.16` / `Build 49` uncommitted on top of `V2.15` / `Build 48`, `V2.14.1` / `Build 47`, `1e6138c` `V2.14` / `Build 46`, and local tag `v2.13.0` / `Build 45`)
- **Version (`version.properties`):** `V2.16` (`VERSION_MAJOR=2`, `VERSION_MINOR=16`, `VERSION_PATCH=0`, `VERSION_CODE=49`, `versionName=2.16`)
- **Gate Verification (`V2.16` / `Build 49` — Milestone 2: Institutional Short-DTE Strategy Desk UI & ViewModel):**
  - **Gate A:** `PASS` (`:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug`, `BUILD SUCCESSFUL in 1m 29s`; `102 suites / 712 tests / 0 failures / 0 errors / 0 skipped`, `ShortDteDeskViewModelTest`: `9/9`; `227` `.kt` files scanned / `0` logging violations / `0` `ZoneId.systemDefault()` matches).
  - **Gate B:** `PASS` (`schwab-safety-auditor` Mode A -> `H-1` & `M-1` remediated -> Mode B Fast Micro-Audit `PASS`; `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`; non-blocking `LOW` backlog: `L-1`–`L-5`, `V2.15 L-2`/`L-3`).
  - **Gate C:** `PASS` (`bumpVersion` `V2.15` `code 48` -> `V2.16` `code 49`; `printVersion :app:assembleDebug :app:assembleRelease` succeeded in `3m 16s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `releases/debug/SchwabQuant-V2.16-debug.apk` `79.13 MB` / `82,969,319` bytes, `releases/release/SchwabQuant-V2.16-release-unsigned.apk` `9.20 MB` / `9,647,671` bytes).
  - **Gate D:** `PASS` (`100.119.136.51:35211`: `adb install -r` upgraded `V2.15` `code 48` -> `V2.16` `code 49`; cold-start PID `14179`, `0 fatal crashes`).
- **`V2.16` Scope (Milestone 2):**
  - Added 3-tab Institutional Short-DTE Strategy Desk UI & ViewModel (`ShortDteDeskScreen`, `ShortDteConfigLabContent`, `ShortDteDeskViewModel`, `ShortDteDeskUiState`, `ShortDteGuidedFormState`, `ShortDteLaunchCard`).
  - Wired `NavRoutes.SHORT_DTE_DESK` into protected `MainScaffold.kt` (`TerminalBottomBar` hidden, `PersistentSafetyTopBar` & global `OrderTicketSheet` mounted) with Dashboard & Sentinel launch cards.
  - Hardened with root-guarded vertical/runner-locked net mark & realized P&L accounting (`H-1`), pre-catalyst `calendarGate` forwarding (`M-1`), fail-closed `LIVE` staging firewall, mode-flip state isolation, and immutable built-in preset auto-clone.
- **Prior Baselines:** `V2.15` (`Build 48` — Milestone 1 pure-JVM 3-Layer Short-DTE Engine & atomic profile repo); `V2.14.1` (`Build 47` — `L-1` optimizer runner-up staging & `README.md`); `V2.14` (`1e6138c` — Precision Quant Terminal UI redesign); `V2.13` (Phase 4A/4B `ThinkScriptEngine` & `SentinelSessionController`).
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Complete 3-point manual `SHADOW`-only phone check on `V2.16` (`code 49`); `git commit`/`git tag`/`git push` remain held pending explicit `"yes"`.
