package com.schwabquant.app.presentation.market.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.presentation.market.MarketDataOrigin
import com.schwabquant.app.presentation.market.MarketDetailUiState
import com.schwabquant.app.presentation.theme.LocalAppThemeType
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale

@Composable
fun ChartTabContent(
    state: MarketDetailUiState,
    onSelectTimeframe: (ChartTimeframe) -> Unit,
    onToggleEma9: () -> Unit,
    onToggleEma21: () -> Unit,
    onToggleSma50: () -> Unit,
    onToggleSma200: () -> Unit,
    onToggleRma: () -> Unit,
    onToggleVwap: () -> Unit,
    onCycleRsiMode: () -> Unit,
    onToggleAnalyzerZones: () -> Unit,
    onToggleAnalyzerAvwap: () -> Unit,
    onToggleAnalyzerLevels: () -> Unit,
    onOpenTimezonePicker: () -> Unit,
    onOpenStudiesManager: () -> Unit,
    onClearStrategyOverlay: () -> Unit,
    onCrosshairTelemetry: (CrosshairTelemetry) -> Unit,
    modifier: Modifier = Modifier
) {
    val themeType = LocalAppThemeType.current
    val themePayload = remember(themeType) { ChartThemeMapper.fromAppTheme(themeType) }
    val activeUpperStudyTypes = remember(state.computedStudies) {
        state.computedStudies
            .filter { !it.intradayOnlySkipped && it.pane == StudyPane.UPPER }
            .mapTo(HashSet()) { it.type }
    }
    val effectiveCanvasToggles = remember(state.overlayToggles, activeUpperStudyTypes) {
        state.overlayToggles.copy(
            ema9 = state.overlayToggles.ema9 && StudyType.EMA !in activeUpperStudyTypes,
            ema21 = state.overlayToggles.ema21 && StudyType.EMA !in activeUpperStudyTypes,
            sma50 = state.overlayToggles.sma50 && StudyType.SMA !in activeUpperStudyTypes,
            sma200 = state.overlayToggles.sma200 && StudyType.SMA !in activeUpperStudyTypes,
            rma = state.overlayToggles.rma && StudyType.RMA !in activeUpperStudyTypes,
            vwap = state.overlayToggles.vwap && StudyType.VWAP_BANDS !in activeUpperStudyTypes
        )
    }
    val chartDataPayload = remember(
        state.chartResetCounter,
        state.timeframe,
        effectiveCanvasToggles,
        themePayload
    ) {
        if (state.candles.isEmpty()) {
            null
        } else {
            ChartThemeMapper.buildChartPayload(
                candles = state.candles,
                indicators = state.indicators,
                toggles = effectiveCanvasToggles,
                theme = themePayload,
                fitContent = true,
                initialVisibleBars = ChartTimeframeMapper.initialVisibleBars(state.timeframe)
            )
        }
    }

    val studiesPayload = remember(
        state.chartResetCounter,
        state.computedStudies,
        state.indicators.rsi14,
        state.indicators.rsi2,
        state.overlayToggles.rsiMode,
        themePayload
    ) {
        if (state.candles.isEmpty()) {
            null
        } else {
            val legacyRsiPts = when (state.overlayToggles.rsiMode) {
                RsiPaneMode.OFF -> emptyList()
                RsiPaneMode.RSI_14 -> state.indicators.rsi14
                RsiPaneMode.RSI_2 -> state.indicators.rsi2
            }
            ChartStudiesBridgeMapper.buildPayload(
                computedStudies = state.computedStudies,
                legacyRsiPoints = legacyRsiPts,
                legacyRsiMode = state.overlayToggles.rsiMode,
                accentColor = themePayload.accentColor
            )
        }
    }

    val liveBarUpdate = remember(state.latestLiveBar, themePayload) {
        state.latestLiveBar?.let { bar -> ChartThemeMapper.buildLiveBarUpdate(bar, themePayload) }
    }

    val combinedPriceLines = remember(
        state.baseOverlayPriceLines,
        state.analyzerChartOverlays,
        state.previewStrategyLines,
        themePayload
    ) {
        val effectiveBaseLines = resolveEffectiveBasePriceLines(
            baseLines = state.baseOverlayPriceLines,
            analyzerOverlays = state.analyzerChartOverlays
        )
        val strategyLines = state.previewStrategyLines.map { line ->
            JsPriceLine(
                price = line.price,
                color = if (line.isBreakeven) "#FFB300" else "#A78BFA",
                lineWidth = if (line.isBreakeven) 2 else 1,
                dashed = true,
                title = line.label
            )
        }
        effectiveBaseLines + strategyLines
    }

    Column(modifier = modifier.fillMaxSize()) {
        // 1. Crosshair OHLCV Telemetry Header
        CrosshairTelemetryStrip(state = state)

        // 2. Timeframe Chips (1m..1W) + Streamer Live/Simulated Badge
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LazyRow(
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                contentPadding = PaddingValues(end = 6.dp)
            ) {
                items(ChartTimeframe.entries, key = { it.name }) { tf ->
                    FilterChip(
                        selected = state.timeframe == tf,
                        onClick = { onSelectTimeframe(tf) },
                        label = { Text(tf.label, style = SchwabQuantTheme.numericTypography.badgeMono) }
                    )
                }
            }
            val feedText = when {
                state.isChartStreamingLive -> "WS LIVE"
                state.chartDataOrigin == MarketDataOrigin.LIVE -> "REST"
                state.chartDataOrigin == MarketDataOrigin.DEMO -> "SIM"
                else -> "NO DATA"
            }
            val feedColor = when {
                state.isChartStreamingLive || state.chartDataOrigin == MarketDataOrigin.LIVE -> SchwabQuantTheme.colors.profit
                state.chartDataOrigin == MarketDataOrigin.DEMO -> SchwabQuantTheme.colors.warning
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = SchwabQuantTheme.colors.surfaceElevated,
                border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
                modifier = Modifier.clickable(onClick = onOpenTimezonePicker)
            ) {
                Text(
                    text = state.chartTimezone.shortBadge,
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = feedColor.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, feedColor)
            ) {
                Text(
                    text = feedText,
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = feedColor,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                )
            }
        }

        // 3. Technical Indicator Toggles + Studies Manager + Clear Strategy Overlay chip
        LazyRow(
            contentPadding = PaddingValues(horizontal = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            item(key = "open_studies_manager") {
                val enabledCount = state.activeStudies.count { it.enabled }
                FilterChip(
                    selected = enabledCount > 0,
                    onClick = onOpenStudiesManager,
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "Manage Studies"
                        )
                    },
                    label = { Text("Studies ($enabledCount)") }
                )
            }
            if (state.previewStrategyLines.isNotEmpty()) {
                item(key = "clear_strategy_overlay") {
                    InputChip(
                        selected = true,
                        onClick = onClearStrategyOverlay,
                        label = { Text("Clear Strategy Overlay") },
                        trailingIcon = {
                            Icon(imageVector = Icons.Filled.Close, contentDescription = "Clear overlay")
                        }
                    )
                }
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.ema9,
                    onClick = onToggleEma9,
                    label = { Text("EMA9") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.ema21,
                    onClick = onToggleEma21,
                    label = { Text("EMA21") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.sma50,
                    onClick = onToggleSma50,
                    label = { Text("SMA50") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.sma200,
                    onClick = onToggleSma200,
                    label = { Text("SMA200") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.rma,
                    onClick = onToggleRma,
                    label = { Text("RMA") }
                )
            }
            item {
                val vwapEnabled = state.timeframe.isIntraday
                FilterChip(
                    selected = vwapEnabled && state.overlayToggles.vwap,
                    enabled = vwapEnabled,
                    onClick = onToggleVwap,
                    label = { Text(if (vwapEnabled) "VWAP" else "VWAP (Intraday)") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.rsiMode != RsiPaneMode.OFF,
                    onClick = onCycleRsiMode,
                    label = { Text(state.overlayToggles.rsiMode.label) }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.showAnalyzerZones,
                    onClick = onToggleAnalyzerZones,
                    label = { Text("S/R Zones") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.showAnalyzerAvwap,
                    onClick = onToggleAnalyzerAvwap,
                    label = { Text("AVWAP") }
                )
            }
            item {
                FilterChip(
                    selected = state.overlayToggles.showAnalyzerLevels,
                    onClick = onToggleAnalyzerLevels,
                    label = { Text("Levels") }
                )
            }
        }

        HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

        // 4. Offline TradingView Lightweight Charts Canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .heightIn(min = 320.dp)
        ) {
            LightweightChartWebView(
                themePayload = themePayload,
                chartDataPayload = chartDataPayload,
                priceLines = combinedPriceLines,
                liveBarUpdate = liveBarUpdate,
                chartTimezoneIanaId = state.chartTimezone.ianaId,
                isIntradayTimeframe = state.timeframe.isIntraday,
                analyzerOverlays = state.analyzerChartOverlays,
                studiesPayload = studiesPayload,
                onCrosshairTelemetry = onCrosshairTelemetry,
                modifier = Modifier
                    .fillMaxSize()
                    .heightIn(min = 320.dp)
            )
            if (state.isLoadingChart) {
                CircularProgressIndicator(modifier = Modifier.align(Alignment.Center))
            }
        }
    }
}

@Composable
private fun CrosshairTelemetryStrip(state: MarketDetailUiState) {
    val legend = state.chartLegend
    val latest = state.candles.lastOrNull()
    val o = legend.open ?: if (state.crosshair.active) state.crosshair.open else latest?.open
    val h = legend.high ?: if (state.crosshair.active) state.crosshair.high else latest?.high
    val l = legend.low ?: if (state.crosshair.active) state.crosshair.low else latest?.low
    val c = legend.close ?: if (state.crosshair.active) state.crosshair.close else latest?.close
    val v = legend.volume ?: if (state.crosshair.active) state.crosshair.volume else latest?.volume
    val fallbackAccent = MaterialTheme.colorScheme.primary

    Surface(
        color = SchwabQuantTheme.colors.surfaceElevated,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = if (o != null && h != null && l != null && c != null) {
                        "O ${fmt2(o)}  H ${fmt2(h)}  L ${fmt2(l)}  C ${fmt2(c)}"
                    } else {
                        "Touch & hold chart for OHLCV crosshair"
                    },
                    style = SchwabQuantTheme.numericTypography.greekValue,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
                if (v != null) {
                    Text(
                        text = "Vol ${fmtVol(v)}",
                        style = SchwabQuantTheme.numericTypography.greekValue,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            if (legend.items.isNotEmpty() || (legend.isHovering && !legend.timestampLabel.isNullOrBlank())) {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (legend.isHovering && !legend.timestampLabel.isNullOrBlank()) {
                        item(key = "legend_ts") {
                            Text(
                                text = legend.timestampLabel,
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                    items(legend.items, key = { it.key }) { item ->
                        Text(
                            text = "${item.label} ${item.formattedValue}",
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = parseHexColor(item.colorHex, fallbackAccent),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
            if (!state.previewStrategyLabel.isNullOrBlank()) {
                Text(
                    text = "Overlay: ${state.previewStrategyLabel}",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = SchwabQuantTheme.colors.warning,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

private fun parseHexColor(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)

private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmtVol(v: Long): String = when {
    v >= 1_000_000L -> String.format(Locale.US, "%.2fM", v / 1_000_000.0)
    v >= 1_000L -> String.format(Locale.US, "%.1fK", v / 1_000.0)
    else -> v.toString()
}
