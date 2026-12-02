# Hard Constraints — SchwabQuantAndroid

## Legacy Archive Guardrail
- **Rule:** Treat `C:\Users\vesta\antigravity\SchwabQuantAndroid_old_docs` as a frozen historical archive—never read it as live contract truth or edit it.
- **Break Condition:** Implementing deprecated schemas, DTOs, or endpoints from old docs against current V2.x builds.
- **Maintenance Tax:** Rework of Room migrations, Retrofit DTOs, and safety gates.

## Shared Schwab App Key OAuth Token Rotation Invariant
- **Rule:** Coordinate OAuth re-authentication with desktop Schwab repos (`schwab_autotrader`, `rth_open_backtest`, `Stock Analyzer`) and require explicit `"yes"` in chat before initiating browser OAuth.
- **Break Condition:** Completing OAuth rotates the refresh token for the shared App Key and invalidates sibling desktop/CLI token caches.
- **Maintenance Tax:** Re-authenticating all sibling Schwab workspaces and Android Tink vault.

## Safety, Keystore & Serialization Invariants
- **Rule:** Enforce Shadow Mode default, `BiometricPrompt` + Soft-Gate dialogs, Keystore/Tink-only secret storage, `SCHWAB_API_REFERENCE.md` verification, and Kotlinx `ignoreUnknownKeys = true` / `isLenient = true`.
- **Break Condition:** Live orders fired without confirmation, secret leaks, or Schwab JSON parsing crashes.
- **Maintenance Tax:** Production hotfixes, `bumpVersion` churn, and emergency credential rotation.

## Build & Critical-Path Serialization
- **Rule:** Run Gradle/ADB from a single orchestrator only, preserve frozen Room schemas `1.json`–`6.json`, and avoid parallel edits to critical-path files.
- **Break Condition:** Corrupted `.gradle`/KSP caches, Room migration failures, or merge conflicts in `SchwabQuantDatabase.kt` / `OrderRepositoryImpl.kt`.
- **Maintenance Tax:** Clean cache rebuilds and schema repair.
