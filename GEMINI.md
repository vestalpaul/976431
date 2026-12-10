# Schwab Quant Android — Workspace Engineering Standards

Never guess Streamer field indices or Schwab enum strings; verify against `@SCHWAB_API_REFERENCE.md` per `.agents/rules/brain.md`.

## Hard Constraints
* Stack: Kotlin 2.x, Jetpack Compose (Material 3), Hilt, Room, OkHttp/Retrofit, Kotlinx Serialization (`ignoreUnknownKeys = true`, `isLenient = true`).
* Safety & Security: Enforced via `.agents/rules/brain.md` (`constraints.md`) — Shadow Mode default, `BiometricPrompt`/Soft-Gate dialogs, Keystore/Tink-only vault, and OAuth coordination.
* Fast Local Build Wrapper: Prefer `.\scripts\gradlew-fast.ps1` over raw `.\gradlew.bat` for all Gradle invocations so KSP, DEX, and R8 execute in `C:\BuildCache` off Google Drive.
* Audit-Before-APK Release Pipeline: Follow the strict sequence in `.agents/brain/testOracle.md`:
  1. **Gate A:** Run `:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug` via `.\scripts\gradlew-fast.ps1` and resolve all compiler, test, and lint errors.
  2. **Gate B:** Run the read-only `schwab-safety-auditor` Gate B audit on the unbumped working tree and remediate any findings **before** bumping versions or assembling APKs.
  3. **Gate C:** Only after Gate B `PASS` and explicit `"yes"` confirmation in chat (per `.agents/rules/brain.md`), run `.\scripts\gradlew-fast.ps1 bumpVersion` once (default `minor`; `-Pbump=patch` for hotfixes) in a separate invocation.
  4. **Gate D:** Assemble `:app:assembleDebug :app:assembleRelease` via `.\scripts\gradlew-fast.ps1` (which automatically fails if R8 emits `missing_rules.txt`), then verify on-device via `.\scripts\smoke-test.ps1`. Never bump `version.properties` during intermediate compile-fix loops.

## Subagent Orchestration Guardrails
- **Allowed Subagents:** Permit read-only research/audit subagents (`schwab-safety-auditor`) and up to 2 parallel coding subagents strictly on disjoint, non-overlapping file sets.
- **Single Build Runner:** Coding subagents MUST NOT run `.\scripts\gradlew-fast.ps1`, `.\gradlew.bat`, `bumpVersion`, or `adb.exe`. The primary orchestrator owns all compilation, JUnit 5 runs, `bumpVersion`, and APK assembly sequentially after subagent edits complete.
- **No Worktree Duplication on Android:** Prefer `inherit` workspace mode with strict file partitioning over `branch` Git worktrees for Android builds to avoid duplicating Gradle/KSP caches.
- **Sequential Critical-Path Edits:** Never parallelize edits to `version.properties`, `SchwabQuantDatabase.kt`, `DatabaseModule.kt`, `OrderRepositoryImpl.kt`, `MainScaffold.kt`, or `proguard-rules.pro`.
