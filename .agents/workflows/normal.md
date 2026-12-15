---
description: Single-Agent Normal Mode workflow for SchwabQuantAndroid (1 model, 1 chat, zero subagents -> sequential Gate A -> hold before Gate B/C)
---

# SchwabQuantAndroid `/normal` Workflow (Normal Single-Agent Mode)

Run this workflow in **Normal IDE Mode** (single model, single chat). Do **NOT** invoke `/swarm` or spawn subagents — use `/normal` for localized tasks (`<= 4` files, single package, bug fixes, Gate B remediation, isolated tests) to minimize token usage.

## Model & Reasoning Level Governance
- **Small fix / `<= 4` non-protected files / Gate B remediation:** `Gemini 4 Hydrogen (Medium)`
- **Medium single-layer non-protected refactor (`3–6` files) or concurrency work:** `Gemini 4 Hydrogen (High)`
- **Localized edit touching Protected Critical-Path Files (`AGENTS.md`):** `Gemini 4 Neon (High)`

## Execution Procedure (Gate A Stop-Point)
1. **Targeted Pre-Flight Reads:** Read `AGENTS.md`, `GEMINI.md`, `.agents/brain/constraints.md`, `.agents/brain/testOracle.md`, and ONLY the directly relevant target files/callers (plus `SCHWAB_API_REFERENCE.md` if Schwab contracts are touched).
2. **Scoped Implementation:** Apply minimal, verified edits strictly within scope. Do NOT modify Protected Critical-Path Files (`AGENTS.md`) or frozen Room schemas (`1.json`–`7.json`) unless explicitly authorized in the prompt. Preserve Shadow-Mode defaults, pure-JVM boundaries (`core/quant/**`, `domain/**`), `America/New_York` pinning, and Kotlinx Serialization rules.
3. **Ground-Truth JUnit 5 Tests:** Add or update independent ground-truth tests covering every new/modified branch (never tautologically copy production formulas into assertions).
4. **Hygiene Scan (Windows PowerShell No-Globstar Rule):** Run recursive scan via `Get-ChildItem -LiteralPath app/src/main/java -Filter *.kt -Recurse -File` (never PowerShell `**` globs); confirm scanned file count > 0 and `0` matches for `android.util.Log`, `println(`, or `printStackTrace(`.
5. **Sequential Gate A:** Run once (never concurrently):
   `powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain`
6. **STOP After Gate A:** Report every created/modified/deleted file with exact `path:line`, test classes added/updated, designated Gate B mode (`Mode A: Full Audit` or `Mode B: Fast Micro-Audit`), and the last 20 lines of Gate A terminal output. **NEVER** run Gate B (`@schwab-safety-auditor`), `bumpVersion`, `:app:assemble*`, `.\scripts\smoke-test.ps1`, or `git commit`/`tag`/`push` without explicit user confirmation.
