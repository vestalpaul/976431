# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (annotated tag `v2.10.0` / `Build 42` committed and pushed to `origin`)
- **Version (`version.properties`):** `V2.10` (`VERSION_MAJOR=2`, `VERSION_MINOR=10`, `VERSION_PATCH=0`, `VERSION_CODE=42`, `versionName=2.10`)
- **Gate Verification (`V2.10` / `Build 42`):**
  - **Gate A:** `PASS` (verified via `@verifier` in execution thread; `:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug`)
  - **Gate B:** `PASS` (`@schwab-safety-auditor` Mode B Fast Targeted Re-Audit: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM`; closed Finding #1 EST `19:00 ET == 00:00 UTC` lookahead/resampler/date bug, Finding #2 `ThinkScriptDependencyAnalyzer` DAG DoS + cooperative cancellation, Finding #3 reference study `estimateOpsPerBar` op-budget modeling, and `LOW #1` overflow-safe `Long` `chargeScaledOps`; 3 non-blocking `LOW` test/edge hardening notes deferred)
  - **Gate C:** `PASS` (`:app:assembleDebug` + `:app:assembleRelease` succeeded in `4m 50s`; `R8 Gate PASSED: No missing_rules.txt generated.`; `SchwabQuant-V2.10-debug.apk` `78.71 MB`, `SchwabQuant-V2.10-release-unsigned.apk` `8.54 MB`)
  - **Gate D:** `PASS` (Wireless ADB `adb-RFCWA003LNA-Xklmqh._adb-tls-connect._tcp`; updated in-place via `adb install -r` from `V2.9` `code 41` -> `V2.10` `code 42`, PID `11098` alive after 5s settle, 0 fatal crashes / 0 high-severity logcat errors)
- **Released `V2.10` Desktop thinkorswim Parity Engine + Gate B Hardening:** Pure-JVM `core/quant/thinkscript/` engine with series-granularity `zoneForSeries` timezone lock (`America/New_York` for intraday `< DAY_MS`, `ZoneOffset.UTC` strictly for UTC-midnight `>= DAY_MS`), bounded/memoized/cancellable `ThinkScriptDependencyAnalyzer` (`MAX_DEPENDENCY_SCAN_NODES = 10_000`, wired to `{ !prepCtx.isActive }`), per-study `estimateOpsPerBar` + saturating `Long` `chargeScaledOps` op-budget enforcement, and read-only `AddOrder` chart marker Hard Execution Firewall preserved.
- **Room Schema Lock:** Frozen at `version = 7` (`1.json`–`7.json` exported; 0 schema changes).
- **Next Actions:** Ready for next feature track or optional hardening of the 3 deferred non-blocking `LOW` Gate B notes.
