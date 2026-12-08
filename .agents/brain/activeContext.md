# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.6.0` to `origin`)
- **Version (`version.properties`):** `V2.6` / tag `v2.6.0` (`VERSION_MAJOR=2`, `VERSION_MINOR=6`, `VERSION_PATCH=0`, `VERSION_CODE=38`, `versionName=2.6`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`), Gate B Mode B (`schwab-safety-auditor PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`; `HIGH-1`, `MEDIUM-1`, `LOW-1`–`LOW-3` closed), Gate C (`:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.6-debug.apk` & `SchwabQuant-V2.6-release-unsigned.apk`), Gate D (`smoke-test.ps1 PASS` on `adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp`, `adb install -r` live Room `v6 -> v7` upgrade over `V2.5.2` preserving DB & Tink vault, `versionCode=38`, `PID 19641`, crash buffer clean).
- **Shipped V2.6.0 Room v6 -> v7 & R8 Keep Rules:** `MIGRATION_6_7` (exported `7.json`, `1.json`–`6.json` preserved) adding 21 `DEFAULT`-backed Chandelier persistence columns to `sentinel_rules` + ProGuard keep rule for `core.quant.chandelier.**`.
- **Shipped V2.6.0 Automated Chandelier Exit Trailing Stops:** Opt-in `SentinelChandelierCoordinator` + `ChandelierSyncPolicy` (`0.10 * ATR` hysteresis), settled NY-pinned `IntradayCandleSanitizer` bar polling, exact `t0` entry-bar partition without look-ahead, crash-safe `lastProcessed` dedup, zombie-proof `NonCancellable` rollback & re-arm phase restoration, and `OVERNIGHT_EXTO` alert-only blocking.
- **Shipped V2.6.0 Dip Buy Guard Decoupling:** `Execution Guards` (`0s` / `2` ticks collapsed, `Max Spread` visible, `Sweep Hard Floor` hidden / `0.0`), exact `BigDecimal` `computeCollarLimitPrice` parity across `SentinelRuleFormHelper`, `SentinelExecutionStateMachine`, and `OvernightAlertBuilder`, and symmetric Shadow/Live prefill firewall.
- **Prior V2.5–V2.5.2 Releases:** Pure-JVM Chandelier engine + chart overlay, Take-Profit guard decoupling, Sentinel execution hardening (`CRITICAL-1`/`HIGH-1`/`HIGH-2`/`MEDIUM-1`/`MEDIUM-2`), 38 ToS studies, synced subgraphs, TTM Squeeze, and fullscreen landscape mode.
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; `1.json`–`6.json` untouched).
- **Next Actions:** Milestone 3 (`V2.7.0` sandboxed thinkScript Custom Study Engine & SAF `.ts` import/export) rebased onto `v2.6.0` (Room `v7`).
