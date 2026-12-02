package com.schwabquant.app.domain.usecase

import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OrderDraft
import com.schwabquant.app.domain.model.OrderDuration
import com.schwabquant.app.domain.model.OrderLeg
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.OrderTicket
import com.schwabquant.app.domain.model.OrderType
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccExitAssumption
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccValidatorConfig
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallEvaluationResult
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.ShortCallOperatingMode
import com.schwabquant.app.domain.model.TradingSession
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.LocalDate
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Pure-JVM engine that evaluates, filters, validates (via [ValidatePmccStructureUseCase]),
 * and scores candidate PMCC short calls against a specific LEAPS leg and optional active short leg.
 *
 * Also exposes deterministic order-draft / order-ticket staging helpers without ever submitting orders.
 */
@Singleton
class EvaluateOptimalShortCallsUseCase @Inject constructor(
    private val validatePmccStructureUseCase: ValidatePmccStructureUseCase
) {

    constructor() : this(ValidatePmccStructureUseCase())

    fun evaluate(
        leapsLeg: PmccOptionLeg,
        chainCalls: List<ParsedOptionContract>,
        currentShortLeg: PmccOptionLeg? = null,
        closedRollCreditsPerShare: Double? = null,
        config: ShortCallFilterConfig = ShortCallFilterConfig(),
        exDivDate: LocalDate? = null,
        upcomingDividendAmount: Double? = null,
        validatorConfig: PmccValidatorConfig = PmccValidatorConfig(),
        underlyingSpot: Double? = null,
        dividendYield: Double = 0.0
    ): ShortCallEvaluationResult {
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
        val effectiveValidatorConfig = validatorConfig.copy(exitAssumption = config.exitAssumption)
        val spotByUnderlying = underlyingSpot
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { mapOf(cleanUnderlying to it) }
            .orEmpty()
        val sanitizedDivYield = dividendYield.takeIf { it.isFinite() && it >= 0.0 } ?: 0.0
        val dividendYieldByUnderlying = mapOf(cleanUnderlying to sanitizedDivYield)

        val leapsDeltaAbs = abs(leapsLeg.delta)
        val operatingMode = if (leapsDeltaAbs < RECOVERY_LEAPS_DELTA_THRESHOLD) {
            ShortCallOperatingMode.RECOVERY_MODE
        } else {
            ShortCallOperatingMode.STANDARD_INCOME
        }

        val (effMinDelta, effMaxDelta) = resolveDeltaBounds(operatingMode, config.deltaPreset)
        val targetDelta = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
            RECOVERY_TARGET_DELTA
        } else {
            STANDARD_TARGET_DELTA
        }

        val recoveryGuidance = if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) {
            "LEAPS delta ${fmt2(leapsDeltaAbs)} < ${fmt2(RECOVERY_LEAPS_DELTA_THRESHOLD)} triggers Recovery Mode: " +
                "restricting short calls to conservative ${fmt2(effMinDelta)}-${fmt2(effMaxDelta)}Δ strikes >= " +
                "$${fmt2(leapsLeg.strike)} protects upside recovery while steadily chipping away at cost basis."
        } else {
            null
        }

        val hasLedgerCredits = closedRollCreditsPerShare?.isFinite() == true
        val closedCredits = closedRollCreditsPerShare?.takeIf { it.isFinite() } ?: 0.0
        val basisMode = if (hasLedgerCredits) {
            PmccBasisMode.LEDGER_ADJUSTED
        } else {
            PmccBasisMode.OPEN_LEG_COST
        }
        val effectiveLeapsDebit = leapsLeg.avgCost - closedCredits
        val openShortClosePnlPerShare = currentShortLeg?.let { it.avgCost - it.mark }
        val postCloseEffectiveDebit = if (openShortClosePnlPerShare != null) {
            effectiveLeapsDebit - openShortClosePnlPerShare
        } else {
            effectiveLeapsDebit
        }
        val basisForRollAndHeader = postCloseEffectiveDebit

        val rawCalls = chainCalls.filter { it.isCall }
        val presetDtes = rawCalls
            .map { it.dte }
            .filter { it in config.dtePreset.minDte..config.dtePreset.maxDte }
            .sorted()
        val representativeShortDte = if (presetDtes.isNotEmpty()) {
            presetDtes[presetDtes.size / 2]
        } else {
            (config.dtePreset.minDte + config.dtePreset.maxDte) / 2
        }

        val normalizedLeaps = leapsLeg.copy(
            underlying = cleanUnderlying,
            quantity = 1.0
        )

        val minSafeParityStrikeAtZeroCredit = leapsLeg.strike + max(0.0, basisForRollAndHeader)
        val minSafeUnwindStrikeAtZeroCredit = validatePmccStructureUseCase.solveMinSafeUnwindStrikeAtZeroCredit(
            leapsLeg = normalizedLeaps,
            effectiveLeapsDebit = basisForRollAndHeader,
            representativeShortDte = representativeShortDte,
            underlyingSpot = underlyingSpot,
            config = effectiveValidatorConfig,
            dividendYield = sanitizedDivYield
        )
        val unwindIvUsed = validatePmccStructureUseCase.resolveUnwindStressedIv(
            leapsLeg = normalizedLeaps,
            underlyingSpot = underlyingSpot,
            config = effectiveValidatorConfig,
            dividendYield = sanitizedDivYield
        )
        val activeMinSafeStrike = if (config.exitAssumption == PmccExitAssumption.STC_UNWIND) {
            minSafeUnwindStrikeAtZeroCredit
        } else {
            minSafeParityStrikeAtZeroCredit
        }

        val existingPair = currentShortLeg?.let { cur ->
            val normalizedCur = cur.copy(
                underlying = cleanUnderlying,
                quantity = -1.0
            )
            validatePmccStructureUseCase.validatePmccBook(
                optionLegs = listOf(normalizedLeaps, normalizedCur),
                rollCreditsByLongSymbol = if (hasLedgerCredits) {
                    mapOf(normalizedLeaps.symbol to closedCredits)
                } else {
                    null
                },
                config = effectiveValidatorConfig,
                spotByUnderlying = spotByUnderlying,
                dividendYieldByUnderlying = dividendYieldByUnderlying
            ).pairs.firstOrNull()
        }

        val normalizedCurrentShort = currentShortLeg?.symbol
            ?.replace(" ", "")
            ?.uppercase()
            ?.takeIf { it.isNotEmpty() }
        val chainHasOi = rawCalls.any { it.openInterest > 0 }
        var filteredOutCount = 0
        val scoredCandidates = ArrayList<OptimalShortCallCandidate>()

        for (call in rawCalls) {
            if (normalizedCurrentShort != null &&
                call.symbol.replace(" ", "").equals(normalizedCurrentShort, ignoreCase = true)
            ) {
                filteredOutCount++
                continue
            }
            if (call.strike < leapsLeg.strike - EPSILON) {
                filteredOutCount++
                continue
            }
            if ((leapsLeg.dte - call.dte) < config.minLeapsGapDays) {
                filteredOutCount++
                continue
            }
            if (call.dte < config.dtePreset.minDte || call.dte > config.dtePreset.maxDte) {
                filteredOutCount++
                continue
            }
            if (!call.bid.isFinite() || call.bid <= 0.0 || !call.mid.isFinite() || call.mid <= 0.0) {
                filteredOutCount++
                continue
            }

            val callDelta = abs(call.delta)
            if (!callDelta.isFinite() || callDelta < effMinDelta - EPSILON || callDelta > effMaxDelta + EPSILON) {
                filteredOutCount++
                continue
            }

            val spreadPct = computeSpreadPct(call)
            if (!spreadPct.isFinite() || spreadPct > config.maxSpreadPct) {
                filteredOutCount++
                continue
            }
            if (chainHasOi && call.openInterest < config.minOpenInterest) {
                filteredOutCount++
                continue
            }

            val shortLeg = PmccOptionLeg(
                symbol = call.symbol,
                underlying = cleanUnderlying,
                strike = call.strike,
                dte = call.dte,
                quantity = -1.0,
                avgCost = call.mid,
                mark = call.mid,
                delta = callDelta,
                isCall = true,
                expirationIsoDate = call.expirationDate.toString(),
                iv = call.iv.takeIf { it.isFinite() && it > 0.0 }
            )

            val netRollCredit = currentShortLeg?.let { call.mid - it.mark }
            val validationReport = if (existingPair == null) {
                validatePmccStructureUseCase.validatePmccBook(
                    optionLegs = listOf(normalizedLeaps, shortLeg),
                    rollCreditsByLongSymbol = if (hasLedgerCredits) {
                        mapOf(normalizedLeaps.symbol to closedCredits)
                    } else {
                        null
                    },
                    config = effectiveValidatorConfig,
                    spotByUnderlying = spotByUnderlying,
                    dividendYieldByUnderlying = dividendYieldByUnderlying
                )
            } else {
                validatePmccStructureUseCase.validateCandidateRoll(
                    existingPair = existingPair,
                    newShortLeg = shortLeg,
                    netRollCredit = netRollCredit ?: 0.0,
                    config = effectiveValidatorConfig,
                    spotByUnderlying = spotByUnderlying,
                    dividendYieldByUnderlying = dividendYieldByUnderlying
                )
            }

            val pair = validationReport.pairs.firstOrNull()
            if (pair == null) {
                filteredOutCount++
                continue
            }

            val primaryBuffer = if (config.exitAssumption == PmccExitAssumption.STC_UNWIND) {
                pair.unwindBufferAtShortStrike ?: pair.widthBufferBasis
            } else {
                pair.widthBufferBasis
            }

            if (config.strictBasisSafeOnly &&
                (primaryBuffer < -EPSILON || call.strike <= leapsLeg.strike + EPSILON)
            ) {
                filteredOutCount++
                continue
            }

            val annualizedRocPct = (call.mid / max(basisForRollAndHeader, 0.01)) *
                (365.0 / max(call.dte, 1)) * 100.0
            val extrinsicRatio = (call.extrinsicValue / max(call.mid, 0.01)).coerceIn(0.0, 1.0)

            val exDivAssignmentRisk = exDivDate != null &&
                upcomingDividendAmount != null &&
                upcomingDividendAmount > 0.0 &&
                !exDivDate.isAfter(call.expirationDate) &&
                call.extrinsicValue <= upcomingDividendAmount

            val compositeScore = computeCompositeScore(
                call = call,
                callDelta = callDelta,
                leapsStrike = leapsLeg.strike,
                netDebitBasisAfterCredit = pair.netDebitBasis,
                widthBufferBasis = pair.widthBufferBasis,
                unwindBufferAtShortStrike = pair.unwindBufferAtShortStrike,
                unwindBufferAtOvershoot = pair.unwindBufferAtOvershoot,
                netPairDelta = pair.netDelta,
                annualizedRocPct = annualizedRocPct,
                extrinsicRatio = extrinsicRatio,
                spreadPct = spreadPct,
                chainHasOi = chainHasOi,
                effMinDelta = effMinDelta,
                effMaxDelta = effMaxDelta,
                targetDelta = targetDelta,
                maxSpreadPct = config.maxSpreadPct,
                exDivAssignmentRisk = exDivAssignmentRisk,
                validatorConfig = effectiveValidatorConfig
            )

            val isNetCreditRoll = netRollCredit?.let { it >= -EPSILON } ?: true
            val cyclesToRecoverBasis = if (call.mid > 0.0 && basisForRollAndHeader > 0.0) {
                ceil(basisForRollAndHeader / call.mid).toInt()
            } else {
                null
            }

            val rationaleTags = buildRationaleTags(
                operatingMode = operatingMode,
                passesAllPmccGates = pair.passed,
                primaryBuffer = primaryBuffer,
                exitAssumption = config.exitAssumption,
                spreadPct = spreadPct,
                dte = call.dte,
                exDivAssignmentRisk = exDivAssignmentRisk,
                hasCurrentShort = currentShortLeg != null,
                isNetCreditRoll = isNetCreditRoll
            )

            scoredCandidates += OptimalShortCallCandidate(
                occSymbol = call.symbol,
                underlying = cleanUnderlying,
                strike = call.strike,
                expirationDate = call.expirationDate,
                dte = call.dte,
                bid = call.bid,
                ask = call.ask,
                mid = call.mid,
                spreadPct = spreadPct,
                openInterest = call.openInterest,
                volume = call.volume,
                delta = callDelta,
                thetaPerDay = call.thetaPerDay,
                iv = call.iv,
                extrinsicValue = call.extrinsicValue,
                netDebitBasisAfterCredit = pair.netDebitBasis,
                strikeWidth = pair.strikeWidth,
                widthBufferBasis = pair.widthBufferBasis,
                widthBufferMark = pair.widthBufferMark,
                upsideMaxProfitPerShare = pair.widthBufferBasis,
                netPairDelta = pair.netDelta,
                annualizedRocPct = annualizedRocPct,
                cyclesToRecoverBasis = cyclesToRecoverBasis,
                isNetCreditRoll = isNetCreditRoll,
                netRollCredit = netRollCredit,
                operatingMode = operatingMode,
                basisMode = pair.basisMode,
                compositeScore = compositeScore,
                passesAllPmccGates = pair.passed,
                pmccFindings = pair.findings,
                exDivAssignmentRisk = exDivAssignmentRisk,
                rationaleTags = rationaleTags,
                projectedLeapsExitValueAtShortStrike = pair.projectedLeapsExitValueAtShortStrike,
                projectedLeapsExtrinsicAtShortStrike = pair.projectedLeapsExtrinsicAtShortStrike,
                unwindBufferAtShortStrike = pair.unwindBufferAtShortStrike,
                unwindBufferAtOvershoot = pair.unwindBufferAtOvershoot,
                parityWidthBufferBasis = pair.widthBufferBasis
            )
        }

        val topCandidates = scoredCandidates
            .sortedWith(
                compareByDescending<OptimalShortCallCandidate> { it.compositeScore }
                    .thenByDescending { cand ->
                        if (config.exitAssumption == PmccExitAssumption.STC_UNWIND) {
                            cand.unwindBufferAtShortStrike ?: cand.widthBufferBasis
                        } else {
                            cand.widthBufferBasis
                        }
                    }
                    .thenBy { it.spreadPct }
                    .thenBy { it.strike }
            )
            .take(MAX_RESULTS)

        return ShortCallEvaluationResult(
            leapsLeg = normalizedLeaps.copy(quantity = leapsLeg.quantity),
            currentShortLeg = currentShortLeg,
            closedRollCreditsPerShare = closedCredits,
            basisMode = basisMode,
            effectiveLeapsDebit = effectiveLeapsDebit,
            operatingMode = operatingMode,
            minSafeStrikeAtZeroCredit = activeMinSafeStrike,
            candidates = topCandidates,
            filteredOutCount = filteredOutCount,
            recoveryGuidance = recoveryGuidance,
            exitAssumption = config.exitAssumption,
            minSafeUnwindStrikeAtZeroCredit = minSafeUnwindStrikeAtZeroCredit,
            minSafeParityStrikeAtZeroCredit = minSafeParityStrikeAtZeroCredit,
            unwindIvUsed = unwindIvUsed,
            openShortClosePnlPerShare = openShortClosePnlPerShare,
            postCloseEffectiveDebit = postCloseEffectiveDebit
        )
    }

    fun resolveSafeAccountHash(
        executionMode: ExecutionMode,
        accountHash: String?
    ): String {
        return when (executionMode) {
            ExecutionMode.SHADOW -> SHADOW_ACCOUNT_HASH
            ExecutionMode.LIVE -> accountHash?.trim().orEmpty()
        }
    }

    fun buildOrderDraft(
        candidate: OptimalShortCallCandidate,
        leapsLeg: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg? = null,
        executionMode: ExecutionMode = ExecutionMode.SHADOW,
        accountHash: String? = null,
        availableUncoveredLots: Int = 1
    ): OrderDraft {
        if (executionMode == ExecutionMode.LIVE) {
            val trimmedHash = accountHash?.trim().orEmpty()
            require(
                !trimmedHash.equals(SHADOW_ACCOUNT_HASH, ignoreCase = true) &&
                    !trimmedHash.equals("SHADOW", ignoreCase = true)
            ) {
                "Cannot build a LIVE order draft using a Shadow Paper accountHash."
            }
        }
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(
            candidate.underlying.ifBlank { leapsLeg.underlying }
        )
        val qty = 1.coerceAtMost(availableUncoveredLots.coerceAtLeast(1))

        if (currentShortLeg == null) {
            val limitPrice = BigDecimal.valueOf(candidate.mid)
                .max(MIN_OPTION_PRICE)
                .setScale(2, RoundingMode.HALF_UP)
            val sellLeg = OrderLeg(
                symbol = candidate.occSymbol,
                category = AssetCategory.OPTION,
                side = OrderSide.SELL_TO_OPEN,
                quantity = qty,
                underlyingSymbol = cleanUnderlying,
                estimatedUnitPrice = limitPrice,
                strike = candidate.strike,
                expirationIsoDate = candidate.expirationDate.toString(),
                dte = candidate.dte,
                isCall = true,
                delta = candidate.delta
            )
            return OrderDraft(
                strategyCategory = OrderStrategyCategory.SINGLE_OPTION,
                underlyingSymbol = cleanUnderlying,
                orderType = OrderType.LIMIT,
                session = TradingSession.NORMAL,
                duration = OrderDuration.DAY,
                limitPrice = limitPrice,
                legs = listOf(sellLeg),
                estimatedBid = candidate.bid,
                estimatedMid = candidate.mid,
                estimatedAsk = candidate.ask,
                sourceLabel = "PMCC Short Call (${executionMode.name})"
            )
        }

        val netRollCredit = candidate.netRollCredit ?: (candidate.mid - currentShortLeg.mark)
        val orderType = if (netRollCredit >= 0.0) OrderType.NET_CREDIT else OrderType.NET_DEBIT
        val limitPrice = BigDecimal.valueOf(abs(netRollCredit))
            .setScale(2, RoundingMode.HALF_UP)
            .max(MIN_OPTION_PRICE)
        val currentExpIso = currentShortLeg.expirationIsoDate?.trim()?.take(10)?.takeIf { it.isNotEmpty() }
        val sameExpiration = if (currentExpIso != null) {
            candidate.expirationDate.toString() == currentExpIso
        } else {
            candidate.dte == currentShortLeg.dte
        }
        val sameStrike = abs(candidate.strike - currentShortLeg.strike) < 0.01
        val strategyCategory = when {
            sameExpiration && !sameStrike -> OrderStrategyCategory.VERTICAL
            sameStrike && !sameExpiration -> OrderStrategyCategory.CALENDAR
            else -> OrderStrategyCategory.DIAGONAL
        }

        val closeLeg = OrderLeg(
            symbol = currentShortLeg.symbol,
            category = AssetCategory.OPTION,
            side = OrderSide.BUY_TO_CLOSE,
            quantity = qty,
            underlyingSymbol = cleanUnderlying,
            estimatedUnitPrice = BigDecimal.valueOf(max(currentShortLeg.mark, 0.01))
                .setScale(2, RoundingMode.HALF_UP),
            strike = currentShortLeg.strike,
            expirationIsoDate = currentShortLeg.expirationIsoDate,
            dte = currentShortLeg.dte,
            isCall = currentShortLeg.isCall,
            delta = abs(currentShortLeg.delta)
        )
        val openLeg = OrderLeg(
            symbol = candidate.occSymbol,
            category = AssetCategory.OPTION,
            side = OrderSide.SELL_TO_OPEN,
            quantity = qty,
            underlyingSymbol = cleanUnderlying,
            estimatedUnitPrice = BigDecimal.valueOf(max(candidate.mid, 0.01))
                .setScale(2, RoundingMode.HALF_UP),
            strike = candidate.strike,
            expirationIsoDate = candidate.expirationDate.toString(),
            dte = candidate.dte,
            isCall = true,
            delta = candidate.delta
        )

        return OrderDraft(
            strategyCategory = strategyCategory,
            underlyingSymbol = cleanUnderlying,
            orderType = orderType,
            session = TradingSession.NORMAL,
            duration = OrderDuration.DAY,
            limitPrice = limitPrice,
            legs = listOf(closeLeg, openLeg),
            estimatedBid = null,
            estimatedMid = abs(netRollCredit).coerceAtLeast(0.01),
            estimatedAsk = null,
            sourceLabel = "PMCC Short Call Roll (${executionMode.name})"
        )
    }

    fun buildOrderTicket(
        candidate: OptimalShortCallCandidate,
        leapsLeg: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg? = null,
        executionMode: ExecutionMode = ExecutionMode.SHADOW,
        accountHash: String? = null,
        availableUncoveredLots: Int = 1
    ): OrderTicket {
        val draft = buildOrderDraft(
            candidate = candidate,
            leapsLeg = leapsLeg,
            currentShortLeg = currentShortLeg,
            executionMode = executionMode,
            accountHash = accountHash,
            availableUncoveredLots = availableUncoveredLots
        )
        return draft.toOrderTicket(
            accountHash = resolveSafeAccountHash(executionMode, accountHash),
            executionMode = executionMode
        )
    }

    private fun resolveDeltaBounds(
        operatingMode: ShortCallOperatingMode,
        preset: ShortCallDeltaPreset
    ): Pair<Double, Double> {
        if (preset == ShortCallDeltaPreset.AUTO) {
            return when (operatingMode) {
                ShortCallOperatingMode.RECOVERY_MODE -> 0.10 to 0.20
                ShortCallOperatingMode.STANDARD_INCOME -> 0.20 to 0.35
            }
        }
        return (preset.minDelta ?: 0.20) to (preset.maxDelta ?: 0.35)
    }

    private fun computeSpreadPct(call: ParsedOptionContract): Double {
        if (call.ask.isFinite() && call.bid.isFinite() && call.mid > 0.0 && call.ask >= call.bid) {
            return ((call.ask - call.bid) / call.mid) * 100.0
        }
        return if (call.spreadWidthPct.isFinite()) call.spreadWidthPct * 100.0 else 100.0
    }

    private fun computeCompositeScore(
        call: ParsedOptionContract,
        callDelta: Double,
        leapsStrike: Double,
        netDebitBasisAfterCredit: Double,
        widthBufferBasis: Double,
        unwindBufferAtShortStrike: Double?,
        unwindBufferAtOvershoot: Double?,
        netPairDelta: Double,
        annualizedRocPct: Double,
        extrinsicRatio: Double,
        spreadPct: Double,
        chainHasOi: Boolean,
        effMinDelta: Double,
        effMaxDelta: Double,
        targetDelta: Double,
        maxSpreadPct: Double,
        exDivAssignmentRisk: Boolean,
        validatorConfig: PmccValidatorConfig
    ): Int {
        // 1. Structural Safety (35 pts)
        val minSafeBuffer = max(
            validatorConfig.thinBufferFloor,
            validatorConfig.thinBufferPct * max(netDebitBasisAfterCredit, 0.0)
        )
        val isDiagonal = call.strike > leapsStrike + EPSILON
        val structuralScore = if (validatorConfig.exitAssumption == PmccExitAssumption.STC_UNWIND) {
            val unwindBuf = unwindBufferAtShortStrike ?: widthBufferBasis
            val overshootBuf = unwindBufferAtOvershoot ?: unwindBuf
            when {
                !isDiagonal || unwindBuf < -EPSILON -> 8.0
                unwindBuf >= minSafeBuffer && overshootBuf >= -EPSILON && widthBufferBasis >= -EPSILON -> 35.0
                unwindBuf >= minSafeBuffer && overshootBuf >= -EPSILON -> 31.0
                unwindBuf >= -EPSILON -> 24.0
                else -> 8.0
            }
        } else {
            when {
                isDiagonal && widthBufferBasis >= minSafeBuffer -> 35.0
                isDiagonal && widthBufferBasis >= -EPSILON -> 24.0
                !isDiagonal -> 5.0
                else -> (10.0 - min(5.0, abs(widthBufferBasis) * 0.25)).coerceIn(5.0, 10.0)
            }
        }

        // 2. Annualized ROC & Extrinsic Efficiency (25 pts)
        val rocScore = (min(annualizedRocPct, 60.0) / 60.0) * 25.0 * (0.4 + 0.6 * extrinsicRatio)

        // 3. Delta & DTE Sweet Spot (20 pts)
        val maxDeltaRadius = max(abs(effMaxDelta - targetDelta), abs(targetDelta - effMinDelta))
            .coerceAtLeast(0.10)
        val deltaScore = 12.0 * (1.0 - (abs(callDelta - targetDelta) / maxDeltaRadius).coerceIn(0.0, 1.0))
        val dteScore = when {
            call.dte in 28..38 -> 8.0
            call.dte < 28 -> 8.0 * (1.0 - ((28 - call.dte) / 28.0).coerceIn(0.0, 1.0))
            else -> 8.0 * (1.0 - ((call.dte - 38) / 30.0).coerceIn(0.0, 1.0))
        }
        val netDeltaPenalty = if (netPairDelta < validatorConfig.netDeltaMin) 6.0 else 0.0
        val deltaDteScore = max(0.0, deltaScore + dteScore - netDeltaPenalty)

        // 4. Liquidity & Execution Quality (15 pts)
        val spreadScore = when {
            spreadPct <= 2.0 -> 10.0
            maxSpreadPct <= 2.0 -> 0.0
            else -> 10.0 * (1.0 - ((spreadPct - 2.0) / (maxSpreadPct - 2.0)).coerceIn(0.0, 1.0))
        }
        val oiScore = if (!chainHasOi) {
            3.0
        } else {
            5.0 * (call.openInterest.toDouble() / 500.0).coerceIn(0.0, 1.0)
        }
        val liquidityScore = spreadScore + oiScore

        // 5. Event Risk (5 pts)
        val eventScore = if (exDivAssignmentRisk) 0.0 else 5.0

        return (structuralScore + rocScore + deltaDteScore + liquidityScore + eventScore)
            .roundToInt()
            .coerceIn(0, 100)
    }

    private fun buildRationaleTags(
        operatingMode: ShortCallOperatingMode,
        passesAllPmccGates: Boolean,
        primaryBuffer: Double,
        exitAssumption: PmccExitAssumption,
        spreadPct: Double,
        dte: Int,
        exDivAssignmentRisk: Boolean,
        hasCurrentShort: Boolean,
        isNetCreditRoll: Boolean
    ): List<String> {
        val tags = ArrayList<String>(7)
        tags += if (operatingMode == ShortCallOperatingMode.RECOVERY_MODE) "RECOVERY" else "STANDARD"
        tags += if (passesAllPmccGates) "PMCC_PASS" else "PMCC_FLAGGED"
        tags += when {
            primaryBuffer >= -EPSILON -> "BASIS_SAFE"
            exitAssumption == PmccExitAssumption.STC_UNWIND -> "UNWIND_BREACH"
            else -> "WIDTH_BREACH"
        }
        if (spreadPct <= 2.0) tags += "TIGHT_SPREAD"
        if (dte in 28..38) tags += "DTE_SWEET_SPOT"
        if (exDivAssignmentRisk) tags += "EX_DIV_RISK"
        if (hasCurrentShort) {
            tags += if (isNetCreditRoll) "NET_CREDIT_ROLL" else "NET_DEBIT_ROLL"
        }
        return tags
    }

    private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)

    companion object {
        private const val EPSILON = 1e-6
        private const val RECOVERY_LEAPS_DELTA_THRESHOLD = 0.65
        private const val STANDARD_TARGET_DELTA = 0.27
        private const val RECOVERY_TARGET_DELTA = 0.15
        private const val MAX_RESULTS = 12
        private const val SHADOW_ACCOUNT_HASH = "SHADOW_PAPER"
        private val MIN_OPTION_PRICE = BigDecimal("0.01")
    }
}
