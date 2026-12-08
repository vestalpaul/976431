# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.5.2` to `origin`)
- **Version (`version.properties`):** `V2.5.2` (`VERSION_MAJOR=2`, `VERSION_MINOR=5`, `VERSION_PATCH=2`, `VERSION_CODE=37`, tag `v2.5.2`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`), Gate B Mode A (`schwab-safety-auditor PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`), Gate C (`bumpVersion -Pbump=patch`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.5.2-debug.apk` & `SchwabQuant-V2.5.2-release-unsigned.apk`), Gate D (`smoke-test.ps1` `PASS` on `100.119.136.51:35597`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=37`, PID `12689`, crash buffer clean).
- **Shipped V2.5.2 Chandelier Exit Option 1:** Pure-JVM Hardened Chandelier Exit Engine (`core/quant/chandelier/`) + 11-case JUnit 5 verification matrix + read-only Signals telemetry card and opt-in `CHANDELIER STOP` chart price line.
- **Shipped V2.5.2 Sentinel Take-Profit Guard Decoupling:** Decoupled `Execution Guards` with `0s` / `1` tick defaults, hidden `Sweep Hard Floor`, computed `SEAMLESS LIMIT DAY` preview, and `collarPct < maxSpreadPct` hint.
- **Shipped V2.5.2 Sentinel Execution Hardening:** Closed `CRITICAL-1` (end-to-end `sentinelRuleId` reconciliation + fail-closed working-order check on re-price), `HIGH-1` (`NonCancellable` post-submit & Step-6 persistence + in-flight shutdown drain guard + fail-closed `replacePriorOrderId == null` check), `HIGH-2` (mode-partitioned `MidPriceWalkUpController` + pre-flip LIVE cancel in `SettingsViewModel`), `MEDIUM-1` (mode-scoped `disarmAllRules`, `armedCount`, guarded `deleteRule`), `MEDIUM-2` (directional Walk-Up ceiling/floor validation + Sell/Credit floor label), and co-located `LOW-1`–`LOW-5`.
- **Shipped V2.5–V2.5.1 Chart & Studies:** 38 customizable ToS Standard Studies, Study Sets, 0–3 synced LWC v4.2.3 subgraphs, Chart Header News, NVDA 1m OOM fix, aligned right axes, exact TTM Squeeze, and zero-refetch fullscreen Landscape mode.
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Next Actions:** Milestone 3 (`V2.6` thinkScript custom study engine) and/or Sentinel Option 2 automated Chandelier trailing stop (`Room v6 -> v7`).
