# Test Oracle — SchwabQuantAndroid

## Verification Gates
- **Compile Kotlin:** `.\gradlew.bat :app:compileDebugKotlin --console=plain` (or via `.\scripts\gradlew-fast.ps1`)
- **Unit Tests (JUnit 5 + MockK + Turbine + MockWebServer; 49 test classes):**
  ```powershell
  .\gradlew.bat :app:testDebugUnitTest --console=plain
  ```
- **Debug APK Assembly:** `.\gradlew.bat :app:assembleDebug --console=plain`
- **Android Lint:** `.\gradlew.bat :app:lintDebug --console=plain` (blocked on pre-existing V2.1.1 WIP `:app:compileDebugKotlin` errors in `PortfolioRepositoryImpl.kt` / `DashboardViewModel.kt`; exit `1`).
- **Device Smoke Test:** `.\scripts\smoke-test.ps1` (verifies installed `versionName`/`versionCode`, PID liveness, and clean `logcat -b crash`).

## Load-Bearing Redlines (`GEMINI.md` & Repo Contracts)
- **Shadow Mode & Auth Gates:** Shadow Mode (paper trading) MUST remain the default; never bypass Soft-Gate Risk Warning Dialogs or `BiometricPrompt` confirmations.
- **Credential Vault:** Store all Schwab tokens/keys exclusively in Android Keystore (`Tink`); `android:allowBackup="false"`.
- **Room Schemas:** Schemas `1.json`–`5.json` are frozen; DB v6 changes require valid migrations verified by `Migration5To6Test`.
- **Versioning (`version.properties`):** Run `.\gradlew.bat bumpVersion` ONCE in a separate invocation before final APK assembly only—never inside compile-fix loops.
- **Single Build Runner & Sequential Critical Path:** Only the primary orchestrator runs `gradlew.bat`, `bumpVersion`, or `adb`; never parallelize edits to `version.properties`, `SchwabQuantDatabase.kt`, `DatabaseModule.kt`, `OrderRepositoryImpl.kt`, `MainScaffold.kt`, or `proguard-rules.pro`.
- **Service & WorkManager:** Keep `SentinelForegroundService` (`specialUse`) and Hilt `WorkManager` custom initializer removal intact.
