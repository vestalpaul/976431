package com.schwabquant.app.presentation.dashboard

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.domain.model.AttributionMethod
import com.schwabquant.app.domain.model.PmccLeapsLot
import com.schwabquant.app.domain.model.PmccLedgerSummary
import com.schwabquant.app.domain.model.PmccShortCycle
import com.schwabquant.app.domain.model.ShortCycleStatus
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PmccRollLedgerBottomSheet(
    summary: PmccLedgerSummary?,
    isLiveMode: Boolean,
    isSyncingRolls: Boolean,
    onSyncRolls: () -> Unit,
    onAssignManualLink: (shortCycleId: String, leapsLotId: String) -> Unit,
    onDismiss: () -> Unit
) {
    var cycleToReassign by remember { mutableStateOf<PmccShortCycle?>(null) }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "PMCC Roll Ledger & Attribution",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    val syncText = summary?.lastSyncEpochMs?.let {
                        "Last sync: ${formatTime(it)} (${summary.lastStatus})"
                    } ?: "Status: ${summary?.lastStatus ?: if (isLiveMode) "NEVER_SYNCED" else "SHADOW_ISOLATED"}"
                    Text(
                        text = syncText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(
                    onClick = onSyncRolls,
                    enabled = isLiveMode && !isSyncingRolls
                ) {
                    if (isSyncingRolls) {
                        CircularProgressIndicator(
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(14.dp)
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Filled.Sync,
                            contentDescription = "Sync Rolls",
                            modifier = Modifier.size(16.dp)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Sync Rolls", maxLines = 1, softWrap = false)
                }
            }

            if (!isLiveMode) {
                Surface(
                    color = SchwabQuantTheme.colors.surfaceElevated,
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Shadow Mode active: Schwab /transactions sync is isolated. Switch to LIVE Mode to sync broker roll history.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }
            }

            if (summary != null && summary.lastStatus == "EMPTY_ANOMALY") {
                LedgerWarningBanner(
                    title = "TX_SYNC_EMPTY_ANOMALY",
                    body = "Schwab /transactions returned 0 fills while options are held; open leg cost is preserved safely without wiping stored ledger lots.",
                    color = SchwabQuantTheme.colors.warning
                )
            }

            if (summary != null && summary.seededPreHistorySymbols.isNotEmpty()) {
                LedgerWarningBanner(
                    title = "LEAPS_OPEN_PREDATES_API_HISTORY",
                    body = "Seeded pre-history LEAPS from live avgCost for: ${summary.seededPreHistorySymbols.sorted().joinToString(", ")}.",
                    color = SchwabQuantTheme.colors.warning
                )
            }

            val lots = summary?.leapsLots.orEmpty()
            val cycles = summary?.shortCycles.orEmpty()
            val links = summary?.rollLinks.orEmpty()
            val linkByCycleId = links.associateBy { it.shortCycleId }
            val cyclesById = cycles.associateBy { it.cycleId }
            val unlinkedCycles = cycles.filter { it.cycleId !in linkByCycleId }

            if (lots.isEmpty() && cycles.isEmpty()) {
                Text(
                    text = if (isLiveMode) {
                        "No PMCC LEAPS lots or short call cycles synced yet. Tap 'Sync Rolls' to backfill 360 days of Schwab transactions."
                    } else {
                        "No live roll ledger entries in Shadow Mode."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(lots, key = { it.lotId }) { lot ->
                        val linkedItems = links
                            .filter { it.leapsLotId == lot.lotId }
                            .mapNotNull { link -> cyclesById[link.shortCycleId]?.let { link to it } }
                            .sortedBy { it.second.openTimeMs }
                        val sameUnderlyingLotsCount = lots.count { it.underlyingSymbol == lot.underlyingSymbol }
                        LeapsLotLedgerCard(
                            lot = lot,
                            linkedCycles = linkedItems,
                            canReassign = sameUnderlyingLotsCount > 1 || lots.size > 1,
                            onReassignCycle = { cycle -> cycleToReassign = cycle }
                        )
                    }

                    if (unlinkedCycles.isNotEmpty()) {
                        item {
                            Text(
                                text = "Unlinked Short Call Cycles (${unlinkedCycles.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = SchwabQuantTheme.colors.warning
                            )
                        }
                        items(unlinkedCycles, key = { it.cycleId }) { cycle ->
                            UnlinkedShortCycleRow(
                                cycle = cycle,
                                hasEligibleLots = lots.isNotEmpty(),
                                onAssign = { cycleToReassign = cycle }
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

    val pendingCycle = cycleToReassign
    if (pendingCycle != null && summary != null) {
        val candidateLots = summary.leapsLots.filter {
            it.underlyingSymbol == pendingCycle.underlyingSymbol
        }.ifEmpty { summary.leapsLots }

        AlertDialog(
            onDismissRequest = { cycleToReassign = null },
            title = { Text("Assign Short Cycle to LEAPS Lot") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${pendingCycle.optionSymbol} (opened ${formatDate(pendingCycle.openTimeMs)} @ $${fmt2(pendingCycle.openNetCredit)})",
                        style = SchwabQuantTheme.numericTypography.tableCell
                    )
                    HorizontalDivider()
                    candidateLots.forEach { lot ->
                        OutlinedButton(
                            onClick = {
                                onAssignManualLink(pendingCycle.cycleId, lot.lotId)
                                cycleToReassign = null
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            val tag = if (lot.isPositionSeed) " [SEED]" else ""
                            Text(
                                text = "${lot.underlyingSymbol} +C${fmt0(lot.strike)} ${lot.expirationIsoDate}$tag (Debit $${fmt2(lot.effectiveEntryDebit)})",
                                style = SchwabQuantTheme.numericTypography.tableCell
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { cycleToReassign = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LeapsLotLedgerCard(
    lot: PmccLeapsLot,
    linkedCycles: List<Pair<com.schwabquant.app.domain.model.PmccRollLink, PmccShortCycle>>,
    canReassign: Boolean,
    onReassignCycle: (PmccShortCycle) -> Unit
) {
    val closedCredits = linkedCycles
        .map { it.second }
        .filter { it.status != ShortCycleStatus.OPEN }
        .sumOf { it.realizedCyclePnl }
    val adjustedBasis = lot.effectiveEntryDebit - closedCredits

    Card(
        colors = CardDefaults.cardColors(containerColor = SchwabQuantTheme.colors.surfaceElevated),
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = "${lot.underlyingSymbol} +C${fmt0(lot.strike)} (${lot.expirationIsoDate})",
                    style = SchwabQuantTheme.numericTypography.greekValue
                )
                SheetBadge(
                    text = if (lot.isOpen) "OPEN LOT" else "CLOSED LOT",
                    color = if (lot.isOpen) SchwabQuantTheme.colors.profit else MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (lot.isPositionSeed) {
                    SheetBadge(text = "POSITION_SEED", color = SchwabQuantTheme.colors.warning)
                }
            }
            Text(
                text = "Entry $${fmt2(lot.effectiveEntryDebit)} • Closed Rolls ${signedDollar(closedCredits)} • Adjusted LEAPS Basis $${fmt2(adjustedBasis)}",
                style = SchwabQuantTheme.numericTypography.tableCell,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (linkedCycles.isNotEmpty()) {
                HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)
                linkedCycles.forEach { (link, cycle) ->
                    val statusColor = when (cycle.status) {
                        ShortCycleStatus.OPEN -> MaterialTheme.colorScheme.primary
                        ShortCycleStatus.CLOSED -> if (cycle.realizedCyclePnl >= 0.0) SchwabQuantTheme.colors.profit else SchwabQuantTheme.colors.loss
                        ShortCycleStatus.EXPIRED_WORTHLESS -> SchwabQuantTheme.colors.profit
                        ShortCycleStatus.ASSIGNED -> SchwabQuantTheme.colors.warning
                    }
                    val methodTag = when (link.method) {
                        AttributionMethod.MANUAL_OVERRIDE -> "MANUAL"
                        AttributionMethod.AUTO_ORDER_LINK -> "ORDER"
                        AttributionMethod.AUTO_MONOTONIC -> "AUTO"
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "-C${fmt0(cycle.strike)} (${cycle.expirationIsoDate}) [${cycle.status.name}] [$methodTag]",
                                style = SchwabQuantTheme.numericTypography.tableCell,
                                color = statusColor
                            )
                            val closeText = if (cycle.status == ShortCycleStatus.OPEN) {
                                "Open net credit $${fmt2(cycle.openNetCredit)}"
                            } else {
                                "Credit $${fmt2(cycle.openNetCredit)} -> Close $${fmt2(cycle.closePrice ?: 0.0)} • P&L ${signedDollar(cycle.realizedCyclePnl)}"
                            }
                            Text(
                                text = closeText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (canReassign) {
                            TextButton(onClick = { onReassignCycle(cycle) }) {
                                Text("Reassign", maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UnlinkedShortCycleRow(
    cycle: PmccShortCycle,
    hasEligibleLots: Boolean,
    onAssign: () -> Unit
) {
    Card(
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.warning.copy(alpha = 0.5f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${cycle.optionSymbol} [${cycle.status.name}]",
                    style = SchwabQuantTheme.numericTypography.tableCell
                )
                Text(
                    text = "Opened ${formatDate(cycle.openTimeMs)} • Net Credit $${fmt2(cycle.openNetCredit)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (hasEligibleLots) {
                TextButton(onClick = onAssign) {
                    Text("Assign Lot")
                }
            }
        }
    }
}

@Composable
private fun LedgerWarningBanner(title: String, body: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Text(text = title, style = SchwabQuantTheme.numericTypography.badgeMono, color = color)
            Spacer(modifier = Modifier.height(2.dp))
            Text(text = body, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun SheetBadge(text: String, color: Color) {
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

private val DATE_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US)
private val TIME_FMT: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm", Locale.US)

private fun formatDate(epochMs: Long): String =
    if (epochMs <= 0L) "Pre-History" else Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(DATE_FMT)

private fun formatTime(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault()).format(TIME_FMT)

private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun signedDollar(v: Double): String =
    if (v >= 0.0) "+$${fmt2(v)}" else "-$${fmt2(abs(v))}"
