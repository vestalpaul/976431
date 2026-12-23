package com.schwabquant.app.presentation.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import com.schwabquant.app.service.ShortDteArmingStatus
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ShortDteLaunchCard(
    profile: ShortDteStrategyProfile,
    executionMode: ExecutionMode,
    onOpenShortDteDesk: () -> Unit,
    modifier: Modifier = Modifier,
    armingStatus: ShortDteArmingStatus = ShortDteArmingStatus.DISARMED
) {
    val colors = SchwabQuantTheme.colors
    val modeColor = if (executionMode == ExecutionMode.LIVE) colors.loss else colors.warning
    val armingColor = when (armingStatus) {
        ShortDteArmingStatus.DISARMED -> MaterialTheme.colorScheme.onSurfaceVariant
        ShortDteArmingStatus.SHADOW_AUTO -> colors.warning
        ShortDteArmingStatus.LIVE_LEASED -> colors.loss
    }
    val armingLabel = when (armingStatus) {
        ShortDteArmingStatus.DISARMED -> "DISARMED"
        ShortDteArmingStatus.SHADOW_AUTO -> "SHADOW AUTO"
        ShortDteArmingStatus.LIVE_LEASED -> "LIVE LEASED"
    }
    val modeLabel = if (executionMode == ExecutionMode.LIVE) "LIVE" else "SHADOW"
    val config = profile.config
    val symbolsSummary = config.primarySymbols.joinToString("/")
    val putPct = formatAllocationPct(config.risk.putAllocPct)
    val callPct = formatAllocationPct(config.risk.callAllocPct)

    TerminalCard(
        modifier = modifier,
        accentRailColor = modeColor
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "INSTITUTIONAL SHORT-DTE",
                style = SchwabQuantTheme.numericTypography.sectionTag,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelemetryPill(
                    text = modeLabel,
                    color = modeColor
                )
                TelemetryPill(
                    text = armingLabel,
                    color = armingColor,
                    showDot = armingStatus != ShortDteArmingStatus.DISARMED
                )
            }
        }

        Text(
            text = profile.name,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            TelemetryPill(
                text = config.dailyTrendBias.name,
                color = MaterialTheme.colorScheme.secondary
            )
            TelemetryPill(
                text = symbolsSummary.ifBlank { "SPY/QQQ" },
                color = MaterialTheme.colorScheme.primary
            )
            TelemetryPill(
                text = config.layer3.defaultDteTier.serialKey,
                color = MaterialTheme.colorScheme.tertiary
            )
            TelemetryPill(
                text = config.executionVehicle.name,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        Text(
            text = "Put $putPct · Call $callPct",
            style = SchwabQuantTheme.numericTypography.tableCell.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Button(
            onClick = onOpenShortDteDesk,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Open Strategy Desk")
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                contentDescription = null
            )
        }
    }
}

private fun formatAllocationPct(fraction: Double): String =
    String.format(Locale.US, "%.2f%%", fraction * 100.0)
