# SchwabQuant Android

> **Precision Quant Terminal & Options Execution Engine for Android**
> Direct-to-Schwab REST & WebSocket portfolio analytics, multi-leg options optimization, custom thinkScript charting, and 24/5 anti-stop-hunt protective monitoring — built with a strict **Shadow-Mode-first** safety firewall.

**Current Release:** `V2.14.1` (`versionCode 47`) · **Package:** `com.schwabquant.app` · **Android:** API 28–36 (`minSdk 28`, `targetSdk 35`, `compileSdk 36`)

---

## Table of Contents

1. [Project Overview](#1-project-overview)
2. [Safety & Security Architecture](#2-safety--security-architecture)
3. [User Guide — Getting Started](#3-user-guide--getting-started)
   - [First Launch & Shadow Paper Mode](#first-launch--shadow-paper-mode)
   - [Connecting Charles Schwab (OAuth 2.0)](#connecting-charles-schwab-oauth-20)
   - [Understanding the Persistent Safety Bar & `?` Glossary](#understanding-the-persistent-safety-bar--glossary)
4. [User Guide — Screen-by-Screen Terminal Reference](#4-user-guide--screen-by-screen-terminal-reference)
   - [Portfolio Dashboard (`Portfolio` Tab)](#portfolio-dashboard-portfolio-tab)
   - [Multi-Strategy Options Scanner (`Scanner` Tab)](#multi-strategy-options-scanner-scanner-tab)
   - [Market Detail Terminal (`Chart`, `Options Chain`, `Signals`, `Optimizer`, `News`)](#market-detail-terminal)
   - [Bear-Market 6-Signal Regime Checklist (`Regime` Tab)](#bear-market-6-signal-regime-checklist-regime-tab)
   - [24/5 Anti-Stop-Hunt Sentinel (`Sentinel` Tab)](#245-anti-stop-hunt-sentinel-sentinel-tab)
   - [Order Ticket, Soft-Gate & Biometric Execution](#order-ticket-soft-gate--biometric-execution)
   - [Settings & Diagnostics (`Settings` Tab)](#settings--diagnostics-settings-tab)
5. [Architecture & Module Map](#5-architecture--module-map)
6. [Developer & Build Guide](#6-developer--build-guide)
   - [Prerequisites & Local Configuration](#prerequisites--local-configuration)
   - [Fast Mirror Build Commands (Windows PowerShell)](#fast-mirror-build-commands-windows-powershell)
   - [Ordered Verification Pipeline (Gates A–D)](#ordered-verification-pipeline-gates-ad)
   - [Android Permissions & Keystore Notes](#android-permissions--keystore-notes)
7. [Disclaimer](#7-disclaimer)

---

## 1. Project Overview

**SchwabQuant Android** is a native Kotlin / Jetpack Compose quantitative options and portfolio workstation that connects **directly** from your Android device to the official Charles Schwab Trader and Market Data REST/WebSocket APIs (`https://api.schwabapi.com/` and `wss://streamer-api.schwab.com/ws`) — no third-party middleware or cloud relay server is required.

### Core Capabilities

| Domain | Capabilities |
| :--- | :--- |
| **Portfolio Analytics** | Live account cash/buying-power telemetry, SPY beta-weighted Portfolio Greeks ($\beta\text{-}\Delta$, $\Theta$/day, $\Gamma$, $\text{Vega}/1\%$), Black-Scholes `-15%` to `+15%` SPY Stress Matrix with volatility skew, PMCC structure parity & roll ledger, 61-day IRC § 1091 Wash-Sale Radar, and Ex-Dividend Early Assignment Radar. |
| **7-Strategy Options Optimizer** | Exhaustive single-ticker chain scanner across **PMCC**, **PMCP**, **Bull Put Vertical**, **Bear Call Vertical**, **Calendar**, **Iron Condor**, and **Wheel / CSP** with a deterministic 100-point 4-pillar ranking (`30%` $\Delta$/DTE, `35%` Structure, `20%` Liquidity, `15%` Regime/Capital), `Optimal #1` / `Alt #2` / `Alt #3` variant switcher, one-tap chain inspection, chart breakeven preview, and direct order staging. |
| **Interactive Chart & thinkScript** | WebView candlestick terminal (`chart_host.html`) with built-in quick-toggle & ToS studies, a pure-JVM **thinkScript MTF Engine** (lexer, parser, constant folder, dependency analyzer, multi-timeframe bar resampler, custom upper clouds & up to 3 lower panes), and strategy breakeven/strike overlays. |
| **2-Year Technical Signals** | 4-step Bottom/Top confirmation ladders with explicit `"Wrong if"` invalidation levels, intraday vs. settled-close conflict flags, 2-year pivot Support/Resistance bands, Anchored VWAPs, and ATR-based Chandelier Exit trailing stops. |
| **Macro Regime Gate** | 6-signal Bear-Market Checklist that automatically computes the active regime (`Risk-On Bull`, `Caution / Elevated Vol`, `Confirmed Bear`) and drives cash-buffer directives, short-call delta guidance, and strategy scoring weights across the app. |
| **24/5 Anti-Stop-Hunt Sentinel** | Android `specialUse` foreground service monitoring live Schwab Streamer quotes with configurable hold-duration, consecutive-tick, and max bid-ask spread filters to defeat thin extended-hours wicks; includes an offline **Shadow Tick Replay Simulator** to dry-run rules safely. |

---

## 2. Safety & Security Architecture

SchwabQuant is engineered around **fail-closed defaults** so paper exploration can never accidentally dispatch a live brokerage order:

1. **Shadow Mode Default (`ExecutionMode.SHADOW`):** Fresh installs and unauthenticated sessions always boot in **Shadow Paper Mode**. Orders staged and submitted in Shadow Mode are recorded only in the local Room paper ledger — **zero** order payloads are transmitted to Schwab.
2. **Strict Live/Shadow Data Firewall:**
   - Demo/synthetic option chains, demo charts, and `"SHADOW"` / `"SHADOW_PAPER"` account artifacts are **strictly blocked** from staging or dispatching in `LIVE` mode.
   - Switching from `SHADOW` to `LIVE` immediately purges demo chains, demo charts, demo optimization reports, and open demo short-call sheets.
   - Upgrading to `LIVE` mode in **Settings** requires an explicit confirmation dialog **plus** Android `BiometricPrompt` authentication. Downgrading back to `SHADOW` is immediate (one tap).
3. **Two-Stage Order Confirmation:** Every live order passes through `OrderSubmissionCoordinator` (`SealedOrderReview`) with a **Soft-Gate Risk Warning Dialog**, working-order conflict detection (`WorkingOrderConflictDetector`), and mandatory **`BiometricPrompt`** verification immediately before transmission.
4. **Hardware-Backed Credential Vault:** Schwab OAuth tokens, App Key, and App Secret are encrypted exclusively via **Google Tink AEAD (`TinkAeadFactory`)** backed by the Android Keystore. `android:allowBackup="false"` is enforced in `AndroidManifest.xml` so secrets and local ledgers are never uploaded to cloud backups.
5. **Rate Limiting & Serialization Hardening:** Outbound API requests are paced by `TokenBucketRateLimiter` (`<= 120 req/min`), outbound JSON omits nulls (`explicitNulls = false`), inbound JSON tolerates schema additions (`ignoreUnknownKeys = true`, `isLenient = true`), and prices are formatted with positive 2-decimal `BigDecimal` precision and strict 21-character OCC option symbols.

---

## 3. User Guide — Getting Started

### First Launch & Shadow Paper Mode

You can explore the entire application immediately without Schwab API credentials:

1. Launch **SchwabQuant**. The persistent top status bar displays **`SHADOW · PAPER`** in amber.
2. Every major workflow works offline using deterministic Black-Scholes demo chains and synthetic historical bars:
   - Inspect Portfolio Greeks, SPY Stress Matrix, PMCC Health, and Tax/Dividend Radars.
   - Scan multi-leg setups in **Scanner** or open any ticker in **Market Detail** to test Charts, Options Chain, 2Y Signals, and the 7-Strategy Optimizer.
   - Stage orders into the **Order Ticket** to rehearse multi-leg pricing, BPR checks, and paper fills.
   - Open **Sentinel** and run the **Shadow Tick Replay Simulator** to watch how synthetic wicks and wide spreads are filtered out before a stop triggers.

### Connecting Charles Schwab (OAuth 2.0)

To stream live market data, sync your brokerage positions, or enable `LIVE` execution:

1. Register an app in the [Charles Schwab Developer Portal](https://developer.schwab.com/) with:
   - **APIs:** Accounts and Trading Production + Market Data Production
   - **Callback URL:** `schwabquant://oauth/callback` (configured in `AndroidManifest.xml`)
2. Open **Settings → Schwab API / OAuth Setup** inside the app.
3. Enter your **App Key** and **App Secret** (stored encrypted in Android Keystore via Tink) and tap **Connect Schwab**.
4. Complete the browser OAuth 2.0 consent flow; Android redirects back to `schwabquant://oauth/callback` and saves your encrypted access/refresh tokens.

> **Important — Shared App Key Token Rotation:** Charles Schwab rotates and invalidates prior refresh tokens whenever a fresh OAuth login completes for the same App Key. If you share the same App Key with desktop tools (e.g., Python CLI scripts or sibling Schwab workspaces), re-authenticating on Android will require refreshing tokens in those sibling workspaces as well.

### Understanding the Persistent Safety Bar & `?` Glossary

- **Persistent Safety Top Bar:** Visible on every primary screen:
  - **Amber `SHADOW · PAPER`:** Local paper simulation only; safe to experiment.
  - **Crimson `LIVE · ARMED`:** Connected to live Schwab order routing (every order still requires Soft-Gate + Biometric approval).
- **Built-in `?` Explainer Sheets (`QuantGlossary`):** Tap any compact **`?`** icon next to a section header (Greeks, Stress Matrix, PMCC Health, Wash-Sale, Ex-Div, Scanner, Regime, Sentinel, Options Chain, 2Y Signals, Optimizer) to open a plain-English bottom sheet explaining **In Plain English**, **How to Read It**, and **What to Do**.

---

## 4. User Guide — Screen-by-Screen Terminal Reference

SchwabQuant uses a 5-tab bottom navigation bar (**Portfolio**, **Scanner**, **Regime**, **Sentinel**, **Settings**) plus the full-screen **Market Detail Terminal** (accessible by tapping any ticker or using ticker search).

### Portfolio Dashboard (`Portfolio` Tab)

Your real-time command center for account risk and active positions:

- **Account Cash & BPR Card:** Displays Net Liquidation Value, Settled Cash %, and Reg-T Margin Buying Power. Cash reserve badges highlight health: Green (`>= 12%`), Amber (`8–12%`), Red (`< 8%`).
- **SPY-Normalized Portfolio Greeks:** Converts all equities and options into **SPY Beta-Weighted Delta ($\beta\text{-}\Delta$)**, daily **Theta ($\Theta$/d)**, **Gamma ($\Gamma$)**, and **Vega/1%**.
- **SPY Stress Matrix (`-15%` to `+15%`):** Black-Scholes repricing across market shocks with an optional **Vol Skew** toggle modeling IV expansion on selloffs and compression on rallies. Flags *Upside Capped* and *Negative Skew* profiles.
- **PMCC Structure Health & Optimal Short Call Finder:** Automatically pairs qualifying long Call LEAPS (`DTE >= 120`, `Delta >= 0.65`) with short calls, computes **Unwind Buffer** (including roll-ledger credits), and provides a one-tap **Roll / Find Short Call** sheet to stage compliant short calls.
- **61-Day Wash-Sale Radar (IRC § 1091):** Flags loss lots with replacement purchases within $\pm 30$ days (including Call LEAPS on the same underlying) and calculates the first **Safe Re-Buy** date.
- **Ex-Dividend Early Assignment Radar:** Alerts (`CRITICAL` / `WARNING`) when an ITM short call's remaining extrinsic value falls below an upcoming dividend before the ex-dividend date.

### Multi-Strategy Options Scanner (`Scanner` Tab)

- Scans your watchlist across all supported multi-leg strategies and ranks setups `0–100` against the active **Market Regime** and IV term structure.
- Each card shows **Composite Score** (`>= 75` Green, `55–74` Amber, `< 55` Red), **Max Risk (BPR)**, **Win Odds (POP)**, and **$\Delta / \Theta$** balance.
- Tap any ticker or setup card to inspect the full payoff breakdown or jump directly into the **Market Detail Terminal**.

### Market Detail Terminal

Tap any ticker from **Portfolio** or **Scanner** to open the 5-tab **Market Detail Terminal** (`Chart`, `Options Chain`, `Signals`, `Optimizer`, `News`):

1. **Chart Tab:**
   - Full-featured candlestick chart with timeframe controls, fullscreen landscape toggle, and live Schwab Streamer quote overlay.
   - **Built-in & Custom thinkScript Studies:** Toggle moving averages, VWAP, RSI, volume profile, or author/enable custom **thinkScript** studies (upper clouds + up to 3 synchronized lower panes).
   - **Quick Sentinel Rule:** Create a synthetic stop/alert rule directly from the chart with strict positive decimal validation.
2. **Options Chain Tab:**
   - Expiration accordion headers displaying **DTE**, **ATM IV**, and the market's 1-$\sigma$ **Expected Move** ($\pm\$$ and $\pm\%$).
   - View presets: **EXEC** (Bid/Ask/Mark/OI), **GREEKS** ($\Delta$, $\Theta$, IV, $\Gamma$), and **INCOME / PMCC** ($\Delta$ & Extrinsic Value).
   - **Interactive Spread Builder:** Toggle **Spread** ON and tap **Ask (Green)** for `BUY_TO_OPEN` or **Bid (Red)** for `SELL_TO_OPEN` to assemble 1–4 leg spreads (Verticals, Calendars, Diagonals/PMCC, Iron Condors) and inspect net Debit/Credit, BPR, $\Delta$, and $\Theta$ before staging.
3. **Signals Tab (2-Year Technical Analyzer):**
   - **4-Step Bottom & Top Confirmation Ladders** with explicit **`Wrong if`** invalidation levels and an amber `✕` marker whenever a provisional RTH intraday bar conflicts with yesterday's settled close.
   - **Support / Resistance Bands**, **Anchored VWAPs**, and **Chandelier Exit** ATR trailing stops.
   - Raw data CSV export / handoff for external analysis.
4. **Optimizer Tab (7-Strategy 100-Pt Composite Ranking):**
   - Evaluates **all 7 strategies** (`PMCC`, `PMCP`, `Bull Put`, `Bear Call`, `Calendar`, `Iron Condor`, `Wheel / CSP`) on the active chain, automatically filtering wide spreads (`> 15%` standard / `> 20%` LEAPS) and low Open Interest (`< 25`).
   - Adjust **Risk Profile** (`Conservative`, `Balanced`, `Aggressive`) and **Capital Budget Preset** (`All`, `Safe Cap`, `$2.5k`–`$20k`) to recompute rankings live.
   - Switch between **`Optimal #1`**, **`Alt #2`**, and **`Alt #3`** runner-up strike variants on any ranked card, then tap:
     - **Stage Order** — stages the exact selected variant (`Optimal #1`, `Alt #2`, or `Alt #3`) into the Order Ticket (validated against the active report, active chain OCC symbols, and Live/Shadow firewall).
     - **Inspect on Chain** — jumps to the Options Chain tab and expands the exact expiration/strike window.
     - **Preview on Chart** — overlays the strategy's leg strikes and breakevens directly onto the Chart tab.
     - **Deep Analysis** — formats a structured quant summary packet for external review.
5. **News Tab:**
   - Ticker-scoped headline feed alongside current spot and session context.

### Bear-Market 6-Signal Regime Checklist (`Regime` Tab)

- Tracks 6 macro/breadth health signals (`GREEN`, `AMBER`, `RED`) to classify the market into **Risk-On Bull**, **Caution / Elevated Vol**, or **Confirmed Bear**.
- Outputs a concrete **Portfolio Directive** (target cash reserve %, short-call delta ceiling, strategies to favor vs. halt).
- Regime state propagates automatically into the **Scanner**, **Optimizer**, and **Portfolio Dashboard**.

### 24/5 Anti-Stop-Hunt Sentinel (`Sentinel` Tab)

- Configure synthetic protective exits and price alerts monitored continuously by `SentinelForegroundService`:
  - **Hold Seconds & Consecutive Ticks:** Price must remain beyond your trigger across sustained ticks to ignore single-tick stop-hunt wicks.
  - **Max Spread Filter:** Blocks execution during illiquid wide-spread prints.
  - **Session Routing:** `SEAMLESS` (limit-collar protection across RTH, Pre-Market, and After-Hours) vs. `ALERT ONLY` (overnight EXTO notification without auto-routing).
  - **Mode Isolation:** Rules created in `SHADOW` vs. `LIVE` are strictly tagged; mode-mismatched rules cannot be armed, deleted, or staged.
- **Shadow Tick Replay Simulator:** Available strictly in `SHADOW` mode to replay synthetic wick/spread scenarios against your rules and verify state-machine transitions (`ARMED → BREACH_HOLDING → TRIGGERED`) without touching real money.

### Order Ticket, Soft-Gate & Biometric Execution

Staging any trade (from **PMCC Short Call Finder**, **Options Chain Spread Builder**, **Scanner**, **Optimizer**, or **Sentinel**) opens the **Order Ticket Sheet**:

1. Review all OCC legs, sides (`BTO`/`STO`/`BTC`/`STC`), quantities, limit price, estimated Bid/Mid/Ask, and BPR.
2. `WorkingOrderConflictDetector` warns if an existing open order conflicts on the same contract/underlying.
3. Tap **Review & Submit**:
   - In **`SHADOW` Mode:** Simulates execution into the local Room paper ledger immediately after review.
   - In **`LIVE` Mode:** Displays the **Soft-Gate Risk Warning Dialog** and requires **`BiometricPrompt`** hardware authentication before `OrderRepositoryImpl` posts the order to Schwab `/trader/v1/accounts/{accountHash}/orders`.

### Settings & Diagnostics (`Settings` Tab)

- **Execution Mode Switch:** One-tap downgrade to `SHADOW`; gated confirmation + `BiometricPrompt` required to arm `LIVE`.
- **Schwab API / OAuth Management:** View token status, re-authenticate, or clear the Tink encrypted vault.
- **Battery Optimization & Notifications:** Helper toggles so `SentinelForegroundService` stays alive reliably on Android Doze devices.
- **App Version & Build Telemetry:** Displays active `versionName` and `versionCode`.

---

## 5. Architecture & Module Map

SchwabQuant follows a clean layered architecture with **pure-JVM quant & domain modules** (zero `android.*` / `androidx.*` / Compose dependencies in `core/quant/**` and `domain/**`) for fast, deterministic JUnit 5 testing.

```mermaid
flowchart TB
    UI["Presentation Layer (Jetpack Compose Material 3)<br/>Dashboard · Scanner · MarketDetail · Regime · Sentinel · Settings · OrderTicket"]
    VM["ViewModels & State Holders (Hilt)<br/>MarketDetailViewModel · OrderTicketViewModel · RegimeStateHolder · StagedOrderHolder"]
    DOM["Pure-JVM Domain & Quant Engine<br/>PortfolioAnalyticsEngine · AnalyzeSingleTickerStrategiesUseCase<br/>ThinkScriptEngine · ToSStudyEngine · ExecutionDomainFirewall · SentinelExecutionStateMachine"]
    DATA["Data & Service Layer<br/>MarketDataRepositoryImpl · PortfolioRepositoryImpl · OrderRepositoryImpl<br/>SchwabStreamerClient (WSS) · SentinelForegroundService · Room DB v7 · Tink Vault"]
    API["Charles Schwab Direct APIs<br/>REST: https://api.schwabapi.com/ (/trader/v1, /marketdata/v1)<br/>Streamer: wss://streamer-api.schwab.com/ws"]

    UI --> VM --> DOM
    VM --> DATA
    DOM --> DATA
    DATA --> API
```

### Key Codebase Seams (`app/src/main/java/com/schwabquant/app/`)

| Subsystem | Canonical Files |
| :--- | :--- |
| **Market Data & Sanitization** | `domain/repository/MarketDataRepository.kt`, `data/repository/MarketDataRepositoryImpl.kt`, `data/repository/DemoOptionChainProvider.kt`, `data/repository/DemoChartCandleProvider.kt` |
| **Portfolio, Greeks & PMCC** | `domain/usecase/PortfolioAnalyticsEngine.kt`, `presentation/components/PmccShortCallFinder.kt`, `presentation/components/OptimalShortCallSheet.kt` |
| **7-Strategy Optimizer** | `domain/model/StrategyOptimizerModels.kt`, `domain/usecase/AnalyzeSingleTickerStrategiesUseCase.kt`, `presentation/market/optimizer/StrategyOptimizerTabContent.kt` |
| **Chart, Studies & thinkScript** | `presentation/market/chart/ChartRenderPipeline.kt`, `StudyWorkspaceManager.kt`, `core/quant/studies/ToSStudyEngine.kt`, `core/quant/thinkscript/ThinkScriptEngine.kt`, `app/src/main/assets/charts/chart_host.html` |
| **Order Execution & Firewall** | `domain/model/ExecutionAccount.kt`, `domain/usecase/ExecutionDomainFirewall.kt`, `domain/usecase/OrderSubmissionCoordinator.kt`, `domain/usecase/WorkingOrderConflictDetector.kt`, `presentation/sentinel/OrderTicketViewModel.kt`, `data/repository/OrderRepositoryImpl.kt` |
| **24/5 Sentinel Daemon** | `service/SentinelForegroundService.kt`, `service/SentinelSessionController.kt`, `service/SentinelPlatformAdapter.kt`, `service/ShadowReplaySimulator.kt`, `domain/usecase/SentinelExecutionStateMachine.kt` |
| **Security & Persistence** | `core/security/CredentialVault.kt`, `core/security/TinkAeadFactory.kt`, `data/local/db/SchwabQuantDatabase.kt` (Room `v7`, schemas `1.json`–`7.json` frozen), `data/local/prefs/AppPreferencesDataStore.kt` |

---

## 6. Developer & Build Guide

### Tech Stack

- **Language & Build:** Kotlin `2.2.21` (Java `17` bytecode target), Android Gradle Plugin `9.1.0`, KSP `2.3.12`
- **UI:** Jetpack Compose (BOM `2026.03.00`, Material 3), Navigation Compose, WebView Asset Loader
- **DI & Persistence:** Hilt `2.59.2`, Room `2.8.5` (schema `v7`), DataStore Preferences, Google Tink `1.16.0`
- **Networking & Serialization:** OkHttp / Retrofit, Kotlinx Serialization `1.8.1`
- **Testing:** JUnit 5 (`5.12.2`), MockK, Turbine, OkHttp MockWebServer

### Prerequisites & Local Configuration

1. **Android Studio** (with bundled JBR 17) and Android SDK `36` installed.
2. Create `local.properties` in the repo root (git-ignored):
   ```properties
   sdk.dir=C:\\Users\\<you>\\AppData\\Local\\Android\\Sdk
   localBuildDir=C:\\BuildCache\\SchwabQuantAndroid-work
   ```
3. *(Optional, for signed release APKs)* Configure `keystore.properties` or environment variables:
   `SCHWABQUANT_STORE_FILE`, `SCHWABQUANT_STORE_PASSWORD`, `SCHWABQUANT_KEY_ALIAS`, `SCHWABQUANT_KEY_PASSWORD`.

### Fast Mirror Build Commands (Windows PowerShell)

All Gradle commands should be executed **sequentially** via `.\scripts\gradlew-fast.ps1`, which mirrors the workspace into `C:\BuildCache` (keeping KSP/DEX/R8 off slow synced folders like Google Drive) and syncs `version.properties`, Room schemas, and APKs back automatically:

```powershell
# Print current versionName and versionCode
powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 printVersion --console=plain

# Run targeted JUnit 5 test class(es)
powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:testDebugUnitTest --tests "com.schwabquant.app.presentation.market.MarketDetailViewModelTest" --console=plain

# Gate A: Compile + Full JUnit 5 Suite + Android Lint
powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 :app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug --console=plain

# Gate C: Bump version (once, post-Gate B PASS) + Assemble Debug & Release APKs (auto-checks R8 missing_rules.txt)
powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 bumpVersion -Pbump=patch --console=plain
powershell -ExecutionPolicy Bypass -File .\scripts\gradlew-fast.ps1 printVersion :app:assembleDebug :app:assembleRelease --console=plain

# Gate D: Wireless ADB in-place install (preserves Room DB & Tink vault) + cold-start crash check
powershell -ExecutionPolicy Bypass -File .\scripts\smoke-test.ps1
```

> **Note:** Never run multiple `gradlew-fast.ps1` invocations concurrently; `robocopy /MIR` shares a single mirror cache in `C:\BuildCache`.

### Ordered Verification Pipeline (Gates A–D)

SchwabQuant enforces an **Audit-Before-APK** release pipeline:

1. **Gate A (Compile, Unit Tests & Lint):** `:app:compileDebugKotlin :app:testDebugUnitTest :app:lintDebug` must exit `0` with 100% JUnit 5 pass rate and zero logging/hygiene violations (`android.util.Log`, `println`, `printStackTrace`) in `app/src/main/java`.
2. **Gate B (Read-Only Safety Audit):** Run `schwab-safety-auditor` on the green, unbumped working tree to verify Shadow/Live isolation, OCC/Schwab payload safety, Keystore vault integrity, and Room schema immutability.
3. **Gate C (Version Bump & APK Assembly):** Run `bumpVersion` once (`minor` for features, `-Pbump=patch` for hotfixes) followed by `:app:assembleDebug :app:assembleRelease`. The wrapper automatically fails if R8 emits `missing_rules.txt`. APKs are synced to `releases/debug/` and `releases/release/` (git-ignored).
4. **Gate D (On-Device Smoke Test):** Run `.\scripts\smoke-test.ps1` over Wireless ADB (`adb install -r` preserving local DB/vault, checking exact `versionName`/`versionCode`, process liveness, and clean `logcat -b crash`).

### Android Permissions & Keystore Notes

- `INTERNET` / `ACCESS_NETWORK_STATE`: Direct communication with Schwab REST & Streamer endpoints.
- `FOREGROUND_SERVICE` / `FOREGROUND_SERVICE_SPECIAL_USE` / `WAKE_LOCK` / `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`: Keeps the 24/5 Sentinel quote monitor alive reliably.
- `USE_BIOMETRIC`: Hardware biometric confirmation for Live Mode arming and live order submission.
- `POST_NOTIFICATIONS` / `VIBRATE`: Sentinel breach alerts and overnight notifications.

---

## 7. Disclaimer

SchwabQuant Android is an independent quantitative trading and portfolio analytics tool built against the official Charles Schwab APIs. It is **not** affiliated with, endorsed by, or sponsored by Charles Schwab & Co., Inc. Options trading involves substantial risk of loss and is not suitable for all investors. Always validate strategies in **Shadow Mode** before enabling **Live Execution**.
