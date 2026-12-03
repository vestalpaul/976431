# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.4` to `origin`)
- **Version (`version.properties`):** `V2.4` (`VERSION_MAJOR=2`, `VERSION_MINOR=4`, `VERSION_PATCH=0`, `VERSION_CODE=33`, tag `v2.4`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`, `58/58` suites / `363/363` tests, `:app:lintDebug` `0` errors); Gate B Mode B (`PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`); Gate C (`bumpVersion -Pbump=minor`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.4-debug.apk` & `SchwabQuant-V2.4-release-unsigned.apk`); Gate D (`smoke-test.ps1` `PASS` on `adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=33`, PID `15998`, crash buffer clean).
- **Shipped V2.4 Chart Analyzer Overlays & Configurable Chart Timezone:** Chart S/R + ladder overlay bridge (`AnalyzerChartOverlayBuilder`, `AnalyzerChartOverlayModels`, `ChartBridgeModels`, `chart_host.html`, `LightweightChartWebView`, `ChartTabContent`, `MarketDetailViewModel`, `MarketDetailScreen`, `proguard-rules.pro`) and configurable chart timezone (`ChartTimezoneCatalog`, `AppPreferencesDataStore`, `ChartTimezonePickerSheet`, `SettingsViewModel`, `SettingsScreen`).
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Next Actions:** Backlog items `LOW-1` and `LOW-5`, and future Stock Analyzer / Trading enhancements.
