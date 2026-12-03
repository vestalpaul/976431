package com.schwabquant.app.presentation.market.news

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.ChartTimezoneOption
import com.schwabquant.app.domain.model.MarketNewsFeedResult
import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import com.schwabquant.app.presentation.theme.SchwabQuantTheme
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class NewsFilterTab(val label: String) {
    ALL("All"),
    SEC_FILINGS("SEC Filings"),
    HEADLINES("Headlines"),
    FINNHUB("Finnhub")
}

private val NEWS_TIMESTAMP_FMT = DateTimeFormatter.ofPattern("MMM d, HH:mm", Locale.US)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChartNewsSheet(
    symbol: String,
    newsFeed: MarketNewsFeedResult?,
    isLoading: Boolean,
    errorMessage: String?,
    chartTimezone: ChartTimezoneOption,
    onRefresh: () -> Unit,
    onInvalidUrlBlocked: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var selectedFilter by rememberSaveable { mutableStateOf(NewsFilterTab.ALL) }
    val zoneId = remember(chartTimezone.ianaId) {
        ChartTimezoneCatalog.resolveZoneId(chartTimezone.ianaId)
    }

    val filteredItems = remember(newsFeed, selectedFilter) {
        val items = newsFeed?.items.orEmpty()
        when (selectedFilter) {
            NewsFilterTab.ALL -> items
            NewsFilterTab.SEC_FILINGS -> items.filter { it.category == NewsSourceCategory.SEC_EDGAR }
            NewsFilterTab.HEADLINES -> items.filter { it.category == NewsSourceCategory.RSS_PUBLISHER }
            NewsFilterTab.FINNHUB -> items.filter { it.category == NewsSourceCategory.FINNHUB }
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
                        text = "$symbol News & SEC Filings",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = buildString {
                            append("Timestamps in ${chartTimezone.shortBadge}")
                            if (newsFeed?.finnhubConfigured == true) {
                                append(" • Finnhub Active")
                            }
                        },
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh) {
                    Icon(Icons.Filled.Refresh, contentDescription = "Refresh News")
                }
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                items(NewsFilterTab.entries, key = { it.name }) { tab ->
                    FilterChip(
                        selected = selectedFilter == tab,
                        onClick = { selectedFilter = tab },
                        label = { Text(tab.label) }
                    )
                }
            }

            val warnings = newsFeed?.sourceWarnings.orEmpty()
            if (warnings.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = SchwabQuantTheme.colors.warning.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, SchwabQuantTheme.colors.warning.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = warnings.joinToString(" • "),
                        style = MaterialTheme.typography.bodySmall,
                        color = SchwabQuantTheme.colors.warning,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            when {
                isLoading && newsFeed == null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator()
                    }
                }
                errorMessage != null && filteredItems.isEmpty() -> {
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = SchwabQuantTheme.colors.loss,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
                filteredItems.isEmpty() -> {
                    Text(
                        text = "No articles found for $symbol under ${selectedFilter.label}.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 16.dp)
                    )
                }
                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp),
                        contentPadding = PaddingValues(bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(filteredItems, key = { it.id }) { item ->
                            NewsArticleCard(
                                item = item,
                                zoneId = zoneId,
                                onClick = {
                                    openExternalArticleSafely(
                                        context = context,
                                        url = item.url,
                                        onBlocked = onInvalidUrlBlocked
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun NewsArticleCard(
    item: MarketNewsItem,
    zoneId: ZoneId,
    onClick: () -> Unit
) {
    val badgeColor = when (item.category) {
        NewsSourceCategory.SEC_EDGAR -> MaterialTheme.colorScheme.primary
        NewsSourceCategory.FINNHUB -> SchwabQuantTheme.colors.profit
        NewsSourceCategory.RSS_PUBLISHER -> MaterialTheme.colorScheme.secondary
    }
    val formattedTime = remember(item.publishedEpochMillis, zoneId) {
        if (item.publishedEpochMillis > 0L) {
            NEWS_TIMESTAMP_FMT.withZone(zoneId).format(Instant.ofEpochMilli(item.publishedEpochMillis))
        } else {
            ""
        }
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = SchwabQuantTheme.colors.surfaceElevated,
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = badgeColor.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = item.filingFormType?.let { "${item.sourceName} • $it" } ?: item.sourceName,
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = badgeColor,
                            maxLines = 1,
                            softWrap = false,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    if (item.isTickerSpecific) {
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = SchwabQuantTheme.colors.profit.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = item.symbol,
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                color = SchwabQuantTheme.colors.profit,
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                            )
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (formattedTime.isNotEmpty()) {
                        Text(
                            text = formattedTime,
                            style = SchwabQuantTheme.numericTypography.badgeMono,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = "Open external link",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(14.dp)
                    )
                }
            }

            Text(
                text = item.headline,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )

            item.summary?.takeIf { it.isNotBlank() }?.let { summary ->
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun openExternalArticleSafely(
    context: Context,
    url: String,
    onBlocked: (String) -> Unit
) {
    if (!isSafeExternalNewsUrl(url)) {
        onBlocked("Blocked unsafe article link (HTTPS required).")
        return
    }
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()))
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        onBlocked("No browser app available to open external link.")
    }
}
