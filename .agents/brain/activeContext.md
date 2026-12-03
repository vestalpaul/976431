# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main` (pushed with annotated tag `v2.5` to `origin`)
- **Version (`version.properties`):** `V2.5` (`VERSION_MAJOR=2`, `VERSION_MINOR=5`, `VERSION_PATCH=0`, `VERSION_CODE=35`, tag `v2.5`)
- **Gate Verification (All PASS):** Gate A (`@verifier [accepted]`); Gate B Mode B (`schwab-safety-auditor PASS`: `0 CRITICAL | 0 HIGH | 0 Blocking MEDIUM | 0 new LOW`); Gate C (`bumpVersion -Pbump=minor`, `:app:assembleDebug` + `:app:assembleRelease`, `R8 Gate PASSED`, synced `SchwabQuant-V2.5-debug.apk` & `SchwabQuant-V2.5-release-unsigned.apk`); Gate D (`smoke-test.ps1` `PASS` on `100.119.136.51:34537`, `adb install -r` preserving Room `v6` & Tink vault, `versionCode=35`, PID `29396`, crash buffer clean).
- **Shipped V2.5 ToS Standard Studies & Chart Header News:** 38 customizable ToS Standard Studies, Study Sets persistence, multi-pane lower subgraphs (0–3 synced panes on LWC v4.2.3), and isolated Chart Header News sheet (SEC EDGAR + XXE-safe RSS + optional Tink-vaulted Finnhub).
- **Room Schema Lock:** Frozen at `version = 6` (`1.json`–`6.json` untouched).
- **Agent Harness Fix (`.agents/agents/`):** Added explicit `tools:` write/edit/read/search allowlist (`read_file`, `write_file`, `edit_file`, `grep_search`, `find_by_name`, `list_dir`, `send_message`) and `commandExecutionPolicy: off` (no `run_command`) to `implementer.md`, and aligned `planner.md` strictly read-only (`commandExecutionPolicy: off`, no write/shell tools).
- **Next Actions:** Commit & push `.agents/` frontmatter fix (awaiting explicit `"yes"`), then Milestone 3 (`V2.6` thinkScript custom study engine).
