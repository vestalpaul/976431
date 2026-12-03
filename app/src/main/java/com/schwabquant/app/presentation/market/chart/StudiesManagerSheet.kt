package com.schwabquant.app.presentation.market.chart

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.studies.StudyCategory
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyMetadata
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPlotStyle
import com.schwabquant.app.core.quant.studies.StudyPriceSource
import com.schwabquant.app.core.quant.studies.StudySet
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.util.Locale
import kotlin.math.roundToInt

private val STUDY_COLOR_SWATCHES = listOf(
    "#29B6F6",
    "#FFA726",
    "#AB47BC",
    "#EC407A",
    "#26A69A",
    "#EF5350",
    "#FFCA28",
    "#58A6FF",
    "#66BB6A",
    "#FFFFFF"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StudiesManagerSheet(
    studySets: List<StudySet>,
    activeStudySetId: String,
    activeStudies: List<StudyInstance>,
    isIntradayTimeframe: Boolean,
    onSelectStudySet: (String) -> Unit,
    onSaveCurrentSet: () -> Unit,
    onSaveStudySetAs: (String) -> Unit,
    onDeleteStudySet: (String) -> Unit,
    onResetStudySets: () -> Unit,
    onAddStudy: (StudyType) -> Unit,
    onToggleStudyEnabled: (String) -> Unit,
    onUpdateStudy: (StudyInstance) -> Unit,
    onRemoveStudy: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableStateOf(0) } // 0 = Active, 1 = Add Study (38)
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var selectedCategory by rememberSaveable { mutableStateOf<StudyCategory?>(null) }
    var editingStudyId by remember { mutableStateOf<String?>(null) }
    var showSaveAsDialog by rememberSaveable { mutableStateOf(false) }

    val activeLowerCount = remember(activeStudies) {
        activeStudies.count { it.enabled && it.pane == StudyPane.LOWER }
    }
    val activeSet = remember(studySets, activeStudySetId) {
        studySets.firstOrNull { it.id == activeStudySetId }
    }
    val allCatalog = remember { ToSStudyCatalog.allMetadata() }
    val filteredCatalog = remember(allCatalog, searchQuery, selectedCategory) {
        val q = searchQuery.trim()
        allCatalog.filter { meta ->
            (selectedCategory == null || meta.category == selectedCategory) &&
                (q.isEmpty() ||
                    meta.displayName.contains(q, ignoreCase = true) ||
                    meta.shortName.contains(q, ignoreCase = true) ||
                    meta.type.name.contains(q, ignoreCase = true))
        }
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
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
                        text = "ThinkorSwim Studies & Sets",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${activeStudies.count { it.enabled }} active • Lower Subgraphs: $activeLowerCount/3",
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = if (activeLowerCount >= 3) {
                            SchwabQuantTheme.colors.warning
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
                TextButton(onClick = onDismiss) {
                    Text("Done")
                }
            }

            // Study Sets Row
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                items(studySets, key = { it.id }) { set ->
                    FilterChip(
                        selected = set.id == activeStudySetId,
                        onClick = { onSelectStudySet(set.id) },
                        label = {
                            Text(
                                text = set.name,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    )
                }
            }

            // Study Set Actions Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onSaveCurrentSet,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Save, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save", maxLines = 1, softWrap = false)
                }
                OutlinedButton(
                    onClick = { showSaveAsDialog = true },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Save As", maxLines = 1, softWrap = false)
                }
                if (activeSet != null && !activeSet.isBuiltIn) {
                    IconButton(onClick = { onDeleteStudySet(activeSet.id) }) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete Study Set",
                            tint = SchwabQuantTheme.colors.loss
                        )
                    }
                }
                IconButton(onClick = onResetStudySets) {
                    Icon(
                        Icons.Filled.RestartAlt,
                        contentDescription = "Reset Study Sets to Defaults"
                    )
                }
            }

            // Active Studies vs Catalog Switcher
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    label = { Text("Active (${activeStudies.size})") },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    label = { Text("Add Study (38)") },
                    modifier = Modifier.weight(1f)
                )
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            if (selectedTab == 0) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (activeStudies.isEmpty()) {
                        item(key = "no_active_studies") {
                            Text(
                                text = "No studies in this set. Switch to \"Add Study (38)\" to add indicators.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(vertical = 12.dp)
                            )
                        }
                    } else {
                        items(activeStudies, key = { it.instanceId }) { study ->
                            val meta = remember(study.type) { ToSStudyCatalog.metadataFor(study.type) }
                            ActiveStudyCard(
                                study = study,
                                meta = meta,
                                isIntradayTimeframe = isIntradayTimeframe,
                                lowerPaneCapReached = activeLowerCount >= 3,
                                onToggle = { onToggleStudyEnabled(study.instanceId) },
                                onEdit = { editingStudyId = study.instanceId },
                                onDelete = { onRemoveStudy(study.instanceId) }
                            )
                        }
                    }
                }
            } else {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    label = { Text("Search 38 ToS studies (e.g. RSI, Cloud, Squeeze, Profile)") },
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null) },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(onClick = { searchQuery = "" }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear search")
                            }
                        }
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    item(key = "cat_all") {
                        FilterChip(
                            selected = selectedCategory == null,
                            onClick = { selectedCategory = null },
                            label = { Text("All (38)") }
                        )
                    }
                    items(StudyCategory.entries, key = { it.name }) { cat ->
                        FilterChip(
                            selected = selectedCategory == cat,
                            onClick = { selectedCategory = cat },
                            label = { Text(cat.displayTitle()) }
                        )
                    }
                }

                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    contentPadding = PaddingValues(bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    items(filteredCatalog, key = { it.type.name }) { meta ->
                        CatalogStudyRow(
                            meta = meta,
                            lowerPaneCapReached = meta.defaultPane == StudyPane.LOWER && activeLowerCount >= 3,
                            onAdd = {
                                onAddStudy(meta.type)
                                selectedTab = 0
                            }
                        )
                    }
                }
            }
        }
    }

    val studyToEdit = editingStudyId?.let { id -> activeStudies.firstOrNull { it.instanceId == id } }
    if (studyToEdit != null) {
        StudyParameterEditorDialog(
            instance = studyToEdit,
            onDismiss = { editingStudyId = null },
            onSave = { updated ->
                onUpdateStudy(updated)
                editingStudyId = null
            }
        )
    }

    if (showSaveAsDialog) {
        var newName by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showSaveAsDialog = false },
            title = { Text("Save Study Set As") },
            text = {
                OutlinedTextField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = { Text("Study Set Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(
                    enabled = newName.trim().isNotEmpty(),
                    onClick = {
                        onSaveStudySetAs(newName.trim())
                        showSaveAsDialog = false
                    }
                ) {
                    Text("Save Set")
                }
            },
            dismissButton = {
                TextButton(onClick = { showSaveAsDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun ActiveStudyCard(
    study: StudyInstance,
    meta: StudyMetadata,
    isIntradayTimeframe: Boolean,
    lowerPaneCapReached: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val primaryColor = study.plotStyles.firstOrNull()?.colorHex
        ?: meta.defaultPlotStyles.firstOrNull()?.colorHex
        ?: "#58A6FF"
    val intradayDisabled = meta.intradayOnly && !isIntradayTimeframe
    val canEnable = study.enabled || study.pane == StudyPane.UPPER || !lowerPaneCapReached

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(parseStudyHex(primaryColor, MaterialTheme.colorScheme.primary))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = meta.displayName,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val paneLabel = if (study.pane == StudyPane.UPPER) "Upper Chart" else "Lower Subgraph"
                val paramSummary = buildParamSummary(study, meta)
                val suffix = if (intradayDisabled) " • Intraday only" else ""
                Text(
                    text = "$paneLabel${if (paramSummary.isNotEmpty()) " • $paramSummary" else ""}$suffix",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Filled.Edit, contentDescription = "Edit parameters", modifier = Modifier.size(18.dp))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = "Remove study",
                    tint = SchwabQuantTheme.colors.loss,
                    modifier = Modifier.size(18.dp)
                )
            }
            Switch(
                checked = study.enabled,
                enabled = canEnable,
                onCheckedChange = { onToggle() }
            )
        }
    }
}

@Composable
private fun CatalogStudyRow(
    meta: StudyMetadata,
    lowerPaneCapReached: Boolean,
    onAdd: () -> Unit
) {
    val primaryColor = meta.defaultPlotStyles.firstOrNull()?.colorHex ?: "#58A6FF"
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = !lowerPaneCapReached, onClick = onAdd)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(parseStudyHex(primaryColor, MaterialTheme.colorScheme.primary))
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "${meta.displayName} (${meta.shortName})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val paneTag = if (meta.defaultPane == StudyPane.UPPER) "Upper" else "Lower"
                val intradayTag = if (meta.intradayOnly) " • Intraday Only" else ""
                val capTag = if (lowerPaneCapReached) " • 3/3 Lower Limit" else ""
                Text(
                    text = "${meta.category.displayTitle()} • $paneTag$intradayTag$capTag",
                    style = SchwabQuantTheme.numericTypography.badgeMono,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onAdd,
                enabled = !lowerPaneCapReached,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add ${meta.displayName}")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StudyParameterEditorDialog(
    instance: StudyInstance,
    onDismiss: () -> Unit,
    onSave: (StudyInstance) -> Unit
) {
    val meta = remember(instance.type) { ToSStudyCatalog.metadataFor(instance.type) }
    var selectedPriceSource by remember(instance) { mutableStateOf(instance.priceSource) }

    val intValues = remember(instance) {
        mutableStateMapOf<String, Int>().apply {
            meta.intParams.forEach { spec ->
                put(spec.key, (instance.intParams[spec.key] ?: spec.defaultValue).coerceIn(spec.minValue, spec.maxValue))
            }
        }
    }
    val doubleValues = remember(instance) {
        mutableStateMapOf<String, Double>().apply {
            meta.doubleParams.forEach { spec ->
                put(
                    spec.key,
                    (instance.doubleParams[spec.key] ?: spec.defaultValue).coerceIn(spec.minValue, spec.maxValue)
                )
            }
        }
    }
    val plotStyles = remember(instance) {
        val byKey = instance.plotStyles.associateBy { it.plotKey }
        mutableStateMapOf<String, StudyPlotStyle>().apply {
            meta.defaultPlotStyles.forEach { def ->
                put(def.plotKey, byKey[def.plotKey] ?: def)
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Configure ${meta.displayName}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (meta.supportsPriceSource) {
                    Text(
                        text = "Price Source",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        StudyPriceSource.entries.forEach { src ->
                            FilterChip(
                                selected = selectedPriceSource == src,
                                onClick = { selectedPriceSource = src },
                                label = { Text(src.name) }
                            )
                        }
                    }
                }

                meta.intParams.forEach { spec ->
                    val cur = intValues[spec.key] ?: spec.defaultValue
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(spec.label, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = cur.toString(),
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        Slider(
                            value = cur.toFloat(),
                            onValueChange = { raw ->
                                val stepped = ((raw / spec.step).roundToInt() * spec.step)
                                    .coerceIn(spec.minValue, spec.maxValue)
                                intValues[spec.key] = stepped
                            },
                            valueRange = spec.minValue.toFloat()..spec.maxValue.toFloat()
                        )
                    }
                }

                meta.doubleParams.forEach { spec ->
                    val cur = doubleValues[spec.key] ?: spec.defaultValue
                    var textVal by remember(spec.key) {
                        mutableStateOf(String.format(Locale.US, "%.2f", cur))
                    }
                    OutlinedTextField(
                        value = textVal,
                        onValueChange = { raw ->
                            textVal = raw
                            raw.toDoubleOrNull()?.takeIf { it.isFinite() }?.let { parsed ->
                                doubleValues[spec.key] = parsed.coerceIn(spec.minValue, spec.maxValue)
                            }
                        },
                        label = {
                            Text(
                                "${spec.label} (${String.format(Locale.US, "%.2f", spec.minValue)}–${
                                    String.format(Locale.US, "%.2f", spec.maxValue)
                                })"
                            )
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                if (meta.defaultPlotStyles.isNotEmpty()) {
                    Text(
                        text = "Plots, Colors & Line Styles",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    meta.defaultPlotStyles.forEach { def ->
                        val style = plotStyles[def.plotKey] ?: def
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(style.label, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                Switch(
                                    checked = style.visible,
                                    onCheckedChange = { vis ->
                                        plotStyles[def.plotKey] = style.copy(visible = vis)
                                    }
                                )
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                STUDY_COLOR_SWATCHES.forEach { hex ->
                                    val selected = style.colorHex.equals(hex, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .size(22.dp)
                                            .clip(CircleShape)
                                            .background(parseStudyHex(hex, MaterialTheme.colorScheme.primary))
                                            .border(
                                                width = if (selected) 2.5.dp else 1.dp,
                                                color = if (selected) Color.White else SchwabQuantTheme.colors.borderSubtle,
                                                shape = CircleShape
                                            )
                                            .clickable {
                                                plotStyles[def.plotKey] = style.copy(colorHex = hex)
                                            }
                                    )
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                StudyLineStyle.entries.forEach { ls ->
                                    FilterChip(
                                        selected = style.style == ls,
                                        onClick = { plotStyles[def.plotKey] = style.copy(style = ls) },
                                        label = { Text(ls.name) }
                                    )
                                }
                                listOf(1, 2, 3).forEach { w ->
                                    FilterChip(
                                        selected = style.lineWidth == w,
                                        onClick = { plotStyles[def.plotKey] = style.copy(lineWidth = w) },
                                        label = { Text("${w}px") }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val updatedStyles = meta.defaultPlotStyles.map { def ->
                        plotStyles[def.plotKey] ?: def
                    }
                    onSave(
                        instance.copy(
                            priceSource = selectedPriceSource,
                            intParams = intValues.toMap(),
                            doubleParams = doubleValues.toMap(),
                            plotStyles = updatedStyles
                        )
                    )
                }
            ) {
                Text("Apply")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

private fun StudyCategory.displayTitle(): String = when (this) {
    StudyCategory.MOVING_AVERAGES -> "Moving Averages"
    StudyCategory.VOLATILITY_CHANNELS -> "Volatility & Channels"
    StudyCategory.MOMENTUM -> "Momentum"
    StudyCategory.VOLUME_STRUCTURE -> "Volume & Structure"
}

private fun buildParamSummary(study: StudyInstance, meta: StudyMetadata): String {
    val parts = mutableListOf<String>()
    meta.intParams.forEach { spec ->
        parts += (study.intParams[spec.key] ?: spec.defaultValue).toString()
    }
    meta.doubleParams.forEach { spec ->
        parts += String.format(Locale.US, "%.1f", study.doubleParams[spec.key] ?: spec.defaultValue)
    }
    return parts.joinToString(", ")
}

private fun parseStudyHex(hex: String, fallback: Color): Color =
    runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(fallback)
