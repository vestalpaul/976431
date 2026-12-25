package com.schwabquant.app.presentation.shortdte

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.shortdte.DailyTrendBias
import com.schwabquant.app.core.quant.shortdte.DteTierName
import com.schwabquant.app.core.quant.shortdte.EodUnlockedFlattenMode
import com.schwabquant.app.core.quant.shortdte.ExecutionVehicle
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGuidedFieldId
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteUserGuideCatalog
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.components.TerminalCard
import com.schwabquant.app.presentation.components.TerminalSectionHeader
import com.schwabquant.app.presentation.shortdte.guide.ShortDteParamHelpButton
import com.schwabquant.app.presentation.shortdte.guide.ShortDteSettingExplainerSheet
import com.schwabquant.app.presentation.shortdte.guide.resolveGuidedFormDisplayValue
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ShortDteConfigLabContent(
    state: ShortDteDeskUiState,
    onSelectProfile: (String) -> Unit,
    onDeleteCustomProfile: (String) -> Unit,
    onResetBuiltIns: () -> Unit,
    onUpdateCustomName: (String) -> Unit,
    onUpdateGuidedForm: ((ShortDteGuidedFormState) -> ShortDteGuidedFormState) -> Unit,
    onSaveGuidedForm: () -> Unit,
    onUpdateRawJson: (String) -> Unit,
    onReloadRawJson: () -> Unit,
    onExportJson: ((String) -> Unit) -> Unit,
    onImportRawJson: () -> Unit,
    onOpenGuide: (String?) -> Unit
) {
    val context = LocalContext.current
    val colors = SchwabQuantTheme.colors
    val form = state.guidedForm
    var activeHelpFieldId by remember { mutableStateOf<ShortDteGuidedFieldId?>(null) }
    val helpClick: (ShortDteGuidedFieldId) -> Unit = { activeHelpFieldId = it }

    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        // Profile selector & built-in management
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.primary) {
            TerminalSectionHeader(
                eyebrow = "STRATEGY PROFILES",
                title = "Active Preset & Custom Profiles",
                subtitle = if (state.activeProfile.isBuiltIn) {
                    "Built-in presets are immutable. Saving edits auto-clones a new active custom profile."
                } else {
                    "Custom profile active — edits update this profile in place."
                },
                trailing = {
                    TextButton(onClick = onResetBuiltIns) {
                        Text("Reset Built-Ins")
                    }
                }
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                state.profiles.forEach { profile ->
                    val selected = profile.id == state.activeProfile.id
                    FilterChip(
                        selected = selected,
                        onClick = { onSelectProfile(profile.id) },
                        label = {
                            Text(
                                text = profile.name,
                                maxLines = 1
                            )
                        },
                        leadingIcon = if (profile.isBuiltIn) {
                            {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Built-in",
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        } else {
                            null
                        },
                        trailingIcon = if (!profile.isBuiltIn) {
                            {
                                IconButton(
                                    onClick = { onDeleteCustomProfile(profile.id) },
                                    modifier = Modifier.size(20.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Delete,
                                        contentDescription = "Delete ${profile.name}",
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        } else {
                            null
                        }
                    )
                }
            }

            OutlinedTextField(
                value = state.customProfileNameInput,
                onValueChange = onUpdateCustomName,
                label = { Text("Custom Profile Name (used when cloning/saving)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Inline validation errors
        if (state.validationErrors.isNotEmpty()) {
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = colors.loss.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, colors.loss.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "VALIDATION ERRORS (${state.validationErrors.size})",
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = colors.loss
                    )
                    state.validationErrors.forEach { err ->
                        Text(
                            text = "• $err",
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.loss
                        )
                    }
                }
            }
        }

        // Guided Form: Account & Universe
        TerminalCard {
            TerminalSectionHeader(
                eyebrow = "GUIDED FORM · 1/3",
                title = "Account & Universe"
            )
            OutlinedTextField(
                value = form.accountEquity,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(accountEquity = v) } },
                label = { Text("Account Equity ($)") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain Account Equity",
                        onClick = { helpClick(ShortDteGuidedFieldId.ACCOUNT_EQUITY) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = form.primarySymbolsCsv,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(primarySymbolsCsv = v) } },
                label = { Text("Primary Symbols (CSV, e.g. SPY, QQQ)") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain Primary Symbols",
                        onClick = { helpClick(ShortDteGuidedFieldId.PRIMARY_SYMBOLS) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            GuidedLabelWithHelp(
                label = "Daily Trend Bias",
                fieldId = ShortDteGuidedFieldId.DAILY_TREND_BIAS,
                onHelpClick = helpClick
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DailyTrendBias.entries.forEach { bias ->
                    FilterChip(
                        selected = form.dailyTrendBias == bias,
                        onClick = { onUpdateGuidedForm { it.copy(dailyTrendBias = bias) } },
                        label = { Text(bias.name) }
                    )
                }
            }

            GuidedLabelWithHelp(
                label = "Execution Vehicle",
                fieldId = ShortDteGuidedFieldId.EXECUTION_VEHICLE,
                onHelpClick = helpClick
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ExecutionVehicle.entries.forEach { vehicle ->
                    FilterChip(
                        selected = form.executionVehicle == vehicle,
                        onClick = { onUpdateGuidedForm { it.copy(executionVehicle = vehicle) } },
                        label = { Text(vehicle.name) }
                    )
                }
            }

            GuidedLabelWithHelp(
                label = "Default DTE Tier",
                fieldId = ShortDteGuidedFieldId.DEFAULT_DTE_TIER,
                onHelpClick = helpClick
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DteTierName.entries.forEach { tier ->
                    FilterChip(
                        selected = form.defaultDteTier == tier,
                        onClick = { onUpdateGuidedForm { it.copy(defaultDteTier = tier) } },
                        label = { Text(tier.serialKey) }
                    )
                }
            }

            SwitchRow(
                label = "Allow High-IV Put Debit Spread",
                checked = form.allowHighIvPutDebitSpread,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(allowHighIvPutDebitSpread = checked) } },
                helpFieldId = ShortDteGuidedFieldId.ALLOW_HIGH_IV_PUT_DEBIT_SPREAD,
                onHelpClick = helpClick
            )
            SwitchRow(
                label = "Always Use Debit Spread (Force Vertical)",
                checked = form.alwaysUseDebitSpread,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(alwaysUseDebitSpread = checked) } },
                helpFieldId = ShortDteGuidedFieldId.ALWAYS_USE_DEBIT_SPREAD,
                onHelpClick = helpClick
            )

            OutlinedTextField(
                value = form.maxImpliedChartStopPct,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(maxImpliedChartStopPct = v) } },
                label = { Text("Max Implied Chart Stop % (optional decimal, e.g. 0.28)") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain Max Implied Chart Stop %",
                        onClick = { helpClick(ShortDteGuidedFieldId.MAX_IMPLIED_CHART_STOP_PCT) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Guided Form: Layer 1 & 2 Gates
        TerminalCard {
            TerminalSectionHeader(
                eyebrow = "GUIDED FORM · 2/3",
                title = "Layer 1 & 2 Gates"
            )
            SwitchRow(
                label = "Block Positive GEX Entries",
                checked = form.blockPositiveGexEntries,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(blockPositiveGexEntries = checked) } },
                helpFieldId = ShortDteGuidedFieldId.BLOCK_POSITIVE_GEX_ENTRIES,
                onHelpClick = helpClick
            )
            SwitchRow(
                label = "Require Positive GEX Pin Alignment",
                checked = form.requirePositiveGexPinAlignment,
                onCheckedChange = { checked ->
                    onUpdateGuidedForm { it.copy(requirePositiveGexPinAlignment = checked) }
                },
                helpFieldId = ShortDteGuidedFieldId.REQUIRE_POSITIVE_GEX_PIN_ALIGNMENT,
                onHelpClick = helpClick
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = form.minVixEntry,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(minVixEntry = v) } },
                    label = { Text("Min VIX (opt)") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Min VIX Entry",
                            onClick = { helpClick(ShortDteGuidedFieldId.MIN_VIX_ENTRY) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = form.maxVixEntry,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(maxVixEntry = v) } },
                    label = { Text("Max VIX (opt)") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Max VIX Entry",
                            onClick = { helpClick(ShortDteGuidedFieldId.MAX_VIX_ENTRY) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = form.minVixEntryCall,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(minVixEntryCall = v) } },
                    label = { Text("Min VIX Call") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Min VIX Call",
                            onClick = { helpClick(ShortDteGuidedFieldId.MIN_VIX_ENTRY_CALL) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = form.putSetupAMinRvol,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(putSetupAMinRvol = v) } },
                    label = { Text("Put A Min RVOL") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Put Setup A Min RVOL",
                            onClick = { helpClick(ShortDteGuidedFieldId.PUT_SETUP_A_MIN_RVOL) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }
            OutlinedTextField(
                value = form.callTickMin,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(callTickMin = v) } },
                label = { Text("Call \$TICK Minimum") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain Call \$TICK Minimum",
                        onClick = { helpClick(ShortDteGuidedFieldId.CALL_TICK_MIN) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )
        }

        // Guided Form: Risk & Lifecycle
        TerminalCard {
            TerminalSectionHeader(
                eyebrow = "GUIDED FORM · 3/3",
                title = "Risk & Lifecycle"
            )
            GuidedLabelWithHelp(
                label = "Sizing Mode",
                fieldId = ShortDteGuidedFieldId.SIZING_MODE,
                onHelpClick = helpClick
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ShortDteSizingMode.entries.forEach { mode ->
                    FilterChip(
                        selected = form.sizingMode == mode,
                        onClick = { onUpdateGuidedForm { it.copy(sizingMode = mode) } },
                        label = {
                            Text(
                                if (mode == ShortDteSizingMode.MAX_TRADE_DOLLARS) {
                                    "Max Trade Cap"
                                } else {
                                    "Live Brokerage NLV"
                                }
                            )
                        }
                    )
                }
            }
            OutlinedTextField(
                value = form.maxBaseTradeDollars,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(maxBaseTradeDollars = v) } },
                label = { Text("Max Base Trade Cap ($ optional; blank = default)") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain Max Base Trade Dollars",
                        onClick = { helpClick(ShortDteGuidedFieldId.MAX_BASE_TRADE_DOLLARS) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = form.putAllocPct,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(putAllocPct = v) } },
                    label = { Text("Put Alloc (dec)") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Put Allocation %",
                            onClick = { helpClick(ShortDteGuidedFieldId.PUT_ALLOC_PCT) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = form.callAllocPct,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(callAllocPct = v) } },
                    label = { Text("Call Alloc (dec)") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Call Allocation %",
                            onClick = { helpClick(ShortDteGuidedFieldId.CALL_ALLOC_PCT) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = form.globalMaxConsecutiveStops,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(globalMaxConsecutiveStops = v) } },
                    label = { Text("Max Consec Stops") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Max Consecutive Stops",
                            onClick = { helpClick(ShortDteGuidedFieldId.GLOBAL_MAX_CONSECUTIVE_STOPS) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = form.globalDailyDrawdownPct,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(globalDailyDrawdownPct = v) } },
                    label = { Text("Daily DD % (dec)") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Global Daily Drawdown %",
                            onClick = { helpClick(ShortDteGuidedFieldId.GLOBAL_DAILY_DRAWDOWN_PCT) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = form.putHardPremiumStopPct,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(putHardPremiumStopPct = v) } },
                    label = { Text("Put Hard Stop") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Put Hard Premium Stop %",
                            onClick = { helpClick(ShortDteGuidedFieldId.PUT_HARD_PREMIUM_STOP_PCT) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = form.callHardPremiumStopPct,
                    onValueChange = { v -> onUpdateGuidedForm { it.copy(callHardPremiumStopPct = v) } },
                    label = { Text("Call Hard Stop") },
                    trailingIcon = {
                        ShortDteParamHelpButton(
                            contentDescription = "Explain Call Hard Premium Stop %",
                            onClick = { helpClick(ShortDteGuidedFieldId.CALL_HARD_PREMIUM_STOP_PCT) }
                        )
                    },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                    modifier = Modifier.weight(1f)
                )
            }

            SwitchRow(
                label = "Allow Selective Trend Window",
                checked = form.allowSelectiveTrendWindow,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(allowSelectiveTrendWindow = checked) } },
                helpFieldId = ShortDteGuidedFieldId.ALLOW_SELECTIVE_TREND_WINDOW,
                onHelpClick = helpClick
            )
            SwitchRow(
                label = "Single-Contract T1 Trail Breakeven",
                checked = form.singleContractT1TrailBe,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(singleContractT1TrailBe = checked) } },
                helpFieldId = ShortDteGuidedFieldId.SINGLE_CONTRACT_T1_TRAIL_BE,
                onHelpClick = helpClick
            )
            SwitchRow(
                label = "Intrabar Breakeven Stop",
                checked = form.intrabarBreakevenStop,
                onCheckedChange = { checked -> onUpdateGuidedForm { it.copy(intrabarBreakevenStop = checked) } },
                helpFieldId = ShortDteGuidedFieldId.INTRABAR_BREAKEVEN_STOP,
                onHelpClick = helpClick
            )

            GuidedLabelWithHelp(
                label = "EOD Unlocked Flatten Mode",
                fieldId = ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_MODE,
                onHelpClick = helpClick
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EodUnlockedFlattenMode.entries.forEach { mode ->
                    FilterChip(
                        selected = form.eodUnlockedFlattenMode == mode,
                        onClick = { onUpdateGuidedForm { it.copy(eodUnlockedFlattenMode = mode) } },
                        label = { Text(mode.name) }
                    )
                }
            }
            OutlinedTextField(
                value = form.eodUnlockedFlattenEt,
                onValueChange = { v -> onUpdateGuidedForm { it.copy(eodUnlockedFlattenEt = v) } },
                label = { Text("EOD Unlocked Flatten ET (HH:MM:SS)") },
                trailingIcon = {
                    ShortDteParamHelpButton(
                        contentDescription = "Explain EOD Unlocked Flatten ET",
                        onClick = { helpClick(ShortDteGuidedFieldId.EOD_UNLOCKED_FLATTEN_ET) }
                    )
                },
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = onSaveGuidedForm,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    if (state.activeProfile.isBuiltIn) {
                        "Save Guided Profile (Auto-Clones Built-In)"
                    } else {
                        "Save Guided Profile"
                    }
                )
            }
        }

        // 1:1 rth_open_backtest Raw JSON Lab
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.tertiary) {
            TerminalSectionHeader(
                eyebrow = "RAW JSON LAB",
                title = "1:1 rth_open_backtest Config JSON",
                subtitle = "Snake-case InstitutionalShortDteConfig schema with lossless import/export.",
                trailing = {
                    TelemetryPill(text = "JSON", color = MaterialTheme.colorScheme.tertiary)
                }
            )

            OutlinedTextField(
                value = state.rawJsonText,
                onValueChange = onUpdateRawJson,
                label = { Text("InstitutionalShortDteConfig JSON") },
                textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                minLines = 10,
                maxLines = 20,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 200.dp)
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = onReloadRawJson,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Reload Active JSON")
                }
                OutlinedButton(
                    onClick = {
                        onExportJson { exported ->
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                            cm?.setPrimaryClip(ClipData.newPlainText("Short-DTE Config JSON", exported))
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Copy JSON")
                }
            }

            Button(
                onClick = onImportRawJson,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Filled.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Validate & Import JSON")
            }

            OutlinedButton(
                onClick = { onOpenGuide(null) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.AutoMirrored.Outlined.MenuBook, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Browse All Raw JSON Fields in Guide")
            }
        }
    }

    activeHelpFieldId?.let { fieldId ->
        val entry = ShortDteUserGuideCatalog.settingByGuidedField(fieldId)
        val liveValue = resolveGuidedFormDisplayValue(
            fieldId = fieldId,
            form = form,
            activeConfig = state.activeProfile.config
        )
        ShortDteSettingExplainerSheet(
            entry = entry,
            currentValue = liveValue,
            onOpenInFullManual = { entryId ->
                activeHelpFieldId = null
                onOpenGuide(entryId)
            },
            onDismiss = { activeHelpFieldId = null }
        )
    }
}

@Composable
private fun GuidedLabelWithHelp(
    label: String,
    fieldId: ShortDteGuidedFieldId,
    onHelpClick: (ShortDteGuidedFieldId) -> Unit
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold
        )
        ShortDteParamHelpButton(
            contentDescription = "Explain $label",
            onClick = { onHelpClick(fieldId) }
        )
    }
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    helpFieldId: ShortDteGuidedFieldId,
    onHelpClick: (ShortDteGuidedFieldId) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f, fill = false)
            )
            ShortDteParamHelpButton(
                contentDescription = "Explain $label",
                onClick = { onHelpClick(helpFieldId) }
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange
        )
    }
}
