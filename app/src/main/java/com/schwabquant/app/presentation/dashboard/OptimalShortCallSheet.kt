package com.schwabquant.app.presentation.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallDtePreset
import com.schwabquant.app.domain.model.ShortCallEvaluationResult
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.ShortCallOperatingMode
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

data class OptimalShortCallSheetState(
    val leapsLeg: PmccOptionLeg,
    val currentShortLeg: PmccOptionLeg? = null,
    val filterConfig: ShortCallFilterConfig = ShortCallFilterConfig(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val result: ShortCallEvaluationResult? = null,
    val availableUncoveredLots: Int = 1,
    val stagingBlockedReason: String? = null,
    val isDemoChain: Boolean = false
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun OptimalShortCallModalSheet(
    state: OptimalShortCallSheetState,
    onUpdateFilter: (ShortCallFilterConfig) -> Unit,
    onRetry: () -> Unit,
    onStageCandidate: (OptimalShortCallCandidate) -> Unit,
    onCopyAiPacket: () -> Unit,
    onDismiss: () -> Unit
) {
    val result = state.result
    val leaps = result?.leapsLeg ?: state.leapsLeg
    val operatingMode = result?.operatingMode ?: if (abs(leaps.delta) < 0.65) {
        ShortCallOperatingMode.RECOVERY_MODE
    } else {
        ShortCallOperatingMode.STANDARD_INCOME
    }
    val modeColor = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
        SchwabQuantTheme.colors.warning
    } else {
        SchwabQuantTheme.colors.profit
    }
    val modeLabel = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
        "RECOVERY MODE"
    } else {
        "STANDARD INCOME"
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Held LEAPS Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (state.currentShortLeg != null) {
                            "Optimal Short Call Roll — ${leaps.underlying}"
                        } else {
                            "Optimal Short Call Finder — ${leaps.underlying}"
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = leaps.symbol,
                        style = SchwabQuantTheme.numericTypography.greekValue
                    )
                    val basisMode = result?.basisMode ?: PmccBasisMode.OPEN_LEG_COST
                    val effDebit = result?.effectiveLeapsDebit ?: leaps.avgCost
                    Text(
                        text = "K=$${fmt2(leaps.strike)} • ${leaps.dte}DTE • Δ=${fmt2(abs(leaps.delta))} • Eff Debit $${fmt2(effDebit)} [${basisMode.name}]",
                        style = SchwabQuantTheme.numericTypography.tableCell,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                    if (result != null) {
                        val ivSuffix = result.unwindIvUsed?.let { " • IV ${fmt1(it * 100.0)}%" }.orEmpty()
                        Text(
                            text = "STC Unwind Safe Strike: $${fmt2(result.minSafeUnwindStrikeAtZeroCredit)}",
                            style = SchwabQuantTheme.numericTypography.greekValue,
                            fontWeight = FontWeight.SemiBold,
                            color = SchwabQuantTheme.colors.profit,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = "15% IV-crush stress$ivSuffix • Parity Floor: $${fmt2(result.minSafeParityStrikeAtZeroCredit)}",
                            style = SchwabQuantTheme.numericTypography.tableCell,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FinderStatusChip(text = modeLabel, color = modeColor)
                    if (state.isDemoChain) {
                        Surface(
                            color = SchwabQuantTheme.colors.warning.copy(alpha = 0.22f),
                            border = BorderStroke(1.dp, SchwabQuantTheme.colors.warning),
                            shape = RoundedCornerShape(6.dp)
                        ) {
                            Text(
                                text = "DEMO DATA",
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                fontWeight = FontWeight.Bold,
                                color = SchwabQuantTheme.colors.warning,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (result != null) {
                        OutlinedButton(
                            onClick = onCopyAiPacket,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("Copy AI Packet", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }

            if (state.currentShortLeg != null) {
                val curShort = state.currentShortLeg
                Text(
                    text = "Rolling existing short: ${curShort.symbol} (K=$${fmt2(curShort.strike)}, ${curShort.dte}DTE, Mark $${fmt2(curShort.mark)})",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = MaterialTheme.colorScheme.primary
                )
                if (result != null && result.currentShortLeg != null) {
                    val closePnl = result.openShortClosePnlPerShare ?: (curShort.avgCost - curShort.mark)
                    Text(
                        text = "Post-Close Basis: $${fmt2(result.postCloseEffectiveDebit)} • Short Close P&L: ${signedDollar(closePnl)}/sh",
                        style = SchwabQuantTheme.numericTypography.tableCell,
                        color = if (closePnl >= 0.0) SchwabQuantTheme.colors.profit else SchwabQuantTheme.colors.warning,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            val guidance = result?.recoveryGuidance
            if (!guidance.isNullOrBlank()) {
                Surface(
                    color = SchwabQuantTheme.colors.warning.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, SchwabQuantTheme.colors.warning.copy(alpha = 0.5f)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = SchwabQuantTheme.colors.warning,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = guidance,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            val blockedReason = state.stagingBlockedReason
            if (!blockedReason.isNullOrBlank()) {
                Surface(
                    color = SchwabQuantTheme.colors.loss.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, SchwabQuantTheme.colors.loss.copy(alpha = 0.55f)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = SchwabQuantTheme.colors.loss,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = blockedReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            // Exit Mode & Basis-Safe Toggle Row
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilterChip(
                    selected = state.filterConfig.exitAssumption == PmccExitAssumption.STC_UNWIND,
                    onClick = {
                        if (state.filterConfig.exitAssumption != PmccExitAssumption.STC_UNWIND) {
                            onUpdateFilter(
                                state.filterConfig.copy(exitAssumption = PmccExitAssumption.STC_UNWIND)
                            )
                        }
                    },
                    label = { Text("STC Unwind", maxLines = 1, softWrap = false) }
                )
                FilterChip(
                    selected = state.filterConfig.exitAssumption == PmccExitAssumption.EXERCISE_AT_PARITY,
                    onClick = {
                        if (state.filterConfig.exitAssumption != PmccExitAssumption.EXERCISE_AT_PARITY) {
                            onUpdateFilter(
                                state.filterConfig.copy(exitAssumption = PmccExitAssumption.EXERCISE_AT_PARITY)
                            )
                        }
                    },
                    label = { Text("Parity Floor", maxLines = 1, softWrap = false) }
                )
            }

            // DTE Preset Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(ShortCallDtePreset.entries, key = { it.name }) { preset ->
                    FilterChip(
                        selected = state.filterConfig.dtePreset == preset,
                        onClick = { onUpdateFilter(state.filterConfig.copy(dtePreset = preset)) },
                        label = { Text(preset.label, maxLines = 1, softWrap = false) }
                    )
                }
            }

            // Delta Band & Basis-Safe Toggle Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                items(
                    listOf(
                        ShortCallDeltaPreset.AUTO,
                        ShortCallDeltaPreset.RECOVERY,
                        ShortCallDeltaPreset.STANDARD,
                        ShortCallDeltaPreset.WIDE
                    ),
                    key = { it.name }
                ) { deltaPreset ->
                    FilterChip(
                        selected = state.filterConfig.deltaPreset == deltaPreset,
                        onClick = { onUpdateFilter(state.filterConfig.copy(deltaPreset = deltaPreset)) },
                        label = { Text(deltaPreset.label, maxLines = 1, softWrap = false) }
                    )
                }
                item(key = "basis_safe_only") {
                    FilterChip(
                        selected = state.filterConfig.strictBasisSafeOnly,
                        onClick = {
                            onUpdateFilter(
                                state.filterConfig.copy(strictBasisSafeOnly = !state.filterConfig.strictBasisSafeOnly)
                            )
                        },
                        label = { Text("Basis-Safe Only", maxLines = 1, softWrap = false) }
                    )
                }
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            when {
                state.isLoading && result == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(220.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CircularProgressIndicator()
                            Text(
                                text = "Scanning ${leaps.underlying} call chain...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                state.errorMessage != null && result == null -> {
                    Surface(
                        color = SchwabQuantTheme.colors.loss.copy(alpha = 0.12f),
                        border = BorderStroke(1.dp, SchwabQuantTheme.colors.loss.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodySmall,
                                color = SchwabQuantTheme.colors.loss
                            )
                            OutlinedButton(onClick = onRetry) {
                                Text("Retry Chain Scan", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                result != null && result.candidates.isEmpty() -> {
                    Surface(
                        color = SchwabQuantTheme.colors.surfaceElevated,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "No candidates matched active filters (${result.filteredOutCount} excluded).",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "All strikes below $${fmt2(leaps.strike)} are strictly excluded to prevent inverted diagonals. STC Unwind Safe Strike: $${fmt2(result.minSafeUnwindStrikeAtZeroCredit)} (Parity Floor: $${fmt2(result.minSafeParityStrikeAtZeroCredit)}).",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val resetConfig = if (state.filterConfig == ShortCallFilterConfig()) {
                                ShortCallFilterConfig(
                                    dtePreset = ShortCallDtePreset.ALL,
                                    deltaPreset = ShortCallDeltaPreset.WIDE,
                                    strictBasisSafeOnly = false
                                )
                            } else {
                                ShortCallFilterConfig()
                            }
                            OutlinedButton(onClick = { onUpdateFilter(resetConfig) }) {
                                Text("Reset Filters", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }

                result != null -> {
                    val activeSafeLabel = if (result.exitAssumption == PmccExitAssumption.STC_UNWIND) {
                        "Unwind Safe >= $${fmt2(result.minSafeUnwindStrikeAtZeroCredit)}"
                    } else {
                        "Parity Safe >= $${fmt2(result.minSafeParityStrikeAtZeroCredit)}"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Top ${result.candidates.size} Candidates (${result.filteredOutCount} filtered)",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = activeSafeLabel,
                            style = SchwabQuantTheme.numericTypography.tableCell,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 440.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val canStage = state.stagingBlockedReason == null
                        items(result.candidates, key = { it.occSymbol }) { candidate ->
                            ShortCallCandidateCard(
                                candidate = candidate,
                                exitAssumption = result.exitAssumption,
                                isRoll = state.currentShortLeg != null,
                                stagingEnabled = canStage,
                                onStage = { onStageCandidate(candidate) }
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortCallCandidateCard(
    candidate: OptimalShortCallCandidate,
    exitAssumption: PmccExitAssumption,
    isRoll: Boolean,
    stagingEnabled: Boolean = true,
    onStage: () -> Unit
) {
    val scoreColor = when {
        candidate.compositeScore >= 80 -> SchwabQuantTheme.colors.profit
        candidate.compositeScore >= 60 -> SchwabQuantTheme.colors.warning
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val isStcUnwind = exitAssumption == PmccExitAssumption.STC_UNWIND
    val primaryBuffer = if (isStcUnwind) {
        candidate.unwindBufferAtShortStrike ?: candidate.widthBufferBasis
    } else {
        candidate.parityWidthBufferBasis
    }
    val bufColor = when {
        primaryBuffer >= 0.0 -> SchwabQuantTheme.colors.profit
        candidate.passesAllPmccGates -> SchwabQuantTheme.colors.warning
        else -> SchwabQuantTheme.colors.loss
    }
    val primaryLabel = if (isStcUnwind) {
        "Unwind ${signedDollar(primaryBuffer)}/sh"
    } else {
        "Parity ${signedDollar(primaryBuffer)}/sh"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = SchwabQuantTheme.colors.surfaceElevated),
        border = BorderStroke(1.dp, bufColor.copy(alpha = 0.40f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    FinderStatusChip(
                        text = "${candidate.compositeScore}",
                        color = scoreColor
                    )
                    Column {
                        Text(
                            text = "-C${stripStrike(candidate.strike)} • ${candidate.expirationDate.format(EXP_FORMAT)} (${candidate.dte}D)",
                            style = SchwabQuantTheme.numericTypography.greekValue,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            softWrap = false
                        )
                        Text(
                            text = "Mid $${fmt2(candidate.mid)} (${fmt2(candidate.bid)}–${fmt2(candidate.ask)}) • Spr ${fmt1(candidate.spreadPct)}% • OI ${candidate.openInterest}",
                            style = SchwabQuantTheme.numericTypography.tableCell,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                FinderStatusChip(
                    text = primaryLabel,
                    color = bufColor
                )
            }

            val unwindAtKText = (candidate.unwindBufferAtShortStrike ?: candidate.widthBufferBasis).let(::signedDollar)
            val gapText = candidate.unwindBufferAtOvershoot?.let(::signedDollar) ?: "N/A"
            val parityText = signedDollar(candidate.parityWidthBufferBasis)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "STC Unwind P&L $unwindAtKText/sh • +15% Gap $gapText",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = if ((candidate.unwindBufferAtShortStrike ?: candidate.widthBufferBasis) >= 0.0) {
                        SchwabQuantTheme.colors.profit
                    } else {
                        SchwabQuantTheme.colors.loss
                    },
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = "Parity: $parityText",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Δ ${fmt2(candidate.delta)} • Θ $${fmt2(candidate.thetaPerDay)}/d • NetΔ ${fmt2(candidate.netPairDelta)}",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = "Ann ROC ${fmt1(candidate.annualizedRocPct)}%",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }

            if (candidate.netRollCredit != null) {
                val roll = candidate.netRollCredit
                val rollSign = if (roll >= 0.0) "+" else "-"
                val rollColor = if (candidate.isNetCreditRoll) SchwabQuantTheme.colors.profit else SchwabQuantTheme.colors.warning
                Text(
                    text = "Net Roll ${rollSign}$${fmt2(abs(roll))}/sh (${if (candidate.isNetCreditRoll) "NET_CREDIT" else "NET_DEBIT"}) • W $${fmt2(candidate.strikeWidth)}",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = rollColor
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                FinderStatusChip(
                    text = candidate.basisMode.name,
                    color = if (candidate.basisMode == PmccBasisMode.LEDGER_ADJUSTED) {
                        SchwabQuantTheme.colors.profit
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    }
                )
                if (candidate.exDivAssignmentRisk) {
                    FinderStatusChip(text = "Ex-Div Risk", color = SchwabQuantTheme.colors.loss)
                }
                candidate.rationaleTags.take(3).forEach { tag ->
                    FinderStatusChip(text = tag, color = MaterialTheme.colorScheme.primary)
                }
            }

            Button(
                onClick = onStage,
                enabled = stagingEnabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = if (isRoll) "Stage Roll" else "Stage Short Call",
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
private fun FinderStatusChip(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.16f),
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = text,
            style = SchwabQuantTheme.numericTypography.badgeMono,
            color = color,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private val EXP_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("MMM dd", Locale.US)

private fun signedDollar(v: Double): String =
    if (v >= 0.0) "+$${fmt2(v)}" else "-$${fmt2(abs(v))}"

private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun stripStrike(v: Double): String =
    if (abs(v - v.toInt()) < 1e-4) v.toInt().toString() else fmt2(v)
