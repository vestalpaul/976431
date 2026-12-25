package com.schwabquant.app.presentation.shortdte.guide

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteEditSurface
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGuidedFieldId
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteSettingGuideEntry
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteUserGuideCatalog
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.shortdte.ShortDteGuidedFormState
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

/**
 * Compact 22dp hairline '?' icon matching [com.schwabquant.app.presentation.components.QuantHelpButton].
 */
@Composable
internal fun ShortDteParamHelpButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription }
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

internal fun resolveGuidedFormDisplayValue(
    fieldId: ShortDteGuidedFieldId,
    form: ShortDteGuidedFormState,
    activeConfig: InstitutionalShortDteConfig
): String {
    val entry = ShortDteUserGuideCatalog.settingByGuidedField(fieldId)
    val applied = form.applyTo(activeConfig).getOrNull()
    if (applied != null) {
        return entry.valueExtractor(applied)
    }
    return when (fieldId) {
        ShortDteGuidedFieldId.ACCOUNT_EQUITY -> form.accountEquity.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.PRIMARY_SYMBOLS -> form.primarySymbolsCsv.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.DAILY_TREND_BIAS -> form.dailyTrendBias.name
        ShortDteGuidedFieldId.EXECUTION_VEHICLE -> form.executionVehicle.name
        ShortDteGuidedFieldId.DEFAULT_DTE_TIER -> form.defaultDteTier.serialKey
        ShortDteGuidedFieldId.ALLOW_HIGH_IV_PUT_DEBIT_SPREAD ->
            if (form.allowHighIvPutDebitSpread) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.ALWAYS_USE_DEBIT_SPREAD ->
            if (form.alwaysUseDebitSpread) "Enabled (Forced)" else "Disabled"
        ShortDteGuidedFieldId.MAX_IMPLIED_CHART_STOP_PCT ->
            form.maxImpliedChartStopPct.ifBlank { "Disabled (null)" }
        ShortDteGuidedFieldId.BLOCK_POSITIVE_GEX_ENTRIES ->
            if (form.blockPositiveGexEntries) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.REQUIRE_POSITIVE_GEX_PIN_ALIGNMENT ->
            if (form.requirePositiveGexPinAlignment) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.MIN_VIX_ENTRY -> form.minVixEntry.ifBlank { "Disabled (null)" }
        ShortDteGuidedFieldId.MAX_VIX_ENTRY -> form.maxVixEntry.ifBlank { "Disabled (null)" }
        ShortDteGuidedFieldId.MIN_VIX_ENTRY_CALL -> form.minVixEntryCall.ifBlank { "Disabled (null)" }
        ShortDteGuidedFieldId.PUT_SETUP_A_MIN_RVOL -> form.putSetupAMinRvol.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.CALL_TICK_MIN -> form.callTickMin.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.SIZING_MODE -> form.sizingMode.name
        ShortDteGuidedFieldId.MAX_BASE_TRADE_DOLLARS -> form.maxBaseTradeDollars.ifBlank { "Auto (null)" }
        ShortDteGuidedFieldId.PUT_ALLOC_PCT -> form.putAllocPct.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.CALL_ALLOC_PCT -> form.callAllocPct.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.GLOBAL_MAX_CONSECUTIVE_STOPS -> form.globalMaxConsecutiveStops.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.GLOBAL_DAILY_DRAWDOWN_PCT -> form.globalDailyDrawdownPct.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.PUT_HARD_PREMIUM_STOP_PCT -> form.putHardPremiumStopPct.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.CALL_HARD_PREMIUM_STOP_PCT -> form.callHardPremiumStopPct.ifBlank { "Invalid" }
        ShortDteGuidedFieldId.ALLOW_SELECTIVE_TREND_WINDOW ->
            if (form.allowSelectiveTrendWindow) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.SINGLE_CONTRACT_T1_TRAIL_BE ->
            if (form.singleContractT1TrailBe) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.INTRABAR_BREAKEVEN_STOP ->
            if (form.intrabarBreakevenStop) "Enabled" else "Disabled"
        ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_MODE -> form.eodUnlockedFlattenMode.name
        ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_ET -> form.eodUnlockedFlattenEt.ifBlank { "Invalid" }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun ShortDteSettingExplainerSheet(
    entry: ShortDteSettingGuideEntry,
    currentValue: String,
    onOpenInFullManual: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    var expandedGlossaryId by remember(entry.id) { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    TelemetryPill(
                        text = entry.category.label.uppercase(),
                        color = MaterialTheme.colorScheme.primary,
                        showDot = true
                    )
                    TelemetryPill(
                        text = entry.surface.label,
                        color = if (entry.surface == ShortDteEditSurface.GUIDED_FORM_AND_JSON) {
                            colors.profit
                        } else {
                            MaterialTheme.colorScheme.tertiary
                        }
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Got it")
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold
                )
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = colors.surfaceElevated,
                    border = BorderStroke(1.dp, colors.borderSubtle)
                ) {
                    Text(
                        text = entry.jsonPath,
                        style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // 3-column Live Value Comparison Strip
            LiveValueComparisonStrip(
                currentLabel = "CURRENT / FORM",
                currentValue = currentValue,
                config9Value = entry.config9Value(),
                baselineValue = entry.baselineDefaultValue()
            )

            HorizontalDivider(color = colors.borderSubtle)

            GuideSectionBlock(
                heading = "WHAT IT MEANS",
                body = entry.whatItMeans
            )

            GuideSectionBlock(
                heading = "ROLE IN 3-LAYER PIPELINE",
                body = entry.pipelineRole
            )

            GuideSectionBlock(
                heading = "WHEN & WHY TO RAISE / ENABLE (↑)",
                body = entry.howAndWhyToRaise,
                headingColor = colors.profit
            )

            GuideSectionBlock(
                heading = "WHEN & WHY TO LOWER / DISABLE (↓)",
                body = entry.howAndWhyToLower,
                headingColor = colors.warning
            )

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.warning.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "TRADING DESK CAUTION",
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = colors.warning
                    )
                    Text(
                        text = entry.practicalTipOrCaution,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            val relatedGlossary = entry.relatedGlossaryIds.mapNotNull(ShortDteUserGuideCatalog::glossaryById)
            if (relatedGlossary.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "RELATED GLOSSARY TERMS",
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        relatedGlossary.forEach { gl ->
                            val selected = expandedGlossaryId == gl.id
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    expandedGlossaryId = if (selected) null else gl.id
                                },
                                label = { Text(gl.term, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                            )
                        }
                    }
                    expandedGlossaryId?.let(ShortDteUserGuideCatalog::glossaryById)?.let { gl ->
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = colors.surfaceElevated,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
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
                                        text = gl.term,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.weight(1f)
                                    )
                                    TelemetryPill(text = gl.shortTag, color = MaterialTheme.colorScheme.primary)
                                }
                                Text(
                                    text = gl.definition,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = gl.formulaOrRule,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "Desk Impact: ${gl.deskImpact}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            Button(
                onClick = { onOpenInFullManual(entry.id) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text("Open in Full Manual")
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
internal fun LiveValueComparisonStrip(
    currentLabel: String,
    currentValue: String,
    config9Value: String,
    baselineValue: String,
    modifier: Modifier = Modifier
) {
    val colors = SchwabQuantTheme.colors
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = colors.surfaceElevated,
        border = BorderStroke(1.dp, colors.borderSubtle),
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ComparisonCell(
                label = currentLabel,
                value = currentValue,
                accentColor = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f)
            )
            ComparisonCell(
                label = "CONFIG 9",
                value = config9Value,
                accentColor = colors.profit,
                modifier = Modifier.weight(1f)
            )
            ComparisonCell(
                label = "BASELINE",
                value = baselineValue,
                accentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun ComparisonCell(
    label: String,
    value: String,
    accentColor: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = label,
            style = SchwabQuantTheme.numericTypography.sectionTag,
            color = accentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall.copy(
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.SemiBold
            ),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
internal fun GuideSectionBlock(
    heading: String,
    body: String,
    headingColor: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.onSurfaceVariant
) {
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(
            text = heading,
            style = SchwabQuantTheme.numericTypography.sectionTag,
            color = headingColor
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
