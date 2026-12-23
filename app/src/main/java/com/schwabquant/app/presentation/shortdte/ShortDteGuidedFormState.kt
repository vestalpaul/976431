package com.schwabquant.app.presentation.shortdte

import com.schwabquant.app.core.quant.shortdte.DailyTrendBias
import com.schwabquant.app.core.quant.shortdte.DteTierName
import com.schwabquant.app.core.quant.shortdte.EodUnlockedFlattenMode
import com.schwabquant.app.core.quant.shortdte.ExecutionVehicle
import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode
import java.math.BigDecimal
import java.util.Locale

class ShortDteValidationException(
    val errors: List<String>
) : IllegalArgumentException(errors.joinToString("; "))

data class ShortDteGuidedFormState(
    // Account & Universe
    val accountEquity: String = "50000",
    val dailyTrendBias: DailyTrendBias = DailyTrendBias.BEARISH,
    val executionVehicle: ExecutionVehicle = ExecutionVehicle.ETF,
    val primarySymbolsCsv: String = "SPY, QQQ",
    val defaultDteTier: DteTierName = DteTierName.TIER_1_2_DTE,
    val allowHighIvPutDebitSpread: Boolean = true,
    val alwaysUseDebitSpread: Boolean = false,
    val maxImpliedChartStopPct: String = "0.28",
    // Layer 1 & 2 Gates
    val blockPositiveGexEntries: Boolean = false,
    val requirePositiveGexPinAlignment: Boolean = true,
    val minVixEntry: String = "16",
    val maxVixEntry: String = "25",
    val minVixEntryCall: String = "13.5",
    val putSetupAMinRvol: String = "1",
    val callTickMin: String = "400",
    // Risk & Lifecycle
    val sizingMode: ShortDteSizingMode = ShortDteSizingMode.MAX_TRADE_DOLLARS,
    val maxBaseTradeDollars: String = "",
    val putAllocPct: String = "0.02",
    val callAllocPct: String = "0.0125",
    val globalMaxConsecutiveStops: String = "2",
    val globalDailyDrawdownPct: String = "0.015",
    val putHardPremiumStopPct: String = "-0.25",
    val callHardPremiumStopPct: String = "-0.2",
    val allowSelectiveTrendWindow: Boolean = false,
    val singleContractT1TrailBe: Boolean = true,
    val intrabarBreakevenStop: Boolean = true,
    val eodUnlockedFlattenMode: EodUnlockedFlattenMode = EodUnlockedFlattenMode.SELECTIVE,
    val eodUnlockedFlattenEt: String = "15:45:00"
) {
    fun applyTo(baseConfig: InstitutionalShortDteConfig): Result<InstitutionalShortDteConfig> {
        val errors = mutableListOf<String>()

        val parsedEquity = parseFiniteDouble(accountEquity, "account_equity", errors)
            ?.also { if (it <= 0.0) errors.add("account_equity must be > 0, got $it") }

        val parsedSymbols = primarySymbolsCsv
            .split(',', ' ', ';', '\n', '\t')
            .map { it.trim().uppercase(Locale.US) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (parsedSymbols.isEmpty()) {
            errors.add("primary_symbols must contain at least one non-blank ticker")
        }

        val parsedMaxImpliedChartStopPct = parseOptionalFiniteDouble(
            maxImpliedChartStopPct,
            "layer3.max_implied_chart_stop_pct",
            errors
        )?.also { if (it <= 0.0) errors.add("layer3.max_implied_chart_stop_pct must be > 0, got $it") }

        val parsedMinVix = parseOptionalFiniteDouble(minVixEntry, "layer1.min_vix_entry", errors)
            ?.also { if (it < 0.0) errors.add("layer1.min_vix_entry must be >= 0, got $it") }
        val parsedMaxVix = parseOptionalFiniteDouble(maxVixEntry, "layer1.max_vix_entry", errors)
            ?.also { if (it < 0.0) errors.add("layer1.max_vix_entry must be >= 0, got $it") }
        val parsedMinVixCall = parseOptionalFiniteDouble(minVixEntryCall, "layer1.min_vix_entry_call", errors)
            ?.also { if (it < 0.0) errors.add("layer1.min_vix_entry_call must be >= 0, got $it") }

        val parsedPutSetupAMinRvol = parseFiniteDouble(putSetupAMinRvol, "layer2.put_setup_a_min_rvol", errors)
            ?.also { if (it < 0.0) errors.add("layer2.put_setup_a_min_rvol must be >= 0, got $it") }
        val parsedCallTickMin = parseFiniteDouble(callTickMin, "layer2.call_tick_min", errors)

        val parsedMaxBaseTradeDollars = parseOptionalFiniteDouble(
            maxBaseTradeDollars,
            "risk.max_base_trade_dollars",
            errors
        )?.also {
            if (it <= 0.0) {
                errors.add("risk.max_base_trade_dollars must be > 0, got $it")
            }
        }

        val parsedPutAlloc = parseFiniteDouble(putAllocPct, "risk.put_alloc_pct", errors)
            ?.also {
                if (it <= 0.0 || it > MAX_GUIDED_ALLOC_PCT) {
                    errors.add("risk.put_alloc_pct must be in (0, $MAX_GUIDED_ALLOC_PCT], got $it")
                }
            }
        val parsedCallAlloc = parseFiniteDouble(callAllocPct, "risk.call_alloc_pct", errors)
            ?.also {
                if (it <= 0.0 || it > MAX_GUIDED_ALLOC_PCT) {
                    errors.add("risk.call_alloc_pct must be in (0, $MAX_GUIDED_ALLOC_PCT], got $it")
                }
            }

        val parsedMaxConsecStops = globalMaxConsecutiveStops.trim().toIntOrNull()
        if (parsedMaxConsecStops == null || parsedMaxConsecStops < 1) {
            errors.add("risk.global_max_consecutive_stops must be an integer >= 1")
        }

        val parsedDrawdownPct = parseFiniteDouble(globalDailyDrawdownPct, "risk.global_daily_drawdown_pct", errors)
            ?.also {
                if (it <= 0.0 || it > 1.0) {
                    errors.add("risk.global_daily_drawdown_pct must be in (0, 1], got $it")
                }
            }

        val parsedPutHardStop = parseFiniteDouble(putHardPremiumStopPct, "risk.put_hard_premium_stop_pct", errors)
            ?.also {
                if (it >= 0.0 || it <= -1.0) {
                    errors.add("risk.put_hard_premium_stop_pct must be in (-1, 0), got $it")
                }
            }
        val parsedCallHardStop = parseFiniteDouble(callHardPremiumStopPct, "risk.call_hard_premium_stop_pct", errors)
            ?.also {
                if (it >= 0.0 || it <= -1.0) {
                    errors.add("risk.call_hard_premium_stop_pct must be in (-1, 0), got $it")
                }
            }

        val cleanEodFlattenEt = eodUnlockedFlattenEt.trim()
        if (cleanEodFlattenEt.isEmpty()) {
            errors.add("risk.eod_unlocked_flatten_et must be non-empty (HH:MM:SS)")
        }

        if (errors.isNotEmpty()) {
            return Result.failure(ShortDteValidationException(errors))
        }

        val finalPutAlloc = parsedPutAlloc!!
        val finalCallAlloc = parsedCallAlloc!!

        val updated = baseConfig.copy(
            accountEquity = parsedEquity!!,
            dailyTrendBias = dailyTrendBias,
            executionVehicle = executionVehicle,
            primarySymbols = parsedSymbols,
            layer1 = baseConfig.layer1.copy(
                blockPositiveGexEntries = blockPositiveGexEntries,
                requirePositiveGexPinAlignment = requirePositiveGexPinAlignment,
                minVixEntry = parsedMinVix,
                maxVixEntry = parsedMaxVix,
                minVixEntryCall = parsedMinVixCall
            ),
            layer2 = baseConfig.layer2.copy(
                putSetupAMinRvol = parsedPutSetupAMinRvol!!,
                callTickMin = parsedCallTickMin!!
            ),
            layer3 = baseConfig.layer3.copy(
                defaultDteTier = defaultDteTier,
                allowHighIvPutDebitSpread = allowHighIvPutDebitSpread,
                alwaysUseDebitSpread = alwaysUseDebitSpread,
                maxImpliedChartStopPct = parsedMaxImpliedChartStopPct
            ),
            risk = baseConfig.risk.copy(
                sizingMode = sizingMode,
                maxBaseTradeDollars = parsedMaxBaseTradeDollars,
                putAllocPct = finalPutAlloc,
                putAllocMinPct = minOf(baseConfig.risk.putAllocMinPct, finalPutAlloc),
                putAllocMaxPct = maxOf(baseConfig.risk.putAllocMaxPct, finalPutAlloc),
                callAllocPct = finalCallAlloc,
                callAllocMinPct = minOf(baseConfig.risk.callAllocMinPct, finalCallAlloc),
                callAllocMaxPct = maxOf(baseConfig.risk.callAllocMaxPct, finalCallAlloc),
                globalMaxConsecutiveStops = parsedMaxConsecStops!!,
                globalDailyDrawdownPct = parsedDrawdownPct!!,
                putHardPremiumStopPct = parsedPutHardStop!!,
                callHardPremiumStopPct = parsedCallHardStop!!,
                allowSelectiveTrendWindow = allowSelectiveTrendWindow,
                singleContractT1TrailBe = singleContractT1TrailBe,
                intrabarBreakevenStop = intrabarBreakevenStop,
                eodUnlockedFlattenMode = eodUnlockedFlattenMode,
                eodUnlockedFlattenEt = cleanEodFlattenEt
            )
        )

        val domainErrors = updated.validate()
        if (domainErrors.isNotEmpty()) {
            return Result.failure(ShortDteValidationException(domainErrors))
        }
        return Result.success(updated)
    }

    private fun parseFiniteDouble(
        raw: String,
        fieldName: String,
        errors: MutableList<String>
    ): Double? {
        val value = raw.trim().toDoubleOrNull()
        if (value == null || !value.isFinite()) {
            errors.add("$fieldName must be a finite number, got '$raw'")
            return null
        }
        return value
    }

    private fun parseOptionalFiniteDouble(
        raw: String,
        fieldName: String,
        errors: MutableList<String>
    ): Double? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        return parseFiniteDouble(trimmed, fieldName, errors)
    }

    companion object {
        const val MAX_GUIDED_ALLOC_PCT = 0.10

        fun fromConfig(config: InstitutionalShortDteConfig): ShortDteGuidedFormState =
            ShortDteGuidedFormState(
                accountEquity = formatDouble(config.accountEquity),
                dailyTrendBias = config.dailyTrendBias,
                executionVehicle = config.executionVehicle,
                primarySymbolsCsv = config.primarySymbols.joinToString(", "),
                defaultDteTier = config.layer3.defaultDteTier,
                allowHighIvPutDebitSpread = config.layer3.allowHighIvPutDebitSpread,
                alwaysUseDebitSpread = config.layer3.alwaysUseDebitSpread,
                maxImpliedChartStopPct = config.layer3.maxImpliedChartStopPct?.let(::formatDouble).orEmpty(),
                blockPositiveGexEntries = config.layer1.blockPositiveGexEntries,
                requirePositiveGexPinAlignment = config.layer1.requirePositiveGexPinAlignment,
                minVixEntry = config.layer1.minVixEntry?.let(::formatDouble).orEmpty(),
                maxVixEntry = config.layer1.maxVixEntry?.let(::formatDouble).orEmpty(),
                minVixEntryCall = config.layer1.minVixEntryCall?.let(::formatDouble).orEmpty(),
                putSetupAMinRvol = formatDouble(config.layer2.putSetupAMinRvol),
                callTickMin = formatDouble(config.layer2.callTickMin),
                sizingMode = config.risk.sizingMode,
                maxBaseTradeDollars = config.risk.maxBaseTradeDollars?.let(::formatDouble).orEmpty(),
                putAllocPct = formatDouble(config.risk.putAllocPct),
                callAllocPct = formatDouble(config.risk.callAllocPct),
                globalMaxConsecutiveStops = config.risk.globalMaxConsecutiveStops.toString(),
                globalDailyDrawdownPct = formatDouble(config.risk.globalDailyDrawdownPct),
                putHardPremiumStopPct = formatDouble(config.risk.putHardPremiumStopPct),
                callHardPremiumStopPct = formatDouble(config.risk.callHardPremiumStopPct),
                allowSelectiveTrendWindow = config.risk.allowSelectiveTrendWindow,
                singleContractT1TrailBe = config.risk.singleContractT1TrailBe,
                intrabarBreakevenStop = config.risk.intrabarBreakevenStop,
                eodUnlockedFlattenMode = config.risk.eodUnlockedFlattenMode,
                eodUnlockedFlattenEt = config.risk.eodUnlockedFlattenEt
            )

        private fun formatDouble(value: Double): String =
            if (!value.isFinite()) {
                ""
            } else {
                BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()
            }
    }
}
