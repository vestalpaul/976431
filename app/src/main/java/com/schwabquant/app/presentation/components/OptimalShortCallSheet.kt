package com.schwabquant.app.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OptimalShortCallSheetState
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallDtePreset
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.ShortCallOperatingMode
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale
import kotlin.math.abs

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
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = SchwabQuantTheme.colors
    val leaps = state.leapsLeg
    val result = state.result
    val operatingMode = result?.operatingMode ?: if (abs(leaps.delta) < 0.65) {
        ShortCallOperatingMode.RECOVERY_MODE
    } else {
        ShortCallOperatingMode.STANDARD_INCOME
    }
    val modeLabel = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
        "RECOVERY MODE"
    } else {
        "STANDARD INCOME"
    }
    val modeColor = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
        colors.warning
    } else {
        colors.profit
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${leaps.underlying} Optimal Short Call",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${leaps.symbol} · K=$${fmt2(leaps.strike)} · ${leaps.dte}d · Δ=${fmt2(abs(leaps.delta))} · Avg $${fmt2(leaps.avgCost)}",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(modifier = Modifier.width(8.dp))
                FilledTonalButton(
                    onClick = onCopyAiPacket,
                    enabled = result != null,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "Copy AI Packet",
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SheetBadge(text = modeLabel, color = modeColor)
                if (state.isDemoChain) {
                    SheetBadge(text = "DEMO DATA", color = colors.warning)
                }
                if (result != null) {
                    val basisLabel = when (result.basisMode) {
                        PmccBasisMode.LEDGER_ADJUSTED -> "LEDGER BASIS $${fmt2(result.postCloseEffectiveDebit)}"
                        PmccBasisMode.OPEN_LEG_COST -> "OPEN BASIS $${fmt2(result.postCloseEffectiveDebit)}"
                        PmccBasisMode.MARK_TO_MARKET -> "MARK BASIS $${fmt2(result.postCloseEffectiveDebit)}"
                    }
                    SheetBadge(text = basisLabel, color = MaterialTheme.colorScheme.primary)
                }
                if (state.availableUncoveredLots > 1) {
                    SheetBadge(
                        text = "${state.availableUncoveredLots} LOTS",
                        color = MaterialTheme.colorScheme.secondary
                    )
                }
            }

            state.currentShortLeg?.let { curShort ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.borderSubtle),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Rolling existing short: ${curShort.symbol} (K=$${fmt2(curShort.strike)}, ${curShort.dte}d, Mark $${fmt2(curShort.mark)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            result?.recoveryGuidance?.takeIf { it.isNotBlank() }?.let { guidance ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.shadowBannerBg,
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = guidance,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.shadowBannerFg,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }

            state.stagingBlockedReason?.let { blockedReason ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = colors.liveBannerBg,
                    border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.7f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Warning,
                            contentDescription = null,
                            tint = colors.liveBannerFg,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = blockedReason,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.liveBannerFg
                        )
                    }
                }
            }

            // Exit assumption selector + safe strikes ribbon
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    FilterChip(
                        selected = state.filterConfig.exitAssumption == PmccExitAssumption.STC_UNWIND,
                        onClick = {
                            onUpdateFilter(
                                state.filterConfig.copy(exitAssumption = PmccExitAssumption.STC_UNWIND)
                            )
                        },
                        label = { Text("STC Unwind", maxLines = 1, softWrap = false) }
                    )
                    FilterChip(
                        selected = state.filterConfig.exitAssumption == PmccExitAssumption.EXERCISE_AT_PARITY,
                        onClick = {
                            onUpdateFilter(
                                state.filterConfig.copy(exitAssumption = PmccExitAssumption.EXERCISE_AT_PARITY)
                            )
                        },
                        label = { Text("Parity Floor", maxLines = 1, softWrap = false) }
                    )
                }
                if (result != null) {
                    Text(
                        text = "Safe Strike @0cr: STC Unwind $${fmt2(result.minSafeUnwindStrikeAtZeroCredit)} · Parity Floor $${fmt2(result.minSafeParityStrikeAtZeroCredit)}",
                        style = SchwabQuantTheme.numericTypography.tableCell,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // DTE Presets
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ShortCallDtePreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.filterConfig.dtePreset == preset,
                        onClick = {
                            onUpdateFilter(state.filterConfig.copy(dtePreset = preset))
                        },
                        label = { Text(preset.label, maxLines = 1, softWrap = false) }
                    )
                }
            }

            // Delta Presets + Basis-Safe Only
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                ShortCallDeltaPreset.entries.forEach { preset ->
                    FilterChip(
                        selected = state.filterConfig.deltaPreset == preset,
                        onClick = {
                            onUpdateFilter(state.filterConfig.copy(deltaPreset = preset))
                        },
                        label = { Text(preset.label, maxLines = 1, softWrap = false) }
                    )
                }
                FilterChip(
                    selected = state.filterConfig.strictBasisSafeOnly,
                    onClick = {
                        onUpdateFilter(
                            state.filterConfig.copy(
                                strictBasisSafeOnly = !state.filterConfig.strictBasisSafeOnly
                            )
                        )
                    },
                    label = { Text("Basis-Safe Only", maxLines = 1, softWrap = false) }
                )
            }

            when {
                state.isLoading -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator()
                        Text(
                            text = "Scanning ${leaps.underlying} call chain...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                state.errorMessage != null -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.surfaceElevated),
                        border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = state.errorMessage,
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.loss
                            )
                            OutlinedButton(
                                onClick = onRetry,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("Retry Chain Scan")
                            }
                        }
                    }
                }
                result != null && result.candidates.isEmpty() -> {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = colors.surfaceElevated),
                        border = BorderStroke(1.dp, colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "No candidates matched the active filters (${result.filteredOutCount} filtered out).",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedButton(
                                onClick = { onUpdateFilter(ShortCallFilterConfig()) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("Reset Filters")
                            }
                        }
                    }
                }
                result != null -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp),
                        contentPadding = PaddingValues(bottom = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(
                            items = result.candidates,
                            key = { it.occSymbol }
                        ) { candidate ->
                            ShortCallCandidateCard(
                                candidate = candidate,
                                isRoll = state.currentShortLeg != null,
                                exitAssumption = result.exitAssumption,
                                stagingEnabled = state.stagingBlockedReason == null,
                                onStage = { onStageCandidate(candidate) }
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = colors.borderSubtle)
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Close")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ShortCallCandidateCard(
    candidate: OptimalShortCallCandidate,
    isRoll: Boolean,
    exitAssumption: PmccExitAssumption,
    stagingEnabled: Boolean,
    onStage: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val primaryBuffer = if (exitAssumption == PmccExitAssumption.STC_UNWIND) {
        candidate.unwindBufferAtShortStrike ?: candidate.widthBufferBasis
    } else {
        candidate.widthBufferBasis
    }
    val borderColor = when {
        candidate.passesAllPmccGates -> colors.profit.copy(alpha = 0.55f)
        primaryBuffer < 0.0 -> colors.loss.copy(alpha = 0.55f)
        else -> colors.warning.copy(alpha = 0.55f)
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = colors.surfaceElevated),
        border = BorderStroke(1.dp, borderColor),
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
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$${fmt2(candidate.strike)}C · ${candidate.expirationDate} (${candidate.dte}d)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = candidate.occSymbol,
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                SheetBadge(
                    text = "${candidate.compositeScore}/100",
                    color = if (candidate.passesAllPmccGates) colors.profit else colors.warning
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Mid $${fmt2(candidate.mid)} (${fmt2(candidate.bid)}/${fmt2(candidate.ask)})",
                    style = SchwabQuantTheme.numericTypography.tableCell
                )
                Text(
                    text = "Δ ${fmt2(candidate.delta)} · ROC ${fmt1(candidate.annualizedRocPct)}%",
                    style = SchwabQuantTheme.numericTypography.tableCell
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val unwindText = candidate.unwindBufferAtShortStrike?.let { signedDollar(it) } ?: "N/A"
                val parityText = signedDollar(candidate.parityWidthBufferBasis)
                Text(
                    text = "Unwind $unwindText · Parity $parityText",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = if (primaryBuffer >= 0.0) colors.profit else colors.loss
                )
                Text(
                    text = "Spr ${fmt1(candidate.spreadPct)}% · OI ${candidate.openInterest}",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (candidate.netRollCredit != null) {
                val rollType = if (candidate.isNetCreditRoll) "Net Credit" else "Net Debit"
                Text(
                    text = "Roll ($rollType): ${signedDollar(candidate.netRollCredit)}/sh",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    color = if (candidate.isNetCreditRoll) colors.profit else colors.warning
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                candidate.rationaleTags.forEach { tag ->
                    val tagColor = when {
                        tag == "PMCC_PASS" || tag == "BASIS_SAFE" || tag == "NET_CREDIT_ROLL" -> colors.profit
                        tag == "EX_DIV_RISK" || tag == "UNWIND_BREACH" || tag == "WIDTH_BREACH" -> colors.loss
                        else -> MaterialTheme.colorScheme.primary
                    }
                    SheetBadge(text = tag, color = tagColor)
                }
            }

            Button(
                onClick = onStage,
                enabled = stagingEnabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(if (isRoll) "Stage Roll" else "Stage Short Call")
            }
        }
    }
}

@Composable
private fun SheetBadge(
    text: String,
    color: Color
) {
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

private fun signedDollar(v: Double): String =
    if (v >= 0.0) "+$${fmt2(v)}" else "-$${fmt2(abs(v))}"

private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
