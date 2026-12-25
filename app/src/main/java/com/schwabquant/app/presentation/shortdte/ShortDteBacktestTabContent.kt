package com.schwabquant.app.presentation.shortdte

import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.shortdte.OptionStructure
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteAbComparisonDiff
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestChainMode
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestSummary
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestTrade
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteBacktestWindow
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteEquityPoint
import com.schwabquant.app.core.quant.shortdte.backtest.ShortDteStructureAttribution
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.components.TerminalCard
import com.schwabquant.app.presentation.components.TerminalMetricTile
import com.schwabquant.app.presentation.components.TerminalSectionHeader
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

private enum class BacktestTradeFilter(val label: String) {
    ALL("ALL"),
    PUT("PUT"),
    CALL("CALL"),
    SPREAD("SPREAD"),
    SINGLE("SINGLE")
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortDteBacktestTabContent(
    state: ShortDteDeskUiState,
    onUpdateOptions: (
        window: ShortDteBacktestWindow,
        chainMode: ShortDteBacktestChainMode,
        compareVsConfig9: Boolean,
        forceRefreshBars: Boolean
    ) -> Unit,
    onRunBacktest: () -> Unit,
    onCancelBacktest: () -> Unit,
    onImportChainUri: (uriString: String, displayName: String) -> Unit,
    onClearImportedChains: (symbol: String?) -> Unit
) {
    val bt = state.backtest
    val colors = SchwabQuantTheme.colors
    val context = LocalContext.current
    var tradeFilter by remember { mutableStateOf(BacktestTradeFilter.ALL) }
    var expandedTradeId by remember { mutableStateOf<String?>(null) }

    val openDocLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        val displayName = runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && cursor.moveToFirst()) cursor.getString(idx) else null
                }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment ?: "chains.csv"
        onImportChainUri(uri.toString(), displayName)
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Controls Card
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.primary) {
            TerminalSectionHeader(
                eyebrow = "CHRONOLOGICAL 3-LAYER SIMULATOR",
                title = "Backtest Lab",
                subtitle = "Local read-only closed-5m RTH replay · zero live order mutations",
                trailing = {
                    if (bt.evaluatedUsingUnsavedGuidedForm) {
                        TelemetryPill(text = "UNSAVED DRAFT", color = colors.warning)
                    }
                }
            )

            // Window selector
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ShortDteBacktestWindow.entries.forEach { w ->
                    FilterChip(
                        selected = bt.window == w,
                        onClick = {
                            onUpdateOptions(w, bt.chainMode, bt.compareVsConfig9, bt.forceRefreshBars)
                        },
                        enabled = !bt.isRunning,
                        label = { Text("${w.sessions} Sessions (${w.label})") }
                    )
                }
            }

            // Chain mode selector
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ShortDteBacktestChainMode.entries.forEach { cm ->
                    FilterChip(
                        selected = bt.chainMode == cm,
                        onClick = {
                            onUpdateOptions(bt.window, cm, bt.compareVsConfig9, bt.forceRefreshBars)
                        },
                        enabled = !bt.isRunning,
                        label = { Text(cm.label) }
                    )
                }
            }

            // Toggles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Compare A/B vs Config 9",
                    style = MaterialTheme.typography.bodySmall
                )
                Switch(
                    checked = bt.compareVsConfig9,
                    onCheckedChange = { checked ->
                        onUpdateOptions(bt.window, bt.chainMode, checked, bt.forceRefreshBars)
                    },
                    enabled = !bt.isRunning
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Force Refresh Schwab 5m Bars",
                    style = MaterialTheme.typography.bodySmall
                )
                Switch(
                    checked = bt.forceRefreshBars,
                    onCheckedChange = { checked ->
                        onUpdateOptions(bt.window, bt.chainMode, bt.compareVsConfig9, checked)
                    },
                    enabled = !bt.isRunning
                )
            }

            // Historical Chain SAF Import + Coverage
            HorizontalDivider(color = colors.borderSubtle)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        openDocLauncher.launch(
                            arrayOf("text/csv", "text/comma-separated-values", "application/json", "text/plain", "*/*")
                        )
                    },
                    enabled = !bt.isImportingChains && !bt.isRunning
                ) {
                    Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(if (bt.isImportingChains) "Importing…" else "Import Chains CSV/JSON")
                }
                if (bt.importedCoverage.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { onClearImportedChains(null) },
                        enabled = !bt.isImportingChains && !bt.isRunning
                    ) {
                        Icon(Icons.Filled.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Clear Imported")
                    }
                }
            }
            if (bt.importedCoverage.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    bt.importedCoverage.forEach { cov ->
                        val range = if (cov.minDateIso != null && cov.maxDateIso != null) {
                            " ${cov.minDateIso}..${cov.maxDateIso}"
                        } else {
                            ""
                        }
                        TelemetryPill(
                            text = "${cov.symbol}: ${cov.sessionCount}d/${cov.snapshotCount}s$range",
                            color = colors.profit
                        )
                    }
                }
            } else {
                Text(
                    text = "No imported desktop chain shards on device — Causal Synthetic BS pricing will be used.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Run / Cancel button
            if (bt.isRunning) {
                OutlinedButton(
                    onClick = onCancelBacktest,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.loss)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Cancel Backtest")
                }
            } else {
                Button(
                    onClick = onRunBacktest,
                    modifier = Modifier.fillMaxWidth(),
                    enabled = !bt.isImportingChains
                ) {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Run ${bt.window.label} Backtest")
                }
            }

            bt.progress?.let { prog ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinearProgressIndicator(
                        progress = { prog.fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "${prog.stage}${if (prog.detail.isNotBlank()) " · ${prog.detail}" else ""}",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            bt.errorMessage?.let { err ->
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = colors.loss.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.loss,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }
        }

        val comp = bt.result ?: return@Column
        val cand = comp.candidate
        val base = comp.baselineConfig9
        val diff = comp.diffVsConfig9

        // A/B Delta Card
        if (base != null && diff != null) {
            AbDeltaCard(candidate = cand, baseline = base, diff = diff)
        }

        // Equity Curve & Drawdown Chart
        if (cand.equityCurve.isNotEmpty()) {
            EquityAndDrawdownCard(
                candidateCurve = cand.equityCurve,
                baselineCurve = base?.equityCurve.orEmpty(),
                startingEquity = cand.startingEquityUsd
            )
        }

        // Core Tearsheet Card
        TearsheetCard(summary = cand)

        // Structure Attribution Table
        StructureAttributionCard(
            spread = cand.debitSpreadAttribution,
            single = cand.longOptionAttribution
        )

        // Expandable Trade Audit Log
        val filteredTrades = cand.trades.filter { trade ->
            when (tradeFilter) {
                BacktestTradeFilter.ALL -> true
                BacktestTradeFilter.PUT -> trade.direction == TradeDirection.PUT
                BacktestTradeFilter.CALL -> trade.direction == TradeDirection.CALL
                BacktestTradeFilter.SPREAD -> trade.structure == OptionStructure.DEBIT_SPREAD
                BacktestTradeFilter.SINGLE -> trade.structure == OptionStructure.LONG_OPTION
            }
        }
        TerminalCard {
            TerminalSectionHeader(
                eyebrow = "TRADE AUDIT LOG",
                title = "${filteredTrades.size} / ${cand.tradeCount} Trades"
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BacktestTradeFilter.entries.forEach { f ->
                    FilterChip(
                        selected = tradeFilter == f,
                        onClick = { tradeFilter = f },
                        label = { Text(f.label) }
                    )
                }
            }
            if (filteredTrades.isEmpty()) {
                Text(
                    text = "No trades match the selected filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                filteredTrades.forEach { trade ->
                    BacktestTradeRow(
                        trade = trade,
                        expanded = expandedTradeId == trade.tradeId,
                        onToggle = {
                            expandedTradeId = if (expandedTradeId == trade.tradeId) null else trade.tradeId
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun AbDeltaCard(
    candidate: ShortDteBacktestSummary,
    baseline: ShortDteBacktestSummary,
    diff: ShortDteAbComparisonDiff
) {
    val colors = SchwabQuantTheme.colors
    val netColor = if (diff.netPnlDeltaUsd >= 0.0) colors.profit else colors.loss
    TerminalCard(accentRailColor = netColor) {
        TerminalSectionHeader(
            eyebrow = "A/B VS CONFIG 9 BASELINE",
            title = candidate.profileName,
            subtitle = "Baseline: ${baseline.profileName} (${baseline.tradeCount} trades)",
            trailing = {
                TelemetryPill(
                    text = "${if (diff.netPnlDeltaUsd >= 0.0) "+" else ""}\$${btFmt2(diff.netPnlDeltaUsd)}",
                    color = netColor
                )
            }
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Δ Return",
                value = "${btSigned2(diff.returnPctDelta)}%",
                valueColor = if (diff.returnPctDelta >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Δ Win Rate",
                value = "${btSigned1(diff.winRatePctDelta)}%",
                valueColor = if (diff.winRatePctDelta >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Δ PF",
                value = btSigned2(diff.profitFactorDelta),
                valueColor = if (diff.profitFactorDelta >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Δ Max DD",
                value = "${btSigned2(diff.maxDrawdownPctDelta)}%",
                valueColor = if (diff.maxDrawdownPctDelta <= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Δ Sharpe",
                value = btSigned2(diff.sharpeDelta),
                valueColor = if (diff.sharpeDelta >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Δ Trades",
                value = "${if (diff.tradeCountDelta >= 0) "+" else ""}${diff.tradeCountDelta}",
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun EquityAndDrawdownCard(
    candidateCurve: List<ShortDteEquityPoint>,
    baselineCurve: List<ShortDteEquityPoint>,
    startingEquity: Double
) {
    val colors = SchwabQuantTheme.colors
    val primaryColor = MaterialTheme.colorScheme.primary
    val baseColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
    val ddColor = colors.loss
    val gridColor = colors.borderSubtle

    TerminalCard {
        TerminalSectionHeader(
            eyebrow = "EQUITY CURVE & DRAWDOWN",
            title = "Start \$${btFmt0(startingEquity)} → End \$${btFmt0(candidateCurve.last().equityUsd)}",
            subtitle = if (baselineCurve.isNotEmpty()) "Solid: Candidate · Muted: Config 9" else "Daily EOD mark"
        )
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
        ) {
            val allVals = (candidateCurve.map { it.equityUsd } + baselineCurve.map { it.equityUsd } + listOf(startingEquity))
            val minV = allVals.minOrNull() ?: 0.0
            val maxV = allVals.maxOrNull() ?: 1.0
            val span = max(1.0, maxV - minV)

            // Reference line at starting equity
            val refY = size.height - ((startingEquity - minV) / span).toFloat() * size.height
            drawLine(gridColor, Offset(0f, refY), Offset(size.width, refY), strokeWidth = 1.5f)

            fun drawEquityPath(curve: List<ShortDteEquityPoint>, color: Color, stroke: Float) {
                if (curve.size < 2) return
                val path = Path()
                curve.forEachIndexed { idx, pt ->
                    val x = (idx.toFloat() / (curve.size - 1).coerceAtLeast(1)) * size.width
                    val y = size.height - ((pt.equityUsd - minV) / span).toFloat() * size.height
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = color, style = Stroke(width = stroke))
            }

            if (baselineCurve.isNotEmpty()) {
                drawEquityPath(baselineCurve, baseColor, 2.5f)
            }
            drawEquityPath(candidateCurve, primaryColor, 4f)
        }

        // Drawdown sub-chart
        Text(
            text = "Drawdown % (peak-to-trough)",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
        ) {
            val maxDd = max(1.0, candidateCurve.maxOfOrNull { it.drawdownPct } ?: 1.0)
            drawLine(gridColor, Offset(0f, 0f), Offset(size.width, 0f), strokeWidth = 1f)
            if (candidateCurve.size >= 2) {
                val path = Path()
                candidateCurve.forEachIndexed { idx, pt ->
                    val x = (idx.toFloat() / (candidateCurve.size - 1).coerceAtLeast(1)) * size.width
                    val y = (pt.drawdownPct / maxDd).toFloat().coerceIn(0f, 1f) * size.height
                    if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, color = ddColor, style = Stroke(width = 3f))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TearsheetCard(summary: ShortDteBacktestSummary) {
    val colors = SchwabQuantTheme.colors
    TerminalCard(accentRailColor = if (summary.netPnlUsd >= 0.0) colors.profit else colors.loss) {
        TerminalSectionHeader(
            eyebrow = "CORE TEARSHEET",
            title = "${summary.evaluationStartDateIso} → ${summary.evaluationEndDateIso}",
            subtitle = "${summary.sessionsEvaluated} sessions · ${summary.datasetOrigin}",
            trailing = {
                TelemetryPill(
                    text = summary.datasetOrigin,
                    color = if (summary.datasetOrigin == "DEMO_SYNTHETIC") colors.warning else colors.profit
                )
            }
        )
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Net P&L",
                value = "\$${btFmt2(summary.netPnlUsd)}",
                valueColor = if (summary.netPnlUsd >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Return",
                value = "${btFmt2(summary.totalReturnPct)}%",
                valueColor = if (summary.totalReturnPct >= 0.0) colors.profit else colors.loss,
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Max DD",
                value = "${btFmt2(summary.maxDrawdownPct)}%",
                hint = "\$${btFmt0(summary.maxDrawdownUsd)}",
                valueColor = colors.loss,
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Win Rate",
                value = "${btFmt1(summary.winRatePct)}%",
                hint = "${summary.winCount}W / ${summary.lossCount}L",
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Profit Factor",
                value = btFmt2(summary.profitFactor),
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Sharpe",
                value = btFmt2(summary.sharpeRatio),
                modifier = Modifier.weight(1f)
            )
        }
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TerminalMetricTile(
                label = "Expectancy",
                value = "\$${btFmt2(summary.expectancyUsd)}",
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Commissions",
                value = "\$${btFmt2(summary.totalCommissionsUsd)}",
                modifier = Modifier.weight(1f)
            )
            TerminalMetricTile(
                label = "Avg W / L",
                value = "\$${btFmt0(summary.avgWinUsd)} / \$${btFmt0(abs(summary.avgLossUsd))}",
                modifier = Modifier.weight(1f)
            )
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryPill(
                text = "PUT: ${summary.putTradeCount} (\$${btFmt0(summary.putNetPnlUsd)})",
                color = if (summary.putNetPnlUsd >= 0.0) colors.profit else colors.loss
            )
            TelemetryPill(
                text = "CALL: ${summary.callTradeCount} (\$${btFmt0(summary.callNetPnlUsd)})",
                color = if (summary.callNetPnlUsd >= 0.0) colors.profit else colors.loss
            )
            TelemetryPill(
                text = "HIST:${summary.historicalChainSnapshotsUsed} SYNTH:${summary.syntheticChainSnapshotsUsed}",
                color = MaterialTheme.colorScheme.secondary
            )
        }
        if (summary.warnings.isNotEmpty()) {
            Text(
                text = summary.warnings.joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = colors.warning
            )
        }
    }
}

@Composable
private fun StructureAttributionCard(
    spread: ShortDteStructureAttribution,
    single: ShortDteStructureAttribution
) {
    val colors = SchwabQuantTheme.colors
    TerminalCard {
        TerminalSectionHeader(
            eyebrow = "STRUCTURE ATTRIBUTION",
            title = "Debit Spread vs Single-Leg"
        )
        listOf(spread, single).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1.6f)) {
                    Text(
                        text = row.label,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${row.tradeCount} trades · ${btFmt1(row.winRatePct)}% WR · Comm \$${btFmt2(row.commissionsUsd)}",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                    Text(
                        text = "\$${btFmt2(row.netPnlUsd)}",
                        style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace),
                        color = if (row.netPnlUsd >= 0.0) colors.profit else colors.loss,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "PF ${btFmt2(row.profitFactor)} · Avg \$${btFmt0(row.avgNetPnlUsd)}",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (row == spread) {
                HorizontalDivider(color = colors.borderSubtle)
            }
        }
    }
}

@Composable
private fun BacktestTradeRow(
    trade: ShortDteBacktestTrade,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val pnlColor = if (trade.netPnlUsd >= 0.0) colors.profit else colors.loss
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.25f),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onToggle)
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    TelemetryPill(
                        text = trade.direction.name,
                        color = if (trade.direction == TradeDirection.CALL) colors.profit else colors.loss
                    )
                    Text(
                        text = "${trade.symbol} ${trade.longStrike}${trade.shortStrike?.let { "/$it" }.orEmpty()}",
                        style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "\$${btFmt2(trade.netPnlUsd)}",
                        style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace),
                        fontWeight = FontWeight.SemiBold,
                        color = pnlColor
                    )
                    Icon(
                        imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Text(
                text = "${trade.entryDateIso} · ${trade.setupType.name} · ${trade.exitReason} (${trade.initialContracts}ct)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (expanded) {
                HorizontalDivider(color = colors.borderSubtle)
                Text(
                    text = "Long: ${trade.longOptionSymbol.trim()}" +
                        (trade.shortOptionSymbol?.let { "\nShort: ${it.trim()}" }.orEmpty()) +
                        "\nEntry \$${btFmt2(trade.entryFillPrice)} · Avg Exit \$${btFmt2(trade.avgExitPrice)} · Return ${btFmt1(trade.returnPct)}%" +
                        "\nGross \$${btFmt2(trade.grossPnlUsd)} · Comm \$${btFmt2(trade.commissionsUsd)} · MFE ${btFmt1(trade.mfePct * 100.0)}% · MAE ${btFmt1(trade.maePct * 100.0)}%" +
                        "\nOrigin: ${trade.entryChainOrigin.name} · Driver: ${trade.driverTag.name} · T1=${trade.t1Done} T2=${trade.t2Done} Lock=${trade.runnerLockActive}",
                    style = SchwabQuantTheme.numericTypography.greekValue.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

private fun btFmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
private fun btFmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun btFmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun btSigned1(v: Double): String = String.format(Locale.US, "%+.1f", v)
private fun btSigned2(v: Double): String = String.format(Locale.US, "%+.2f", v)
