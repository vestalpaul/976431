# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.5.1` to `origin`)
- **Version (`version.properties`):** `V2.5.1` (`VERSION_MAJOR=2`, `VERSION_MINOR=5`, `VERSION_PATCH=1`, `VERSION_CODE=36`, tag `v2.5.1`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`: 66 suites / 410 tests, 0 lint errors); Gate B Mode B (`schwab-safety-auditor PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM | 0 new LOW`); Gate C (`bumpVersion -Pbump=patch`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.5.1-debug.apk` & `SchwabQuant-V2.5.1-release-unsigned.apk`); Gate D (`smoke-test.ps1` `PASS` on `adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=36`, PID `25910`, crash buffer clean).
- **Shipped V2.5.1 Chart OOM, Alignment, TTM Squeeze & Fullscreen Landscape:** NVDA 1m 122 MB OOM fix (raw JS object literals + off-main-thread bridge serialization + intraday render windows), pixel-aligned lower subgraphs (1:1 whitespace padding + unified 68px right axis), exact ToS TTM Squeeze math/legend, and Maximize + zero-refetch Landscape mode with persistent `LIVE`/`SHADOW` & provenance pills.
- **Shipped V2.5 ToS Standard Studies & Chart Header News:** 38 customizable ToS Standard Studies, Study Sets persistence, multi-pane lower subgraphs (0–3 synced panes on LWC v4.2.3), and isolated Chart Header News sheet (SEC EDGAR + XXE-safe RSS + optional Tink-vaulted Finnhub).
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Next Actions:** Milestone 3 (`V2.6` thinkScript custom study engine).
