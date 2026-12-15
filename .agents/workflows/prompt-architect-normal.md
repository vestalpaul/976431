---
description: Run read-only prompt-architect targeting Normal IDE Mode (/normal Single-Agent or Normal-mode /swarm) with single-model reasoning levels and zero Orchestrator handoff blocks.
---

Invoke the `prompt-architect` agent strictly read-only (`commandExecutionPolicy: off`) targeting **Normal IDE Mode** (choosing between `/normal` Single-Agent and Normal-mode `/swarm` based on the disjoint-parallelism and context-weight criteria—no Antigravity Orchestrator dual-model handoff blocks). Have it inspect only the directly relevant repository files, include the required **Execution Mode Decision** (explicitly noting whether Antigravity Orchestrator Mode would have saved quota or been overkill), recommend exact single-model and reasoning levels per gate, and emit separate copy/paste-ready prompts for Gate A and Gate B (`/schwab-safety-auditor`).
