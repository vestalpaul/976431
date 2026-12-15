---
description: Run the read-only prompt-architect agent to choose across Normal Single-Agent, Antigravity Orchestrator Mode, and /swarm and generate token-efficient, gate-split copy/paste IDE prompts with Orchestrator/Planner and Executor model/effort recommendations.
---

Invoke the `prompt-architect` agent strictly read-only (`commandExecutionPolicy: off`) on the user's request. Have it inspect only the directly relevant repository files, explicitly choose the lightest effective mode across **Normal Single-Agent (`/normal`)**, **Antigravity Orchestrator Mode (`/orchestrator`)**, and **`/swarm` (in Normal IDE Mode)**, explain **why or why not to use Orchestrator Mode** (and `/swarm`), recommend exact Orchestrator/Planner and Executor (or solo) models and reasoning levels per gate, and output clean, separate copy/paste-ready IDE prompts for the needed gates.
