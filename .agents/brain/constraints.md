# Hard Constraints — SchwabQuantAndroid

## Legacy Archive Guardrail
- **Rule:** Treat `C:\Users\vesta\antigravity\SchwabQuantAndroid_old_docs` as frozen history—never read or edit it.
- **Break Condition:** Using deprecated schemas/DTOs/endpoints against V2.x builds.
- **Maintenance Tax:** Rework of Room migrations, DTOs, and safety gates.

## Shared Schwab App Key OAuth Token Rotation Invariant
- **Rule:** Coordinate OAuth re-authentication with desktop Schwab repos (`schwab_autotrader`, `rth_open_backtest`, `Stock Analyzer`) and require explicit `"yes"` in chat before initiating browser OAuth.
- **Break Condition:** Completing OAuth rotates the refresh token for the shared App Key and invalidates sibling desktop/CLI token caches.
- **Maintenance Tax:** Re-authenticating all sibling Schwab workspaces and Android Tink vault.

## Safety, Keystore & Serialization Invariants
- **Rule:** Enforce Shadow Mode default, `BiometricPrompt` + Soft-Gate dialogs, Keystore/Tink-only secret storage, `SCHWAB_API_REFERENCE.md` verification, and Kotlinx `ignoreUnknownKeys = true` / `isLenient = true`.
- **Break Condition:** Live orders fired without confirmation, secret leaks, or Schwab JSON parsing crashes.
- **Maintenance Tax:** Production hotfixes, `bumpVersion` churn, and emergency credential rotation.

## Build & Critical-Path Serialization
- **Rule:** Run Gradle/ADB from a single orchestrator only, preserve frozen Room schemas `1.json`–`7.json`, and avoid parallel edits to critical-path files.
- **Break Condition:** Corrupted `.gradle`/KSP caches, Room migration failures, or merge conflicts in `SchwabQuantDatabase.kt` / `OrderRepositoryImpl.kt`.
- **Maintenance Tax:** Clean cache rebuilds and schema repair.

## Fail-Closed Live NLV & Proportional Base-Cap Sizing
- **Rule:** In `ExecutionMode.LIVE` under `LIVE_BROKERAGE_NLV`, require a mode-matched positive `AccountSummary.netLiquidationValue` across entry sizing, Day-2 risk tracking, manual resets, and arming UI (`UNAVAILABLE (fail-closed)` when absent); under `MAX_TRADE_DOLLARS`, scale Put/Call, GEX haircuts, daily drawdown limits, and `XSP`/`SPX` thresholds from implied strategy equity, clamped by `optionBuyingPower`.
- **Break Condition:** Falling back to `config.accountEquity` when live NLV is null or flattening asymmetric Put/Call and GEX haircuts under a flat dollar cap.
- **Maintenance Tax:** Mis-sized live orders, uncalibrated daily circuit breakers, and Gate B remediation loops.

## Short-DTE Option Accounting, 0DTE Horizon & Causal Session State
- **Rule:** Retain `0DTE` (`dte == 0`) chain contracts with a `(1/390)/252` RTH BS `timeYears` floor while restricting `1-Day EM` straddles and stored ATM IVs to `tradingDte >= 1`; rank bootstrap vol indices apples-to-apples (`$VXN` vs `$VXN`, `$VIX` vs `$VIX`); include `+ lockedShortCreditPerShare` in runner-locked net marks, expiration settlement, and prior-close EOD MTM; close full scale-outs via ledger finalization before zeroing `remainingContracts`; and reset `ONH`/`ONL` at each `>= 18:00 ET` / new-session boundary.
- **Break Condition:** Dropping `0DTE` contracts, leaking `0DTE` decay into `1D EM`, comparing `QQQ` chain IV to `$VIX`, omitting locked runner credit at settlement/MTM, or pre-decrementing `remainingContracts` before ledger close.
- **Maintenance Tax:** Blind Day-2 `0DTE` runner marks, distorted IV Rank/drawdown metrics, and stranded open-position ledgers.

## Bounded Streaming & Sandbox Containment on Imported Files
- **Rule:** Parse SAF/external CSV or JSON imports with bounded `CharArray` chunk loops enforcing both per-record char caps and total stream byte caps (never unbounded `BufferedReader.readLine()`), and verify `Path.toAbsolutePath().normalize()` stays strictly inside normalized `baseDir` with canonical `LocalDate` shard names.
- **Break Condition:** Single-line no-newline payload OOMs or `../` symbol/date strings escaping `filesDir` shard directories.
- **Maintenance Tax:** Heap crashes or overwrite of sibling runtime state files (`short_dte_runtime_state.json`).
