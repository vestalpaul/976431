# Schwab Quant Android — Workspace Engineering Standards

Never guess Streamer field indices or Schwab enum strings; verify against `@SCHWAB_API_REFERENCE.md` per `.agents/rules/brain.md`.

## Hard Constraints
* Stack: Kotlin 2.x, Jetpack Compose (Material 3), Hilt, Room, OkHttp/Retrofit, Kotlinx Serialization (`ignoreUnknownKeys = true`, `isLenient = true`).
* Safety & Security: Enforced via `.agents/rules/brain.md` (`constraints.md`) — Shadow Mode default, `BiometricPrompt`/Soft-Gate dialogs, Keystore/Tink-only vault, and OAuth coordination.
* Verification: Run `.\gradlew.bat :app:compileDebugKotlin --console=plain` (or `.\scripts\gradlew-fast.ps1`) and unit tests per `.agents/brain/testOracle.md`, resolving all compiler errors before reporting completion.
* Versioning & Release Rule: Source of truth is `version.properties`. Before assembling the final APK of any new feature, bugfix, or hardening iteration—and only after explicit `"yes"` confirmation in chat (per `.agents/rules/brain.md`)—run `.\gradlew.bat bumpVersion` once (default `minor`; `-Pbump=patch` for hotfixes) in a separate Gradle invocation before `:app:assembleDebug` / `:app:assembleRelease`. Never bump during intermediate compile-fix loops.

## Subagent Orchestration Guardrails
- **Allowed Subagents:** Permit read-only research/audit subagents (`schwab-safety-auditor`) and up to 2 parallel coding subagents strictly on disjoint, non-overlapping file sets.
- **Single Build Runner:** Coding subagents MUST NOT run `.\gradlew.bat`, `bumpVersion`, or `adb.exe`. The primary orchestrator owns all compilation, JUnit 5 runs, `bumpVersion`, and APK assembly sequentially after subagent edits complete.
- **No Worktree Duplication on Android:** Prefer `inherit` workspace mode with strict file partitioning over `branch` Git worktrees for Android builds to avoid duplicating Gradle/KSP caches.
- **Sequential Critical-Path Edits:** Never parallelize edits to `version.properties`, `SchwabQuantDatabase.kt`, `DatabaseModule.kt`, `OrderRepositoryImpl.kt`, `MainScaffold.kt`, or `proguard-rules.pro`.