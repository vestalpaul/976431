---
trigger: always_on
description: Always-on lean brain rule, safety gates, and writeback protocol for SchwabQuantAndroid.
---

# Schwab Quant Android — Lean Brain Protocol

## Hot Memory (Auto-Inlined)
@[Active Context](../brain/activeContext.md)
@[Hard Constraints](../brain/constraints.md)

## On-Demand Context Reads
- Read `.agents/brain/testOracle.md` BEFORE modifying Kotlin, Compose, Room, or order code.
- Read `.agents/brain/runtimeEnv.md` BEFORE running Gradle, ADB, or emulator commands.
- Consult `SCHWAB_API_REFERENCE.md` BEFORE editing Schwab REST, OAuth 2.0, Order JSON, OCC symbol, or WebSocket Streamer code.

## Confidence Bounding
- **<70% confidence:** STOP. Inspect more files or ask the user before editing.
- **70–90% confidence:** Proceed, explicitly flagging all assumptions in your response.
- **>90% confidence:** Freeze design and verify syntax, types, and edge cases only.

## Skill Delegation
- Invoke the global `quant-safety-auditor` skill BEFORE finalizing changes to trading calculations, risk sizing, options/PMCC math, or order payload construction.

## Cross-Repository Execution Sequence
- `C:\Users\vesta\schwab_autotrader` is the backend source of truth. Verify finalized API contracts and payloads in `schwab_autotrader` BEFORE updating Android DTOs or endpoints.

## Explicit Chat Confirmation Gate
- NEVER run `git commit`, `git push`, branch switches, `bumpVersion`/release signing mutations, or fresh Schwab OAuth flows without explicit `"yes"` confirmation in chat.

## End-of-Task Writeback
- Update `.agents/brain/activeContext.md` after completed work (keep a sliding window of `<= 10` entries and stay `<= 4,096` bytes).
- Record failure lessons in `.agents/brain/constraints.md` (`<= 4,096` bytes) using **Rule / Break Condition / Maintenance Tax**.
- Never create `myStory.md`, `decisionsMade.md`, or `.agents/workflows/` files.
