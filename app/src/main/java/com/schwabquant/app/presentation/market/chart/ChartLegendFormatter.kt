package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.studies.StudyPoint
import java.util.Locale

object ChartLegendFormatter {

    private val AVWAP_PALETTE = listOf("#A78BFA", "#22D3EE", "#F472B6")

    fun buildLegend(input: ChartLegendInput): ChartLegendSnapshot {
        val items = mutableListOf<ChartLegendItem>()

        addPriceItem(items, input.showEma9, "ema9", "EMA9", input.ema9, "#38BDF8")
        addPriceItem(items, input.showEma21, "ema21", "EMA21", input.ema21, "#F59E0B")
        addPriceItem(items, input.showSma50, "sma50", "SMA50", input.sma50, "#A78BFA")
        addPriceItem(items, input.showSma200, "sma200", "SMA200", input.sma200, "#EC4899")
        addPriceItem(items, input.showRma, "rma9", "RMA9", input.rmaFast, "#2DD4BF")
        addPriceItem(items, input.showRma, "rma21", "RMA21", input.rmaSlow, "#FB7185")
        addPriceItem(
            items,
            input.showVwap && input.isIntradayTimeframe,
            "vwap",
            "VWAP",
            input.vwap,
            "#FBBF24"
        )

        val rsi = input.rsi14
        if (input.showRsi && rsi != null && rsi.isFinite() && rsi in 0.0..100.0) {
            items += ChartLegendItem(
                key = "rsi",
                label = input.rsiLabel.ifBlank { "RSI(14)" },
                formattedValue = String.format(Locale.US, "%.1f", rsi),
                colorHex = "#58A6FF"
            )
        }

        if (input.showAvwap) {
            input.avwapLevels.forEachIndexed { idx, (rawKey, value) ->
                if (value.isFinite() && value > 0.0) {
                    items += ChartLegendItem(
                        key = "avwap_$idx",
                        label = normalizeAvwapLabel(rawKey),
                        formattedValue = formatPrice(value),
                        colorHex = AVWAP_PALETTE[idx % AVWAP_PALETTE.size]
                    )
                }
            }
        }

        if (input.showLevels) {
            val wrongIfLabel = input.wrongIfLabel.ifBlank { "Wrong If" }
            val wrongIfColor = if (wrongIfLabel.equals("Swing Low", ignoreCase = true)) {
                "#F59E0B"
            } else {
                "#FF5252"
            }
            addPriceItem(items, true, "wrong_if", wrongIfLabel, input.wrongIfPrice, wrongIfColor)
            addPriceItem(items, true, "avg_cost", "Avg Cost", input.positionAvgCost, "#58A6FF")
        }

        if (input.studyItems.isNotEmpty()) {
            val seenKeys = items.mapTo(HashSet(items.size + input.studyItems.size)) { it.key }
            for (studyItem in input.studyItems) {
                if (studyItem.label.isNotBlank() &&
                    studyItem.formattedValue.isNotBlank() &&
                    seenKeys.add(studyItem.key)
                ) {
                    items += studyItem
                }
            }
        }

        return ChartLegendSnapshot(
            timestampLabel = input.timestampLabel,
            isHovering = input.isHovering,
            open = input.open?.takeIf { it.isFinite() },
            high = input.high?.takeIf { it.isFinite() },
            low = input.low?.takeIf { it.isFinite() },
            close = input.close?.takeIf { it.isFinite() },
            volume = input.volume,
            items = items
        )
    }

    fun formatTtmSqueezeLegendItems(
        instanceId: String,
        momentumPoint: StudyPoint?,
        squeezePoint: StudyPoint?,
        momentumFallbackColor: String = "#00E5FF"
    ): List<ChartLegendItem> {
        val out = mutableListOf<ChartLegendItem>()
        if (momentumPoint != null && momentumPoint.value.isFinite()) {
            val normalized = if (momentumPoint.value == 0.0) 0.0 else momentumPoint.value
            val sign = if (normalized >= 0.0) "+" else ""
            out += ChartLegendItem(
                key = "study_${instanceId}_momentum",
                label = "Mom",
                formattedValue = String.format(Locale.US, "%s%.2f", sign, normalized),
                colorHex = momentumPoint.colorHex ?: momentumFallbackColor
            )
        }
        if (squeezePoint != null) {
            val stateText = squeezePoint.stateLabel?.takeIf { it.isNotBlank() }
                ?: if (squeezePoint.colorHex.equals("#FF3B30", ignoreCase = true) ||
                    squeezePoint.colorHex.equals("#FF5252", ignoreCase = true)
                ) {
                    "ON"
                } else {
                    "OFF"
                }
            val colorHex = when {
                stateText.startsWith("ON") -> "#FF3B30"
                stateText == "FIRED ▲" -> "#22C55E"
                stateText == "FIRED ▼" -> "#F97316"
                else -> "#6EE7B7"
            }
            out += ChartLegendItem(
                key = "study_${instanceId}_squeeze",
                label = "Sqz:",
                formattedValue = stateText,
                colorHex = colorHex
            )
        }
        return out
    }

    private fun addPriceItem(
        items: MutableList<ChartLegendItem>,
        enabled: Boolean,
        key: String,
        label: String,
        value: Double?,
        colorHex: String
    ) {
        if (enabled && value != null && value.isFinite() && value > 0.0) {
            items += ChartLegendItem(
                key = key,
                label = label,
                formattedValue = formatPrice(value),
                colorHex = colorHex
            )
        }
    }

    private fun formatPrice(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun normalizeAvwapLabel(rawKey: String): String {
        val trimmed = rawKey.trim()
        if (trimmed.startsWith("AVWAP", ignoreCase = true)) {
            return trimmed
        }
        return when (trimmed.lowercase(Locale.US)) {
            "pullback low", "swing low" -> "AVWAP Low"
            "run peak" -> "AVWAP Peak"
            "swing high" -> "AVWAP High"
            "latest catalyst day" -> "AVWAP Cat"
            "" -> "AVWAP"
            else -> "AVWAP $trimmed"
        }
    }
}
