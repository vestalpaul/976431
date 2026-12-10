package com.schwabquant.app.presentation.market.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptDiagnosticSeverity
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptInputType
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptTemplates
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptValidationResult
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThinkScriptEditorDialog(
    initialStudy: CustomThinkScriptStudy?,
    initialTemplateName: String? = null,
    initialTemplateSource: String? = null,
    onValidate: (String) -> ThinkScriptValidationResult,
    onSave: (CustomThinkScriptStudy) -> Unit,
    onDismiss: () -> Unit
) {
    val defaultTemplate = ThinkScriptTemplates.ALL.first()
    var scriptName by remember(initialStudy, initialTemplateName) {
        mutableStateOf(
            initialStudy?.name
                ?: initialTemplateName
                ?: defaultTemplate.name
        )
    }
    var sourceCode by remember(initialStudy, initialTemplateSource) {
        mutableStateOf(
            initialStudy?.sourceCode
                ?: initialTemplateSource
                ?: defaultTemplate.sourceCode
        )
    }
    var validationResult by remember(initialStudy, initialTemplateSource) {
        mutableStateOf(onValidate(sourceCode))
    }
    var hasUnvalidatedEdits by remember(initialStudy, initialTemplateSource) {
        mutableStateOf(false)
    }
    val inputValues = remember(initialStudy) {
        mutableStateMapOf<String, String>().apply {
            initialStudy?.inputOverrides?.forEach { (k, v) -> put(k, v) }
        }
    }

    val lineCount = remember(sourceCode) {
        if (sourceCode.isEmpty()) 1 else sourceCode.count { it == '\n' } + 1
    }
    val overCharLimit = sourceCode.length > ThinkScriptLimits.MAX_SOURCE_CHARS
    val canSave = scriptName.trim().isNotEmpty() &&
        sourceCode.trim().isNotEmpty() &&
        !overCharLimit &&
        (!validationResult.hasErrors || hasUnvalidatedEdits)

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
            modifier = Modifier
                .fillMaxWidth(0.95f)
                .widthIn(max = 560.dp)
                .imePadding()
                .padding(vertical = 16.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = if (initialStudy == null) "New thinkScript Study" else "Edit thinkScript Study",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Sandboxed • ${validationResult.placement.name} pane • $lineCount lines • ${sourceCode.length}/${ThinkScriptLimits.MAX_SOURCE_CHARS} chars",
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = if (overCharLimit) SchwabQuantTheme.colors.loss else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close editor")
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedTextField(
                        value = scriptName,
                        onValueChange = { raw ->
                            if (raw.length <= ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS) {
                                scriptName = raw
                            }
                        },
                        label = { Text("Script Name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = "Starter Templates",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(ThinkScriptTemplates.ALL, key = { it.id }) { template ->
                            FilterChip(
                                selected = sourceCode.trim() == template.sourceCode.trim(),
                                onClick = {
                                    if (initialStudy == null) {
                                        scriptName = template.name
                                    }
                                    sourceCode = template.sourceCode
                                    inputValues.clear()
                                    validationResult = onValidate(template.sourceCode)
                                    hasUnvalidatedEdits = false
                                },
                                label = {
                                    Text(
                                        text = template.name,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            )
                        }
                    }

                    OutlinedTextField(
                        value = sourceCode,
                        onValueChange = {
                            sourceCode = it
                            hasUnvalidatedEdits = true
                        },
                        label = { Text("thinkScript Source") },
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        ),
                        minLines = 7,
                        maxLines = 12,
                        modifier = Modifier.fillMaxWidth()
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = {
                                validationResult = onValidate(sourceCode)
                                hasUnvalidatedEdits = false
                            }
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Validate")
                        }
                        if (!validationResult.hasErrors && validationResult.diagnostics.isEmpty() && !overCharLimit) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = SchwabQuantTheme.colors.profit,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Valid (${validationResult.placement.name})",
                                    style = SchwabQuantTheme.numericTypography.badgeMono,
                                    color = SchwabQuantTheme.colors.profit
                                )
                            }
                        } else if (!validationResult.hasErrors && validationResult.diagnostics.isNotEmpty() && !overCharLimit) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Icon(
                                    Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = SchwabQuantTheme.colors.warning,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Valid (${validationResult.placement.name}) • ${validationResult.diagnostics.size} warning(s) — safe to save",
                                    style = SchwabQuantTheme.numericTypography.badgeMono,
                                    color = SchwabQuantTheme.colors.warning
                                )
                            }
                        }
                    }

                    if (validationResult.diagnostics.isNotEmpty() || overCharLimit) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = SchwabQuantTheme.colors.surfaceElevated,
                            border = BorderStroke(
                                1.dp,
                                if (validationResult.hasErrors || overCharLimit) {
                                    SchwabQuantTheme.colors.loss
                                } else {
                                    SchwabQuantTheme.colors.warning
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(
                                modifier = Modifier.padding(10.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                if (overCharLimit) {
                                    Text(
                                        text = "Source exceeds ${ThinkScriptLimits.MAX_SOURCE_CHARS} character sandbox limit.",
                                        style = SchwabQuantTheme.numericTypography.badgeMono,
                                        color = SchwabQuantTheme.colors.loss
                                    )
                                }
                                validationResult.diagnostics.take(8).forEach { diag ->
                                    val diagColor = if (diag.severity == ThinkScriptDiagnosticSeverity.ERROR) {
                                        SchwabQuantTheme.colors.loss
                                    } else {
                                        SchwabQuantTheme.colors.warning
                                    }
                                    Text(
                                        text = "L${diag.line}:C${diag.column} [${diag.severity.name}] ${diag.message}",
                                        style = SchwabQuantTheme.numericTypography.badgeMono,
                                        color = diagColor
                                    )
                                }
                            }
                        }
                    }

                    if (validationResult.inputs.isNotEmpty()) {
                        HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)
                        Text(
                            text = "Script Inputs",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary
                        )
                        validationResult.inputs.forEach { spec ->
                            val currentVal = inputValues[spec.name] ?: spec.defaultValue
                            when (spec.type) {
                                ThinkScriptInputType.BOOLEAN -> {
                                    val checked = currentVal.equals("yes", ignoreCase = true) ||
                                        currentVal.equals("true", ignoreCase = true) ||
                                        currentVal == "1"
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(spec.name, style = MaterialTheme.typography.bodyMedium)
                                        Switch(
                                            checked = checked,
                                            onCheckedChange = { isChecked ->
                                                inputValues[spec.name] = if (isChecked) "yes" else "no"
                                            }
                                        )
                                    }
                                }
                                ThinkScriptInputType.INTEGER,
                                ThinkScriptInputType.DOUBLE,
                                ThinkScriptInputType.STRING -> {
                                    if (spec.enumValues.isNotEmpty()) {
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                text = "${spec.name} (default ${spec.defaultValue})",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            FlowRow(
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                spec.enumValues.forEach { option ->
                                                    FilterChip(
                                                        selected = currentVal.equals(option, ignoreCase = true),
                                                        onClick = { inputValues[spec.name] = option },
                                                        label = { Text(option) }
                                                    )
                                                }
                                            }
                                        }
                                    } else {
                                        val kbType = when (spec.type) {
                                            ThinkScriptInputType.INTEGER -> KeyboardType.Number
                                            ThinkScriptInputType.DOUBLE -> KeyboardType.Decimal
                                            else -> KeyboardType.Text
                                        }
                                        OutlinedTextField(
                                            value = currentVal,
                                            onValueChange = { inputValues[spec.name] = it },
                                            label = { Text("${spec.name} (default ${spec.defaultValue})") },
                                            keyboardOptions = KeyboardOptions(keyboardType = kbType),
                                            singleLine = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Cancel")
                    }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        enabled = canSave,
                        onClick = {
                            val checkedValidation = onValidate(sourceCode)
                            validationResult = checkedValidation
                            hasUnvalidatedEdits = false
                            if (checkedValidation.hasErrors || sourceCode.length > ThinkScriptLimits.MAX_SOURCE_CHARS) {
                                return@Button
                            }
                            val validNames = checkedValidation.inputs.mapTo(HashSet()) { it.name }
                            val cleanedOverrides = checkedValidation.inputs.mapNotNull { spec ->
                                val rawVal = inputValues[spec.name]?.trim()
                                if (!rawVal.isNullOrEmpty() && rawVal != spec.defaultValue) {
                                    spec.name to rawVal
                                } else {
                                    null
                                }
                            }.filter { it.first in validNames }.toMap()

                            onSave(
                                CustomThinkScriptStudy(
                                    id = initialStudy?.id.orEmpty(),
                                    name = scriptName.trim(),
                                    sourceCode = sourceCode,
                                    isEnabled = initialStudy?.isEnabled ?: true,
                                    inputOverrides = cleanedOverrides,
                                    updatedAtEpochMillis = initialStudy?.updatedAtEpochMillis ?: 0L
                                )
                            )
                        }
                    ) {
                        Text("Save")
                    }
                }
            }
        }
    }
}
