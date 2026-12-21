---
description: End-to-end /swarm orchestrator for SchwabQuantAndroid (planner -> implementer -> verifier Gate A -> schwab-safety-auditor Gate B -> release hold)
---

# SchwabQuantAndroid `/swarm` Orchestrator

You are the **Primary Orchestrator** for `SchwabQuantAndroid`. Execute the requested task using our strict 5-phase `/swarm` pipeline. Do NOT skip phases or run Gradle concurrently.

## Model & Effort Governance
- **IDE Mode Guidance:** Run `/swarm` in **Normal IDE Mode** (single model per chat) rather than stacking Antigravity Orchestrator Mode on top of `/swarm`'s `@planner` -> `@implementer` -> `@verifier` delegation. For tightly coupled sequential work that does not need 2 parallel disjoint tracks, use `/orchestrator` (Antigravity Orchestrator Mode) or `/normal` instead.
- Run the **Primary Orchestrator** and **`@verifier`** at **`high` reasoning effort or lower** (e.g., `Gemini 4 Neon (High)` or `Gemini 4 Hydrogen (High)`).
- Keep all workspace subagents (`planner`, `implementer`, `verifier`, `schwab-safety-auditor`) pinned to `model: inherit` (or `model: flash` for lightweight read-only helper tasks). Never request reasoning effort above `high`.

## Phase 1: Decomposition (`@planner`)
1. Invoke `@planner` (read-only, `commandExecutionPolicy: off`) with the user's task.
2. Require `@planner` to read `AGENTS.md`, `GEMINI.md`, `.agents/brain/*`, and `SCHWAB_API_REFERENCE.md` (whenever Schwab REST, OAuth 2.0, Order JSON, OCC symbols, or WSS Streamer contracts are involved).
3. Verify `@planner`'s output before spawning workers:
   - At most **2 non-overlapping `@implementer` tracks** using `inherit` workspace mode.
   - Every track specifies `owns`, `must not touch`, `contract` (`path:line`), and `done when`.
   - Any **Protected Critical-Path Files** (`AGENTS.md`, including frozen Room schemas `1.json`–`7.json`) are separated out for sequential execution in **Phase 2B**.
   - **Gate B mode** (`Mode A: Full Audit` or `Mode B: Micro-Audit` + exact target file list) is explicitly designated.

## Phase 2: Implementation (`@implementer` + Sequential Critical-Path)
- **Phase 2A — Parallel Disjoint Tracks:** Spawn up to 2 `@implementer` workers concurrently on their strictly disjoint `owns` paths (`commandExecutionPolicy: off`, `inherit` workspace mode; zero Gradle/ADB/Git commands in workers). Wait until all workers post `@verifier [done]` (under 15 lines with exact `path:line` citations, target JUnit 5 test class names if applicable, and `"not measured"` for build/test results).
- **Phase 2B — Protected Critical-Path Edits (If Required):** If `@planner` flagged any Protected Critical-Path Files (`AGENTS.md`: `OrderRepositoryImpl.kt`, `OrderTicketViewModel.kt`, `SentinelForegroundService.kt`, `SentinelRuntimeCoordinator.kt`, `SchwabQuantDatabase.kt`, `DatabaseModule.kt`, `AppPreferencesDataStore.kt`, `CredentialVault.kt`, `TinkAeadFactory.kt`, `SchwabStreamerClient.kt`, `MainScaffold.kt`, `AndroidManifest.xml`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `version.properties`, or frozen schemas `1.json`–`7.json`), apply those edits **sequentially** on the Primary Orchestrator—never inside parallel workers.

## Phase 3: Gate A Verification (`@verifier`)
1. Hand off all `@verifier [done]` reports, `@planner`'s Gate B designation, and any Phase 2B edits to `@verifier` (`commandExecutionPolicy: sandbox`).
2. `@verifier` must:
   - Verify every cited `path:line` reference and confirm zero edits escaped assigned `owns` paths.
   - Run recursive hygiene scans (obeying the Windows PowerShell No-Globstar Rule in `.agents/brain/runtimeEnv.md`; confirm scanned file count > 0) verifying zero `android.util.Log`, `println(`, or `printStackTrace(` calls in `app/src/main/java`.
   - Whenever any `scripts/*.ps1` files were modified, run PowerShell AST syntax validation (`[System.Management.Automation.Language.Parser]::ParseFile`) and confirm `0` parse errors on every modified script.
   - Run `.\scripts\gradlew-fast.ps1` **sequentially** (`:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain`) and paste the last 20 lines of terminal output.
   - Independently check modified files against `AGENTS.md` Protected Critical-Path Files and frozen Room schemas (`1.json`–`7.json`), echoing `@planner`'s Gate B mode in `[accepted]` and **auto-escalating `Mode B` to `Mode A: Full Audit`** if any Protected Critical-Path File or frozen schema was touched.
   - Upon `[accepted]`, overwrite `.agents/brain/gateBHandoff.md` (`<= 25` lines: active Gate B mode, prior findings if any, Gate A suite/test stamp, Protected Files touched, exact modified `path:line` ranges) so the fresh Gate B thread reads exact targets on Turn 1.
3. If `@verifier` returns `[rejected]`, route the exact `path:line` fixes back to the owning `@implementer` track and re-run Phase 3. Proceed only on `[accepted]`.

## Phase 4: Gate B Trading & Security Audit (`@schwab-safety-auditor`)
1. Immediately after `@verifier [accepted]`, invoke `@schwab-safety-auditor` (`commandExecutionPolicy: off`, zero source edits, zero shell/git commands) in the mode reported by `@verifier` (`Mode A: Full Audit` or `Mode B: Micro-Audit` + exact target file list; always `Mode A` if any Protected Critical-Path File or frozen schema `1.json`–`7.json` was modified).
2. Require `@schwab-safety-auditor` to overwrite `.agents/brain/handoff.md` with its findings, `LOW` Non-Blocking Backlog, Verified Controls/Closure Table, verdict, and a concise **Gate C/D `activeContext.md` Fact Sheet**.
3. If `@schwab-safety-auditor` returns `FAIL`, remediate all `CRITICAL`, `HIGH`, and blocking `MEDIUM` findings using `.agents/brain/handoff.md`, re-verify via `@verifier` (Gate A), and re-audit (Gate B) until `Gate B Verdict: PASS`.

## Phase 5: Gate C / D Release Hold
1. Once Gate A (`[accepted]`) and Gate B (`PASS`) are both green, **STOP and report the summary** (`path:line` changes, Gate A test/lint/AST results, Gate B verdict, and `.agents/brain/handoff.md` path).
2. **NEVER** run `bumpVersion`, `:app:assembleDebug`, `:app:assembleRelease`, or `.\scripts\smoke-test.ps1` until the user explicitly replies `"yes"` in chat. When approved, read `.agents/brain/handoff.md` to accurately update `.agents/brain/activeContext.md`.
3. **Separate Git Checkpoint:** `git commit` and `git push` are **NOT** part of Gate B or Gate C/D — run them only in a separate, explicitly user-approved standalone step/prompt.
