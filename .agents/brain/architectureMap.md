# Architecture Seam Map — SchwabQuantAndroid (`v2.14.1`)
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

## Retired / Deleted Legacy Classes (Do Not Search For)
- `ChartIndicatorCalculator` / `ChartIndicatorBundle` -> `ToSStudyEngine` + `QuickToggleStudies`.
- `ChartBridgePayloadBuilder` / `ChartStudiesBridgeMapper` / `ChartLegendInput` -> `ChartRenderPipeline`.
- `presentation/dashboard/OptimalShortCallSheet.kt` -> `presentation/components/OptimalShortCallSheet.kt` + `OptimalShortCallSheetState.kt`.
- `SentinelForegroundService` 7 static test-only helpers -> `SentinelSessionController` + `SentinelPlatformAdapter` tests.
