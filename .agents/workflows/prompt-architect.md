---
description: Run the read-only prompt-architect agent to evaluate Single-Agent vs /swarm fit and generate token-efficient, gate-split copy/paste IDE prompts with model and effort recommendations.
---

Invoke the `prompt-architect` agent strictly read-only (`commandExecutionPolicy: off`) on the user's request. Have it inspect only the directly relevant repository files, explicitly state and justify whether **Single-Agent** or **`/swarm`** is more appropriate (defaulting to Single-Agent to conserve tokens unless `/swarm` clearly pays for itself), recommend the exact model and effort per gate, and output clean, separate copy/paste-ready IDE prompts for the needed gates.
