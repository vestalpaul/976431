package com.schwabquant.app.presentation.market.signals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.analyzer.LadderOddsRow
import com.schwabquant.app.core.quant.analyzer.LadderOddsTable
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LadderOddsModal(
    oddsTable: LadderOddsTable,
    initialSector: String?,
    onDismiss: () -> Unit
) {
    val availableGroups = oddsTable.groups
    val defaultGroupId = remember(oddsTable, initialSector) {
        if (!initialSector.isNullOrBlank()) {
            oddsTable.findGroup(initialSector)?.groupId
                ?: availableGroups.firstOrNull()?.groupId
                ?: "ALL_STOCKS"
        } else {
            availableGroups.firstOrNull()?.groupId ?: "ALL_STOCKS"
        }
    }
    var selectedGroupId by rememberSaveable(defaultGroupId) { mutableStateOf(defaultGroupId) }
    var showAbove200Dma by rememberSaveable { mutableStateOf(true) }

    val selectedGroup = remember(oddsTable, selectedGroupId) {
        oddsTable.findGroup(selectedGroupId) ?: availableGroups.firstOrNull()
    }
    val targetSpyRegime = if (showAbove200Dma) {
        LadderOddsTable.SPY_ABOVE_200DMA
    } else {
        LadderOddsTable.SPY_BELOW_200DMA
    }
    val filteredRows = remember(selectedGroup, targetSpyRegime) {
        selectedGroup?.rows?.filter { it.spyRegime == targetSpyRegime }.orEmpty()
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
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
                        text = "Bottom Ladder Reference Odds (Illustrative Baseline)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Illustrative 21-day pullback-low hold baselines (0/4 vs 2+/4 steps — not audited live backtest statistics)",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }

            if (availableGroups.isNotEmpty()) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 2.dp)
                ) {
                    items(availableGroups, key = { it.groupId }) { group ->
                        FilterChip(
                            selected = group.groupId == selectedGroup?.groupId,
                            onClick = { selectedGroupId = group.groupId },
                            label = {
                                Text(
                                    text = group.displayName,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        )
                    }
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = showAbove200Dma,
                    onClick = { showAbove200Dma = true },
                    label = { Text(LadderOddsTable.SPY_ABOVE_200DMA, maxLines = 1, softWrap = false) }
                )
                FilterChip(
                    selected = !showAbove200Dma,
                    onClick = { showAbove200Dma = false },
                    label = { Text(LadderOddsTable.SPY_BELOW_200DMA, maxLines = 1, softWrap = false) }
                )
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            if (filteredRows.isEmpty()) {
                Text(
                    text = "No reference baseline rows available for this filter.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 16.dp)
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(
                        items = filteredRows,
                        key = { "${it.spyRegime}|${it.sectorLadderRegime}" }
                    ) { row ->
                        OddsMatrixRowCard(row = row)
                    }
                }
            }

            if (oddsTable.methodology.isNotBlank()) {
                Text(
                    text = oddsTable.methodology,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun OddsMatrixRowCard(row: LadderOddsRow) {
    val colors = SchwabQuantTheme.colors
    val delta = row.holdRateDeltaPct()
    val deltaColor = if (delta >= 0.0) colors.profit else colors.loss

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = row.sectorLadderRegime,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = "${if (delta >= 0.0) "+" else ""}${fmt1(delta)} pts edge",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = deltaColor,
                    maxLines = 1,
                    softWrap = false
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OddsMetricColumn(
                    title = "0/4 Steps (n=${row.sampleCount0of4})",
                    holdPct = row.holdRate0of4Pct,
                    medRetPct = row.medianReturn21d0of4Pct,
                    modifier = Modifier.weight(1f)
                )
                OddsMetricColumn(
                    title = "2+/4 Steps (n=${row.sampleCount2of4})",
                    holdPct = row.holdRate2of4Pct,
                    medRetPct = row.medianReturn21d2of4Pct,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun OddsMetricColumn(
    title: String,
    holdPct: Double,
    medRetPct: Double,
    modifier: Modifier = Modifier
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "Hold ${fmt1(holdPct)}% • Med ${if (medRetPct >= 0.0) "+" else ""}${fmt1(medRetPct)}%",
            style = SchwabQuantTheme.numericTypography.tableCell,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false
        )
    }
}

private fun fmt1(value: Double): String {
    val safe = if (value.isFinite()) value else 0.0
    return String.format(Locale.US, "%.1f", safe)
}
