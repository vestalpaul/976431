package com.schwabquant.app.core.quant.analyzer

import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.StockAnalyzerReport
import java.time.LocalDate
import java.time.ZoneId

/**
 * Pure-JVM builder that translates a [StockAnalyzerReport] into chart overlay primitives
 * (S/R bands, squeeze trendlines, anchored VWAP curves/references, and invalidation lines).
 */
object AnalyzerChartOverlayBuilder {

    const val STYLE_WRONG_IF = "WRONG_IF"
    const val STYLE_STRUCTURAL_LOW = "STRUCTURAL_LOW"
    const val STYLE_POSITION_COST = "POSITION_COST"
    const val STYLE_AVWAP_REF = "AVWAP_REF"

    private val NY_ZONE: ZoneId = ZoneId.of("America/New_York")

    fun build(
        symbol: String,
        report: StockAnalyzerReport,
        isIntradayTimeframe: Boolean,
        showZones: Boolean,
        showAvwaps: Boolean,
        showInvalidationLevels: Boolean,
        allowPositionCostLine: Boolean
    ): AnalyzerChartOverlaysPayload {
        // LadderStateMachine computes anchored VWAPs over settled bars only, whereas rawRows
        // includes a trailing provisional intraday bar when isProvisionalIntraday is true.
        val settledRows = (if (report.isProvisionalIntraday) {
            report.ladder.rawRows.dropLast(1)
        } else {
            report.ladder.rawRows
        }).sortedBy { it.isoDate }

        val zones = if (showZones) buildZoneOverlays(report.zones) else emptyList()
        val squeezeLines = if (showZones) {
            buildSqueezeLinesOverlay(
                squeeze = report.zones.squeeze,
                settledRows = settledRows,
                fallbackEndDate = report.asOfDate
            )
        } else {
            null
        }

        val keyLevels = ArrayList<ChartKeyLevelLine>()
        if (showInvalidationLevels) {
            val bottom = report.ladder.bottomLadder
            val structuralLow = report.ladder.structuralInvalidationLow
            if (bottom != null && bottom.isActive && isPositiveFinite(bottom.wrongIfPrice)) {
                keyLevels.add(
                    ChartKeyLevelLine(
                        id = "wrong_if",
                        price = bottom.wrongIfPrice,
                        label = "WRONG IF",
                        style = STYLE_WRONG_IF
                    )
                )
            } else if (structuralLow != null && isPositiveFinite(structuralLow)) {
                keyLevels.add(
                    ChartKeyLevelLine(
                        id = "structural_low",
                        price = structuralLow,
                        label = "SWING LOW",
                        style = STYLE_STRUCTURAL_LOW
                    )
                )
            }

            val canEmitPositionCost = allowPositionCostLine && report.origin != MarketDataOrigin.DEMO
            val avgCost = report.positionInvalidation?.avgCost
            if (canEmitPositionCost && avgCost != null && isPositiveFinite(avgCost)) {
                keyLevels.add(
                    ChartKeyLevelLine(
                        id = "position_cost",
                        price = avgCost,
                        label = "AVG COST",
                        style = STYLE_POSITION_COST
                    )
                )
            }
        }

        val avwapCurves: List<ChartAvwapCurveOverlay>
        if (!showAvwaps) {
            avwapCurves = emptyList()
        } else if (isIntradayTimeframe) {
            avwapCurves = emptyList()
            for (avwap in report.ladder.anchoredVwaps) {
                if (!isPositiveFinite(avwap.vwapPrice)) continue
                keyLevels.add(
                    ChartKeyLevelLine(
                        id = "avwap_${avwap.anchorType}_${avwap.anchorDate}",
                        price = avwap.vwapPrice,
                        label = shortAvwapLabel(avwap.anchorType),
                        style = STYLE_AVWAP_REF
                    )
                )
            }
        } else {
            avwapCurves = buildAvwapCurves(
                anchoredVwaps = report.ladder.anchoredVwaps,
                settledRows = settledRows
            )
        }

        return AnalyzerChartOverlaysPayload(
            symbol = symbol,
            isIntradayTimeframe = isIntradayTimeframe,
            zones = zones,
            avwapCurves = avwapCurves,
            keyLevels = keyLevels,
            squeezeLines = squeezeLines
        )
    }

    private fun buildZoneOverlays(zoneResult: ZoneDetectionResult): List<ChartZoneBandOverlay> {
        val seenIds = HashSet<String>()
        val result = ArrayList<ChartZoneBandOverlay>()
        val squeezeBandId = zoneResult.squeezeBand?.id

        var resistanceIdx = 0
        for (band in zoneResult.resistanceBands) {
            if (!isValidZoneBand(band)) continue
            if (!seenIds.add(band.id)) continue
            resistanceIdx++
            val isSqueeze = band.isSqueezeBand || (squeezeBandId != null && band.id == squeezeBandId)
            result.add(
                ChartZoneBandOverlay(
                    id = band.id,
                    lowPrice = band.lowPrice,
                    highPrice = band.highPrice,
                    isResistance = true,
                    isFormerPolarityFlip = band.polarityFlip.type != BandPolarityFlipType.NONE,
                    isSqueezeBand = isSqueeze,
                    label = formatZoneLabel(
                        band = band,
                        isResistance = true,
                        isSqueezeBand = isSqueeze,
                        index1Based = resistanceIdx
                    )
                )
            )
        }

        var supportIdx = 0
        for (band in zoneResult.supportBands) {
            if (!isValidZoneBand(band)) continue
            if (!seenIds.add(band.id)) continue
            supportIdx++
            val isSqueeze = band.isSqueezeBand || (squeezeBandId != null && band.id == squeezeBandId)
            result.add(
                ChartZoneBandOverlay(
                    id = band.id,
                    lowPrice = band.lowPrice,
                    highPrice = band.highPrice,
                    isResistance = false,
                    isFormerPolarityFlip = band.polarityFlip.type != BandPolarityFlipType.NONE,
                    isSqueezeBand = isSqueeze,
                    label = formatZoneLabel(
                        band = band,
                        isResistance = false,
                        isSqueezeBand = isSqueeze,
                        index1Based = supportIdx
                    )
                )
            )
        }

        zoneResult.squeezeBand?.let { band ->
            if (isValidZoneBand(band) && seenIds.add(band.id)) {
                val isRes = band.isAbovePrice
                val nextIdx = if (isRes) resistanceIdx + 1 else supportIdx + 1
                result.add(
                    ChartZoneBandOverlay(
                        id = band.id,
                        lowPrice = band.lowPrice,
                        highPrice = band.highPrice,
                        isResistance = isRes,
                        isFormerPolarityFlip = band.polarityFlip.type != BandPolarityFlipType.NONE,
                        isSqueezeBand = true,
                        label = formatZoneLabel(
                            band = band,
                            isResistance = isRes,
                            isSqueezeBand = true,
                            index1Based = nextIdx
                        )
                    )
                )
            }
        }

        return result
    }

    private fun buildSqueezeLinesOverlay(
        squeeze: NarrowingRangeSqueeze?,
        settledRows: List<DailyRawIndicatorRow>,
        fallbackEndDate: String
    ): ChartSqueezeLinesOverlay? {
        if (squeeze == null || !squeeze.isActive) return null
        if (!isPositiveFinite(squeeze.upperStart) ||
            !isPositiveFinite(squeeze.upperNow) ||
            !isPositiveFinite(squeeze.lowerStart) ||
            !isPositiveFinite(squeeze.lowerNow)
        ) {
            return null
        }

        val startDate = squeeze.startDate.trim()
        val endDate = (settledRows.lastOrNull()?.isoDate ?: fallbackEndDate).trim()
        val startEpochSeconds = parseNyCloseEpochSeconds(startDate) ?: return null
        val endEpochSeconds = parseNyCloseEpochSeconds(endDate) ?: return null
        if (endEpochSeconds < startEpochSeconds) return null

        return ChartSqueezeLinesOverlay(
            startDate = startDate,
            startEpochSeconds = startEpochSeconds,
            endDate = endDate,
            endEpochSeconds = endEpochSeconds,
            upperStart = squeeze.upperStart,
            upperNow = squeeze.upperNow,
            lowerStart = squeeze.lowerStart,
            lowerNow = squeeze.lowerNow
        )
    }

    private fun buildAvwapCurves(
        anchoredVwaps: List<AnchoredVwapPoint>,
        settledRows: List<DailyRawIndicatorRow>
    ): List<ChartAvwapCurveOverlay> {
        if (anchoredVwaps.isEmpty() || settledRows.isEmpty()) return emptyList()
        val curves = ArrayList<ChartAvwapCurveOverlay>(anchoredVwaps.size)

        for (avwap in anchoredVwaps) {
            if (parseNyCloseEpochSeconds(avwap.anchorDate) == null) continue
            var cumPv = 0.0
            var cumVol = 0.0
            val points = ArrayList<ChartAvwapPoint>()

            for (row in settledRows) {
                if (row.isoDate < avwap.anchorDate) continue
                if (row.volume <= 0L) continue
                if (!row.open.isFinite() ||
                    !row.high.isFinite() ||
                    !row.low.isFinite() ||
                    !row.close.isFinite()
                ) {
                    continue
                }
                val epochSeconds = parseNyCloseEpochSeconds(row.isoDate) ?: continue
                val typical = (row.high + row.low + row.close) / 3.0
                if (!typical.isFinite()) continue
                val vol = row.volume.toDouble()
                val nextCumPv = cumPv + typical * vol
                val nextCumVol = cumVol + vol
                if (!nextCumPv.isFinite() || !nextCumVol.isFinite() || nextCumVol <= 0.0) continue
                val v = nextCumPv / nextCumVol
                if (!isPositiveFinite(v)) continue

                cumPv = nextCumPv
                cumVol = nextCumVol
                points.add(
                    ChartAvwapPoint(
                        isoDate = row.isoDate,
                        epochSeconds = epochSeconds,
                        value = v
                    )
                )
            }

            val latestValue = points.lastOrNull()?.value
            if (points.isNotEmpty() && latestValue != null && isPositiveFinite(latestValue)) {
                curves.add(
                    ChartAvwapCurveOverlay(
                        anchorType = avwap.anchorType,
                        anchorDate = avwap.anchorDate,
                        latestValue = latestValue,
                        label = shortAvwapLabel(avwap.anchorType),
                        points = points
                    )
                )
            }
        }

        return curves
    }

    private fun isValidZoneBand(band: PriceBandZone): Boolean {
        return isPositiveFinite(band.lowPrice) &&
            isPositiveFinite(band.highPrice) &&
            band.highPrice >= band.lowPrice
    }

    private fun isPositiveFinite(value: Double): Boolean = value.isFinite() && value > 0.0

    private fun formatZoneLabel(
        band: PriceBandZone,
        isResistance: Boolean,
        isSqueezeBand: Boolean,
        index1Based: Int
    ): String = when {
        isSqueezeBand -> "▲ SQZ"
        band.polarityFlip.type == BandPolarityFlipType.RECLAIM_IN_PROGRESS -> "RECLAIM"
        band.polarityFlip.type == BandPolarityFlipType.FORMER_SUPPORT -> "FLIP R"
        band.polarityFlip.type == BandPolarityFlipType.FORMER_RESISTANCE -> "FLIP S"
        isResistance -> "R$index1Based"
        else -> "S$index1Based"
    }

    private fun shortAvwapLabel(anchorType: String): String = when (anchorType.trim()) {
        "Pullback Low", "Swing Low" -> "AVWAP Low"
        "Run Peak" -> "AVWAP Peak"
        "Swing High" -> "AVWAP High"
        "Latest Catalyst Day" -> "AVWAP Cat"
        else -> {
            val trimmed = anchorType.trim()
            if (trimmed.isEmpty()) "AVWAP" else "AVWAP $trimmed"
        }
    }

    private fun parseNyCloseEpochSeconds(isoDate: String): Long? {
        val trimmed = isoDate.trim()
        if (trimmed.isEmpty()) return null
        return runCatching {
            LocalDate.parse(trimmed)
                .atTime(16, 0)
                .atZone(NY_ZONE)
                .toEpochSecond()
        }.getOrNull()
    }
}
