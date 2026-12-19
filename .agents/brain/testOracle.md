# Test Oracle — SchwabQuantAndroid

- **Current Verified Baseline:** See `.agents/brain/activeContext.md` for the single source of truth on current version, build number, and Gate A–D test/audit counts.

## Ordered Verification Gates (Audit-Before-APK)
Execute in strict order via `.\scripts\gradlew-fast.ps1` (mirrors to `C:\BuildCache` off Google Drive):

1. **Gate A — Compile, Unit Tests & Lint (Required Before Audit):**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain
   ```
   - Must exit `0` with 100% JUnit 5 pass rate (`MockK` + `Turbine` + `MockWebServer`), zero unresolved KSP/Kotlin warnings, and exported Room schema parity.
2. **Gate B — Read-Only Safety Audit (Before Version Bump / APK Packaging):**
   - Run `/schwab-safety-auditor` in a fresh thread on the green, unbumped working tree.
   - Remediate any `CRITICAL` / `HIGH` (and targeted `MEDIUM`) findings in place and re-run Gate A until Gate B returns `PASS`. Use a diff-scoped re-audit for small non-firewall patches.
3. **Gate C — Single Version Bump, APK Assembly & Automated R8 Check:**
   - Only after Gate B `PASS` and explicit `"yes"` confirmation in chat:
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 bumpVersion -Pbump=minor --console=plain
   powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 printVersion :app:assembleDebug :app:assembleRelease --console=plain
   ```
   - `scripts\gradlew-fast.ps1` automatically checks release R8 outputs and exits non-zero if `missing_rules.txt` is generated.
4. **Gate D — Wireless ADB Cold-Start Smoke Test:**
   ```powershell
   powershell -ExecutionPolicy Bypass -File .\scripts\smoke-test.ps1
   ```
   - Verifies in-place `adb install -r` (preserving Room DB & Tink vault), exact `versionName`/`versionCode`, PID liveness, and clean `logcat -b crash`.

## Load-Bearing Redlines (`GEMINI.md` & Repo Contracts)
- **Shadow Mode & Auth Gates:** Shadow Mode (paper trading) MUST remain the default; never bypass Soft-Gate Risk Warning Dialogs or `BiometricPrompt` confirmations.
- **Credential Vault:** Store all Schwab tokens/keys exclusively in Android Keystore (`Tink`); `android:allowBackup="false"`.
- **Room Schemas:** Schemas `1.json`–`7.json` are frozen; any future `v8+` change must be strictly additive with an explicit migration test.
- **Versioning (`version.properties`):** Run `bumpVersion` ONCE in a separate invocation only after Gate B `PASS`—never inside compile-fix loops.
- **Single Build Runner & Sequential Critical Path:** Only the primary orchestrator runs `gradlew-fast.ps1`, `gradlew.bat`, `bumpVersion`, or `adb`; never parallelize edits to `version.properties`, `SchwabQuantDatabase.kt`, `DatabaseModule.kt`, `OrderRepositoryImpl.kt`, `MainScaffold.kt`, or `proguard-rules.pro`.
- **Service & WorkManager:** Keep `SentinelForegroundService` (`specialUse`) and Hilt `WorkManager` custom initializer removal intact.
