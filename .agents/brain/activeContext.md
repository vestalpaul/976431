# Active Context — SchwabQuantAndroid

## Repo & Git State
- **Branch:** `main`
- **Version (`version.properties`):** `V2.1.1` (`VERSION_CODE=28`).
- **Recent Commits:**
  - `155add8` Release V1.9.1 (Build 24): Quant engine, PMCC validator, and Gate 1 PASS
  - `708a8ec` Release V1.8.2 (Build 22): UI/Chart hardware fixes on Gate 1 baseline
  - `43361c9` Release V1.8.1 (Build 21): Milestone 6 Chart/Chain/Optimizer + V2 Audit Gate 1 Pass
  - `90f46ab` chore: baseline V1.8 (build 20) prior to V1.8.1
- **Working Tree (Unstaged):** Ongoing V2.1.1 iteration touching `SchwabQuantDatabase.kt` (Room v6, `Migration5To6Test`), `SchwabTraderApi.kt`, `PortfolioRepositoryImpl.kt`, `SentinelRepositoryImpl.kt`, `EvaluatePreTradeRisksUseCase.kt`, `GeneratePortfolioAdviceUseCase.kt`, `SentinelExecutionStateMachine.kt`, `DashboardScreen/ViewModel`, `MarketDetailScreen/ViewModel`, `OrderTicketViewModel`, `SentinelScreen/ViewModel`, and `proguard-rules.pro`.

## Core Packages (`com.schwabquant.app`)
- `core/`, `data/{local,remote/api,remote/dto,remote/streamer,repository}`, `di/`, `domain/{model,repository,usecase}`, `presentation/{dashboard,market/{chain,chart,optimizer},regime,scanner,sentinel,settings,navigation,theme}`, `service/SentinelForegroundService`.
- Existing untouched files: `GEMINI.md`, `SCHWAB_API_REFERENCE.md`, `.agents/agents/schwab-safety-auditor.md`, `.agents/workflows/schwab-safety-auditor.md`.
