---
description: Run the read-only V3.1 schwab-safety-auditor subagent in Full Mode (Focus Areas 1-5) or Fast 2-to-3 File Micro-Audit Mode for Gate 1 verification.
---

Invoke the `schwab-safety-auditor` subagent strictly read-only across `SchwabQuantAndroid` without modifying files or running Gradle/shell commands. If the user specifies 2–3 target files, a subsystem pass, or specific findings to re-verify, run **Mode B (Fast Micro-Audit)** scoped strictly to those files; otherwise run **Mode A (Full Milestone Audit)**. Return its severity-ranked findings, Non-Blocking Backlog, Verified Controls summary, and Gate 1 verdict verbatim.
