package com.schwabquant.app.presentation.shortdte.guide

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteEditSurface
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGlossaryEntry
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteGuideCategory
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteSettingGuideEntry
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteUserGuideCatalog
import com.schwabquant.app.core.quant.shortdte.guide.ShortDteWalkthroughChapter
import com.schwabquant.app.presentation.components.TelemetryPill
import com.schwabquant.app.presentation.components.TerminalCard
import com.schwabquant.app.presentation.components.TerminalSectionHeader
import com.schwabquant.app.presentation.shortdte.ShortDteDeskUiState
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

/**
 * Emits all Strategy Manual, All-Settings Dictionary, and Glossary items directly into
 * [com.schwabquant.app.presentation.shortdte.ShortDteDeskScreen]'s outer LazyColumn to
 * avoid nested unbounded scrollable containers.
 */
@OptIn(ExperimentalLayoutApi::class)
internal fun LazyListScope.shortDteGuideTabContent(
    state: ShortDteDeskUiState,
    onUpdateSearchQuery: (String) -> Unit,
    onSelectCategory: (ShortDteGuideCategory) -> Unit,
    onClearFocus: () -> Unit
) {
    val effectiveConfig = state.guidedForm
        .applyTo(state.activeProfile.config)
        .getOrDefault(state.activeProfile.config)
    val guide = state.guide
    val results = ShortDteUserGuideCatalog.search(
        query = guide.searchQuery,
        category = guide.selectedCategory
    )
    val focusedEntry = guide.focusedEntryId?.let(ShortDteUserGuideCatalog::settingById)

    item(key = "guide_search_header") {
        val colors = SchwabQuantTheme.colors
        TerminalCard(accentRailColor = MaterialTheme.colorScheme.primary) {
            TerminalSectionHeader(
                eyebrow = "STRATEGY MANUAL & DICTIONARY",
                title = "Short-DTE Reference Guide",
                subtitle = "${ShortDteUserGuideCatalog.walkthroughChapters.size} chapters · " +
                    "${ShortDteUserGuideCatalog.settingEntries.size} setting groups · " +
                    "${ShortDteUserGuideCatalog.glossaryEntries.size} glossary terms",
                trailing = {
                    TelemetryPill(
                        text = "${results.totalMatches} matches",
                        color = if (results.totalMatches > 0) colors.profit else colors.warning
                    )
                }
            )

            OutlinedTextField(
                value = guide.searchQuery,
                onValueChange = onUpdateSearchQuery,
                placeholder = { Text("Search settings, JSON keys, \$TICK, gamma flip, 10:20…") },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Search,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = if (guide.searchQuery.isNotEmpty()) {
                    {
                        IconButton(onClick = { onUpdateSearchQuery("") }) {
                            Icon(
                                imageVector = Icons.Filled.Close,
                                contentDescription = "Clear search",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                } else {
                    null
                },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                ShortDteGuideCategory.entries.forEach { category ->
                    FilterChip(
                        selected = guide.selectedCategory == category,
                        onClick = { onSelectCategory(category) },
                        label = { Text(category.label) }
                    )
                }
            }
        }
    }

    if (focusedEntry != null) {
        item(key = "guide_focused_banner") {
            val colors = SchwabQuantTheme.colors
            Surface(
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Focused from Config Lab: ${focusedEntry.title}",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onClearFocus) {
                        Text("Clear Focus", color = colors.warning)
                    }
                }
            }
        }
        item(key = "guide_focused_card") {
            SettingGuideCard(
                entry = focusedEntry,
                activeValue = focusedEntry.valueExtractor(effectiveConfig),
                defaultExpanded = true,
                isFocused = true
            )
        }
    }

    if (results.totalMatches == 0) {
        item(key = "guide_empty_state") {
            TerminalCard {
                Text(
                    text = "No manual entries matched \"${guide.searchQuery}\".",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "Try searching for a JSON key (e.g. max_implied_chart_stop_pct), concept (gamma flip, debit spread, runner lock), or clear the category filter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    if (results.walkthroughs.isNotEmpty()) {
        item(key = "guide_sec_walkthrough") {
            GuideSectionDividerHeader(
                eyebrow = "ARCHITECTURE & OPERATIONS",
                title = "Walkthrough Chapters (${results.walkthroughs.size})"
            )
        }
        items(
            items = results.walkthroughs,
            key = { "guide_wt_${it.id}" }
        ) { chapter ->
            WalkthroughGuideCard(chapter = chapter)
        }
    }

    val remainingSettings = if (focusedEntry != null) {
        results.settings.filterNot { it.id == focusedEntry.id }
    } else {
        results.settings
    }
    if (remainingSettings.isNotEmpty()) {
        item(key = "guide_sec_settings") {
            GuideSectionDividerHeader(
                eyebrow = "ALL-SETTINGS DICTIONARY (100% JSON COVERAGE)",
                title = "Configuration Parameters (${remainingSettings.size})"
            )
        }
        items(
            items = remainingSettings,
            key = { "guide_set_${it.id}" }
        ) { entry ->
            SettingGuideCard(
                entry = entry,
                activeValue = entry.valueExtractor(effectiveConfig),
                defaultExpanded = false,
                isFocused = false
            )
        }
    }

    if (results.glossary.isNotEmpty()) {
        item(key = "guide_sec_glossary") {
            GuideSectionDividerHeader(
                eyebrow = "QUANT, GEX, AMT & SAFETY",
                title = "Institutional Glossary (${results.glossary.size})"
            )
        }
        items(
            items = results.glossary,
            key = { "guide_gl_${it.id}" }
        ) { item ->
            GlossaryGuideCard(item = item)
        }
    }
}

@Composable
private fun GuideSectionDividerHeader(
    eyebrow: String,
    title: String
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp, bottom = 2.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = eyebrow,
            style = SchwabQuantTheme.numericTypography.sectionTag,
            color = MaterialTheme.colorScheme.primary
        )
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun WalkthroughGuideCard(
    chapter: ShortDteWalkthroughChapter
) {
    val colors = SchwabQuantTheme.colors
    var expanded by remember(chapter.id) { mutableStateOf(chapter.chapterNumber == 1) }

    TerminalCard(
        accentRailColor = MaterialTheme.colorScheme.primary,
        modifier = Modifier.clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "CHAPTER ${chapter.chapterNumber}",
                    style = SchwabQuantTheme.numericTypography.sectionTag,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = chapter.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = chapter.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded) {
            HorizontalDivider(color = colors.borderSubtle)
            Text(
                text = chapter.summary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                chapter.bulletPoints.forEach { bullet ->
                    Text(
                        text = "• $bullet",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.profit.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = "KEY TAKEAWAY",
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = colors.profit
                    )
                    Text(
                        text = chapter.keyTakeaway,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SettingGuideCard(
    entry: ShortDteSettingGuideEntry,
    activeValue: String,
    defaultExpanded: Boolean,
    isFocused: Boolean
) {
    val colors = SchwabQuantTheme.colors
    var expanded by remember(entry.id, defaultExpanded) { mutableStateOf(defaultExpanded) }
    val railColor = if (isFocused) {
        MaterialTheme.colorScheme.primary
    } else if (entry.surface == ShortDteEditSurface.GUIDED_FORM_AND_JSON) {
        colors.profit
    } else {
        MaterialTheme.colorScheme.tertiary
    }

    TerminalCard(
        accentRailColor = railColor,
        borderColor = if (isFocused) MaterialTheme.colorScheme.primary else colors.borderSubtle,
        modifier = Modifier.clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = entry.jsonPath,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = if (expanded) 4 else 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            TelemetryPill(
                text = "Active: $activeValue",
                color = MaterialTheme.colorScheme.primary
            )
            TelemetryPill(
                text = "C9: ${entry.config9Value()}",
                color = colors.profit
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

        if (expanded) {
            HorizontalDivider(color = colors.borderSubtle)
            LiveValueComparisonStrip(
                currentLabel = "ACTIVE",
                currentValue = activeValue,
                config9Value = entry.config9Value(),
                baselineValue = entry.baselineDefaultValue()
            )
            GuideSectionBlock(heading = "WHAT IT MEANS", body = entry.whatItMeans)
            GuideSectionBlock(heading = "PIPELINE ROLE", body = entry.pipelineRole)
            GuideSectionBlock(
                heading = "RAISE / ENABLE (↑)",
                body = entry.howAndWhyToRaise,
                headingColor = colors.profit
            )
            GuideSectionBlock(
                heading = "LOWER / DISABLE (↓)",
                body = entry.howAndWhyToLower,
                headingColor = colors.warning
            )
            GuideSectionBlock(
                heading = "TRADING DESK CAUTION",
                body = entry.practicalTipOrCaution,
                headingColor = colors.warning
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "COVERED JSON KEYS",
                    style = SchwabQuantTheme.numericTypography.sectionTag,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                    verticalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    entry.coveredJsonKeys.sorted().forEach { key ->
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = colors.surfaceElevated,
                            border = BorderStroke(1.dp, colors.borderSubtle)
                        ) {
                            Text(
                                text = key,
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlossaryGuideCard(
    item: ShortDteGlossaryEntry
) {
    val colors = SchwabQuantTheme.colors
    var expanded by remember(item.id) { mutableStateOf(false) }

    TerminalCard(
        accentRailColor = MaterialTheme.colorScheme.secondary,
        modifier = Modifier.clickable { expanded = !expanded }
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                TelemetryPill(
                    text = item.shortTag,
                    color = MaterialTheme.colorScheme.secondary
                )
                Text(
                    text = item.term,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                imageVector = if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (expanded) {
            HorizontalDivider(color = colors.borderSubtle)
            Text(
                text = item.definition,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface
            )
            Surface(
                shape = RoundedCornerShape(6.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = item.formulaOrRule,
                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(10.dp)
                )
            }
            GuideSectionBlock(
                heading = "DESK IMPACT",
                body = item.deskImpact,
                headingColor = colors.profit
            )
        }
    }
}
