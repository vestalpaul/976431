# Architecture Seam Map — SchwabQuantAndroid (`v2.20`)
Base: `app/src/main/` (unless noted).

## Market Data
- `java/com/schwabquant/app/domain/repository/MarketDataRepository.kt` & `java/com/schwabquant/app/data/repository/MarketDataRepositoryImpl.kt` — mode-isolated `getChartCandles`, `getOptionChain`, `getSingleTickerOptionChain`, `getTwoYearDailyBars` (`LIVE` fail-closed, `SHADOW` demo fallback, `IntradayCandleSanitizer`).

## Portfolio, PMCC & 7-Strategy Optimizer
- `java/com/schwabquant/app/domain/usecase/PortfolioAnalyticsEngine.kt` (`MIN_LEAPS_DTE = 120`, `LEAPS_MIN_DELTA = 0.65`), `presentation/components/PmccShortCallFinder.kt`, `OptimalShortCallSheet.kt`, `domain/model/OptimalShortCallSheetState.kt`.
- `java/com/schwabquant/app/domain/model/StrategyOptimizerModels.kt` (`StrategyOptimizationResult.allCandidates`), `domain/usecase/AnalyzeSingleTickerStrategiesUseCase.kt`, `presentation/market/optimizer/StrategyOptimizerTabContent.kt`.
- Precision Quant Terminal UI: `presentation/components/TerminalPrimitives.kt`, `presentation/components/QuantGlossary.kt` (`QuantHelpButton` / `QuantExplainerSheet`).

## Chart, Studies & WebView
- `java/com/schwabquant/app/presentation/market/chart/ChartRenderPipeline.kt` (`render()`, `renderLegendForCrosshair()`), `StudyWorkspaceManager.kt` (cached placement, 3-lower-pane cap).
- `java/com/schwabquant/app/core/quant/studies/QuickToggleStudies.kt`, `ToSStudyEngine.kt`, `assets/charts/chart_host.html` (generic study path; 7 legacy JS series deleted).

## Order Execution & Shadow Firewall
- `java/com/schwabquant/app/domain/model/ExecutionAccount.kt`, `domain/usecase/ExecutionDomainFirewall.kt`, `OrderSubmissionCoordinator.kt` (`OrderReviewState`/`SealedOrderReview`), `WorkingOrderConflictDetector.kt` (shared w/ Sentinel).
- Thin `presentation/sentinel/OrderTicketViewModel.kt` (`BiometricPrompt`) & `data/repository/OrderRepositoryImpl.kt`.

## thinkScript MTF Engine
- `java/com/schwabquant/app/core/quant/thinkscript/ThinkScriptEngine.kt` (`CompiledThinkScript`, `SecondaryBarSource`), `ThinkScriptConstantFolder.kt`, `ThinkScriptEvaluator.kt`, `ThinkScriptDependencyAnalyzer.kt`, `ThinkScriptBarResampler.kt`.
- Thin `java/com/schwabquant/app/data/repository/ThinkScriptExecutionCoordinator.kt` (`SchwabBarAdapter`).

## 24/5 Sentinel Daemon
- `java/com/schwabquant/app/service/SentinelSessionController.kt`, `SentinelPlatformAdapter.kt`, `ShadowReplaySimulator.kt`.
- Thin `SentinelForegroundService.kt`, `SentinelRuntimeCoordinator.kt` (`SentinelChandelierSink`), `SentinelChandelierCoordinator.kt`, `domain/usecase/SentinelExecutionStateMachine.kt`.

## Institutional Short-DTE Options Engine
- `java/com/schwabquant/app/core/quant/shortdte/` — `ShortDteStrategyEvaluator.kt`, `ShortDteLayer1RegimeEngine.kt`, `ShortDteLayer2SignalEngine.kt`, `ShortDteLayer3ExecutionEngine.kt`, `ShortDtePositionLifecycleEngine.kt` (`ShortDteOrderDraftBuilder`, `ShortDteOccRootValidator`), `InstitutionalShortDteConfig.kt`, `ShortDtePresetCatalog.kt`, `ShortDteTradingCalendar.kt`, `ShortDteRuntimePayloadModels.kt` (R8-covered by `proguard-rules.pro:95-96`).
- `java/com/schwabquant/app/core/security/ShortDteLiveLeaseManager.kt` — RAM-only per-session biometric `ShortDteLiveExecutionLease` bound to `(accountHash, profileId, configSha256, 16:15:00 ET)` via `MessageDigest.isEqual` (never persisted to disk/DataStore/Room).
- `java/com/schwabquant/app/domain/repository/ShortDteConfigRepository.kt` & `data/repository/ShortDteConfigRepositoryImpl.kt` — atomic `filesDir/short_dte_strategy_profiles.json` persistence (2 MB cap, `.tmp` + `fd.sync()` + `ATOMIC_MOVE`).
- `java/com/schwabquant/app/data/repository/ShortDteRuntimeStore.kt` — atomic mode-partitioned `filesDir/short_dte_runtime_state.json` persistence (2 MB cap, `.tmp` + `fd.sync()` + `ATOMIC_MOVE`, durable `PersistedShortDteLifecycleOrder` tracking, omits `liveArmed`).
- `java/com/schwabquant/app/service/ShortDteSentinelCoordinator.kt` — 24/5 Short-DTE background polling (drain-safe `pollSleepJob`/`pollingGeneration`, non-canceling coalesced `scheduleQuoteEval`, serialized `persistMutex`), quote-driven terminal-only anti-chase & runner monitor, pre-exit conflict cleanup, fail-closed `PendingShortDteEscalation` routing (`NavRoutes.SHORT_DTE_DESK` with domain-aligned `replacePriorOrderId` + `isEscalatedReprice = true`), and `ShortDteArmingStatus` (`DISARMED` / `SHADOW_AUTO` / `LIVE_LEASED`) wired into `SentinelSessionController`, `SentinelRuntimeCoordinator`, `SentinelForegroundService`, `ShortDteDeskViewModel`, `DashboardViewModel`, and `SentinelViewModel`.
- `java/com/schwabquant/app/presentation/shortdte/ShortDteDeskViewModel.kt`, `ShortDteDeskScreen.kt`, `ShortDteBacktestTabContent.kt`, `ShortDteGuideTabContent.kt`, `ShortDteParamHelpComponents.kt`, `ShortDteConfigLabContent.kt`, `ShortDteGuidedFormState.kt`, `ShortDteDeskUiState.kt`, `presentation/components/ShortDteLaunchCard.kt` — mode-isolated 5-tab Short-DTE Strategy Desk (`Live Desk`, `Runners & Risk`, `Config & JSON Lab`, `Backtest`, `Guide` + top-bar `MenuBook`) wired via `NavRoutes.SHORT_DTE_DESK` in `MainScaffold.kt` with fail-closed `LIVE` staging into global `OrderTicketSheet`.
- `java/com/schwabquant/app/core/quant/shortdte/guide/` — `ShortDteUserGuideCatalog.kt`, `ShortDteGuideSettingsData.kt`, `ShortDteGuideRiskSettingsData.kt`, `ShortDteGuideGlossaryData.kt` (pure-JVM 6-chapter `Config 9` walkthrough, 26-entry quant glossary, searchable reference for 100% of `@SerialName` keys across all 10 config classes).
- `java/com/schwabquant/app/core/quant/shortdte/backtest/` — `ShortDteBacktestModels.kt` (`@Serializable`, R8-covered by `proguard-rules.pro:95-96`), `CausalSyntheticChainGenerator.kt`, `HistoricalChainCsvParser.kt` (150 MB streaming cap + 8M-char single-shard cap + strict ISO/ET/quote-ratio/OCC validation), `ShortDteBacktestChainPort.kt` (causal same-session `<= 600s` LRU shard port + synthetic fallback), `ShortDteBacktestRunner.kt` (pure-JVM chronological 5m RTH simulator, causal EOD MTM equity/DD/Sharpe, A/B vs `Config 9`, strict zero-order execution firewall).
- `java/com/schwabquant/app/domain/repository/ShortDteBacktestDataRepository.kt` & `data/repository/ShortDteBacktestDataRepositoryImpl.kt` — 30-day chunked Schwab 5m history cache (`TokenBucketRateLimiter`, signed `$TICK`, 8 MB/file atomic writes, `LIVE` fail-closed, `SHADOW`-only uncached `DEMO_SYNTHETIC`) + sandbox-contained `chainsDir` shard store (`64 MB` incremental oldest-first eviction).

## Retired / Deleted Legacy Classes (Do Not Search For)
- `ChartIndicatorCalculator` / `ChartIndicatorBundle` -> `ToSStudyEngine` + `QuickToggleStudies`.
- `ChartBridgePayloadBuilder` / `ChartStudiesBridgeMapper` / `ChartLegendInput` -> `ChartRenderPipeline`.
- `presentation/dashboard/OptimalShortCallSheet.kt` -> `presentation/components/OptimalShortCallSheet.kt` + `OptimalShortCallSheetState.kt`.
- `SentinelForegroundService` 7 static test-only helpers -> `SentinelSessionController` + `SentinelPlatformAdapter` tests.
