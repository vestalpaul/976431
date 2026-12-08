package com.schwabquant.app.presentation.market

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddShoppingCart
import androidx.compose.material.icons.filled.Newspaper
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.schwabquant.app.domain.model.SentinelRuleType
import com.schwabquant.app.presentation.components.ChartTimezonePickerSheet
import com.schwabquant.app.presentation.dashboard.OptimalShortCallModalSheet
import com.schwabquant.app.presentation.market.chain.OptionsChainTabContent
import com.schwabquant.app.presentation.market.chart.ChartTabContent
import com.schwabquant.app.presentation.market.chart.StudiesManagerSheet
import com.schwabquant.app.presentation.market.news.ChartNewsSheet
import com.schwabquant.app.presentation.market.optimizer.StrategyOptimizerTabContent
import com.schwabquant.app.presentation.market.signals.SignalsTabContent
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarketDetailScreen(
    onNavigateBack: () -> Unit,
    isChartFullscreen: Boolean = false,
    onToggleChartFullscreen: () -> Unit = {},
    onExitChartFullscreen: () -> Unit = {},
    onLandscapeCompactChanged: (Boolean) -> Unit = {},
    viewModel: MarketDetailViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val lifecycleOwner = LocalLifecycleOwner.current
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var showTickerSearch by rememberSaveable { mutableStateOf(false) }
    var showAddSentinelDialog by rememberSaveable { mutableStateOf(false) }
    var showChartTimezoneSheet by rememberSaveable { mutableStateOf(false) }
    var showStudiesManagerSheet by rememberSaveable { mutableStateOf(false) }
    var showNewsSheet by rememberSaveable { mutableStateOf(false) }
    var isForcedLandscape by rememberSaveable { mutableStateOf(false) }
    var landscapeCompactDismissed by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(isLandscape) {
        if (!isLandscape) {
            landscapeCompactDismissed = false
        }
    }

    val isCompactChartMode = state.activeTab == MarketDetailTab.CHART &&
        (isChartFullscreen || (isLandscape && !landscapeCompactDismissed))

    LaunchedEffect(isCompactChartMode, isLandscape) {
        onLandscapeCompactChanged(isCompactChartMode && isLandscape)
    }

    LaunchedEffect(state.activeTab, isChartFullscreen) {
        if (state.activeTab != MarketDetailTab.CHART && isChartFullscreen) {
            onExitChartFullscreen()
        }
    }

    BackHandler(enabled = isChartFullscreen || isForcedLandscape) {
        onExitChartFullscreen()
        if (isForcedLandscape) {
            isForcedLandscape = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    DisposableEffect(activity) {
        onDispose {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            onExitChartFullscreen()
            onLandscapeCompactChanged(false)
        }
    }

    val onToggleRotate: () -> Unit = {
        if (isForcedLandscape) {
            isForcedLandscape = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        } else {
            isForcedLandscape = true
            landscapeCompactDismissed = false
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    val onToggleFullscreen: () -> Unit = {
        if (isCompactChartMode) {
            onExitChartFullscreen()
            if (isForcedLandscape) {
                isForcedLandscape = false
                activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            } else if (isLandscape) {
                landscapeCompactDismissed = true
            }
        } else {
            landscapeCompactDismissed = false
            onToggleChartFullscreen()
        }
    }

    DisposableEffect(lifecycleOwner, viewModel) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> viewModel.onScreenResumed()
                Lifecycle.Event.ON_STOP -> viewModel.onScreenPaused()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.onScreenPaused()
        }
    }

    LaunchedEffect(state.snackbarMessage) {
        val msg = state.snackbarMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.consumeSnackbar()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = if (isCompactChartMode) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets
    ) { scaffoldPadding ->
        val rootModifier = when {
            isCompactChartMode -> Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
            isLandscape -> Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
                .displayCutoutPadding()
            else -> Modifier
                .fillMaxSize()
                .padding(scaffoldPadding)
        }
        Column(modifier = rootModifier) {
            if (!isCompactChartMode) {
                // 1. Header Bar: Back + Ticker + Spot + Change + Vol Rank + Shortcuts
                MarketDetailHeader(
                    state = state,
                    onBack = onNavigateBack,
                    onSearchTicker = { showTickerSearch = true },
                    onOpenNews = {
                        showNewsSheet = true
                        viewModel.loadNewsForCurrentSymbol(forceRefresh = false)
                    },
                    onRefresh = viewModel::refreshAll,
                    onTradeStock = viewModel::stageEquityOrder,
                    onAddSentinelStop = { showAddSentinelDialog = true }
                )

                // 2. 4-Tab Segmented Switcher
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp)
                ) {
                    MarketDetailTab.entries.forEachIndexed { idx, tab ->
                        SegmentedButton(
                            selected = state.activeTab == tab,
                            onClick = { viewModel.selectTab(tab) },
                            shape = SegmentedButtonDefaults.itemShape(
                                index = idx,
                                count = MarketDetailTab.entries.size
                            ),
                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                            icon = {},
                            label = {
                                Text(
                                    text = tab.label,
                                    style = MaterialTheme.typography.labelMedium,
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        )
                    }
                }

                HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)
            }

            // 3. Active Tab Content
            when (state.activeTab) {
                MarketDetailTab.CHART -> ChartTabContent(
                    state = state,
                    isCompactMode = isCompactChartMode,
                    isLandscape = isLandscape || isForcedLandscape,
                    onSelectTimeframe = viewModel::selectTimeframe,
                    onToggleEma9 = viewModel::toggleEma9,
                    onToggleEma21 = viewModel::toggleEma21,
                    onToggleSma50 = viewModel::toggleSma50,
                    onToggleSma200 = viewModel::toggleSma200,
                    onToggleRma = viewModel::toggleRma,
                    onToggleVwap = viewModel::toggleVwap,
                    onCycleRsiMode = viewModel::cycleRsiMode,
                    onToggleAnalyzerZones = viewModel::toggleAnalyzerZones,
                    onToggleAnalyzerAvwap = viewModel::toggleAnalyzerAvwap,
                    onToggleAnalyzerLevels = viewModel::toggleAnalyzerLevels,
                    onToggleChandelierStop = viewModel::toggleChandelierStop,
                    onOpenTimezonePicker = { showChartTimezoneSheet = true },
                    onOpenStudiesManager = { showStudiesManagerSheet = true },
                    onToggleFullscreen = onToggleFullscreen,
                    onToggleRotate = onToggleRotate,
                    onClearStrategyOverlay = viewModel::clearStrategyOverlay,
                    onCrosshairTelemetry = viewModel::updateCrosshair,
                    modifier = Modifier.weight(1f)
                )
                MarketDetailTab.OPTIONS_CHAIN -> OptionsChainTabContent(
                    state = state,
                    onSelectStrikeWindow = viewModel::selectStrikeWindow,
                    onSelectColumnPreset = viewModel::selectColumnPreset,
                    onToggleExpiration = viewModel::toggleExpirationExpanded,
                    onToggleSpreadBuilder = viewModel::setSpreadBuilderEnabled,
                    onQuoteTapped = viewModel::onChainQuoteTapped,
                    onClearSpread = viewModel::clearSpreadSelection,
                    onStageSpread = viewModel::stageAssembledSpread,
                    modifier = Modifier.weight(1f)
                )
                MarketDetailTab.OPTIMIZER -> StrategyOptimizerTabContent(
                    state = state,
                    onSelectRiskProfile = viewModel::selectRiskProfile,
                    onSelectCapitalPreset = viewModel::selectCapitalPreset,
                    onStageOrder = viewModel::stageOptimizerCandidate,
                    onInspectOnChain = viewModel::inspectOptimizerCandidateOnChain,
                    onPreviewOnChart = viewModel::previewOptimizerCandidateOnChart,
                    onDeepAnalysisSingle = viewModel::handoffSingleStrategyToGemini,
                    onDeepAnalysisAllSeven = viewModel::handoffAllSevenToGemini,
                    onOpenHeldLeapsFinder = viewModel::openHeldLeapsShortCallFinder,
                    modifier = Modifier.weight(1f)
                )
                MarketDetailTab.SIGNALS -> SignalsTabContent(
                    state = state,
                    onRetry = viewModel::retrySignals,
                    onCsvExportResult = viewModel::showSignalsMessage,
                    onSelectChandelierAnchorMode = viewModel::setChandelierAnchorMode,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    if (showTickerSearch) {
        TickerPickerSheet(
            onDismiss = { showTickerSearch = false },
            onSelectTicker = { selected -> viewModel.switchTicker(selected) }
        )
    }

    if (showAddSentinelDialog) {
        val context = LocalContext.current
        QuickSentinelRuleDialog(
            state = state,
            onDismiss = { showAddSentinelDialog = false },
            onConfirm = { type, price, qty ->
                viewModel.addQuickSentinelRule(type, price, qty, context)
                showAddSentinelDialog = false
            }
        )
    }

    state.shortCallFinderState?.let { finderState ->
        OptimalShortCallModalSheet(
            state = finderState,
            onUpdateFilter = viewModel::updateShortCallFilter,
            onRetry = viewModel::openHeldLeapsShortCallFinder,
            onStageCandidate = viewModel::stageOptimalShortCall,
            onCopyAiPacket = viewModel::copyShortCallAiPacket,
            onDismiss = viewModel::dismissOptimalShortCallFinder
        )
    }

    if (showChartTimezoneSheet) {
        ChartTimezonePickerSheet(
            selectedOption = state.chartTimezone,
            onSelectTimezone = viewModel::setChartTimezone,
            onDismiss = { showChartTimezoneSheet = false }
        )
    }

    if (showStudiesManagerSheet) {
        StudiesManagerSheet(
            studySets = state.studySets,
            activeStudySetId = state.activeStudySetId,
            activeStudies = state.activeStudies,
            isIntradayTimeframe = state.timeframe.isIntraday,
            customScripts = state.customThinkScriptStudies,
            customScriptDiagnosticsById = state.customStudyDiagnosticsById,
            customLowerPaneCapWarning = state.customLowerPaneCapWarning,
            onSelectStudySet = viewModel::selectStudySet,
            onSaveCurrentSet = viewModel::saveCurrentStudySet,
            onSaveStudySetAs = viewModel::saveStudySetAs,
            onDeleteStudySet = viewModel::deleteStudySet,
            onResetStudySets = viewModel::resetStudySetsToDefaults,
            onAddStudy = viewModel::addStudy,
            onToggleStudyEnabled = viewModel::toggleStudyEnabled,
            onUpdateStudy = viewModel::updateStudyInstance,
            onRemoveStudy = viewModel::removeStudy,
            onValidateCustomScript = viewModel::validateThinkScript,
            onSaveCustomScript = viewModel::saveCustomThinkScriptStudy,
            onToggleCustomScriptEnabled = viewModel::toggleCustomThinkScriptStudy,
            onDeleteCustomScript = viewModel::deleteCustomThinkScriptStudy,
            onImportCustomScript = viewModel::importCustomThinkScript,
            onCustomScriptMessage = viewModel::showCustomScriptMessage,
            onDismiss = { showStudiesManagerSheet = false }
        )
    }

    if (showNewsSheet) {
        ChartNewsSheet(
            symbol = state.symbol,
            newsFeed = state.newsFeed,
            isLoading = state.isLoadingNews,
            errorMessage = state.newsErrorMessage,
            chartTimezone = state.chartTimezone,
            onRefresh = { viewModel.loadNewsForCurrentSymbol(forceRefresh = true) },
            onInvalidUrlBlocked = { msg -> viewModel.showSignalsMessage(msg) },
            onDismiss = { showNewsSheet = false }
        )
    }
}

@Composable
private fun MarketDetailHeader(
    state: MarketDetailUiState,
    onBack: () -> Unit,
    onSearchTicker: () -> Unit,
    onOpenNews: () -> Unit,
    onRefresh: () -> Unit,
    onTradeStock: () -> Unit,
    onAddSentinelStop: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val chgDollar = state.dayChangeDollar
    val chgPct = state.dayChangePct
    val chgColor = when {
        chgDollar == null -> MaterialTheme.colorScheme.onSurfaceVariant
        chgDollar >= 0.0 -> colors.profit
        else -> colors.loss
    }

    Surface(color = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                        modifier = Modifier.size(20.dp)
                    )
                }
                Text(
                    text = state.symbol,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp)
                )
                IconButton(
                    onClick = onSearchTicker,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = "Switch Ticker",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onOpenNews,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Newspaper,
                        contentDescription = "Market News",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.Refresh,
                        contentDescription = "Refresh",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onTradeStock,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AddShoppingCart,
                        contentDescription = "Trade Stock",
                        modifier = Modifier.size(20.dp)
                    )
                }
                IconButton(
                    onClick = onAddSentinelStop,
                    modifier = Modifier.size(36.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Shield,
                        contentDescription = "Add Sentinel Stop",
                        modifier = Modifier.size(20.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (state.spotPrice > 0.0) {
                    Text(
                        text = "$${fmt2(state.spotPrice)}",
                        style = SchwabQuantTheme.numericTypography.priceMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                if (chgDollar != null && chgPct != null) {
                    val sign = if (chgDollar >= 0.0) "+" else "-"
                    Text(
                        text = "${sign}$${fmt2(kotlin.math.abs(chgDollar))} (${sign}${fmt2(kotlin.math.abs(chgPct))}%)",
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = chgColor,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                }
                state.volRank52w?.let { vr ->
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.surfaceElevated,
                        border = BorderStroke(1.dp, colors.borderSubtle)
                    ) {
                        Text(
                            text = "VR ${fmt0(vr)}%",
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                if (state.isShowingDemoData) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.warning.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.65f))
                    ) {
                        Text(
                            text = "DEMO DATA",
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            fontWeight = FontWeight.Bold,
                            color = colors.warning,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSentinelRuleDialog(
    state: MarketDetailUiState,
    onDismiss: () -> Unit,
    onConfirm: (SentinelRuleType, String, String) -> Unit
) {
    val spot = state.spotPrice.takeIf { it > 0.0 } ?: 100.0
    var selectedType by rememberSaveable { mutableStateOf(SentinelRuleType.LONG_STOP_LOSS) }
    var triggerInput by rememberSaveable(spot) {
        mutableStateOf(fmt2(spot * 0.98))
    }
    var qtyInput by rememberSaveable(state.suggestedStopQty) {
        mutableStateOf(state.suggestedStopQty.toString())
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Arm Sentinel Rule (${state.symbol} • ${state.executionMode.name})")
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(
                        SentinelRuleType.LONG_STOP_LOSS,
                        SentinelRuleType.TAKE_PROFIT,
                        SentinelRuleType.OVERNIGHT_PRICE_ALERT
                    ).forEach { type ->
                        FilterChip(
                            selected = selectedType == type,
                            onClick = {
                                selectedType = type
                                val mult = if (type == SentinelRuleType.TAKE_PROFIT) 1.05 else 0.98
                                triggerInput = fmt2(spot * mult)
                            },
                            label = { Text(type.shortTag) }
                        )
                    }
                }
                OutlinedTextField(
                    value = triggerInput,
                    onValueChange = { triggerInput = it },
                    label = { Text("Trigger Price ($)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = qtyInput,
                    onValueChange = { qtyInput = it },
                    label = { Text("Equity Shares Quantity") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.width(2.dp))
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(selectedType, triggerInput, qtyInput) }) {
                Text("Arm Rule")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
