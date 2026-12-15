# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (annotated tag `v2.11.0` / `Build 43` committed locally)
- **Version (`version.properties`):** `V2.11` (`VERSION_MAJOR=2`, `VERSION_MINOR=11`, `VERSION_PATCH=0`, `VERSION_CODE=43`, `versionName=2.11`)
- **Gate Verification (`V2.11` / `Build 43`):**
  - **Gate A & Gate B:** `PASS` (Phase 1 & Phase 2 verified prior to Gate C; 5 non-blocking `LOW` backlog items from Phase 2 Gate B deferred)
  - **Gate C:** `PASS` (`:app:assembleDebug` + `:app:assembleRelease` succeeded in `4m 34s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `SchwabQuant-V2.11-debug.apk` `78 MB` / `81,789,675` bytes, `SchwabQuant-V2.11-release-unsigned.apk` `8.62 MB` / `9,041,419` bytes; frozen Room schemas `1.json`–`7.json` untouched)
  - **Gate D:** `PASS` (Wireless ADB `100.119.136.51:37717`; updated in-place via `adb install -r` from `V2.10` `code 42` -> `V2.11` `code 43`, PID `27102` alive after 5s settle, `logcat -b crash` clean with 0 fatal crashes, and recent `logcat` clean with 0 `ANR` or WebView `CONSOLE`/`Uncaught` errors)
- **Phase 1 & Phase 2 Scope (`V2.11`):** Chart pipeline & study workspace refactor (`ChartRenderPipeline`, `StudyWorkspaceManager`, `QuickToggleStudies`, `chart_host.html`), PMCC Short-Call Finder & `OptimalShortCallSheet` consolidation (`PortfolioAnalyticsEngine`, `PmccShortCallFinder`), and mode-isolated `MarketDataRepository` / `PortfolioRepositoryImpl` updates.
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Ready for Phase 3 planning/execution or optional hardening of the 5 deferred non-blocking `LOW` Phase 2 Gate B items (and `git push` when ready).
