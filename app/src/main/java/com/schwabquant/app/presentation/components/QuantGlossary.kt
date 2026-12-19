package com.schwabquant.app.presentation.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

/**
 * Plain-English explainers for quantitative, options, and safety concepts surfaced in the UI.
 */
enum class QuantConcept(
    val tag: String,
    val title: String,
    val shortSummary: String,
    val plainEnglish: String,
    val howToRead: String,
    val nextAction: String
) {
    EXECUTION_MODE(
        tag = "SAFETY GATE",
        title = "Shadow Mode vs. Live Execution",
        shortSummary = "Shadow Mode simulates orders locally; Live Mode routes real orders to Schwab.",
        plainEnglish = "Shadow Mode is a safe paper ledger on your phone. Nothing is sent to Charles Schwab's order servers. Live Mode unlocks real brokerage routing and requires an explicit confirmation dialog plus biometric verification.",
        howToRead = "Amber top bar = Shadow Paper Mode (safe to experiment). Crimson top bar = Live Schwab Execution armed.",
        nextAction = "Keep Shadow Mode active while testing rules, charts, and scanner ideas; switch to Live only when ready to place real trades."
    ),
    ACCOUNT_CASH_BPR(
        tag = "ACCOUNT",
        title = "Cash Buffer & Buying Power",
        shortSummary = "How much settled cash cushion and margin capacity your account has.",
        plainEnglish = "Net Liquidation Value is what your account would be worth if closed right now. Settled Cash is unencumbered cash, while Reg-T Margin Buying Power is your remaining capacity to open new positions without triggering a margin call.",
        howToRead = "Green cash badge (>=12%): healthy cushion. Amber (8-12%): tighter reserve. Red (<8%): low cash buffer against drawdowns or assignment.",
        nextAction = "Avoid sizing new trades so tightly that a normal 5-10% pullback exhausts your settled cash buffer."
    ),
    PORTFOLIO_GREEKS(
        tag = "GREEKS",
        title = "Portfolio Greeks (SPY-Normalized)",
        shortSummary = "Converts all stocks & options into directional exposure, daily time decay, and volatility sensitivity.",
        plainEnglish = "SPY Beta-Weighted Delta (SPY β-Δ) translates your entire portfolio into an equivalent number of SPY shares. Theta/d estimates how many dollars time decay adds (positive) or costs (negative) per day. Gamma measures how fast Delta shifts on big moves, and Vega/1% shows your P&L change if implied volatility rises 1%.",
        howToRead = "Positive β-Δ = bullish overall; Negative = bearish/hedged. Positive Theta/d = time works in your favor.",
        nextAction = "Check that SPY β-Δ matches your Market Regime stance and that negative Theta doesn't silently bleed cash in choppy markets."
    ),
    STRESS_MATRIX(
        tag = "SCENARIOS",
        title = "SPY Stress Matrix & Vol Skew",
        shortSummary = "Estimates portfolio P&L if SPY jumps or drops -15% to +15% right now.",
        plainEnglish = "Instead of guessing how options react in a crash or rally, the Black-Scholes stress engine reprices every position across SPY shocks from -15% to +15%. Enabling Vol Skew models how implied volatility spikes during selloffs and compresses during rallies.",
        howToRead = "Red bars show projected dollar loss; green bars show projected gain. 'Upside Capped' means short calls limit gains above +5%. 'Negative Skew' means losses accelerate faster than gains.",
        nextAction = "Expand the full matrix before big macro events (CPI/FOMC/earnings) to verify your -10% and -15% downside is survivable."
    ),
    PMCC_HEALTH(
        tag = "PMCC",
        title = "PMCC Structure Health & Parity",
        shortSummary = "Checks whether your Poor Man's Covered Calls are safely structured without upside lock-in loss.",
        plainEnglish = "A Poor Man's Covered Call pairs a deep long-dated Call LEAPS with a shorter-dated short call. If your net debit basis is wider than the strike width, a sharp rally can force you to unwind the spread at a loss.",
        howToRead = "Unwind Buffer >= $0 (green) means even if the stock shoots past your short strike, closing the pair locks in a profit. 'Ledger Adjusted' includes credits collected from prior short call rolls.",
        nextAction = "Tap 'Roll' on any pair with thin buffer or near-term expiration to scan safer short call strikes, or inspect Roll Ledger."
    ),
    WASH_SALE(
        tag = "TAX RADAR",
        title = "61-Day IRC § 1091 Wash-Sale Radar",
        shortSummary = "Flags repurchases within 30 days before or after selling a lot at a loss.",
        plainEnglish = "If you sell a stock or call at a loss and buy a substantially identical position (including Call LEAPS on the same underlying) within +/- 30 days (a 61-day window), the IRS disallows deducting that loss immediately and adds it to your new cost basis.",
        howToRead = "Each flagged card lists the original loss lot, the replacement lot, the disallowed loss dollar amount, and the first 'Safe Re-Buy' date.",
        nextAction = "Wait until the Safe Re-Buy date before adding back to flagged tickers if you want to harvest the tax loss cleanly."
    ),
    EX_DIV_RADAR(
        tag = "DIVIDENDS",
        title = "Ex-Dividend Early Assignment Radar",
        shortSummary = "Warns when an in-the-money short call is likely to be assigned early for a dividend.",
        plainEnglish = "Call holders only get a stock's dividend if they own shares before the ex-dividend date. When a short call has less remaining extrinsic (time) value than the upcoming dividend, the buyer has a financial incentive to exercise early—leaving you short shares and owing the dividend.",
        howToRead = "CRITICAL (red) = extrinsic value is below the dividend and ex-div is imminent. WARNING (amber) = thin extrinsic margin.",
        nextAction = "Consider rolling the short call out in time (to restore extrinsic value) or closing it before the market closes on the day prior to ex-div."
    ),
    SCANNER_METRICS(
        tag = "SCANNER",
        title = "Composite Score, BPR & Win Odds",
        shortSummary = "Ranks multi-leg option setups by regime fit, volatility edge, and capital efficiency.",
        plainEnglish = "Each setup is scored 0-100 against the active Market Regime and IV term structure. Max Risk (BPR) is the Buying Power Requirement (capital tied up). Win Odds (POP) is the Probability of Profit at expiration. Δ / Θ shows directional tilt versus daily time decay.",
        howToRead = "Score >= 75 (green) = strong fit for current regime. 55-74 (amber) = selective. < 55 (red) = poor fit or regime conflict.",
        nextAction = "Tap any ranked card to open the full payoff breakdown, leg Greeks, and risk checks before staging an order."
    ),
    REGIME_CHECKLIST(
        tag = "MACRO GATE",
        title = "Bear-Market 6-Signal Checklist",
        shortSummary = "Six market health signals that automatically adjust position sizing and strategy rules.",
        plainEnglish = "Instead of trading every market the same way, this checklist tracks 6 macro and breadth indicators (trend, volatility, credit, breadth). The count of triggered Red and Amber signals determines whether the desk is Risk-On Bull, Caution, or Confirmed Bear.",
        howToRead = "GREEN = normal risk. AMBER = early warning / watch threshold. RED = defensive trigger active. Higher red count raises recommended cash reserves.",
        nextAction = "Follow the Portfolio Directive card for target cash %, short-call delta guidance, and which strategies to favor or halt."
    ),
    SENTINEL_ENGINE(
        tag = "24/5 GUARD",
        title = "Anti-Stop-Hunt Sentinel & SEAMLESS Exits",
        shortSummary = "Filters thin pre/after-hours price wicks before triggering protective exits.",
        plainEnglish = "Extended-hours quotes often have wide bid-ask spreads and brief single-tick spikes ('stop hunts'). Sentinel requires price to stay past your trigger for your Hold seconds AND consecutive ticks while the bid-ask spread stays inside Max Spread.",
        howToRead = "SEAMLESS = automated limit-collar exits active across RTH/Pre/After-Hours. ALERT ONLY = overnight EXTO notifies you without auto-routing.",
        nextAction = "In Shadow Mode, use the Tick Replay Simulator below your rules to watch how Sentinel blocks fake wicks and wide spreads."
    ),
    OPTIONS_CHAIN_GREEKS(
        tag = "OPTIONS CHAIN",
        title = "Option Chain, Expected Move & Spread Builder",
        shortSummary = "Displays calls & puts around spot with live Greeks, implied volatility, and multi-leg staging.",
        plainEnglish = "Each expiration header shows Days to Expiration (DTE), At-The-Money Implied Volatility (IV), and the market's 1-standard-deviation Expected Move (±$ and ±%). Tap Ask (green) to Buy To Open or Bid (red) to Sell To Open.",
        howToRead = "EXEC = Bid/Ask, Mark, Open Interest. GREEKS = Delta, Theta, IV, Gamma. INCOME/PMCC = Delta & Extrinsic value. Shaded rows are In-The-Money (ITM).",
        nextAction = "Toggle 'Spread' ON to assemble 1–4 leg spreads (verticals, calendars, iron condors, PMCCs) and inspect net BPR, Delta, and Theta before staging."
    ),
    SIGNALS_ANALYZER(
        tag = "2Y ANALYZER",
        title = "Bottom/Top Ladders, S/R Zones & Chandelier",
        shortSummary = "Tracks 4-step trend reversals, 2-year pivot zones, Anchored VWAPs, and trailing stops.",
        plainEnglish = "Instead of guessing tops and bottoms, the 2-year analyzer scores 4-step confirmation ladders and marks the exact price ('Wrong if') that invalidates the setup. Support/Resistance bands cluster historical pivot highs and lows.",
        howToRead = "Green checkmarks = confirmed ladder steps; amber '✕' = intraday bar disagrees with yesterday's settled close. Chandelier Exit shows ATR-based trailing stop levels.",
        nextAction = "Check the 'Wrong if' invalidation level and nearest S/R band before sizing a swing or LEAPS entry."
    ),
    STRATEGY_OPTIMIZER(
        tag = "OPTIMIZER",
        title = "7-Strategy 100-Pt Composite Ranking",
        shortSummary = "Scores all 7 option structures on Δ/DTE, structural edge, liquidity, and regime fit.",
        plainEnglish = "The optimizer scans the live option chain for your ticker across PMCC, PMCP, Bull Put, Bear Call, Calendar, Iron Condor, and Wheel/CSP. Wide bid-ask spreads and illiquid strikes are filtered out automatically.",
        howToRead = "Score >= 75 (green) = strong fit; 55–74 (amber) = selective; < 55 (red) = weak or counter-regime. Each card shows Optimal #1 and runner-up Alt #2/#3 strikes.",
        nextAction = "Use 'Inspect on Chain' to verify bid-ask depth, 'Preview on Chart' to plot breakevens, or 'Stage Order' to open the ticket."
    )
}

/**
 * Compact clickable '?' icon that opens a plain-English [QuantExplainerSheet] on tap.
 */
@Composable
fun QuantHelpButton(
    concept: QuantConcept,
    modifier: Modifier = Modifier
) {
    var showSheet by remember { mutableStateOf(false) }

    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, SchwabQuantTheme.colors.borderSubtle),
        modifier = modifier
            .size(22.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button) { showSheet = true }
            .semantics { contentDescription = "Explain ${concept.title}" }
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

    if (showSheet) {
        QuantExplainerSheet(
            concept = concept,
            onDismiss = { showSheet = false }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QuantExplainerSheet(
    concept: QuantConcept,
    onDismiss: () -> Unit
) {
    val colors = SchwabQuantTheme.colors
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TelemetryPill(
                    text = concept.tag,
                    color = MaterialTheme.colorScheme.primary,
                    showDot = true
                )
                TextButton(onClick = onDismiss) {
                    Text("Got it")
                }
            }

            Text(
                text = concept.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )

            Text(
                text = concept.shortSummary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )

            HorizontalDivider(color = colors.borderSubtle)

            ExplainerBlock(
                heading = "IN PLAIN ENGLISH",
                body = concept.plainEnglish
            )

            ExplainerBlock(
                heading = "HOW TO READ IT",
                body = concept.howToRead
            )

            Surface(
                shape = RoundedCornerShape(8.dp),
                color = colors.surfaceElevated,
                border = BorderStroke(1.dp, colors.borderSubtle),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "WHAT TO DO",
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = colors.profit
                    )
                    Text(
                        text = concept.nextAction,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}

@Composable
private fun ExplainerBlock(
    heading: String,
    body: String
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = heading,
            style = SchwabQuantTheme.numericTypography.sectionTag,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}
