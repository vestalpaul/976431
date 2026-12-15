package com.schwabquant.app.domain.usecase

import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.data.local.dao.WashSaleDao
import com.schwabquant.app.data.local.entity.WashSaleTradeEntity
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.LiquidUniverse
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccSeverity
import com.schwabquant.app.domain.model.PortfolioSnapshot
import com.schwabquant.app.domain.model.PreTradeRiskAssessment
import com.schwabquant.app.domain.model.RiskRuleCode
import com.schwabquant.app.domain.model.RiskSeverity
import com.schwabquant.app.domain.model.RiskWarning
import com.schwabquant.app.domain.model.TickerSectorMap
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Pure-JVM, deterministic Soft-Gate Pre-Trade Risk Engine.
 * Zero hard blocks (`isBlocked = false`) — every triggered rule is surfaced cleanly inside
 * RiskWarningDialog for explicit user override and audit logging.
 */
@Singleton
class EvaluatePreTradeRisksUseCase(
    private val washSaleDao: WashSaleDao? = null,
    private val evaluateExDivRadarUseCase: EvaluateExDivRadarUseCase = EvaluateExDivRadarUseCase(),
    private val occSymbolFormatter: OccSymbolFormatter = OccSymbolFormatter(),
    private val validatePmccStructureUseCase: ValidatePmccStructureUseCase = ValidatePmccStructureUseCase(),
    private val zoneId: ZoneId = NY_ZONE,
    private val analyticsEngine: PortfolioAnalyticsEngine = PortfolioAnalyticsEngine(validatePmccStructureUseCase)
) {

    @Inject
    constructor(
        washSaleDao: WashSaleDao,
        evaluateExDivRadarUseCase: EvaluateExDivRadarUseCase,
        occSymbolFormatter: OccSymbolFormatter,
        validatePmccStructureUseCase: ValidatePmccStructureUseCase,
        analyticsEngine: PortfolioAnalyticsEngine
    ) : this(
        washSaleDao = washSaleDao,
        evaluateExDivRadarUseCase = evaluateExDivRadarUseCase,
        occSymbolFormatter = occSymbolFormatter,
        validatePmccStructureUseCase = validatePmccStructureUseCase,
        zoneId = NY_ZONE,
        analyticsEngine = analyticsEngine
    )

    suspend operator fun invoke(
        draft: OrderDraft,
        snapshot: PortfolioSnapshot?,
        today: LocalDate = LocalDate.now(zoneId),
        requirePortfolioTelemetry: Boolean = false
    ): PreTradeRiskAssessment {
        val washHistory = washSaleDao?.getAll().orEmpty().map { it.toLot() }
        val exDivAlerts = snapshot?.let { evaluateExDivRadarUseCase(it.positions, today) }.orEmpty()
        return evaluate(
            draft = draft,
            snapshot = snapshot,
            washSaleHistory = washHistory,
            exDivAlerts = exDivAlerts,
            today = today,
            requirePortfolioTelemetry = requirePortfolioTelemetry
        )
    }

    fun evaluate(
        draft: OrderDraft,
        snapshot: PortfolioSnapshot?,
        washSaleHistory: List<WashSaleLot>,
        exDivAlerts: List<ExDivRadarAlert> = emptyList(),
        today: LocalDate = LocalDate.now(zoneId),
        requirePortfolioTelemetry: Boolean = false
    ): PreTradeRiskAssessment {
        val warnings = mutableListOf<RiskWarning>()

        if (requirePortfolioTelemetry && snapshot == null) {
            warnings += RiskWarning(
                code = RiskRuleCode.PORTFOLIO_TELEMETRY_UNAVAILABLE,
                severity = RiskSeverity.WARNING,
                plainEnglishImpact = "Live Schwab account balances and open positions could not be loaded. Reg-T margin borrow, ticker/sector concentration, settled cash reserve (< ${fmt0(PortfolioHealthThresholds.CASH_BUFFER_WARNING_PCT)}%), and ex-dividend assignment checks could not be verified.",
                metricDetail = "Live Portfolio Snapshot Unavailable"
            )
        }

        checkDiagonalStructureRules(draft, warnings)
        checkHeldLeapsRollGatekeeper(draft, snapshot, today, warnings)
        val cashOutlay = estimateCashOutlayDollars(draft)
        val addedExposure = estimateAddedRiskExposureDollars(draft, cashOutlay)
        checkCapitalConcentrationAndCashRules(draft, snapshot, cashOutlay, addedExposure, warnings)
        checkBidirectionalWashSale(draft, snapshot, washSaleHistory, today, warnings)
        checkEarningsAndExDivHazards(draft, exDivAlerts, today, warnings)

        return PreTradeRiskAssessment(
            warnings = warnings.distinctBy { it.code },
            isBlocked = false,
            blockReason = null
        )
    }

    private fun checkDiagonalStructureRules(
        draft: OrderDraft,
        warnings: MutableList<RiskWarning>
    ) {
        if (draft.strategyCategory != OrderStrategyCategory.DIAGONAL || draft.legs.size < 2) return

        val longLeg = draft.legs.firstOrNull {
            it.side == OrderSide.BUY_TO_OPEN || it.side == OrderSide.BUY
        } ?: return
        val shortLeg = draft.legs.firstOrNull {
            it.side == OrderSide.SELL_TO_OPEN || it.side == OrderSide.SELL
        } ?: return

        val longOcc = occSymbolFormatter.parse(longLeg.symbol)
        val shortOcc = occSymbolFormatter.parse(shortLeg.symbol)
        val longStrike = longLeg.strike ?: longOcc?.strike?.toDouble() ?: return
        val shortStrike = shortLeg.strike ?: shortOcc?.strike?.toDouble() ?: return
        val isCall = longLeg.isCall ?: longOcc?.isCall ?: true

        val isInverted = if (isCall) {
            shortStrike < longStrike
        } else {
            shortStrike > longStrike
        }

        if (isInverted) {
            warnings += RiskWarning(
                code = RiskRuleCode.INVERTED_DIAGONAL,
                severity = RiskSeverity.CRITICAL,
                plainEnglishImpact = "Short strike ($${fmt2(shortStrike)}) is inverted across long LEAPS " +
                    "strike ($${fmt2(longStrike)}), creating an immediate intrinsic deficit and elevated margin assignment risk.",
                metricDetail = "Long $${fmt2(longStrike)} vs Short $${fmt2(shortStrike)} (${if (isCall) "Call" else "Put"} Diagonal)"
            )
            return
        }

        val netDebit = (draft.limitPrice?.toDouble() ?: draft.estimatedMid ?: 0.0).coerceAtLeast(0.0)
        val strikeWidth = abs(shortStrike - longStrike)
        if (strikeWidth <= 0.0) return

        if (isCall && netDebit >= strikeWidth) {
            warnings += RiskWarning(
                code = RiskRuleCode.PMCC_UPSIDE_LOSS_RISK,
                severity = RiskSeverity.CRITICAL,
                plainEnglishImpact = "Net debit ($${fmt2(netDebit)}) equals or exceeds strike width ($${fmt2(strikeWidth)}). " +
                    "If ${draft.underlyingSymbol} rallies past short strike $${fmt2(shortStrike)}, max spread value guarantees an expiration loss.",
                metricDetail = "Debit $${fmt2(netDebit)} >= Width $${fmt2(strikeWidth)} (${fmt1((netDebit / strikeWidth) * 100.0)}%)"
            )
        } else if (!isCall && netDebit > 0.85 * strikeWidth) {
            warnings += RiskWarning(
                code = RiskRuleCode.PMCP_WEAK_STRUCTURE,
                severity = RiskSeverity.WARNING,
                plainEnglishImpact = "PMCP Net Debit ($${fmt2(netDebit)}) exceeds 85% of strike width ($${fmt2(strikeWidth)}), " +
                    "leaving thin convexity if volatility drops.",
                metricDetail = "Debit $${fmt2(netDebit)} (${fmt1((netDebit / strikeWidth) * 100.0)}% > 85% target)"
            )
        }
    }

    private data class NormalizedDraftCallLeg(
        val leg: OrderLeg,
        val underlying: String,
        val strike: Double,
        val dte: Int,
        val expirationIsoDate: String?,
        var remainingQuantity: Int
    )

    private fun normalizeDraftCallLeg(
        leg: OrderLeg,
        defaultUnderlying: String,
        today: LocalDate,
        defaultDte: Int
    ): NormalizedDraftCallLeg? {
        val occ = occSymbolFormatter.parse(leg.symbol)
        val isCall = leg.isCall ?: occ?.isCall ?: true
        if (!isCall) return null
        val strike = leg.strike ?: occ?.strike?.toDouble() ?: return null
        val expirationIsoDate = leg.expirationIsoDate?.trim()?.takeIf { it.isNotEmpty() }
            ?: occ?.expiration?.toString()
        val parsedExpiration = expirationIsoDate?.let { raw ->
            runCatching { LocalDate.parse(raw.take(10)) }.getOrNull()
        } ?: occ?.expiration
        val dte = leg.dte
            ?: parsedExpiration?.let { ChronoUnit.DAYS.between(today, it).toInt().coerceAtLeast(0) }
            ?: defaultDte
        val underlying = SchwabSymbolNormalizer.toDisplaySymbol(
            leg.underlyingSymbol ?: defaultUnderlying
        )
        return NormalizedDraftCallLeg(
            leg = leg,
            underlying = underlying,
            strike = strike,
            dte = dte,
            expirationIsoDate = expirationIsoDate,
            remainingQuantity = leg.quantity.coerceAtLeast(1)
        )
    }

    private fun sharesSameExpiration(
        first: NormalizedDraftCallLeg,
        second: NormalizedDraftCallLeg
    ): Boolean {
        val expA = first.expirationIsoDate?.take(10)
        val expB = second.expirationIsoDate?.take(10)
        return if (expA != null && expB != null) {
            expA == expB
        } else {
            first.dte == second.dte
        }
    }

    private fun checkHeldLeapsRollGatekeeper(
        draft: OrderDraft,
        snapshot: PortfolioSnapshot?,
        today: LocalDate,
        warnings: MutableList<RiskWarning>
    ) {
        if (snapshot == null) return

        val stoCallLegs = draft.legs
            .filter {
                it.category == AssetCategory.OPTION &&
                    (it.side == OrderSide.SELL_TO_OPEN || it.side == OrderSide.SELL)
            }
            .mapNotNull { normalizeDraftCallLeg(it, draft.underlyingSymbol, today, defaultDte = 30) }
        if (stoCallLegs.isEmpty()) return

        val btoCallLegs = draft.legs
            .filter {
                it.category == AssetCategory.OPTION &&
                    (it.side == OrderSide.BUY_TO_OPEN || it.side == OrderSide.BUY)
            }
            .mapNotNull { normalizeDraftCallLeg(it, draft.underlyingSymbol, today, defaultDte = 30) }

        val btcOrderLeg = draft.legs.firstOrNull { leg ->
            leg.category == AssetCategory.OPTION &&
                leg.side == OrderSide.BUY_TO_CLOSE &&
                (leg.isCall ?: occSymbolFormatter.parse(leg.symbol)?.isCall ?: true)
        }

        // Exclude self-hedged same-expiration spreads (Bear Call Vertical / Iron Condor)
        for (sto in stoCallLegs) {
            while (sto.remainingQuantity > 0) {
                val matchingBto = btoCallLegs.firstOrNull { bto ->
                    bto.remainingQuantity > 0 &&
                        bto.underlying == sto.underlying &&
                        sharesSameExpiration(sto, bto)
                } ?: break
                val matchedQty = minOf(sto.remainingQuantity, matchingBto.remainingQuantity)
                sto.remainingQuantity -= matchedQty
                matchingBto.remainingQuantity -= matchedQty
            }
        }

        val uncoveredDraftShorts = stoCallLegs.filter { it.remainingQuantity > 0 }
        if (uncoveredDraftShorts.isEmpty()) return

        val primaryShort = uncoveredDraftShorts.first()
        val cleanUnderlying = primaryShort.underlying
        val spotByUnderlying = analyticsEngine.extractSpotByUnderlying(
            positions = snapshot.positions,
            groups = snapshot.groups
        )
        val dividendYieldByUnderlying = analyticsEngine.extractDividendYieldByUnderlying(
            positions = snapshot.positions
        )
        val rollCredits = snapshot.closedRollCreditsByLongSymbol.takeIf { it.isNotEmpty() }
        val snapshotReport = snapshot.pmccReport ?: analyticsEngine.validatePortfolioPmcc(
            positions = snapshot.positions,
            groups = snapshot.groups,
            rollCreditsByLongSymbol = rollCredits,
            explicitSpots = spotByUnderlying,
            explicitDivYields = dividendYieldByUnderlying
        )
        val matchingPairs = snapshotReport.pairs.filter { it.underlying == cleanUnderlying }
        val matchingUnhedgedLeaps = snapshotReport.unhedgedLeaps.filter { it.underlying == cleanUnderlying }
        val scopedShorts = uncoveredDraftShorts.filter { it.underlying == cleanUnderlying }
        if (matchingPairs.isEmpty() && matchingUnhedgedLeaps.isEmpty()) {
            var uncoveredDraftShortCallQty = 0
            for (sto in scopedShorts) {
                var remaining = sto.remainingQuantity
                while (remaining > 0) {
                    val matchingLongBto = btoCallLegs.firstOrNull { bto ->
                        bto.remainingQuantity > 0 &&
                            bto.underlying == cleanUnderlying &&
                            (sharesSameExpiration(sto, bto) ||
                                (sto.expirationIsoDate != null &&
                                    bto.expirationIsoDate != null &&
                                    bto.expirationIsoDate >= sto.expirationIsoDate) ||
                                bto.dte >= sto.dte)
                    } ?: break
                    val coveredQty = minOf(remaining, matchingLongBto.remainingQuantity)
                    remaining -= coveredQty
                    matchingLongBto.remainingQuantity -= coveredQty
                }
                uncoveredDraftShortCallQty += remaining
            }
            if (uncoveredDraftShortCallQty > 0) {
                val equitySharesHeld = snapshot.positions
                    .filter {
                        SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying &&
                            it.category == AssetCategory.EQUITY &&
                            it.quantity.toDouble() > 0.0
                    }
                    .sumOf { it.quantity.toDouble() }
                val existingShortCallContracts = snapshot.positions
                    .filter { pos ->
                        SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol) == cleanUnderlying &&
                            pos.category == AssetCategory.OPTION &&
                            pos.quantity.toDouble() < 0.0 &&
                            (pos.isCall ?: occSymbolFormatter.parse(pos.symbol)?.isCall ?: false)
                    }
                    .sumOf { kotlin.math.abs(it.quantity.toDouble()).toInt() }
                val closingShortCallQty = draft.legs
                    .filter { leg ->
                        leg.category == AssetCategory.OPTION &&
                            leg.side == OrderSide.BUY_TO_CLOSE &&
                            SchwabSymbolNormalizer.toDisplaySymbol(
                                leg.underlyingSymbol ?: draft.underlyingSymbol
                            ) == cleanUnderlying &&
                            (leg.isCall ?: occSymbolFormatter.parse(leg.symbol)?.isCall ?: true)
                    }
                    .sumOf { it.quantity }
                val netExistingShortCalls = (existingShortCallContracts - closingShortCallQty).coerceAtLeast(0)
                val availableEquityLots =
                    (kotlin.math.floor(kotlin.math.max(0.0, equitySharesHeld) / 100.0).toInt() - netExistingShortCalls)
                        .coerceAtLeast(0)
                if (uncoveredDraftShortCallQty > availableEquityLots) {
                    warnings += RiskWarning(
                        code = RiskRuleCode.NAKED_SHORT_CALL,
                        severity = RiskSeverity.CRITICAL,
                        plainEnglishImpact = "Selling $uncoveredDraftShortCallQty $cleanUnderlying call(s) to open without covering LEAPS or sufficient 100-share equity lots exposes this account to uncapped upside assignment loss.",
                        metricDetail = "$cleanUnderlying Uncovered STO Calls: $uncoveredDraftShortCallQty vs Available Equity Lots: $availableEquityLots (${fmt0(equitySharesHeld)} sh, $netExistingShortCalls open short calls)"
                    )
                }
            }
            return
        }
        val candidateShorts = scopedShorts.map { sto ->
            val unitPx = sto.leg.estimatedUnitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                ?: draft.estimatedMid?.takeIf { it.isFinite() && it > 0.0 }
                ?: draft.limitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                ?: 0.0
            PmccOptionLeg(
                symbol = sto.leg.symbol,
                underlying = cleanUnderlying,
                strike = sto.strike,
                dte = sto.dte,
                quantity = -sto.remainingQuantity.toDouble(),
                avgCost = unitPx,
                mark = unitPx,
                delta = sto.leg.delta ?: 0.30,
                isCall = true,
                expirationIsoDate = sto.expirationIsoDate
            )
        }
        val candidateShort = candidateShorts.first()

        val draftLongCalls = if (btcOrderLeg == null) {
            btoCallLegs
                .filter { bto ->
                    bto.remainingQuantity > 0 &&
                        bto.underlying == cleanUnderlying &&
                        scopedShorts.any { sto -> bto.dte > sto.dte }
                }
                .map { bto ->
                    val longUnitPx = bto.leg.estimatedUnitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                        ?: draft.limitPrice?.toDouble()?.takeIf { it.isFinite() && it > 0.0 }
                        ?: draft.estimatedMid?.takeIf { it.isFinite() && it > 0.0 }
                        ?: 0.0
                    PmccOptionLeg(
                        symbol = bto.leg.symbol,
                        underlying = cleanUnderlying,
                        strike = bto.strike,
                        dte = bto.dte,
                        quantity = bto.remainingQuantity.toDouble(),
                        avgCost = longUnitPx,
                        mark = longUnitPx,
                        delta = bto.leg.delta ?: 0.80,
                        isCall = true,
                        expirationIsoDate = bto.expirationIsoDate
                    )
                }
        } else {
            emptyList()
        }

        val validationReport = if (btcOrderLeg != null && matchingPairs.isNotEmpty()) {
            val targetPair = matchingPairs.firstOrNull {
                it.shortLeg.symbol.equals(btcOrderLeg.symbol, ignoreCase = true)
            } ?: matchingPairs.first()
            val netRollCredit = when (draft.orderType) {
                OrderType.NET_CREDIT -> draft.limitPrice?.toDouble() ?: draft.estimatedMid ?: 0.0
                OrderType.NET_DEBIT -> -(draft.limitPrice?.toDouble() ?: draft.estimatedMid ?: 0.0)
                else -> candidateShort.avgCost - (btcOrderLeg.estimatedUnitPrice?.toDouble() ?: 0.0)
            }
            analyticsEngine.validateCandidateRoll(
                existingPair = targetPair,
                newShortLeg = candidateShort,
                netRollCredit = netRollCredit,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            )
        } else if (draftLongCalls.isNotEmpty()) {
            val existingLegs = matchingPairs.flatMap { listOf(it.longLeg, it.shortLeg) }
            val baselineLegs = if (existingLegs.isNotEmpty()) {
                existingLegs + matchingUnhedgedLeaps
            } else {
                matchingUnhedgedLeaps
            }
            analyticsEngine.validatePmccBook(
                optionLegs = baselineLegs + draftLongCalls + candidateShorts,
                rollCreditsByLongSymbol = rollCredits,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            )
        } else if (matchingUnhedgedLeaps.isNotEmpty()) {
            val targetLeaps = matchingUnhedgedLeaps.first()
            analyticsEngine.validatePmccBook(
                optionLegs = listOf(targetLeaps) + candidateShorts,
                rollCreditsByLongSymbol = rollCredits,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            )
        } else {
            val existingLegs = matchingPairs.flatMap { listOf(it.longLeg, it.shortLeg) }
            analyticsEngine.validatePmccBook(
                optionLegs = existingLegs + candidateShorts,
                rollCreditsByLongSymbol = rollCredits,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            )
        }

        val blockingFindings = validationReport.findings.filter {
            it.supersededBy == null && it.severity != PmccSeverity.INFO
        }
        if (blockingFindings.isEmpty()) return

        val worstSeverity = if (blockingFindings.any { it.severity == PmccSeverity.CRITICAL }) {
            RiskSeverity.CRITICAL
        } else {
            RiskSeverity.WARNING
        }
        val pair = validationReport.pairs.firstOrNull()
        val basisDetail = pair?.let { p ->
            val unwindPart = p.unwindBufferAtShortStrike?.let { ub ->
                "Unwind ${if (ub >= 0) "+" else "-"}$${fmt2(abs(ub))} | "
            }.orEmpty()
            "${unwindPart}Parity ${if (p.widthBufferBasis >= 0) "+" else "-"}$${fmt2(abs(p.widthBufferBasis))} (Basis $${fmt2(p.netDebitBasis)} vs W $${fmt2(p.strikeWidth)})"
        } ?: "${blockingFindings.size} PMCC finding(s)"

        warnings += RiskWarning(
            code = RiskRuleCode.PMCC_ROLL_STRUCTURE_RISK,
            severity = worstSeverity,
            plainEnglishImpact = blockingFindings.joinToString(" | ") { "${it.code}: ${it.message}" },
            metricDetail = basisDetail
        )
    }

    private fun checkCapitalConcentrationAndCashRules(
        draft: OrderDraft,
        snapshot: PortfolioSnapshot?,
        cashOutlay: Double,
        addedExposure: Double,
        warnings: MutableList<RiskWarning>
    ) {
        if (snapshot == null) return
        val summary = snapshot.accountSummary
        val netLiq = summary.netLiquidationValue.toDouble()
        val settledCash = summary.settledCash.toDouble()

        // Rule 4: MARGIN_BORROW_WARNING
        if (cashOutlay > 0.0 && cashOutlay > settledCash + 0.01) {
            val shortfall = cashOutlay - settledCash
            warnings += RiskWarning(
                code = RiskRuleCode.MARGIN_BORROW_WARNING,
                severity = RiskSeverity.WARNING,
                plainEnglishImpact = "Estimated cash outlay ($${fmt2(cashOutlay)}) exceeds settled cash ($${fmt2(settledCash)}). " +
                    "This trade borrows $${fmt2(shortfall)} on Reg-T margin (~11%–12% annual interest).",
                metricDetail = "Outlay $${fmt0(cashOutlay)} vs Settled Cash $${fmt0(settledCash)}"
            )
        }

        if (netLiq <= 0.0) return

        // Rule 5: CONCENTRATION_BREACH (ticker > 25% OR sector > 40%)
        if (addedExposure > 0.0) {
            val concentrationEligibleGroups = snapshot.groups.filter {
                analyticsEngine.isConcentrationEligible(it)
            }
            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(draft.underlyingSymbol)
            val existingTickerVal = concentrationEligibleGroups
                .filter { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
                .sumOf { it.totalMarketValue.toDouble().coerceAtLeast(0.0) }
            val postTickerVal = existingTickerVal + addedExposure
            val postTickerPct = (postTickerVal / netLiq) * 100.0

            val sector = TickerSectorMap.sectorFor(cleanUnderlying)
            val existingSectorVal = concentrationEligibleGroups
                .filter { TickerSectorMap.sectorFor(SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol)) == sector }
                .sumOf { it.totalMarketValue.toDouble().coerceAtLeast(0.0) }
            val postSectorVal = existingSectorVal + addedExposure
            val postSectorPct = (postSectorVal / netLiq) * 100.0

            if (postTickerPct > PortfolioHealthThresholds.TICKER_CONCENTRATION_WARNING_PCT ||
                postSectorPct > PortfolioHealthThresholds.SECTOR_CONCENTRATION_WARNING_PCT
            ) {
                val reasons = buildList {
                    if (postTickerPct > PortfolioHealthThresholds.TICKER_CONCENTRATION_WARNING_PCT) {
                        add("$cleanUnderlying = ${fmt1(postTickerPct)}% (> ${fmt0(PortfolioHealthThresholds.TICKER_CONCENTRATION_WARNING_PCT)}%)")
                    }
                    if (postSectorPct > PortfolioHealthThresholds.SECTOR_CONCENTRATION_WARNING_PCT) {
                        add("$sector sector = ${fmt1(postSectorPct)}% (> ${fmt0(PortfolioHealthThresholds.SECTOR_CONCENTRATION_WARNING_PCT)}%)")
                    }
                }
                warnings += RiskWarning(
                    code = RiskRuleCode.CONCENTRATION_BREACH,
                    severity = if (postTickerPct > PortfolioHealthThresholds.TICKER_CONCENTRATION_CRITICAL_PCT ||
                        postSectorPct > PortfolioHealthThresholds.SECTOR_CONCENTRATION_CRITICAL_PCT
                    ) {
                        RiskSeverity.CRITICAL
                    } else {
                        RiskSeverity.WARNING
                    },
                    plainEnglishImpact = "Post-trade portfolio exposure breaches concentration caps: ${reasons.joinToString("; ")}.",
                    metricDetail = reasons.joinToString(" | ")
                )
            }
        }

        // Rule 6: LOW_CASH_RESERVE (< 12% of Net Liq remaining after trade)
        if (cashOutlay > 0.0) {
            val postCash = settledCash - cashOutlay
            val postCashPct = (postCash / netLiq) * 100.0
            if (postCashPct < PortfolioHealthThresholds.CASH_BUFFER_WARNING_PCT) {
                warnings += RiskWarning(
                    code = RiskRuleCode.LOW_CASH_RESERVE,
                    severity = if (postCashPct < PortfolioHealthThresholds.CASH_BUFFER_CRITICAL_PCT) {
                        RiskSeverity.CRITICAL
                    } else {
                        RiskSeverity.WARNING
                    },
                    plainEnglishImpact = "Remaining settled cash ($${fmt0(postCash)}) drops to ${fmt1(postCashPct)}% of Net Liq, below the ${fmt0(PortfolioHealthThresholds.CASH_BUFFER_WARNING_PCT)}% cash cushion floor.",
                    metricDetail = "Post-Trade Cash ${fmt1(postCashPct)}% (< ${fmt1(PortfolioHealthThresholds.CASH_BUFFER_WARNING_PCT)}%)"
                )
            }
        }
    }

    private fun checkBidirectionalWashSale(
        draft: OrderDraft,
        snapshot: PortfolioSnapshot?,
        washSaleHistory: List<WashSaleLot>,
        today: LocalDate,
        warnings: MutableList<RiskWarning>
    ) {
        if (washSaleHistory.isEmpty()) return
        val windowStart = today.minusDays(WASH_WINDOW_DAYS)
        val underlying = SchwabSymbolNormalizer.toDisplaySymbol(draft.underlyingSymbol)

        val recentSameUnderlying = washSaleHistory.filter { lot ->
            val lotDate = Instant.ofEpochMilli(lot.tradeTimestampEpochMs).atZone(zoneId).toLocalDate()
            SchwabSymbolNormalizer.toDisplaySymbol(lot.underlyingSymbol) == underlying &&
                !lotDate.isBefore(windowStart) &&
                !lotDate.isAfter(today)
        }
        if (recentSameUnderlying.isEmpty()) return

        // Direction A: Closing an existing position at an estimated loss with a prior 30d buy/call acquisition
        val closingAtLossLeg = draft.legs.firstOrNull { leg ->
            if (leg.side != OrderSide.SELL && leg.side != OrderSide.SELL_TO_CLOSE) return@firstOrNull false
            val targetSym = if (leg.category == AssetCategory.OPTION) {
                leg.symbol.trim()
            } else {
                SchwabSymbolNormalizer.toDisplaySymbol(leg.symbol)
            }
            val pos = snapshot?.positions?.firstOrNull { p ->
                val heldSym = if (p.category == AssetCategory.OPTION) {
                    p.symbol.trim()
                } else {
                    SchwabSymbolNormalizer.toDisplaySymbol(p.symbol)
                }
                heldSym.equals(targetSym, ignoreCase = true)
            } ?: return@firstOrNull false
            if (pos.quantity.toDouble() <= 0.0) return@firstOrNull false
            val unitPx = leg.estimatedUnitPrice?.toDouble()
                ?: draft.limitPrice?.toDouble()
                ?: draft.estimatedMid
                ?: return@firstOrNull false
            unitPx < pos.averageCost.toDouble()
        }

        if (closingAtLossLeg != null) {
            val priorReplacement = recentSameUnderlying.firstOrNull { lot ->
                val inst = lot.instruction.uppercase()
                val isBuy = inst == "BUY" || inst == "BUY_TO_OPEN"
                if (!isBuy) return@firstOrNull false
                val isOption = lot.assetType.equals("OPTION", ignoreCase = true)
                val isPut = isOption && occSymbolFormatter.parse(lot.symbol)?.isCall == false
                !isPut
            }
            if (priorReplacement != null) {
                val priorDate = Instant.ofEpochMilli(priorReplacement.tradeTimestampEpochMs)
                    .atZone(zoneId).toLocalDate()
                warnings += RiskWarning(
                    code = RiskRuleCode.WASH_SALE_WARNING,
                    severity = RiskSeverity.WARNING,
                    plainEnglishImpact = "Selling ${closingAtLossLeg.symbol} at an estimated loss triggers an IRC § 1091 wash sale against your $priorDate ${priorReplacement.symbol} acquisition within 30 days.",
                    metricDetail = "Loss Close + Prior Acquisition ($priorDate)"
                )
                return
            }
        }

        // Direction B: Opening an Equity or Call purchase within 30d after a realized loss sale
        val openingCallOrEquity = draft.legs.firstOrNull { leg ->
            when (leg.side) {
                OrderSide.BUY -> leg.category == AssetCategory.EQUITY
                OrderSide.BUY_TO_OPEN -> {
                    if (leg.category == AssetCategory.EQUITY) {
                        true
                    } else {
                        val isCall = leg.isCall ?: occSymbolFormatter.parse(leg.symbol)?.isCall
                        isCall == true // Stock-to-Option wash sale applies to Calls, never Puts
                    }
                }
                else -> false
            }
        }

        if (openingCallOrEquity != null) {
            val recentLossSale = recentSameUnderlying.firstOrNull { lot ->
                (lot.realizedPnl ?: 0.0) < 0.0
            }
            if (recentLossSale != null) {
                val lossDate = Instant.ofEpochMilli(recentLossSale.tradeTimestampEpochMs)
                    .atZone(zoneId).toLocalDate()
                warnings += RiskWarning(
                    code = RiskRuleCode.WASH_SALE_WARNING,
                    severity = RiskSeverity.WARNING,
                    plainEnglishImpact = "Opening ${openingCallOrEquity.symbol} within 30 days of your $lossDate realized loss on $underlying ($${fmt2(abs(recentLossSale.realizedPnl ?: 0.0))}) will disallow that tax loss.",
                    metricDetail = "Replacement ${openingCallOrEquity.symbol} within 30d of $lossDate loss"
                )
            }
        }
    }

    private fun checkEarningsAndExDivHazards(
        draft: OrderDraft,
        exDivAlerts: List<ExDivRadarAlert>,
        today: LocalDate,
        warnings: MutableList<RiskWarning>
    ) {
        val underlying = SchwabSymbolNormalizer.toDisplaySymbol(draft.underlyingSymbol)
        val hasShortOptionLeg = draft.legs.any { leg ->
            leg.category == AssetCategory.OPTION &&
                (leg.side == OrderSide.SELL_TO_OPEN || leg.side == OrderSide.SELL)
        }

        // Check known earnings window before short expiration
        val earningsDate = draft.knownEarningsDateIso?.let { raw ->
            runCatching { LocalDate.parse(raw.trim().take(10)) }.getOrNull()
        }
        val shortExps = draft.legs
            .filter { it.category == AssetCategory.OPTION && it.side == OrderSide.SELL_TO_OPEN }
            .mapNotNull { leg ->
                leg.expirationIsoDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?: occSymbolFormatter.parse(leg.symbol)?.expiration
            }

        if (earningsDate != null && !earningsDate.isBefore(today)) {
            val maxShortExp = shortExps.maxOrNull()
            val insideShortWindow = maxShortExp != null && !earningsDate.isAfter(maxShortExp)
            if (insideShortWindow || hasShortOptionLeg) {
                warnings += RiskWarning(
                    code = RiskRuleCode.EARNINGS_OR_EXDIV_HAZARD,
                    severity = RiskSeverity.CRITICAL,
                    plainEnglishImpact = "$underlying has scheduled earnings ($earningsDate) before short option expiration (${maxShortExp ?: "active cycle"}), creating severe overnight gap risk.",
                    metricDetail = "Earnings $earningsDate <= Exp ${maxShortExp ?: "N/A"}"
                )
                return
            }
        }

        // Check Ex-Dividend CRITICAL/WARNING hazard unless the order is strictly BTC closing the exposed call
        val isStrictBuyToClose = draft.legs.all { it.side == OrderSide.BUY_TO_CLOSE }
        if (!isStrictBuyToClose) {
            val matchingExDiv = exDivAlerts.firstOrNull { alert ->
                SchwabSymbolNormalizer.toDisplaySymbol(alert.underlyingSymbol) == underlying &&
                    (alert.riskLevel == ExDivRiskLevel.CRITICAL || alert.riskLevel == ExDivRiskLevel.WARNING)
            }
            if (matchingExDiv != null) {
                warnings += RiskWarning(
                    code = RiskRuleCode.EARNINGS_OR_EXDIV_HAZARD,
                    severity = if (matchingExDiv.riskLevel == ExDivRiskLevel.CRITICAL) RiskSeverity.CRITICAL else RiskSeverity.WARNING,
                    plainEnglishImpact = "Short call ${matchingExDiv.optionSymbol} faces ${matchingExDiv.riskLevel.name} ex-dividend early assignment (${matchingExDiv.rationale}).",
                    metricDetail = "Ex-Div ${matchingExDiv.exDivDate} (${matchingExDiv.daysUntilExDiv}d)"
                )
                return
            }
        }

        if (hasShortOptionLeg && !LiquidUniverse.isEtf(underlying)) {
            warnings += RiskWarning(
                code = RiskRuleCode.EARNINGS_OR_EXDIV_HAZARD,
                severity = RiskSeverity.INFO,
                plainEnglishImpact = "Single-stock short option on $underlying: confirm upcoming earnings & ex-dividend calendar dates before submitting.",
                metricDetail = "Single Stock Short Leg — Verify Corporate Calendar"
            )
        }
    }

    private fun estimateCashOutlayDollars(draft: OrderDraft): Double {
        if (draft.legs.isEmpty()) return 0.0
        val baseQty = draft.legs.minOf { it.quantity }.coerceAtLeast(1)

        if (draft.legs.size > 1) {
            if (draft.orderType == OrderType.NET_CREDIT) return 0.0
            val px = draft.limitPrice?.toDouble()?.takeIf { it > 0.0 }
                ?: draft.estimatedMid?.takeIf { it > 0.0 }
                ?: 0.0
            return (px * baseQty * OPTION_MULTIPLIER).coerceAtLeast(0.0)
        }

        val leg = draft.legs.single()
        val mult = if (leg.category == AssetCategory.OPTION) OPTION_MULTIPLIER else 1.0
        val unitPx = draft.limitPrice?.toDouble()?.takeIf { it > 0.0 }
            ?: draft.stopPrice?.toDouble()?.takeIf { it > 0.0 }
            ?: leg.estimatedUnitPrice?.toDouble()?.takeIf { it > 0.0 }
            ?: draft.estimatedMid?.takeIf { it > 0.0 }
            ?: 0.0

        return when (leg.side) {
            OrderSide.BUY, OrderSide.BUY_TO_COVER, OrderSide.BUY_TO_OPEN, OrderSide.BUY_TO_CLOSE ->
                (unitPx * leg.quantity * mult).coerceAtLeast(0.0)
            OrderSide.SELL, OrderSide.SELL_TO_OPEN, OrderSide.SELL_TO_CLOSE -> 0.0
        }
    }

    private fun estimateAddedRiskExposureDollars(draft: OrderDraft, cashOutlay: Double): Double {
        val isOpeningOrder = draft.legs.any {
            it.side == OrderSide.BUY || it.side == OrderSide.BUY_TO_OPEN || it.side == OrderSide.SELL_TO_OPEN
        }
        if (!isOpeningOrder) return 0.0
        draft.estimatedBpr?.takeIf { it > 0.0 }?.let { return it }

        if (draft.legs.size == 1) {
            val leg = draft.legs.single()
            if (leg.category == AssetCategory.OPTION && leg.side == OrderSide.SELL_TO_OPEN) {
                val strike = leg.strike ?: occSymbolFormatter.parse(leg.symbol)?.strike?.toDouble() ?: 0.0
                if (strike > 0.0) return strike * leg.quantity * OPTION_MULTIPLIER
            }
        }
        return cashOutlay
    }

    private fun WashSaleTradeEntity.toLot() = WashSaleLot(
        id = id,
        underlyingSymbol = underlyingSymbol,
        symbol = symbol,
        assetType = assetType,
        instruction = instruction,
        quantity = quantity,
        price = price,
        realizedPnl = realizedPnl,
        tradeTimestampEpochMs = tradeTimestampEpochMs,
        source = source
    )

    private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
    private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    companion object {
        private const val WASH_WINDOW_DAYS = 30L
        private const val OPTION_MULTIPLIER = 100.0
        private val NY_ZONE: ZoneId = ZoneId.of("America/New_York")
    }
}
