package com.schwabquant.app.presentation.market.signals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

private data class ReminderRuleDoc(
    val title: String,
    val trigger: String,
    val clearRule: String
)

private val REMINDER_RULES_DOCS = listOf(
    ReminderRuleDoc(
        title = "Bottom Ladder (0/4 to 4/4)",
        trigger = "Tracks the pullback low since RSI(14) was last >= 50 whenever RSI dipped <= 40. Activates after 2+ consecutive closes strictly above that low. Steps: (1) Close > EMA8 & SMA10, (2) MACD Histogram > 0, (3) Close > SMA20, (4) Close >= 50% retracement or prior swing high.",
        clearRule = "Clears on a new pullback low, after holding 4/4 for 2 consecutive closes, or on a fresh RSI <= 40 reset. During RTH, ✕ marks steps where the provisional intraday price disagrees with the prior settled daily close."
    ),
    ReminderRuleDoc(
        title = "Top Ladder (0/4 to 4/4) & Mutual Exclusivity",
        trigger = "Qualifies when within the last 40 sessions RSI >= 70 or price was >= 20% above SMA50 (BLOW-OFF at RSI >= 80 or >= 35% above SMA50) and at least 1 crack step fires: Close < Prior Low, Close < SMA10, MACD Hist < 0, or Close < SMA50.",
        clearRule = "Only one ladder displays at a time; if both Bottom and Top qualify, the ladder that started more recently wins."
    ),
    ReminderRuleDoc(
        title = "Avoid Buying Too Early (Selloff Guard)",
        trigger = "Triggers when RSI <= 40, Close <= 90% of SMA50, oversold recovery (crossed > 30 after <= 30 in last 10 sessions), MACD bullish turn after RSI <= 30 in last 15 sessions, or Falling Fast (5-day drop <= -2x usual weekly move).",
        clearRule = "Remains active until RSI(14) > 40 AND Close > SMA20 for 10 consecutive sessions."
    ),
    ReminderRuleDoc(
        title = "Avoid Selling Too Early (Extended Run)",
        trigger = "Active while the run holds (RSI >= 70 OR Close >= 95% of 20D high & > SMA10) across 3 stretch tiers: Extended (1-4 RSI>=70 days or +10-20% vs 50DMA), Meaningfully Stretched (5-9 days or +20-35%), Significantly Extended (10+ days or +35%+).",
        clearRule = "Clears when RSI < 70 AND (Close <= 95% of 20D high OR Close < SMA10)."
    ),
    ReminderRuleDoc(
        title = "S/R Bands, 2-Month Polarity Flips & Squeeze (▲)",
        trigger = "Clusters 2-year (up to 504 bars) swing highs/lows within ATR(14) tolerance. Tags Former Support, Reclaim in Progress, or Former Resistance within the last 42 sessions. Squeeze (▲) activates when converging highs/lows contract to <= 50% width.",
        clearRule = "Squeeze persists while inside the wedge or for up to 20 sessions post-breakout while price stays within 20% of the broken trendline."
    ),
    ReminderRuleDoc(
        title = "Anchored VWAPs & Pattern Breaks",
        trigger = "Typical price (H+L+C)/3 volume-weighted from active Pullback Low, Run Peak, and Latest Catalyst Day (last 63 sessions with >= 3x usual daily up move & >= 3x 20D avg volume). Pattern breaks flag ATH, 52W High/Low, and MACD zero-line crosses in the last 5 sessions.",
        clearRule = "Top Alert Banner surfaces only actionable Bottom/Top Ladder inflections or Meaningfully/Significantly Extended runs — never active freefalls."
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderRulesHelpSheet(onDismiss: () -> Unit) {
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
                Text(
                    text = "When does each reminder show?",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) {
                    Text("Close")
                }
            }

            HorizontalDivider(color = SchwabQuantTheme.colors.borderSubtle)

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(REMINDER_RULES_DOCS, key = { it.title }) { doc ->
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = SchwabQuantTheme.colors.surfaceElevated,
                        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = doc.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Trigger: ${doc.trigger}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Text(
                                text = "Clears: ${doc.clearRule}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
