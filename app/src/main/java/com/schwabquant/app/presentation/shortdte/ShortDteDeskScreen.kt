package com.schwabquant.app.presentation.shortdte

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.components.TerminalCard
import com.schwabquant.app.presentation.components.TerminalMetricTile
import com.schwabquant.app.presentation.components.TerminalSectionHeader
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ShortDteDeskScreen(
    onNavigateBack: () -> Unit,
    onOpenMarketDetail: (String) -> Unit,
    viewModel: ShortDteDeskViewModel = hiltViewModel()
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val colors = SchwabQuantTheme.colors

    Column(modifier = Modifier.fillMaxSize()) {
        // Header bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onNavigateBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back"
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Short-DTE Strategy Desk",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = state.activeProfile.name,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TelemetryPill(
                        text = if (state.executionMode == ExecutionMode.LIVE) "LIVE" else "SHADOW",
                        color = if (state.executionMode == ExecutionMode.LIVE) colors.loss else colors.warning,
                        showDot = true
                    )
                }

                // Symbol selector + quick actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        state.activeProfile.config.primarySymbols.forEach { sym ->
                            val clean = sym.trim().uppercase(Locale.US)
                            FilterChip(
                                selected = state.selectedSymbol.equals(clean, ignoreCase = true),
                                onClick = { viewModel.selectSymbol(clean) },
                                label = { Text(clean) }
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        OutlinedButton(
                            onClick = { onOpenMarketDetail(state.selectedSymbol) },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ShowChart,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Chart")
                        }
                        Button(
                            onClick = { viewModel.evaluateSelectedSymbol(forceRefresh = true) },
                            enabled = !state.isEvaluating,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                        ) {
                            if (state.isEvaluating) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(14.dp),
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Evaluate")
                        }
                    }
                }
            }
        }

        // 3-Tab navigation
        PrimaryTabRow(
            selectedTabIndex = state.selectedTab.ordinal
        ) {
            ShortDteDeskTab.entries.forEach { tab ->
                Tab(
                    selected = state.selectedTab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    text = {
                        Text(
                            text = tab.label,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            state.errorMessage?.let { msg ->
                item(key = "error_banner") {
                    StatusBanner(
                        message = msg,
                        accent = colors.loss,
                        onDismiss = viewModel::clearBanners
                    )
                }
            }
            state.statusMessage?.let { msg ->
                item(key = "status_banner") {
                    StatusBanner(
                        message = msg,
                        accent = colors.profit,
                        onDismiss = viewModel::clearBanners
                    )
                }
            }

            when (state.selectedTab) {
                ShortDteDeskTab.LIVE_DESK -> {
                    item(key = "live_desk_content") {
                        LiveDeskContent(
                            state = state,
                            onEvaluate = { viewModel.evaluateSelectedSymbol(forceRefresh = true) },
                            onStageEntry = viewModel::stageEntryOrder,
                            onTrackPlan = { viewModel.trackPositionFromCurrentPlan() }
                        )
                    }
                }

                ShortDteDeskTab.RUNNERS_AND_RISK -> {
                    item(key = "session_risk_card") {
                        SessionRiskCard(
                            risk = state.sessionRisk,
                            onReset = viewModel::resetSessionRiskTracker
                        )
                    }
                    if (state.openPositions.isEmpty()) {
                        item(key = "empty_runners") {
                            TerminalCard {
                                Text(
                                    text = "No open Short-DTE runners tracked in ${state.executionMode.name} mode.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    text = "Evaluate a cycle on Live Desk and tap \"Track as Open Runner\" to monitor stops, T1/T2 scaling, and free-spread runner locks.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        items(
                            items = state.openPositions,
                            key = { it.position.tradeId }
                        ) { item ->
                            OpenRunnerCard(
                                item = item,
                                stagingBlockedReason = state.stagingBlockedReason,
                                onStageScaleOut = { viewModel.stageScaleOutOrder(item.position.tradeId) },
                                onStageFlatten = { viewModel.stageFlattenOrder(item.position.tradeId) },
                                onStageRunnerLock = { viewModel.stageRunnerLockOrder(item.position.tradeId) },
                                onRecordScaleOutFill = { viewModel.recordScaleOutFill(item.position.tradeId) },
                                onRecordRunnerLockFill = { viewModel.recordRunnerLockFill(item.position.tradeId) },
                                onCloseStop = {
                                    viewModel.closeTrackedPosition(item.position.tradeId, isFullStop = true)
                                },
                                onCloseExit = {
                                    viewModel.closeTrackedPosition(item.position.tradeId, isFullStop = false)
                                }
                            )
                        }
                    }
                }

                ShortDteDeskTab.CONFIG_LAB -> {
                    item(key = "config_lab") {
                        ShortDteConfigLabContent(
                            state = state,
                            onSelectProfile = viewModel::selectProfile,
                            onDeleteCustomProfile = viewModel::deleteCustomProfile,
                            onResetBuiltIns = viewModel::resetBuiltInPresets,
                            onUpdateCustomName = viewModel::updateCustomProfileName,
                            onUpdateGuidedForm = viewModel::updateGuidedForm,
                            onSaveGuidedForm = viewModel::saveGuidedForm,
                            onUpdateRawJson = viewModel::updateRawJsonText,
                            onReloadRawJson = viewModel::reloadRawJsonFromActive,
                            onExportJson = viewModel::exportActiveProfileJson,
                            onImportRawJson = viewModel::importRawJson
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LiveDeskContent(
    state: ShortDteDeskUiState,
    onEvaluate: () -> Unit,
    onStageEntry: () -> Unit,
    onTrackPlan: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val snapshot = state.snapshot

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        if (snapshot == null) {
            TerminalCard {
                TerminalSectionHeader(
                    eyebrow = "MODE-ISOLATED TELEMETRY",
                    title = "No Evaluated Cycle Yet",
                    subtitle = "Tap Evaluate Cycle to run Layer 1 Regime, Layer 2 Signals, and Layer 3 Option Planning strictly in ${state.executionMode.name} mode."
                )
                Button(
                    onClick = onEvaluate,
                    enabled = !state.isEvaluating,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (state.isEvaluating) "Evaluating…" else "Evaluate Cycle")
                }
            }
            return
        }

        val eval = snapshot.evaluation

        // Origin telemetry pills
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OriginPill("5m", snapshot.primaryCandlesOrigin)
            OriginPill("Chain", snapshot.optionChainOrigin)
            snapshot.pairedCandlesOrigin?.let { OriginPill("Paired", it) }
            snapshot.vixCandlesOrigin?.let { OriginPill("VIX", it) }
            snapshot.tickCandlesOrigin?.let { OriginPill("TICK", it) }
        }

        // Layer 1 Regime Card
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.primary) {
            TerminalSectionHeader(
                eyebrow = "LAYER 1 · REGIME & GATES",
                title = "${eval.symbol} @ \$${fmt2(snapshot.spotPrice)}",
                subtitle = eval.gexState.regime.name,
                trailing = {
                    TelemetryPill(
                        text = eval.timeGate.window.name,
                        color = if (eval.timeGate.entriesAllowed) colors.profit else colors.warning
                    )
                }
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TerminalMetricTile(
                    label = "Net GEX",
                    value = fmtCompact(eval.gexState.totalGex),
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "Gamma Flip",
                    value = eval.gexState.gammaFlip?.let { "\$${fmt2(it)}" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "1D EM",
                    value = "\$${fmt2(eval.em1DayDollars)}",
                    modifier = Modifier.weight(1f)
                )
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TerminalMetricTile(
                    label = "Call Wall",
                    value = eval.gexState.callWall?.let { "\$${fmt2(it)}" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "Put Wall",
                    value = eval.gexState.putWall?.let { "\$${fmt2(it)}" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "\$VIX / VWAP",
                    value = "${eval.vixClose?.let(::fmt2) ?: "—"} / ${eval.vixVwap?.let(::fmt2) ?: "—"}",
                    hint = eval.vixVwapMode.name,
                    modifier = Modifier.weight(1f)
                )
            }
            if (eval.calendarGate.activeReasons.isNotEmpty() || eval.calendarGate.postCatalystObserveOnly ||
                eval.calendarGate.prohibitOvernight0To2Dte || eval.calendarGate.opexPinGateActive
            ) {
                Text(
                    text = "Calendar Gate: " + eval.calendarGate.activeReasons.joinToString(", ").ifBlank {
                        "Observe=${eval.calendarGate.postCatalystObserveOnly} " +
                            "NoOvernight=${eval.calendarGate.prohibitOvernight0To2Dte} " +
                            "OpEx=${eval.calendarGate.opexPinGateActive}"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warning
                )
            }
        }

        // Layer 2 Signals Card
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.secondary) {
            TerminalSectionHeader(
                eyebrow = "LAYER 2 · SIGNALS & INTERNALS",
                title = eval.selectedSignal?.let { "${it.setupType.name} (${it.direction.name})" } ?: "No Triggered Setup"
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TerminalMetricTile(
                    label = "\$TICK Close",
                    value = snapshot.latestTickClose?.let(::fmt0) ?: "—",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "5m RVOL",
                    value = snapshot.latestRvol5m?.let { "${fmt2(it)}x" } ?: "—",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "Signals",
                    value = eval.emittedSignals.size.toString(),
                    modifier = Modifier.weight(1f)
                )
            }
            eval.selectedSignal?.let { sig ->
                Text(
                    text = "Ref: ${sig.referenceLevelName} @ \$${fmt2(sig.referenceLevelPrice)} · Invalidation \$${fmt2(sig.chartInvalidationLevel)}",
                    style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace)
                )
            }
            if (eval.rejectReasons.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    eval.rejectReasons.forEach { reason ->
                        TelemetryPill(text = reason, color = colors.loss)
                    }
                }
            }
        }

        // Layer 3 Volume Profile & Option Plan Card
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.tertiary) {
            TerminalSectionHeader(
                eyebrow = "LAYER 3 · PLAN & SIZING",
                title = eval.optionPlan?.let {
                    "${it.executionSymbol} ${it.positionSpec.structure.name}"
                } ?: "No Executable Option Plan"
            )
            eval.targetLadder?.let { ladder ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TerminalMetricTile(label = "T1", value = "\$${fmt2(ladder.t1)}", modifier = Modifier.weight(1f))
                    TerminalMetricTile(label = "T2", value = "\$${fmt2(ladder.t2)}", modifier = Modifier.weight(1f))
                    TerminalMetricTile(label = "Runner", value = "\$${fmt2(ladder.runner)}", modifier = Modifier.weight(1f))
                }
                Text(
                    text = "Driver: ${ladder.driverTag.name} · z=${fmt2(ladder.t1ZScore)} · WallMagnet=${ladder.hasGexWallMagnet}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            eval.optionPlan?.let { plan ->
                Text(
                    text = "DTE: ${plan.dteCalendar} (${plan.dteTier.serialKey}) · Limit: \$${fmt2(plan.entryLimitPrice)} · Δ=${fmt2(plan.positionSpec.entryDelta)}",
                    style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace)
                )
                plan.positionSpec.legs.forEach { leg ->
                    Text(
                        text = "${leg.side.name} ${leg.contract.symbol.trim()} (Bid \$${fmt2(leg.contract.bid)} / Ask \$${fmt2(leg.contract.ask)})",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            eval.sizingDecision?.let { sizing ->
                Text(
                    text = "Sizing: ${sizing.contracts} contract(s) · Alloc ${fmt2(sizing.allocPct * 100.0)}% · Max Debit \$${fmt2(sizing.maxDebitUsd)} (${sizing.reason})",
                    style = MaterialTheme.typography.bodySmall
                )
            }

            val draftAvailable = eval.orderDraft != null
            val canStage = draftAvailable && state.stagingBlockedReason == null
            Button(
                onClick = onStageEntry,
                enabled = canStage,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Stage Order in Ticket")
            }
            if (!canStage) {
                Text(
                    text = state.stagingBlockedReason
                        ?: if (!draftAvailable) "Staging disabled: no validated OrderDraft for this cycle." else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.loss
                )
            }
            if (eval.optionPlan != null) {
                OutlinedButton(
                    onClick = onTrackPlan,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Track as Open Runner")
                }
            }
        }
    }
}

@Composable
private fun SessionRiskCard(
    risk: ShortDteSessionRiskUi,
    onReset: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val halted = risk.isPutHalted || risk.isCallHalted
    TerminalCard(accentRailColor = if (halted) colors.loss else colors.profit) {
        TerminalSectionHeader(
            eyebrow = "SESSION CIRCUIT BREAKER",
            title = "ET Session ${risk.sessionDateEt}",
            trailing = {
                TelemetryPill(
                    text = if (halted) "HALTED" else "ACTIVE",
                    color = if (halted) colors.loss else colors.profit,
                    showDot = true
                )
            }
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Consec Stops",
                value = "${risk.consecutiveFullStops}/${risk.maxConsecutiveStops}",
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Call Stops",
                value = "${risk.callFullStopsToday}/${risk.maxCallStopsPerDay}",
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Daily P&L",
                value = "\$${fmt2(risk.dailyRealizedPnlUsd)}",
                hint = "Limit \$${fmt2(risk.dailyDrawdownLimitUsd)}",
                valueColor = if (risk.dailyRealizedPnlUsd < 0.0) colors.loss else colors.profit,
                modifier = Modifier.weight(1f)
            )
        }
        risk.haltReason?.let {
            Text(text = it, style = MaterialTheme.typography.bodySmall, color = colors.loss)
        }
        OutlinedButton(onClick = onReset, modifier = Modifier.fillMaxWidth()) {
            Text("Reset Session Risk Tracker")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenRunnerCard(
    item: ShortDteTrackedPositionUi,
    stagingBlockedReason: String?,
    onStageScaleOut: () -> Unit,
    onStageFlatten: () -> Unit,
    onStageRunnerLock: () -> Unit,
    onRecordScaleOutFill: () -> Unit,
    onRecordRunnerLockFill: () -> Unit,
    onCloseStop: () -> Unit,
    onCloseExit: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val pos = item.position
    val canStageBase = stagingBlockedReason == null

    TerminalCard(accentRailColor = MaterialTheme.colorScheme.primary) {
        TerminalSectionHeader(
            eyebrow = "${pos.symbol} · ${pos.direction.name}",
            title = "${pos.remainingContracts}/${pos.initialContracts}x ${pos.longOptionSymbol.trim()}",
            subtitle = "Entry \$${fmt2(pos.entryFillPrice)} · Mark \$${item.latestMarkMid?.let(::fmt2) ?: "—"} · Bid \$${item.latestBid?.let(::fmt2) ?: "—"}"
        )
        pos.shortOptionSymbol?.let { shortOcc ->
            Text(
                text = "Short Leg: ${shortOcc.trim()} (Locked Credit \$${fmt2(pos.lockedShortCreditPerShare)})",
                style = SchwabQuantTheme.numericTypography.greekValue,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(label = "MFE", value = "${fmt2(pos.mfePct * 100.0)}%", modifier = Modifier.weight(1f))
            TerminalMetricTile(label = "MAE", value = "${fmt2(pos.maePct * 100.0)}%", modifier = Modifier.weight(1f))
            TerminalMetricTile(label = "Invalid", value = "\$${fmt2(pos.chartInvalidationLevel)}", modifier = Modifier.weight(1f))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TelemetryPill(text = if (pos.t1Done) "T1 DONE" else "T1 OPEN", color = if (pos.t1Done) colors.profit else MaterialTheme.colorScheme.onSurfaceVariant)
            TelemetryPill(text = if (pos.t2Done) "T2 DONE" else "T2 OPEN", color = if (pos.t2Done) colors.profit else MaterialTheme.colorScheme.onSurfaceVariant)
            if (pos.breakevenStopActive) TelemetryPill(text = "BE STOP", color = colors.warning)
            if (pos.profitRatchetActive) TelemetryPill(text = "RATCHET", color = colors.profit)
            if (pos.runnerLockActive) TelemetryPill(text = "LOCKED", color = colors.profit)
        }
        item.stopDecision?.takeIf { it.triggered }?.let { stop ->
            Text(
                text = "STOP TRIGGERED: ${stop.layer.name} — ${stop.reason}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.loss
            )
        }

        // 1-Tap Staging actions
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = onStageScaleOut,
                enabled = canStageBase && item.scaleOutDraft != null
            ) {
                Text("Stage Scale-Out")
            }
            Button(
                onClick = onStageFlatten,
                enabled = canStageBase && item.flattenDraft != null
            ) {
                Text("Stage Stop Flatten")
            }
            Button(
                onClick = onStageRunnerLock,
                enabled = canStageBase && item.runnerLockDraft != null
            ) {
                Text("Stage Runner Lock")
            }
        }

        // Post-fill transition controls
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(
                onClick = onRecordScaleOutFill,
                enabled = item.scaleAction != null
            ) {
                Text("Record Scale-Out Fill")
            }
            OutlinedButton(
                onClick = onRecordRunnerLockFill,
                enabled = item.runnerLockOrder != null
            ) {
                Text("Record Runner-Lock Fill")
            }
            OutlinedButton(onClick = onCloseStop) {
                Text("Close / Record Stop")
            }
            OutlinedButton(onClick = onCloseExit) {
                Text("Close / Record Exit")
            }
        }
    }
}

@Composable
private fun OriginPill(label: String, origin: MarketDataOrigin) {
    val colors = SchwabQuantTheme.colors
    val color = if (origin == MarketDataOrigin.LIVE) colors.profit else colors.warning
    TelemetryPill(text = "$label:${origin.name}", color = color)
}

@Composable
private fun StatusBanner(
    message: String,
    accent: androidx.compose.ui.graphics.Color,
    onDismiss: () -> Unit
) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = accent.copy(alpha = 0.12f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = accent,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onDismiss) {
                Icon(Icons.Filled.Close, contentDescription = "Dismiss", modifier = Modifier.size(16.dp), tint = accent)
            }
        }
    }
}

private fun fmt0(value: Double): String = String.format(Locale.US, "%.0f", value)
private fun fmt2(value: Double): String = String.format(Locale.US, "%.2f", value)
private fun fmtCompact(value: Double): String {
    val absVal = kotlin.math.abs(value)
    return when {
        absVal >= 1_000_000_000.0 -> String.format(Locale.US, "%.2fB", value / 1_000_000_000.0)
        absVal >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", value / 1_000_000.0)
        absVal >= 1_000.0 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
        else -> fmt2(value)
    }
}
