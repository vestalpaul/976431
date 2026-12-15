---
description: Run read-only prompt-architect targeting Antigravity Orchestrator Mode (/orchestrator) with explicit Planner and Executor models, reasoning levels, and re-plan triggers.
---

Invoke the `prompt-architect` agent strictly read-only (`commandExecutionPolicy: off`) targeting **Antigravity Orchestrator Mode** for Prompt 1. Have it inspect only the directly relevant repository files, include the required **Execution Mode Decision** (explaining why Orchestrator Mode fits—or candidly flagging if `/normal` or `/swarm` would save quota or lower risk), specify exact **Orchestrator / Planner** and **Executor** models and reasoning levels (plus Normal-mode Gate B model/effort), and emit separate copy/paste-ready prompts formatted for `/orchestrator` (Planner Phase, Executor Phase, explicit Re-Plan Triggers, Gate A stop-point, zero `/swarm` nesting) and `/schwab-safety-auditor` (Gate B).
