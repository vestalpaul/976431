# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.4.1` to `origin`)
- **Version (`version.properties`):** `V2.4.1` (`VERSION_MAJOR=2`, `VERSION_MINOR=4`, `VERSION_PATCH=1`, `VERSION_CODE=34`, tag `v2.4.1`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`); Gate B (`schwab-safety-auditor PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`); Gate C (`bumpVersion -Pbump=patch`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.4.1-debug.apk` & `SchwabQuant-V2.4.1-release-unsigned.apk`); Gate D (`smoke-test.ps1` `PASS` on `100.119.136.51:41243`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=34`, PID `821`, crash buffer clean).
- **Shipped V2.4.1 Chart & Signals Hardening:** SPY swing-bottom persistence, full Schwab history, Form-T bad-wick sanitizer (`IntradayCandleSanitizer`), intraday-only VWAP chip UX, `"Dec '26"` month tick formatting, and full live top indicator legend (`ChartLegendFormatter`, `ChartLegendModels`).
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Next Actions:** Milestone 2 (`V2.5`: ToS Standard Studies + Chart Header News), plus backlog items `LOW-1` and `LOW-5`.
