# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (tracking `origin/main` — synced at `ba48d6b` before local V2.2.x working changes)
- **HEAD:** `ba48d6b` (`ba48d6bc0e42559865a5646fd75e95410437762f`)
- **Version (`version.properties`):** `V2.2.2` (`VERSION_CODE=31`, bumped via `bumpVersion -Pbump=patch`)
- **Current Build Status:** `V2.2.2` (`VERSION_CODE=31`, Room `v6`) packaged cleanly after Gate A (`@verifier [accepted]`: 50 suites / 311 JUnit 5 tests PASS, `:app:lintDebug` 0 errors), Gate B (`schwab-safety-auditor` Mode A + Mode B `PASS`), and Gate C (`:app:assembleDebug :app:assembleRelease` PASS, `R8 Gate PASSED: No missing_rules.txt generated.`, synced APKs in `releases/`).
- **Verified V2.2.x Scope (Gate B `PASS`):**
  - Default `PmccExitAssumption.STC_UNWIND` BSM unwind engine (`M-1`/`M-2`/`L-1`/`L-2` closed; `ValidatePmccStructureUseCase`, `EvaluateOptimalShortCallsUseCase`, `PmccRollAttributionEngine`, `PmccShortCallHandoffFormatter`, `OptimalShortCallSheet`).
  - `MarketDetailViewModel` / `ScannerViewModel` demo-vs-LIVE provenance isolation (`HIGH-1`/`MEDIUM-1` closed; fail-closed live staging, `DEMO DATA` header badge, generation-guarded `switchTicker`).
  - `OrderTicketViewModel` / `SentinelRuntimeCoordinator` concurrency hardening and Dashboard `HIGH-1`/`HIGH-2`/`MEDIUM-1` closures.
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Next Actions:** Gate D Wireless ADB `.\scripts\smoke-test.ps1`, Git commit & tag `v2.2.2`, then Phase 1 `V2.3` Stock Analyzer (or Gate 2 5-session Shadow soak).
