# AGENTS.md — SchwabQuantAndroid `/swarm` Contract

## Project

`SchwabQuantAndroid` is a native Android quantitative options and portfolio trading application built with Kotlin 2.x, Jetpack Compose (Material 3), Hilt, Room `v7`, Tink Keystore encryption, OkHttp/Retrofit, and Kotlinx Serialization (`ignoreUnknownKeys = true`, `isLenient = true`), communicating directly with Charles Schwab Trader and Market Data REST/WebSocket APIs (`https://api.schwabapi.com/`, `wss://streamer-api.schwab.com/ws`). Authoritative engineering, safety, environment, and Schwab contract policies live in `GEMINI.md`, `.agents/rules/brain.md`, `.agents/brain/` (`activeContext.md`, `constraints.md`, `runtimeEnv.md`, `testOracle.md`), and `SCHWAB_API_REFERENCE.md`.

## Commands (run sequentially — NEVER concurrently across parallel workers)

`.\scripts\gradlew-fast.ps1` uses `robocopy /MIR` to mirror the workspace into `C:\BuildCache`; concurrent Gradle runs corrupt the mirror and KSP/R8 caches. Only `@verifier` (sequentially, post-worker completion) or the primary orchestrator may invoke Gradle.

- **Gate A — Compile + JUnit 5 + Lint (`@verifier` or Orchestrator may run without asking):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain
  ```
- **Targeted Single-Suite Test (`@verifier` or Orchestrator):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:testDebugUnitTest --tests "<FullyQualifiedTestClass>" --console=plain
  ```
- **Version Check (Read-Only):**
  ```powershell
  powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 printVersion --console=plain
  ```
- **Gate C & D (Orchestrator ONLY — strictly after Gate B `schwab-safety-auditor` `PASS` and explicit `"yes"` in chat):**
  `.\scripts\gradlew-fast.ps1 bumpVersion` -> `.\scripts\gradlew-fast.ps1 printVersion :app:assembleDebug :app:assembleRelease` (auto-fails if R8 emits `missing_rules.txt`) -> `.\scripts\smoke-test.ps1`.

## Ownership

Use `inherit` workspace mode with strict disjoint file partitioning across 2–4 parallel `/swarm` tracks (prefer 2 coding tracks on Android).

- **Pure-JVM Quant & Domain Engine:**
  - `app/src/main/java/com/schwabquant/app/core/quant/**`
  - `app/src/main/java/com/schwabquant/app/core/handoff/**`
  - `app/src/main/java/com/schwabquant/app/domain/model/**`
  - `app/src/main/java/com/schwabquant/app/domain/usecase/**`
  - Matching tests: `app/src/test/java/com/schwabquant/app/core/quant/**`, `app/src/test/java/com/schwabquant/app/core/handoff/**`, `app/src/test/java/com/schwabquant/app/domain/usecase/**`
- **Presentation — Feature-Partitioned Tracks (1 track per feature package):**
  - `app/src/main/java/com/schwabquant/app/presentation/dashboard/**` (+ `app/src/test/java/com/schwabquant/app/presentation/dashboard/**`)
  - `app/src/main/java/com/schwabquant/app/presentation/components/**` (+ `app/src/test/java/com/schwabquant/app/presentation/components/**`)
  - `app/src/main/java/com/schwabquant/app/presentation/market/**` (+ `app/src/test/java/com/schwabquant/app/presentation/market/**`)
  - `app/src/main/java/com/schwabquant/app/presentation/scanner/**` (+ `app/src/test/java/com/schwabquant/app/presentation/scanner/**`)
  - `app/src/main/java/com/schwabquant/app/presentation/regime/**`
  - `app/src/main/java/com/schwabquant/app/presentation/settings/**`
- **Data & Remote (Non-Critical):**
  - `app/src/main/java/com/schwabquant/app/data/remote/dto/**` (+ `app/src/test/java/com/schwabquant/app/data/remote/dto/**`)
  - `app/src/main/java/com/schwabquant/app/data/repository/DemoChartCandleProvider.kt`
  - `app/src/main/java/com/schwabquant/app/data/repository/DemoOptionChainProvider.kt`
  - `app/src/main/java/com/schwabquant/app/data/repository/MarketDataRepositoryImpl.kt`
  - `app/src/main/java/com/schwabquant/app/data/repository/ThinkScriptExecutionCoordinator.kt`
  - `app/src/main/java/com/schwabquant/app/data/repository/PortfolioRepositoryImpl.kt`
- **Protected Critical-Path Files (Sequential Orchestrator ONLY — NO parallel `/swarm` worker may edit without explicit `@verifier` + `schwab-safety-auditor` sign-off):**
  - `version.properties`, `app/build.gradle.kts`, `app/proguard-rules.pro`
  - `app/schemas/com.schwabquant.app.data.local.db.SchwabQuantDatabase/1.json` through `7.json` (frozen)
  - `app/src/main/java/com/schwabquant/app/data/local/db/SchwabQuantDatabase.kt`
  - `app/src/main/java/com/schwabquant/app/di/DatabaseModule.kt`
  - `app/src/main/java/com/schwabquant/app/data/repository/OrderRepositoryImpl.kt`
  - `app/src/main/java/com/schwabquant/app/presentation/sentinel/OrderTicketViewModel.kt`
  - `app/src/main/java/com/schwabquant/app/data/local/prefs/AppPreferencesDataStore.kt`
  - `app/src/main/java/com/schwabquant/app/service/SentinelForegroundService.kt`
  - `app/src/main/java/com/schwabquant/app/service/SentinelRuntimeCoordinator.kt`
  - `app/src/main/java/com/schwabquant/app/data/remote/streamer/SchwabStreamerClient.kt`
  - `app/src/main/java/com/schwabquant/app/core/security/CredentialVault.kt`
  - `app/src/main/java/com/schwabquant/app/core/security/TinkAeadFactory.kt`
  - `app/src/main/java/com/schwabquant/app/presentation/navigation/MainScaffold.kt`
  - `app/src/main/AndroidManifest.xml`

## Done means

- Worker edits stay 100% inside assigned `owns` paths and introduce zero `android.util.Log`, `println`, or `printStackTrace` calls in `app/src/main/java`.
- Every factual claim in a worker report cites a repo-relative path and exact 1-based line number (`path:line`).
- Worker posts `@verifier [done]` in under 15 lines listing modified files (`path:line`), exact target JUnit 5 test class names for `@verifier` to execute, and `"not measured"` for build/test results.
- `@verifier` verifies every cited `path:line` reference, runs Gate A via `.\scripts\gradlew-fast.ps1` sequentially, pastes the last 20 lines of terminal output, and posts `[accepted]`.
- For trading, security, or stateful changes, `schwab-safety-auditor` clears **Gate B** (`PASS`) before **Gate C** (`bumpVersion` + APK assembly).

## Never

- Never run `scripts\gradlew-fast.ps1`, `gradlew.bat`, `bumpVersion`, or `adb.exe` inside parallel `implementer` workers.
- Never push, commit, deploy, or touch `keystore.properties`, `*.jks`, `*.keystore`, `.env*`, or Schwab credentials.
- Never weaken Shadow-Mode defaults, `BiometricPrompt`/Soft-Gate order checks, or Tink Keystore protections.
- Never modify files outside assigned `owns` paths or alter frozen Room schemas (`1.json`–`7.json`).
- Never invent metrics, line numbers, Schwab API fields, or test counts — if not directly measured via a command or file read, write `"not measured"`.
