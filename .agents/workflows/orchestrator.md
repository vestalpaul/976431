---
description: Dual-model Antigravity Orchestrator Mode workflow for SchwabQuantAndroid (Planner locks contracts -> Executor implements & runs Gate A -> Planner audits & holds before Gate B/C)
---

# SchwabQuantAndroid `/orchestrator` Workflow (Antigravity Orchestrator Mode)

Run this workflow in **Antigravity Orchestrator Mode** (dual-model, single-chat: Planner + Executor). Do **NOT** invoke `/swarm` or spawn parallel subagents inside `/orchestrator` — dual-model handoffs replace multi-agent delegation for tightly coupled or sequential changes.

## Model & Reasoning Level Governance
- **Orchestrator / Planner:** `Gemini 4 Neon (High)` *(or `Gemini 4 Carbon (High)`)* — read-only contract locking, Protected Critical-Path invariant checks, re-planning, and Gate A sign-off.
- **Executor:** `Gemini 4 Hydrogen (High)` *(for concurrency, multi-file refactors, or Protected-adjacent edits)* or `Gemini 4 Hydrogen (Medium)` *(for mechanical wiring and test boilerplate)*. Never request reasoning effort above `high`.

## Phase 1: Planner Contract Lock (Read-Only)
1. Read `AGENTS.md`, `GEMINI.md`, `.agents/brain/*`, and `SCHWAB_API_REFERENCE.md` (whenever Schwab REST, OAuth 2.0, Order JSON, OCC symbols, or WSS Streamer contracts are touched), plus only the directly relevant target files.
2. Lock before any file edit:
   - Exact target files and verified `path:line` contracts/signatures.
   - Protected Critical-Path File posture (`AGENTS.md`): explicitly confirm `NONE` or list the exact authorized sequential Protected files (frozen Room schemas `1.json`–`7.json` untouched unless migrating).
   - Independent ground-truth JUnit 5 test cases to add/update.
   - Designated Gate B mode (`Mode A: Full Audit` if Protected files, WebView, Shadow/Live firewalls, or `@Serializable` models are touched; `Mode B: Fast Micro-Audit` for 2–3 non-protected files).

## Phase 2: Executor Implementation & Sequential Gate A
1. Apply edits sequentially inside the locked scope, preserving Shadow-Mode defaults, pure-JVM boundaries (`core/quant/**`, `domain/**`), `America/New_York` pinning, and Kotlinx Serialization rules (`ignoreUnknownKeys = true`, `isLenient = true`, outbound `explicitNulls = false`).
2. Write independent ground-truth JUnit 5 tests (never tautologically copy production math into assertions).
3. Run the recursive hygiene scan obeying the Windows PowerShell No-Globstar Rule (`.agents/brain/runtimeEnv.md` — never `**` globs):
   `Get-ChildItem -LiteralPath app/src/main/java -Filter *.kt -Recurse -File` — confirm scanned file count > 0 and `0` matches for `android.util.Log`, `println(`, or `printStackTrace(`.
4. Run Gate A **sequentially** (never concurrently):
   `powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain`

## Explicit Re-Plan Triggers (Hand Control Back to Planner Immediately)
- Compile, unit test, or lint failure persists after **1** tactical fix attempt.
- A missing cross-file contract, unexpected caller, or Protected Critical-Path invariant ambiguity surfaces.
- Any temptation to edit a file outside the locked scope or weaken an existing test assertion.

## Phase 3: Planner Gate A Sign-Off & Release Hold
1. Planner verifies every cited `path:line`, confirms zero unauthorized Protected Critical-Path or frozen schema edits, and inspects the last 20 lines of Gate A terminal output.
2. **STOP immediately after Gate A passes** and output a concise **Gate B Handoff Summary** (created/modified/deleted files with `path:line`, test classes added/updated, designated Gate B mode, and last 20 lines of Gate A output).
3. **NEVER** run Gate B (`@schwab-safety-auditor`), `bumpVersion`, `:app:assembleDebug`, `:app:assembleRelease`, `.\scripts\smoke-test.ps1`, or `git commit`/`tag`/`push` in this session without explicit user approval.
