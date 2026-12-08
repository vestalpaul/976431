package com.schwabquant.app.presentation.market.signals

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.analyzer.ActiveLadderType
import com.schwabquant.app.core.quant.analyzer.AnchoredVwapPoint
import com.schwabquant.app.core.quant.analyzer.BandPolarityFlipType
import com.schwabquant.app.core.quant.analyzer.BottomLadderState
import com.schwabquant.app.core.quant.analyzer.DailyRawIndicatorRow
import com.schwabquant.app.core.quant.analyzer.ExtendedRunState
import com.schwabquant.app.core.quant.analyzer.ExtendedTier
import com.schwabquant.app.core.quant.analyzer.LadderStepCheck
import com.schwabquant.app.core.quant.analyzer.NarrowingRangeSqueeze
import com.schwabquant.app.core.quant.analyzer.PatternBreakSignal
import com.schwabquant.app.core.quant.analyzer.PositionInvalidationMetrics
import com.schwabquant.app.core.quant.analyzer.PriceBandZone
import com.schwabquant.app.core.quant.analyzer.ReminderAlert
import com.schwabquant.app.core.quant.analyzer.ReminderAlertSeverity
import com.schwabquant.app.core.quant.analyzer.SellingAbatementState
import com.schwabquant.app.core.quant.analyzer.SelloffGuardState
import com.schwabquant.app.core.quant.analyzer.TopLadderState
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.domain.model.StockAnalyzerReport
import com.schwabquant.app.presentation.market.ChandelierTelemetryUiModel
import com.schwabquant.app.presentation.market.MarketDetailUiState
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

private enum class SignalsSubTab(val label: String) {
    REMINDERS("Reminders"),
    INDICATORS("Indicators"),
    RAW_DATA("Raw Data")
}

@Composable
fun SignalsTabContent(
    state: MarketDetailUiState,
    onRetry: () -> Unit,
    onCsvExportResult: (String) -> Unit,
    onSelectChandelierAnchorMode: (ChandelierAnchorMode) -> Unit = {},
    modifier: Modifier = Modifier
) {
    val report = state.signalsReport
    var selectedSubTab by rememberSaveable { mutableStateOf(SignalsSubTab.REMINDERS) }
    var showRulesHelp by rememberSaveable { mutableStateOf(false) }
    var showLadderOdds by rememberSaveable { mutableStateOf(false) }

    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val csvCreateLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        val activeReport = state.signalsReport
        if (uri == null || activeReport == null) return@rememberLauncherForActivityResult
        scope.launch {
            val writeResult = withContext(Dispatchers.IO) {
                runCatching {
                    val csvPayload = RawDataCsvFormatter.format(activeReport.ladder.rawRows)
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(csvPayload.toByteArray(Charsets.UTF_8))
                        stream.flush()
                    } ?: error("Unable to open destination file.")
                }
            }
            writeResult.onSuccess {
                onCsvExportResult("Exported ${activeReport.ladder.rawRows.size} rows to CSV.")
            }.onFailure { err ->
                onCsvExportResult(err.message ?: "CSV export failed.")
            }
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        when {
            state.isLoadingSignals && report == null -> {
                Column(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator()
                    Text(
                        text = "Analyzing 2-year history for ${state.symbol}...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            report == null -> {
                Column(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = state.signalsErrorMessage ?: "Signals unavailable for ${state.symbol}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    Button(onClick = onRetry) {
                        Text("Retry Signals")
                    }
                }
            }

            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (report.isProvisionalIntraday) {
                        item(key = "provisional_banner") {
                            ProvisionalIntradayBanner(asOfDate = report.asOfDate)
                        }
                    }

                    item(key = "telemetry_card") {
                        TickerTelemetryCard(
                            report = report,
                            onOpenHelp = { showRulesHelp = true }
                        )
                    }

                    item(key = "signals_subtabs") {
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SignalsSubTab.entries.forEachIndexed { idx, subTab ->
                                SegmentedButton(
                                    selected = selectedSubTab == subTab,
                                    onClick = { selectedSubTab = subTab },
                                    shape = SegmentedButtonDefaults.itemShape(
                                        index = idx,
                                        count = SignalsSubTab.entries.size
                                    ),
                                    label = {
                                        Text(
                                            text = subTab.label,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                )
                            }
                        }
                    }

                    when (selectedSubTab) {
                        SignalsSubTab.REMINDERS -> {
                            report.ladder.reminderAlert?.let { alert ->
                                item(key = "reminder_alert") {
                                    ReminderAlertBanner(alert = alert)
                                }
                            }

                            when (report.ladder.activeLadder) {
                                ActiveLadderType.BOTTOM -> {
                                    report.ladder.bottomLadder?.let { bottom ->
                                        item(key = "bottom_ladder") {
                                            BottomLadderCard(
                                                bottom = bottom,
                                                positionInvalidation = report.positionInvalidation,
                                                onOpenOdds = { showLadderOdds = true }
                                            )
                                        }
                                    }
                                }
                                ActiveLadderType.TOP -> {
                                    report.ladder.topLadder?.let { top ->
                                        item(key = "top_ladder") {
                                            TopLadderCard(top = top)
                                        }
                                    }
                                }
                                ActiveLadderType.NONE -> Unit
                            }

                            report.ladder.selloffGuard?.takeIf { it.isActive }?.let { guard ->
                                item(key = "selloff_guard") {
                                    SelloffGuardCard(guard = guard)
                                }
                            }

                            report.ladder.extendedRun?.takeIf { it.isActive }?.let { extended ->
                                item(key = "extended_run") {
                                    ExtendedRunCard(extended = extended)
                                }
                            }

                            item(key = "sr_zones") {
                                SupportResistanceBandsCard(report = report)
                            }

                            state.chandelierTelemetry?.let { chandelier ->
                                item(key = "chandelier_exit_telemetry") {
                                    ChandelierExitTelemetryCard(
                                        telemetry = chandelier,
                                        onSelectAnchorMode = onSelectChandelierAnchorMode
                                    )
                                }
                            }

                            if (report.ladder.anchoredVwaps.isNotEmpty()) {
                                item(key = "anchored_vwaps") {
                                    AnchoredVwapsCard(vwaps = report.ladder.anchoredVwaps)
                                }
                            }

                            if (report.ladder.patternBreaks.isNotEmpty()) {
                                item(key = "pattern_breaks") {
                                    PatternBreaksCard(breaks = report.ladder.patternBreaks)
                                }
                            }

                            if (report.ladder.activeLadder == ActiveLadderType.NONE &&
                                report.ladder.selloffGuard?.isActive != true &&
                                report.ladder.extendedRun?.isActive != true
                            ) {
                                item(key = "neutral_state_note") {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = SchwabQuantTheme.colors.surfaceElevated,
                                        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "No active Bottom/Top Ladder or extreme stretch guard on ${report.symbol}. Horizontal S/R levels remain monitored above.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            }
                        }

                        SignalsSubTab.INDICATORS -> {
                            item(key = "plain_english_indicators") {
                                IndicatorsGridCard(
                                    latest = report.ladder.latestIndicators,
                                    currentClose = report.currentClose
                                )
                            }
                        }

                        SignalsSubTab.RAW_DATA -> {
                            item(key = "raw_data_table") {
                                RawDataTableSection(
                                    symbol = report.symbol,
                                    asOfDate = report.asOfDate,
                                    rows = report.ladder.rawRows,
                                    onExportCsv = {
                                        val fileName = RawDataCsvFormatter.suggestedFileName(
                                            symbol = report.symbol,
                                            asOfDate = report.asOfDate
                                        )
                                        csvCreateLauncher.launch(fileName)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRulesHelp) {
        ReminderRulesHelpSheet(onDismiss = { showRulesHelp = false })
    }

    if (showLadderOdds && report != null) {
        LadderOddsModal(
            oddsTable = report.ladderOdds,
            initialSector = report.fundamentals?.sector,
            onDismiss = { showLadderOdds = false }
        )
    }
}

@Composable
private fun ProvisionalIntradayBanner(asOfDate: String) {
    val colors = SchwabQuantTheme.colors
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.warning.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "RTH Provisional Bar ($asOfDate): today's close is unsettled until 4:00 PM ET. ✕ marks steps disagreeing with yesterday's settled close.",
            style = MaterialTheme.typography.bodySmall,
            color = colors.warning,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
        )
    }
}

@Composable
private fun TickerTelemetryCard(
    report: StockAnalyzerReport,
    onOpenHelp: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val fund = report.fundamentals
    val profile = report.ladder.monthlyProfile
    val sixMoText = profile.sixMonthReturnPct?.takeIf { it.isFinite() }?.let { pct ->
        "${if (pct >= 0.0) "+" else ""}${fmt1(pct)}%"
    } ?: "--"
    val sixMoColor = profile.sixMonthReturnPct?.let {
        if (it >= 0.0) colors.profit else colors.loss
    } ?: MaterialTheme.colorScheme.onSurface
    val w52Text = if (fund?.week52Low != null && fund.week52High != null) {
        "$${fmt2(fund.week52Low)}–$${fmt2(fund.week52High)}"
    } else {
        "--"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${report.symbol} Stock Analyzer",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "As of ${report.asOfDate} • ${report.ladder.rawRows.size} sessions",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(
                    onClick = onOpenHelp,
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = "When does each reminder show?",
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMetricTile(
                    label = "6M Return",
                    value = sixMoText,
                    valueColor = sixMoColor,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Market Cap",
                    value = formatMarketCap(fund?.marketCap),
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "52W Range",
                    value = w52Text,
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMetricTile(
                    label = "P/E (TTM)",
                    value = fund?.peRatio?.takeIf { it.isFinite() }?.let { fmt1(it) } ?: "--",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Div Yield",
                    value = fund?.divYieldPct?.takeIf { it.isFinite() }?.let { "${fmt2(it)}%" } ?: "--",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Normal / Worst Mo",
                    value = "±${fmt1(profile.normalMonthPct)}% / ${fmt1(profile.worstMonthPct)}%",
                    modifier = Modifier.weight(1.3f)
                )
            }
        }
    }
}

@Composable
private fun TelemetryMetricTile(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    valueColor: Color = MaterialTheme.colorScheme.onSurface
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                style = SchwabQuantTheme.numericTypography.tableCell,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun ReminderAlertBanner(alert: ReminderAlert) {
    val colors = SchwabQuantTheme.colors
    val accent = when (alert.severity) {
        ReminderAlertSeverity.ACTIONABLE_BULLISH -> colors.profit
        ReminderAlertSeverity.ACTIONABLE_CAUTION -> colors.warning
        ReminderAlertSeverity.ACTIONABLE_BEARISH -> colors.loss
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = accent.copy(alpha = 0.14f),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.60f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = alert.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = accent
            )
            Text(
                text = alert.summary,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun BottomLadderCard(
    bottom: BottomLadderState,
    positionInvalidation: PositionInvalidationMetrics?,
    onOpenOdds: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.profit.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Bottom Ladder — ${bottom.stepsCompleted}/4",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.profit
                    )
                    Text(
                        text = "Pullback low $${fmt2(bottom.pullbackLow)} (${bottom.pullbackLowDate}) • Prior peak $${fmt2(bottom.priorPeak)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = onOpenOdds) {
                    Text("Bottom Ladder odds", maxLines = 1, softWrap = false)
                }
            }

            LinearProgressIndicator(
                progress = { (bottom.stepsCompleted.coerceIn(0, 4)) / 4f },
                color = colors.profit,
                trackColor = colors.surfaceElevated,
                modifier = Modifier.fillMaxWidth()
            )

            bottom.steps.forEach { step ->
                LadderStepRow(step = step, positiveColor = colors.profit)
            }

            // Red "Wrong if" invalidation box
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.loss.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.50f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "Wrong if: closes at or below $${fmt2(bottom.wrongIfPrice)} (resets ladder)",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.loss,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                )
            }

            // Blue "Your Position" invalidation box
            positionInvalidation?.let { pos ->
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val pnlSign = if (pos.currentPnlPct >= 0.0) "+" else ""
                        val invSign = if (pos.lossAtPullbackLowDollars >= 0.0) "+" else "-"
                        val invPctSign = if (pos.lossAtPullbackLowPct >= 0.0) "+" else ""
                        Text(
                            text = "Your Position: ${fmt0(pos.shares)} sh @ $${fmt2(pos.avgCost)} (${pnlSign}${fmt1(pos.currentPnlPct)}%)",
                            style = SchwabQuantTheme.numericTypography.tableCell,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "At $${fmt2(pos.pullbackLowPrice)} invalidation: ${invSign}$${fmt2(abs(pos.lossAtPullbackLowDollars))} (${invPctSign}${fmt1(pos.lossAtPullbackLowPct)}%)",
                            style = SchwabQuantTheme.numericTypography.tableCell,
                            color = MaterialTheme.colorScheme.onPrimaryContainer
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TopLadderCard(top: TopLadderState) {
    val colors = SchwabQuantTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Top Ladder — ${top.stepsCompleted}/4",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.loss
                    )
                    Text(
                        text = "Run peak $${fmt2(top.runPeak)} (${top.runPeakDate})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (top.isBlowOff) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.loss.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, colors.loss)
                    ) {
                        Text(
                            text = "BLOW-OFF",
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = colors.loss,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            LinearProgressIndicator(
                progress = { (top.stepsCompleted.coerceIn(0, 4)) / 4f },
                color = colors.loss,
                trackColor = colors.surfaceElevated,
                modifier = Modifier.fillMaxWidth()
            )

            top.steps.forEach { step ->
                LadderStepRow(step = step, positiveColor = colors.loss)
            }
        }
    }
}

@Composable
private fun LadderStepRow(
    step: LadderStepCheck,
    positiveColor: Color
) {
    val colors = SchwabQuantTheme.colors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        when {
            step.intradayConflict -> Icon(
                imageVector = Icons.Filled.Close,
                contentDescription = "Intraday conflict",
                tint = colors.warning,
                modifier = Modifier.size(18.dp)
            )
            step.met -> Icon(
                imageVector = Icons.Filled.CheckCircle,
                contentDescription = "Met",
                tint = positiveColor,
                modifier = Modifier.size(18.dp)
            )
            else -> Icon(
                imageVector = Icons.Filled.RadioButtonUnchecked,
                contentDescription = "Pending",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp)
            )
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Step ${step.stepNumber}: ${step.label}",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (step.met) FontWeight.SemiBold else FontWeight.Normal
            )
            Text(
                text = step.detail,
                style = MaterialTheme.typography.labelSmall,
                color = if (step.intradayConflict) colors.warning else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        step.thresholdPrice?.takeIf { it.isFinite() }?.let { threshold ->
            Text(
                text = "$${fmt2(threshold)}",
                style = SchwabQuantTheme.numericTypography.tableCell,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun SelloffGuardCard(guard: SelloffGuardState) {
    val colors = SchwabQuantTheme.colors
    val sellingLabel = when (guard.sellingState) {
        SellingAbatementState.MAKING_NEW_LOWS -> "Still making new lows"
        SellingAbatementState.ONE_CLOSE_NO_NEW_LOW -> "1 close off lows (watch)"
        SellingAbatementState.ABATED_2_PLUS_CLOSES -> "2+ closes off lows (abated)"
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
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
                Text(
                    text = "Avoid Buying Too Early",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.warning
                )
                guard.fallingFastLabel?.let { label ->
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = colors.loss.copy(alpha = 0.16f),
                        border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.6f))
                    ) {
                        Text(
                            text = label,
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = colors.loss,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            Text(
                text = "RSI(14) ${fmt1(guard.rsi14)} • $sellingLabel • ${guard.sessionsRsiAtOrBelow30}d RSI<=30",
                style = SchwabQuantTheme.numericTypography.tableCell
            )
            Text(
                text = "5d move ${fmt1(guard.fiveDayMovePct)}% vs usual ±${fmt1(guard.usualWeeklyMovePct)}% • Intraday range ${fmt1(guard.intradayRangePct)}%",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (guard.oversoldRecoveryActive || guard.momentumTurnActive) {
                val flags = buildList {
                    if (guard.oversoldRecoveryActive) add("Oversold recovery (>30)")
                    if (guard.momentumTurnActive) {
                        add(if (guard.momentumTurnBelow20Dma) "MACD turn (below 20DMA)" else "MACD turn")
                    }
                }.joinToString(" • ")
                Text(
                    text = flags,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun ExtendedRunCard(extended: ExtendedRunState) {
    val colors = SchwabQuantTheme.colors
    val tierLabel = when (extended.tier) {
        ExtendedTier.EXTENDED -> "Extended"
        ExtendedTier.MEANINGFULLY_STRETCHED -> "Meaningfully Stretched"
        ExtendedTier.SIGNIFICANTLY_EXTENDED -> "Significantly Extended"
    }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Avoid Selling Too Early",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.profit
                )
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = colors.warning.copy(alpha = 0.16f),
                    border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.6f))
                ) {
                    Text(
                        text = tierLabel,
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = colors.warning,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
            val dma50Sign = if (extended.pctAbove50Dma >= 0.0) "+" else ""
            Text(
                text = "RSI(14) ${fmt1(extended.rsi14)} (${extended.consecutiveRsi70Sessions}d >=70) • ${dma50Sign}${fmt1(extended.pctAbove50Dma)}% vs 50DMA • ${fmt1(extended.pctOff20DayHigh)}% off 20D high",
                style = SchwabQuantTheme.numericTypography.tableCell
            )
        }
    }
}

@Composable
private fun SupportResistanceBandsCard(report: StockAnalyzerReport) {
    val colors = SchwabQuantTheme.colors
    val zones = report.zones
    val resistanceToShow = buildList {
        addAll(zones.resistanceBands)
        val sq = zones.squeezeBand
        if (sq != null && sq.isAbovePrice && none { it.id == sq.id }) {
            add(sq)
        }
    }
    val supportToShow = buildList {
        addAll(zones.supportBands)
        val sq = zones.squeezeBand
        if (sq != null && !sq.isAbovePrice && none { it.id == sq.id }) {
            add(sq)
        }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "2-Year Support & Resistance Bands",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )

            zones.squeeze?.takeIf { it.isActive }?.let { squeeze ->
                SqueezeBanner(squeeze = squeeze)
            }

            if (resistanceToShow.isEmpty() && supportToShow.isEmpty()) {
                Text(
                    text = "Insufficient pivot clusters in the 2-year window.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                if (resistanceToShow.isNotEmpty()) {
                    Text(
                        text = "Resistance Above / Active",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.loss
                    )
                    resistanceToShow.forEach { band ->
                        PriceBandRow(band = band, accentColor = colors.loss)
                    }
                }
                if (supportToShow.isNotEmpty()) {
                    Text(
                        text = "Support Below",
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.profit
                    )
                    supportToShow.forEach { band ->
                        PriceBandRow(band = band, accentColor = colors.profit)
                    }
                }
            }
        }
    }
}

@Composable
private fun SqueezeBanner(squeeze: NarrowingRangeSqueeze) {
    val statusText = if (squeeze.breakoutDirection != null) {
        "▲ Narrowing-Range Squeeze broke ${squeeze.breakoutDirection} (${squeeze.sessionsSinceBreakout}d ago)"
    } else {
        "▲ Narrowing-Range Squeeze active (${fmt0(squeeze.contractionRatio * 100.0)}% width since ${squeeze.startDate})"
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.50f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "$statusText • Mid $${fmt2(squeeze.squeezeMidPrice)}",
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
        )
    }
}

@Composable
private fun PriceBandRow(
    band: PriceBandZone,
    accentColor: Color
) {
    val colors = SchwabQuantTheme.colors
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${if (band.isSqueezeBand) "▲ " else ""}$${fmt2(band.lowPrice)} – $${fmt2(band.highPrice)}",
                    style = SchwabQuantTheme.numericTypography.tableCell,
                    fontWeight = FontWeight.SemiBold,
                    color = accentColor
                )
                val safeDist = band.distancePctFromClose.takeIf { it.isFinite() } ?: 0.0
                val formattedDist = when {
                    abs(safeDist) < 0.05 -> "0.0%"
                    safeDist > 0.0 -> "+${fmt1(safeDist)}%"
                    else -> "-${fmt1(abs(safeDist))}%"
                }
                Text(
                    text = "$formattedDist • ${band.totalTouches} touches",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false
                )
            }
            Text(
                text = "${band.highTouchCount}H / ${band.lowTouchCount}L (${band.firstTouchDate} → ${band.lastTouchDate})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (band.polarityFlip.type != BandPolarityFlipType.NONE && band.polarityFlip.summary.isNotBlank()) {
                Text(
                    text = band.polarityFlip.summary,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warning
                )
            }
        }
    }
}

@Composable
private fun AnchoredVwapsCard(vwaps: List<AnchoredVwapPoint>) {
    val colors = SchwabQuantTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Anchored VWAPs",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            vwaps.forEach { vwap ->
                val distColor = if (vwap.distancePct >= 0.0) colors.profit else colors.loss
                val sign = if (vwap.distancePct >= 0.0) "+" else ""
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(text = vwap.anchorType, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "Anchored ${vwap.anchorDate}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "$${fmt2(vwap.vwapPrice)} (${sign}${fmt1(vwap.distancePct)}%)",
                        style = SchwabQuantTheme.numericTypography.tableCell,
                        fontWeight = FontWeight.SemiBold,
                        color = distColor,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun PatternBreaksCard(breaks: List<PatternBreakSignal>) {
    val colors = SchwabQuantTheme.colors
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = "Recent Pattern Breaks (5 Sessions)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            breaks.forEach { brk ->
                val color = if (brk.direction.equals("BEARISH", ignoreCase = true)) colors.loss else colors.profit
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = brk.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = color,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = brk.date,
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun IndicatorsGridCard(
    latest: DailyRawIndicatorRow?,
    currentClose: Double
) {
    if (latest == null) {
        Text(
            text = "No daily indicator snapshot available.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val items = buildPlainEnglishIndicators(latest, currentClose)
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items.chunked(2).forEach { pair ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                pair.forEach { item ->
                    IndicatorExplainCard(item = item, modifier = Modifier.weight(1f))
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

private data class PlainEnglishIndicator(
    val title: String,
    val valueText: String,
    val summary: String,
    val isBullish: Boolean?
)

private fun buildPlainEnglishIndicators(
    row: DailyRawIndicatorRow,
    close: Double
): List<PlainEnglishIndicator> {
    fun maCard(name: String, ma: Double?): PlainEnglishIndicator {
        if (ma == null || !ma.isFinite() || ma <= 0.0 || close <= 0.0) {
            return PlainEnglishIndicator(name, "--", "Needs more history", null)
        }
        val pct = ((close - ma) / ma) * 100.0
        val safePct = if (pct.isFinite()) pct else 0.0
        val above = close >= ma
        val dir = if (above) "Above by ${fmt1(safePct)}%" else "Below by ${fmt1(abs(safePct))}%"
        return PlainEnglishIndicator(name, "$${fmt2(ma)}", dir, above)
    }

    val rsiCard = row.rsi14?.takeIf { it.isFinite() }?.let { rsi ->
        val (desc, bull) = when {
            rsi >= 70.0 -> "Overbought momentum" to true
            rsi <= 30.0 -> "Oversold pullback" to false
            rsi >= 50.0 -> "Healthy bullish momentum" to true
            else -> "Weak / defensive momentum" to false
        }
        PlainEnglishIndicator("RSI (14)", fmt1(rsi), desc, bull)
    } ?: PlainEnglishIndicator("RSI (14)", "--", "Needs 15+ sessions", null)

    val macdCard = if (row.macdLine != null && row.macdSignal != null && row.macdHistogram != null &&
        row.macdLine.isFinite() && row.macdSignal.isFinite() && row.macdHistogram.isFinite()
    ) {
        val bull = row.macdHistogram > 0.0
        val desc = if (bull) "Above signal (+${fmt2(row.macdHistogram)})" else "Below signal (${fmt2(row.macdHistogram)})"
        PlainEnglishIndicator("MACD (12,26,9)", fmt2(row.macdLine), desc, bull)
    } else {
        PlainEnglishIndicator("MACD (12,26,9)", "--", "Needs 35+ sessions", null)
    }

    val volCard = if (row.volSma20 != null && row.volSma20.isFinite() && row.volSma20 > 0.0) {
        val ratio = row.volume.toDouble() / row.volSma20
        val safeRatio = if (ratio.isFinite()) ratio else 0.0
        val desc = if (safeRatio >= 1.2) "Elevated volume (${fmt2(safeRatio)}x avg)" else "${fmt2(safeRatio)}x 20D avg"
        PlainEnglishIndicator("Volume vs 20D", formatCompactVol(row.volume), desc, safeRatio >= 1.0)
    } else {
        PlainEnglishIndicator("Volume vs 20D", formatCompactVol(row.volume), "Needs 20+ sessions", null)
    }

    return listOf(
        maCard("EMA (8)", row.ema8),
        maCard("SMA (10)", row.sma10),
        maCard("SMA (20)", row.sma20),
        maCard("SMA (50)", row.sma50),
        maCard("SMA (200)", row.sma200),
        rsiCard,
        macdCard,
        volCard
    )
}

@Composable
private fun IndicatorExplainCard(
    item: PlainEnglishIndicator,
    modifier: Modifier = Modifier
) {
    val colors = SchwabQuantTheme.colors
    val accent = when (item.isBullish) {
        true -> colors.profit
        false -> colors.loss
        null -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = item.valueText,
                style = SchwabQuantTheme.numericTypography.metricValue,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = item.summary,
                style = MaterialTheme.typography.bodySmall,
                color = accent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun RawDataTableSection(
    symbol: String,
    asOfDate: String,
    rows: List<DailyRawIndicatorRow>,
    onExportCsv: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val hScroll = rememberScrollState()
    val newestFirst = remember(rows) { rows.asReversed() }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "$symbol Raw Daily Indicators",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${rows.size} rows (through $asOfDate)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Button(
                    onClick = onExportCsv,
                    enabled = rows.isNotEmpty()
                ) {
                    Icon(
                        imageVector = Icons.Filled.Download,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export CSV", maxLines = 1, softWrap = false)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(hScroll)
            ) {
                RawTableHeaderRow()
                HorizontalDivider(color = colors.borderSubtle)
                val visibleRows = remember(newestFirst) { newestFirst.take(120) }
                visibleRows.forEach { row ->
                    RawTableDataRow(row = row)
                    HorizontalDivider(color = colors.borderSubtle.copy(alpha = 0.4f))
                }
                if (newestFirst.size > 120) {
                    Text(
                        text = "Showing latest 120 of ${newestFirst.size} sessions in preview. Export CSV for all ${newestFirst.size} rows.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun RawTableHeaderRow() {
    Row(
        modifier = Modifier.padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RawCell("Date", 92.dp, FontWeight.Bold)
        RawCell("Close", 68.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Open", 68.dp, FontWeight.Bold, TextAlign.End)
        RawCell("High", 68.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Low", 68.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Vol", 70.dp, FontWeight.Bold, TextAlign.End)
        RawCell("EMA8", 66.dp, FontWeight.Bold, TextAlign.End)
        RawCell("SMA10", 66.dp, FontWeight.Bold, TextAlign.End)
        RawCell("SMA20", 66.dp, FontWeight.Bold, TextAlign.End)
        RawCell("SMA50", 66.dp, FontWeight.Bold, TextAlign.End)
        RawCell("SMA200", 68.dp, FontWeight.Bold, TextAlign.End)
        RawCell("RSI14", 54.dp, FontWeight.Bold, TextAlign.End)
        RawCell("MACD", 62.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Sig", 62.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Hist", 62.dp, FontWeight.Bold, TextAlign.End)
        RawCell("Vol20", 70.dp, FontWeight.Bold, TextAlign.End)
    }
}

@Composable
private fun RawTableDataRow(row: DailyRawIndicatorRow) {
    Row(
        modifier = Modifier.padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        RawCell(row.isoDate, 92.dp)
        RawCell(fmt2(row.close), 68.dp, align = TextAlign.End)
        RawCell(fmt2(row.open), 68.dp, align = TextAlign.End)
        RawCell(fmt2(row.high), 68.dp, align = TextAlign.End)
        RawCell(fmt2(row.low), 68.dp, align = TextAlign.End)
        RawCell(formatCompactVol(row.volume), 70.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.ema8), 66.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.sma10), 66.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.sma20), 66.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.sma50), 66.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.sma200), 68.dp, align = TextAlign.End)
        RawCell(row.rsi14?.takeIf { it.isFinite() }?.let { fmt1(it) } ?: "--", 54.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.macdLine), 62.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.macdSignal), 62.dp, align = TextAlign.End)
        RawCell(fmtOpt2(row.macdHistogram), 62.dp, align = TextAlign.End)
        RawCell(row.volSma20?.takeIf { it.isFinite() }?.let { formatCompactVol(it.toLong()) } ?: "--", 70.dp, align = TextAlign.End)
    }
}

@Composable
private fun RawCell(
    text: String,
    width: Dp,
    weight: FontWeight = FontWeight.Normal,
    align: TextAlign = TextAlign.Start
) {
    Text(
        text = text,
        style = SchwabQuantTheme.numericTypography.tableCell,
        fontWeight = weight,
        textAlign = align,
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.width(width)
    )
}

@Composable
private fun ChandelierExitTelemetryCard(
    telemetry: ChandelierTelemetryUiModel,
    onSelectAnchorMode: (ChandelierAnchorMode) -> Unit
) {
    val colors = SchwabQuantTheme.colors
    val phaseLabel = when (telemetry.phase) {
        ChandelierPhase.INITIAL_STRUCTURAL -> "INITIAL STRUCTURAL"
        ChandelierPhase.CHANDELIER_ACTIVE -> "CHANDELIER ACTIVE"
        ChandelierPhase.TRIGGERED -> "TRIGGERED"
    }
    val phaseColor = when (telemetry.phase) {
        ChandelierPhase.INITIAL_STRUCTURAL -> colors.warning
        ChandelierPhase.CHANDELIER_ACTIVE -> colors.profit
        ChandelierPhase.TRIGGERED -> colors.loss
    }
    val provenanceLabel = if (telemetry.isPositionAnchored) "POSITION" else "PREVIEW"
    val provenanceColor = if (telemetry.isPositionAnchored) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val closeAnchorLabel = if (telemetry.side == PositionSide.SHORT) "Lowest Close" else "Highest Close"
    val extremeAnchorLabel = if (telemetry.side == PositionSide.SHORT) "Lowest Low" else "Highest High"
    val distText = telemetry.stopDistancePct?.takeIf { it.isFinite() }?.let { dist ->
        "${if (dist >= 0.0) "+" else ""}${fmt2(dist)}%"
    } ?: "--"
    val atrText = if (telemetry.atrReady && telemetry.atr != null) {
        "$${fmt2(telemetry.atr)}"
    } else {
        "Warming"
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Chandelier Exit (Read-Only)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = provenanceColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, provenanceColor.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = provenanceLabel,
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = provenanceColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = phaseColor.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, phaseColor.copy(alpha = 0.55f))
                    ) {
                        Text(
                            text = phaseLabel,
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = phaseColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = telemetry.anchorMode == ChandelierAnchorMode.HIGHEST_CLOSE,
                    onClick = { onSelectAnchorMode(ChandelierAnchorMode.HIGHEST_CLOSE) },
                    label = { Text(closeAnchorLabel) }
                )
                FilterChip(
                    selected = telemetry.anchorMode == ChandelierAnchorMode.HIGHEST_HIGH,
                    onClick = { onSelectAnchorMode(ChandelierAnchorMode.HIGHEST_HIGH) },
                    label = { Text(extremeAnchorLabel) }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMetricTile(
                    label = "Active Stop",
                    value = "$${fmt2(telemetry.activeStop)}",
                    valueColor = phaseColor,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Stop Dist",
                    value = distText,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Peak R",
                    value = "${fmt2(telemetry.peakR)}R",
                    modifier = Modifier.weight(1f)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                TelemetryMetricTile(
                    label = "Active k",
                    value = "${fmt1(telemetry.activeK)}x",
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "ATR(${telemetry.atrPeriod})",
                    value = atrText,
                    modifier = Modifier.weight(1f)
                )
                TelemetryMetricTile(
                    label = "Side",
                    value = telemetry.side.name,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

private fun formatMarketCap(rawCap: Double?): String {
    val cap = rawCap?.takeIf { it.isFinite() && it > 0.0 } ?: return "--"
    // Schwab /instruments marketCap may arrive in millions (e.g., 3400000.0 for $3.4T) or raw dollars
    val dollars = if (cap < 1_000_000_000.0) cap * 1_000_000.0 else cap
    return when {
        dollars >= 1_000_000_000_000.0 -> "$${fmt2(dollars / 1_000_000_000_000.0)}T"
        dollars >= 1_000_000_000.0 -> "$${fmt1(dollars / 1_000_000_000.0)}B"
        else -> "$${fmt0(dollars / 1_000_000.0)}M"
    }
}

private fun formatCompactVol(vol: Long): String {
    val v = vol.coerceAtLeast(0L)
    return when {
        v >= 1_000_000_000L -> "${fmt2(v / 1_000_000_000.0)}B"
        v >= 1_000_000L -> "${fmt1(v / 1_000_000.0)}M"
        v >= 1_000L -> "${fmt0(v / 1_000.0)}K"
        else -> v.toString()
    }
}

private fun fmt0(v: Double): String = if (v.isFinite()) String.format(Locale.US, "%.0f", v) else "0"
private fun fmt1(v: Double): String = if (v.isFinite()) String.format(Locale.US, "%.1f", v) else "0.0"
private fun fmt2(v: Double): String = if (v.isFinite()) String.format(Locale.US, "%.2f", v) else "0.00"
private fun fmtOpt2(v: Double?): String = v?.takeIf { it.isFinite() }?.let { fmt2(it) } ?: "--"
