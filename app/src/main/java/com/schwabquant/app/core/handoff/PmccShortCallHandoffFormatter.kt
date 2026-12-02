package com.schwabquant.app.core.handoff

import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.ShortCallEvaluationResult
import com.schwabquant.app.domain.model.ShortCallOperatingMode
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Pure-JVM Markdown handoff formatter for PMCC Optimal Short Call results.
 * Never embeds raw account hashes or account identifiers.
 */
@Singleton
class PmccShortCallHandoffFormatter @Inject constructor() {

    fun format(
        result: ShortCallEvaluationResult,
        spotPrice: Double? = null,
        maxCandidates: Int = 5
    ): String {
        val sb = StringBuilder(2_048)
        val leaps = result.leapsLeg
        val top = result.candidates.take(maxCandidates.coerceAtLeast(1))
        val spotLabel = spotPrice?.let { "$${fmt2(it)}" } ?: "N/A"
        val unwindIvLabel = result.unwindIvUsed?.let { "${fmt1(it * 100.0)}%" } ?: "N/A (Parity Fallback)"

        sb.appendLine("# SchwabQuant PMCC Short Call Analysis — ${leaps.underlying} (${result.operatingMode.name})")
        sb.appendLine()
        sb.appendLine("## LEAPS & Cost Basis Context")
        sb.appendLine("- **LEAPS Anchor:** `${leaps.symbol}` (K=$${fmt2(leaps.strike)}, ${leaps.dte} DTE, Δ=${fmt2(abs(leaps.delta))}, AvgCost=$${fmt2(leaps.avgCost)}, Mark=$${fmt2(leaps.mark)})")
        result.currentShortLeg?.let { cur ->
            sb.appendLine("- **Active Short Leg:** `${cur.symbol}` (K=$${fmt2(cur.strike)}, ${cur.dte} DTE, Δ=${fmt2(abs(cur.delta))}, Mark=$${fmt2(cur.mark)})")
        }
        sb.appendLine("- **Spot Price:** $spotLabel • **Basis Mode:** ${result.basisMode.name} • **Exit Assumption:** ${result.exitAssumption.name}")
        sb.appendLine("- **Closed Roll Credits:** $${fmt2(result.closedRollCreditsPerShare)}/sh • **Effective LEAPS Debit:** $${fmt2(result.effectiveLeapsDebit)}/sh")
        if (result.currentShortLeg != null) {
            val closePnl = result.openShortClosePnlPerShare ?: (result.currentShortLeg.avgCost - result.currentShortLeg.mark)
            sb.appendLine("- **Post-Close Basis:** $${fmt2(result.postCloseEffectiveDebit)}/sh • **Short Close P&L:** ${signedDollar(closePnl)}/sh")
        }
        sb.appendLine("- **STC Unwind Safe Strike:** $${fmt2(result.minSafeUnwindStrikeAtZeroCredit)} • **Parity Floor:** $${fmt2(result.minSafeParityStrikeAtZeroCredit)} • **Unwind Stressed IV:** $unwindIvLabel")
        sb.appendLine("- **Filtered Out:** ${result.filteredOutCount} contracts excluded by safety/liquidity gates")

        if (result.operatingMode == ShortCallOperatingMode.RECOVERY_MODE || !result.recoveryGuidance.isNullOrBlank()) {
            sb.appendLine()
            sb.appendLine("## ⚠️ RECOVERY_MODE Guidance")
            sb.appendLine("> ${result.recoveryGuidance ?: "LEAPS delta < 0.65: prioritize low-delta OTM calls >= LEAPS strike to recover cost basis safely."}")
        }

        sb.appendLine()
        sb.appendLine("## Top ${top.size} Short Call Candidates (100-Pt Composite Model)")
        if (top.isEmpty()) {
            sb.appendLine("_No eligible short call candidates passed the active DTE, delta, and liquidity filters._")
        } else {
            sb.appendLine("| Rank | Contract | Exp (DTE) | Strike | Mid | Spread | OI | Δ | Score | STC Unwind P&L (at K / +15% Gap) | Parity Floor | Ann ROC | Gates / Flags |")
            sb.appendLine("|---:|---|---|---:|---:|---:|---:|---:|---:|---|---:|---:|---|")
            top.forEachIndexed { idx, cand ->
                sb.appendLine(formatTableRow(rank = idx + 1, cand = cand))
            }

            sb.appendLine()
            sb.appendLine("## Candidate Rationale & Risk Flags")
            top.forEachIndexed { idx, cand ->
                val gatesLabel = if (cand.passesAllPmccGates) "PASS" else cand.pmccFindings.joinToString("; ") { "${it.code} (${it.severity.name})" }
                val rollLabel = cand.netRollCredit?.let {
                    val flow = if (cand.isNetCreditRoll) "CR" else "DB"
                    " • Roll: ${signedDollar(it)} $flow"
                } ?: ""
                val exDivLabel = if (cand.exDivAssignmentRisk) " • ⚠️ EX_DIV_ASSIGNMENT_RISK" else ""
                val atKLabel = cand.unwindBufferAtShortStrike?.let { signedDollar(it) } ?: "N/A"
                val atGapLabel = cand.unwindBufferAtOvershoot?.let { signedDollar(it) } ?: "N/A"
                val projExitLabel = cand.projectedLeapsExitValueAtShortStrike?.let { "$${fmt2(it)}" } ?: "N/A"
                val projExtLabel = cand.projectedLeapsExtrinsicAtShortStrike?.let { "$${fmt2(it)}" } ?: "N/A"
                val assumptionTag = if (result.exitAssumption == PmccExitAssumption.STC_UNWIND) "STC_UNWIND" else "EXERCISE_AT_PARITY"
                sb.appendLine(
                    "- **#${idx + 1} `${cand.occSymbol}` (${cand.compositeScore}/100, $assumptionTag):** " +
                        "NetDebit=$${fmt2(cand.netDebitBasisAfterCredit)}, Width=$${fmt2(cand.strikeWidth)}, " +
                        "STC Unwind P&L (at K / +15% Gap)=$atKLabel / $atGapLabel (LEAPS Exit=$projExitLabel, Extrinsic=$projExtLabel), " +
                        "Parity Floor=${signedDollar(cand.parityWidthBufferBasis)}, NetΔ=${fmt2(cand.netPairDelta)}, " +
                        "CyclesToRecover=${cand.cyclesToRecoverBasis ?: "N/A"}$rollLabel$exDivLabel • Gates: $gatesLabel"
                )
            }
        }

        sb.appendLine()
        sb.appendLine("## Prompts for Critique")
        sb.appendLine("1. Validate strike/DTE selection for #1 vs. #2 under current volatility and upcoming catalysts.")
        sb.appendLine("2. Confirm whether roll triggers or early-assignment ex-div cushions warrant adjusting delta bands.")
        return sb.toString()
    }

    private fun formatTableRow(rank: Int, cand: OptimalShortCallCandidate): String {
        val flagTokens = buildList {
            add(if (cand.passesAllPmccGates) "PASS" else "FLAG")
            if (cand.exDivAssignmentRisk) add("EX_DIV")
        }.joinToString("/")
        val unwindAtK = cand.unwindBufferAtShortStrike?.let { signedDollar(it) } ?: "N/A"
        val unwindAtGap = cand.unwindBufferAtOvershoot?.let { signedDollar(it) } ?: "N/A"
        val stcUnwindCell = "$unwindAtK / $unwindAtGap"
        val parityFloorCell = signedDollar(cand.parityWidthBufferBasis)
        return "| #$rank | `${cand.occSymbol}` | ${cand.expirationDate} (${cand.dte}d) | " +
            "$${fmt2(cand.strike)} | $${fmt2(cand.mid)} | ${fmt1(cand.spreadPct)}% | " +
            "${cand.openInterest} | ${fmt2(cand.delta)} | ${cand.compositeScore}/100 | " +
            "$stcUnwindCell | $parityFloorCell | ${fmt1(cand.annualizedRocPct)}% | $flagTokens |"
    }

    private fun signedDollar(v: Double): String =
        if (v >= 0.0) "+$${fmt2(v)}" else "-$${fmt2(abs(v))}"

    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
}
