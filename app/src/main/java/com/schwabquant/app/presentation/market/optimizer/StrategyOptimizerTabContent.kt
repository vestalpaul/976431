package com.schwabquant.app.presentation.market.optimizer

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.domain.model.OptimizedStrategyCandidate
import com.schwabquant.app.domain.model.OptimizerCapitalPreset
import com.schwabquant.app.domain.model.OptimizerRegimeFit
import com.schwabquant.app.domain.model.OptimizerRiskProfile
import com.schwabquant.app.domain.model.StrategyOptimizationResult
import com.schwabquant.app.domain.model.StrategyRankingBreakdown
import com.schwabquant.app.presentation.components.DeepAnalysisButton
import com.schwabquant.app.presentation.components.QuantConcept
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.components.TerminalCard
import com.schwabquant.app.presentation.components.TerminalExpandableHeader
import com.schwabquant.app.presentation.components.TerminalMetricTile
import com.schwabquant.app.presentation.components.TerminalSectionHeader
import com.schwabquant.app.presentation.market.MarketDetailUiState
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale

@Composable
fun StrategyOptimizerTabContent(
    state: MarketDetailUiState,
    onSelectRiskProfile: (OptimizerRiskProfile) -> Unit,
    onSelectCapitalPreset: (OptimizerCapitalPreset) -> Unit,
    onStageOrder: (OptimizedStrategyCandidate) -> Unit,
    onInspectOnChain: (OptimizedStrategyCandidate) -> Unit,
    onPreviewOnChart: (OptimizedStrategyCandidate) -> Unit,
    onDeepAnalysisSingle: (StrategyOptimizationResult) -> Unit,
    onDeepAnalysisAllSeven: () -> Unit,
    onOpenHeldLeapsFinder: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    var methodologyExpanded by rememberSaveable { mutableStateOf(false) }

    val report = state.optimizationReport
    Box(modifier = modifier.fillMaxSize()) {
        if (state.isComputingOptimizer && report == null) {
            CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(12.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (state.heldLeapsForSymbol.isNotEmpty()) {
                    item(key = "held_leaps_finder_banner") {
                        TerminalCard(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.50f),
                            borderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.50f),
                            accentRailColor = MaterialTheme.colorScheme.primary,
                            contentPadding = 12.dp,
                            onClick = onOpenHeldLeapsFinder
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                val actionLabel = if (state.hasUnhedgedLeapsForSymbol) {
                                    "Evaluate Optimal Short Calls"
                                } else {
                                    "Evaluate Short Call Roll"
                                }
                                Text(
                                    text = "You hold ${state.heldLeapsForSymbol.size} LEAPS on ${state.symbol} — $actionLabel",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.padding(horizontal = 4.dp))
                                TelemetryPill(
                                    text = "OPEN",
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
                item(key = "optimizer_controls") {
                    TerminalCard(
                        containerColor = SchwabQuantTheme.colors.surfaceElevated,
                        contentPadding = 12.dp
                    ) {
                        val vrText = state.volRank52w?.let { "VR ${fmt0(it)}%" } ?: "VR N/A"
                        val smaText = state.sma50?.let { "50DMA $${fmt2(it)}" } ?: "50DMA N/A"
                        TerminalSectionHeader(
                            eyebrow = "7-STRATEGY RANKER",
                            title = "Strategy Optimizer",
                            subtitle = "${state.activeRegime.label} • $vrText • $smaText",
                            helpConcept = QuantConcept.STRATEGY_OPTIMIZER,
                            trailing = {
                                TelemetryPill(
                                    text = if (state.resolvedCapitalBudget != null) {
                                        "CAP $${fmt0(state.resolvedCapitalBudget)}"
                                    } else {
                                        "NO CAP"
                                    },
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        )

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(OptimizerRiskProfile.entries, key = { it.name }) { profile ->
                                FilterChip(
                                    selected = state.riskProfile == profile,
                                    onClick = { onSelectRiskProfile(profile) },
                                    label = { Text(profile.label, maxLines = 1, softWrap = false) }
                                )
                            }
                        }

                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(OptimizerCapitalPreset.entries, key = { it.name }) { preset ->
                                FilterChip(
                                    selected = state.capitalPreset == preset,
                                    onClick = { onSelectCapitalPreset(preset) },
                                    label = { Text(preset.label, maxLines = 1, softWrap = false) }
                                )
                            }
                        }

                        DeepAnalysisButton(
                            label = "Deep Analysis (All 7)",
                            onClick = onDeepAnalysisAllSeven,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                item(key = "methodology_banner") {
                    MethodologyBanner(
                        expanded = methodologyExpanded,
                        onToggle = { methodologyExpanded = !methodologyExpanded }
                    )
                }

                if (report == null) {
                    item(key = "loading_chain_hint") {
                        val errMsg = state.chainErrorMessage
                        Text(
                            text = when {
                                errMsg != null -> errMsg
                                state.isLoadingChain || state.isComputingOptimizer -> "Option chain loading..."
                                else -> "No optimizer strategies available for ${state.symbol}."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (errMsg != null) {
                                SchwabQuantTheme.colors.warning
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                } else {
                    items(
                        items = report.rankedStrategies,
                        key = { it.strategyType.name }
                    ) { result ->
                        RankedStrategyCard(
                            result = result,
                            onStageOrder = onStageOrder,
                            onInspectOnChain = onInspectOnChain,
                            onPreviewOnChart = onPreviewOnChart,
                            onDeepAnalysis = { onDeepAnalysisSingle(result) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MethodologyBanner(
    expanded: Boolean,
    onToggle: () -> Unit
) {
    TerminalCard(
        containerColor = SchwabQuantTheme.colors.surfaceElevated,
        contentPadding = 12.dp,
        onClick = onToggle
    ) {
        TerminalExpandableHeader(
            eyebrow = "SCORING WEIGHTS",
            title = "How Strategies Are Ranked",
            summary = "30% Delta/DTE • 35% Structure • 20% Liquidity • 15% Regime/Capital",
            expanded = expanded,
            statusPillText = "100-PT",
            statusPillColor = MaterialTheme.colorScheme.primary
        )
        if (expanded) {
            Text(
                text = "Every single ticker scan evaluates all 7 option structures (PMCC, PMCP, Bull Put, Bear Call, Calendar, Iron Condor, Wheel/CSP), filters out wide spreads (>15% standard / >20% LEAPS) and low OI (<25), and ranks setups from #1 to #7 by composite score.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RankedStrategyCard(
    result: StrategyOptimizationResult,
    onStageOrder: (OptimizedStrategyCandidate) -> Unit,
    onInspectOnChain: (OptimizedStrategyCandidate) -> Unit,
    onPreviewOnChart: (OptimizedStrategyCandidate) -> Unit,
    onDeepAnalysis: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val variants = remember(result) { result.allCandidates }
    val variantIds = remember(variants) { variants.map { it.id } }
    var selectedVariantIdx by remember(variantIds) { mutableIntStateOf(0) }
    val effectiveVariantIdx = selectedVariantIdx.coerceIn(0, (variants.size - 1).coerceAtLeast(0))
    val activeCandidate = variants.getOrNull(effectiveVariantIdx) ?: result.optimalCandidate

    val fitColor = when (result.regimeFit) {
        OptimizerRegimeFit.ALIGNED -> colors.profit
        OptimizerRegimeFit.NEUTRAL -> colors.warning
        OptimizerRegimeFit.COUNTER_REGIME_CAUTION -> colors.loss
    }
    val displayedScore = activeCandidate?.breakdown?.compositeScore ?: result.compositeScore
    val scoreColor = when {
        activeCandidate == null -> MaterialTheme.colorScheme.onSurfaceVariant
        displayedScore >= 75.0 -> colors.profit
        displayedScore >= 55.0 -> colors.warning
        else -> colors.loss
    }

    val isTopPick = result.rank == 1 && activeCandidate != null
    TerminalCard(
        borderColor = if (isTopPick) colors.profit.copy(alpha = 0.7f) else colors.borderSubtle,
        accentRailColor = if (isTopPick) colors.profit else fitColor.copy(alpha = 0.7f)
    ) {
        // Card Header: Rank Pill + Strategy Name + Regime Fit + Composite Score
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                TelemetryPill(
                    text = "#${result.rank}",
                    color = scoreColor,
                    showDot = isTopPick
                )
                Column {
                    Text(
                        text = result.strategyType.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = result.regimeFit.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = fitColor
                    )
                }
            }

            TelemetryPill(
                text = "${fmt1(displayedScore)}/100",
                color = scoreColor
            )
        }

        // 4-Pillar Score Micro-Bars
        val breakdown = activeCandidate?.breakdown ?: result.breakdown
        PillarBreakdownRow(breakdown = breakdown)

        // Mandatory Explicit Ranking Explanation
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = result.rankingExplanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(8.dp)
            )
        }

        if (activeCandidate == null) {
            Text(
                text = result.noValidSetupReason ?: "Unavailable under current chain & budget constraints.",
                style = MaterialTheme.typography.bodySmall,
                color = colors.warning
            )
            return@TerminalCard
        }

        // Optimal #1 / Alt #2 / Alt #3 Switcher
        if (variants.size > 1) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                variants.forEachIndexed { idx, _ ->
                    val label = if (idx == 0) "Optimal #1" else "Alt #${idx + 1}"
                    FilterChip(
                        selected = effectiveVariantIdx == idx,
                        onClick = { selectedVariantIdx = idx },
                        label = { Text(label) }
                    )
                }
            }
        }

        // Leg Table
        HorizontalDivider(color = colors.borderSubtle)
        activeCandidate.legs.forEach { leg ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${leg.action.shortLabel} ${leg.dte}D $${fmtStrike(leg.strike)}${if (leg.isCall) "C" else "P"}",
                    style = SchwabQuantTheme.numericTypography.greekValue,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = "Mid $${fmt2(leg.mid)} • Δ ${fmt2(leg.delta)} • OI ${leg.openInterest}",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // Metrics Strip
        Surface(
            shape = RoundedCornerShape(6.dp),
            color = colors.surfaceElevated,
            border = BorderStroke(1.dp, colors.borderSubtle),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val flowLabel = if (activeCandidate.isNetCredit) "Credit" else "Debit"
                val flowColor = if (activeCandidate.isNetCredit) colors.profit else MaterialTheme.colorScheme.onSurface
                TerminalMetricTile(
                    label = flowLabel,
                    value = "$${fmt2(activeCandidate.netDebitOrCreditPerShare)}",
                    valueColor = flowColor,
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "BPR",
                    value = "$${fmt0(activeCandidate.buyingPowerRequirement)}",
                    modifier = Modifier.weight(1f)
                )
                TerminalMetricTile(
                    label = "POP",
                    value = "${fmt0(activeCandidate.popPct)}%",
                    modifier = Modifier.weight(0.8f)
                )
                TerminalMetricTile(
                    label = "Net Δ",
                    value = fmt2(activeCandidate.netDelta),
                    modifier = Modifier.weight(0.8f)
                )
            }
        }

        // 3 Leg Rationale Bullets
        activeCandidate.legRationaleBullets.forEach { bullet ->
            Text(
                text = "• $bullet",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 4-Action Row: Stage Order | Inspect on Chain | Preview on Chart | Deep Analysis
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Button(onClick = { onStageOrder(activeCandidate) }) {
                Text("Stage Order")
            }
            OutlinedButton(onClick = { onInspectOnChain(activeCandidate) }) {
                Text("Inspect on Chain")
            }
            OutlinedButton(onClick = { onPreviewOnChart(activeCandidate) }) {
                Text("Preview on Chart")
            }
            OutlinedButton(onClick = onDeepAnalysis) {
                Text("Deep Analysis")
            }
        }
    }
}

@Composable
private fun PillarBreakdownRow(breakdown: StrategyRankingBreakdown) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        PillarBar(label = "Δ/DTE", value = breakdown.deltaDteScore, max = 30.0, modifier = Modifier.weight(1f))
        PillarBar(label = "Struct", value = breakdown.structuralEdgeScore, max = 35.0, modifier = Modifier.weight(1f))
        PillarBar(label = "Liq", value = breakdown.liquidityScore, max = 20.0, modifier = Modifier.weight(1f))
        PillarBar(label = "Regime", value = breakdown.regimeCapitalScore, max = 15.0, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun PillarBar(
    label: String,
    value: Double,
    max: Double,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
        Text(
            text = "${fmt1(value)}/${max.toInt()}",
            style = SchwabQuantTheme.numericTypography.badgeMono,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            softWrap = false
        )
        LinearProgressIndicator(
            progress = { (value / max).toFloat().coerceIn(0f, 1f) },
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
        )
    }
}

private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmtStrike(v: Double): String =
    if (kotlin.math.abs(v - v.toLong()) < 0.01) v.toLong().toString() else fmt2(v)
