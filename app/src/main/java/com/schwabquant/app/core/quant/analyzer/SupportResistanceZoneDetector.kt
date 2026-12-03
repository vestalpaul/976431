package com.schwabquant.app.core.quant.analyzer

import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Pure-JVM 2-year (504-session) support/resistance band detector with 2-month (42-session)
 * polarity-flip tagging and narrowing-range wedge squeeze detection.
 */
@Singleton
class SupportResistanceZoneDetector @Inject constructor() {

    private data class PivotPoint(
        val barIndex: Int,
        val isoDate: String,
        val price: Double,
        val isHigh: Boolean,
        val is52WExtreme: Boolean = false
    )

    private data class MutableBandCluster(
        var lowPrice: Double,
        var highPrice: Double,
        var highTouchCount: Int,
        var lowTouchCount: Int,
        var firstTouchIndex: Int,
        var firstTouchDate: String,
        var lastTouchIndex: Int,
        var lastTouchDate: String,
        var has52WExtreme: Boolean
    ) {
        val totalTouches: Int get() = highTouchCount + lowTouchCount
    }

    private data class LinearFit(
        val slope: Double,
        val intercept: Double
    ) {
        fun evaluate(x: Int): Double = slope * x + intercept
    }

    fun detect(
        bars: List<ZoneBarInput>,
        swingWindow: Int = 4,
        liveSpotPrice: Double? = null
    ): ZoneDetectionResult {
        val sanitized = sanitizeBars(bars)
        val recentBars = if (sanitized.size > MAX_LOOKBACK_BARS) {
            sanitized.takeLast(MAX_LOOKBACK_BARS)
        } else {
            sanitized
        }
        val n = recentBars.size
        if (n < MIN_BARS_REQUIRED) {
            return ZoneDetectionResult(
                resistanceBands = emptyList(),
                supportBands = emptyList(),
                squeeze = null,
                squeezeBand = null
            )
        }

        val currentClose = recentBars.last().close
        val distanceReferencePrice = liveSpotPrice?.takeIf { it.isFinite() && it > 0.0 } ?: currentClose
        val atr14 = computeWilderAtr14(recentBars)
        val adaptedWindow = minOf(maxOf(1, swingWindow), maxOf(1, (n - 1) / 4))

        val pivots = collectSwingsAnd52WExtremes(recentBars, adaptedWindow)
        val clustered = clusterPivots(pivots, atr14)
            .filter { it.totalTouches >= 2 || it.has52WExtreme }
            .toMutableList()

        if (pivots.isNotEmpty() && adaptedWindow > 2) {
            val hasResistance = clustered.any { it.highPrice >= currentClose }
            val hasSupport = clustered.any { it.highPrice < currentClose }
            if (!hasResistance || !hasSupport) {
                val secondaryPivots = collectSwingsAnd52WExtremes(recentBars, window = 2)
                val secondaryClusters = clusterPivots(secondaryPivots, atr14)
                    .filter { it.totalTouches >= 2 }
                for (candidate in secondaryClusters) {
                    val isRes = candidate.highPrice >= currentClose
                    if ((isRes && !hasResistance) || (!isRes && !hasSupport)) {
                        val overlapsExisting = clustered.any { existing ->
                            candidate.lowPrice <= existing.highPrice && candidate.highPrice >= existing.lowPrice
                        }
                        if (!overlapsExisting) {
                            clustered.add(candidate)
                        }
                    }
                }
            }
        }

        val squeeze = detectSqueeze(recentBars)

        val candidateBands = buildCandidateBands(
            clusters = clustered,
            squeeze = squeeze,
            recentBars = recentBars,
            currentClose = currentClose,
            distanceReferencePrice = distanceReferencePrice
        )

        val resistanceBands = candidateBands
            .filter { it.isAbovePrice }
            .sortedBy { it.lowPrice }
            .take(MAX_BANDS_PER_SIDE)

        val supportBands = candidateBands
            .filter { !it.isAbovePrice }
            .sortedByDescending { it.highPrice }
            .take(MAX_BANDS_PER_SIDE)

        val squeezeBand = candidateBands.firstOrNull { it.isSqueezeBand }

        return ZoneDetectionResult(
            resistanceBands = resistanceBands,
            supportBands = supportBands,
            squeeze = squeeze,
            squeezeBand = squeezeBand
        )
    }

    private fun sanitizeBars(bars: List<ZoneBarInput>): List<ZoneBarInput> {
        if (bars.isEmpty()) return emptyList()
        val result = ArrayList<ZoneBarInput>(bars.size)
        for (bar in bars) {
            if (!bar.open.isFinite() || bar.open <= 0.0) continue
            if (!bar.high.isFinite() || bar.high <= 0.0) continue
            if (!bar.low.isFinite() || bar.low <= 0.0) continue
            if (!bar.close.isFinite() || bar.close <= 0.0) continue
            val normHigh = maxOf(bar.high, bar.low)
            val normLow = minOf(bar.high, bar.low)
            result.add(
                if (normHigh == bar.high && normLow == bar.low) {
                    bar
                } else {
                    bar.copy(high = normHigh, low = normLow)
                }
            )
        }
        return result
    }

    private fun computeWilderAtr14(bars: List<ZoneBarInput>): Double {
        val n = bars.size
        if (n == 0) return 0.0
        val trueRanges = DoubleArray(n)
        trueRanges[0] = (bars[0].high - bars[0].low).coerceAtLeast(0.0)
        for (i in 1 until n) {
            val hl = bars[i].high - bars[i].low
            val hc = abs(bars[i].high - bars[i - 1].close)
            val lc = abs(bars[i].low - bars[i - 1].close)
            val tr = maxOf(hl, hc, lc)
            trueRanges[i] = if (tr.isFinite() && tr > 0.0) tr else 0.0
        }

        if (n < ATR_WILDER_MIN_BARS) {
            var sum = 0.0
            for (tr in trueRanges) sum += tr
            val mean = sum / n
            return if (mean.isFinite() && mean > 0.0) mean else 0.0
        }

        var seedSum = 0.0
        for (i in 1..ATR_PERIOD) {
            seedSum += trueRanges[i]
        }
        var atr = seedSum / ATR_PERIOD
        for (i in (ATR_PERIOD + 1) until n) {
            atr = (atr * (ATR_PERIOD - 1) + trueRanges[i]) / ATR_PERIOD
        }
        return if (atr.isFinite() && atr > 0.0) atr else 0.0
    }

    private fun collectSwingsAnd52WExtremes(
        bars: List<ZoneBarInput>,
        window: Int
    ): List<PivotPoint> {
        val n = bars.size
        val pivots = mutableListOf<PivotPoint>()

        for (i in window until (n - window)) {
            val candidateHigh = bars[i].high
            var isMax = true
            var strictlyHigherThanAny = false
            for (j in (i - window)..(i + window)) {
                val h = bars[j].high
                if (h > candidateHigh) {
                    isMax = false
                    break
                }
                if (h < candidateHigh) {
                    strictlyHigherThanAny = true
                }
            }
            if (isMax && strictlyHigherThanAny) {
                pivots.add(
                    PivotPoint(
                        barIndex = i,
                        isoDate = bars[i].isoDate,
                        price = candidateHigh,
                        isHigh = true
                    )
                )
            }

            val candidateLow = bars[i].low
            var isMin = true
            var strictlyLowerThanAny = false
            for (j in (i - window)..(i + window)) {
                val l = bars[j].low
                if (l < candidateLow) {
                    isMin = false
                    break
                }
                if (l > candidateLow) {
                    strictlyLowerThanAny = true
                }
            }
            if (isMin && strictlyLowerThanAny) {
                pivots.add(
                    PivotPoint(
                        barIndex = i,
                        isoDate = bars[i].isoDate,
                        price = candidateLow,
                        isHigh = false
                    )
                )
            }
        }

        val lookback52W = minOf(TRADING_YEAR_BARS, n)
        val start52W = n - lookback52W
        var maxHigh52W = Double.NEGATIVE_INFINITY
        var maxHighIdx = -1
        var minLow52W = Double.POSITIVE_INFINITY
        var minLowIdx = -1
        for (i in start52W until n) {
            if (bars[i].high >= maxHigh52W) {
                maxHigh52W = bars[i].high
                maxHighIdx = i
            }
            if (bars[i].low <= minLow52W) {
                minLow52W = bars[i].low
                minLowIdx = i
            }
        }

        if (maxHighIdx >= 0 && minLowIdx >= 0 && maxHigh52W > minLow52W) {
            markOrAdd52WExtreme(pivots, bars, maxHighIdx, maxHigh52W, isHigh = true)
            markOrAdd52WExtreme(pivots, bars, minLowIdx, minLow52W, isHigh = false)
        }

        return pivots
    }

    private fun markOrAdd52WExtreme(
        pivots: MutableList<PivotPoint>,
        bars: List<ZoneBarInput>,
        idx: Int,
        price: Double,
        isHigh: Boolean
    ) {
        val existingIndex = pivots.indexOfFirst { it.barIndex == idx && it.isHigh == isHigh }
        if (existingIndex >= 0) {
            pivots[existingIndex] = pivots[existingIndex].copy(is52WExtreme = true)
        } else {
            pivots.add(
                PivotPoint(
                    barIndex = idx,
                    isoDate = bars[idx].isoDate,
                    price = price,
                    isHigh = isHigh,
                    is52WExtreme = true
                )
            )
        }
    }

    private fun clusterPivots(
        pivots: List<PivotPoint>,
        atr14: Double
    ): List<MutableBandCluster> {
        if (pivots.isEmpty()) return emptyList()
        val sorted = pivots.sortedWith(compareBy<PivotPoint> { it.price }.thenBy { it.barIndex })
        val rawClusters = mutableListOf<MutableBandCluster>()

        var current = newCluster(sorted.first())
        var anchorPrice = sorted.first().price

        for (i in 1 until sorted.size) {
            val pivot = sorted[i]
            val tolerance = if (atr14 > 0.0) {
                maxOf(0.75 * atr14, 0.0075 * anchorPrice)
            } else {
                0.015 * anchorPrice
            }
            val safeTolerance = if (tolerance.isFinite() && tolerance >= 0.0) tolerance else 0.0
            if (pivot.price - anchorPrice <= safeTolerance) {
                mergePivotIntoCluster(current, pivot)
            } else {
                rawClusters.add(current)
                current = newCluster(pivot)
                anchorPrice = pivot.price
            }
        }
        rawClusters.add(current)

        return mergeOverlappingClusters(rawClusters)
    }

    private fun newCluster(pivot: PivotPoint): MutableBandCluster {
        return MutableBandCluster(
            lowPrice = pivot.price,
            highPrice = pivot.price,
            highTouchCount = if (pivot.isHigh) 1 else 0,
            lowTouchCount = if (!pivot.isHigh) 1 else 0,
            firstTouchIndex = pivot.barIndex,
            firstTouchDate = pivot.isoDate,
            lastTouchIndex = pivot.barIndex,
            lastTouchDate = pivot.isoDate,
            has52WExtreme = pivot.is52WExtreme
        )
    }

    private fun mergePivotIntoCluster(cluster: MutableBandCluster, pivot: PivotPoint) {
        if (pivot.price < cluster.lowPrice) cluster.lowPrice = pivot.price
        if (pivot.price > cluster.highPrice) cluster.highPrice = pivot.price
        if (pivot.isHigh) cluster.highTouchCount += 1 else cluster.lowTouchCount += 1
        if (pivot.barIndex < cluster.firstTouchIndex) {
            cluster.firstTouchIndex = pivot.barIndex
            cluster.firstTouchDate = pivot.isoDate
        }
        if (pivot.barIndex > cluster.lastTouchIndex) {
            cluster.lastTouchIndex = pivot.barIndex
            cluster.lastTouchDate = pivot.isoDate
        }
        if (pivot.is52WExtreme) cluster.has52WExtreme = true
    }

    private fun mergeOverlappingClusters(
        clusters: List<MutableBandCluster>
    ): List<MutableBandCluster> {
        if (clusters.size <= 1) return clusters
        val sorted = clusters.sortedWith(
            compareBy<MutableBandCluster> { it.lowPrice }.thenBy { it.highPrice }
        )
        val merged = mutableListOf<MutableBandCluster>()
        var current = sorted.first()
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            if (next.lowPrice <= current.highPrice) {
                current.lowPrice = minOf(current.lowPrice, next.lowPrice)
                current.highPrice = maxOf(current.highPrice, next.highPrice)
                current.highTouchCount += next.highTouchCount
                current.lowTouchCount += next.lowTouchCount
                if (next.firstTouchIndex < current.firstTouchIndex) {
                    current.firstTouchIndex = next.firstTouchIndex
                    current.firstTouchDate = next.firstTouchDate
                }
                if (next.lastTouchIndex > current.lastTouchIndex) {
                    current.lastTouchIndex = next.lastTouchIndex
                    current.lastTouchDate = next.lastTouchDate
                }
                current.has52WExtreme = current.has52WExtreme || next.has52WExtreme
            } else {
                merged.add(current)
                current = next
            }
        }
        merged.add(current)
        return merged
    }

    private fun buildCandidateBands(
        clusters: List<MutableBandCluster>,
        squeeze: NarrowingRangeSqueeze?,
        recentBars: List<ZoneBarInput>,
        currentClose: Double,
        distanceReferencePrice: Double
    ): List<PriceBandZone> {
        var matchedClusterIndex = -1
        if (squeeze != null) {
            val sqMid = squeeze.squeezeMidPrice
            val sqLow = minOf(squeeze.lowerNow, squeeze.upperNow)
            val sqHigh = maxOf(squeeze.lowerNow, squeeze.upperNow)

            matchedClusterIndex = clusters.indices
                .filter { idx ->
                    val c = clusters[idx]
                    sqMid in c.lowPrice..c.highPrice
                }
                .minByOrNull { idx ->
                    val mid = (clusters[idx].lowPrice + clusters[idx].highPrice) / 2.0
                    abs(mid - sqMid)
                } ?: -1

            if (matchedClusterIndex < 0) {
                matchedClusterIndex = clusters.indices
                    .filter { idx ->
                        val c = clusters[idx]
                        c.lowPrice <= sqHigh && c.highPrice >= sqLow
                    }
                    .minByOrNull { idx ->
                        val mid = (clusters[idx].lowPrice + clusters[idx].highPrice) / 2.0
                        abs(mid - sqMid)
                    } ?: -1
            }
        }

        val zones = ArrayList<PriceBandZone>(clusters.size + 1)
        for (i in clusters.indices) {
            val cluster = clusters[i]
            zones.add(
                toPriceBandZone(
                    lowPrice = cluster.lowPrice,
                    highPrice = cluster.highPrice,
                    highTouchCount = cluster.highTouchCount,
                    lowTouchCount = cluster.lowTouchCount,
                    totalTouches = cluster.totalTouches,
                    firstTouchDate = cluster.firstTouchDate,
                    lastTouchDate = cluster.lastTouchDate,
                    isSqueezeBand = (i == matchedClusterIndex),
                    recentBars = recentBars,
                    currentClose = currentClose,
                    distanceReferencePrice = distanceReferencePrice,
                    idSuffix = i.toString()
                )
            )
        }

        if (squeeze != null && matchedClusterIndex < 0) {
            val sqLow = minOf(squeeze.lowerNow, squeeze.upperNow)
            val sqHigh = maxOf(squeeze.lowerNow, squeeze.upperNow)
            zones.add(
                toPriceBandZone(
                    lowPrice = sqLow,
                    highPrice = sqHigh,
                    highTouchCount = 0,
                    lowTouchCount = 0,
                    totalTouches = 1,
                    firstTouchDate = squeeze.startDate,
                    lastTouchDate = recentBars.last().isoDate,
                    isSqueezeBand = true,
                    recentBars = recentBars,
                    currentClose = currentClose,
                    distanceReferencePrice = distanceReferencePrice,
                    idSuffix = "SQZ"
                )
            )
        }

        return zones
    }

    private fun toPriceBandZone(
        lowPrice: Double,
        highPrice: Double,
        highTouchCount: Int,
        lowTouchCount: Int,
        totalTouches: Int,
        firstTouchDate: String,
        lastTouchDate: String,
        isSqueezeBand: Boolean,
        recentBars: List<ZoneBarInput>,
        currentClose: Double,
        distanceReferencePrice: Double,
        idSuffix: String
    ): PriceBandZone {
        val safeLow = minOf(lowPrice, highPrice)
        val safeHigh = maxOf(lowPrice, highPrice)
        val rawMid = (safeLow + safeHigh) / 2.0
        val midpoint = if (rawMid.isFinite()) rawMid else currentClose
        val rawDist = if (distanceReferencePrice > 0.0) {
            ((midpoint - distanceReferencePrice) / distanceReferencePrice) * 100.0
        } else {
            0.0
        }
        val distancePct = if (rawDist.isFinite() && abs(rawDist) >= 1e-9) rawDist else 0.0
        val isAbovePrice = safeHigh >= currentClose
        val polarityFlip = evaluatePolarityFlip(safeLow, safeHigh, recentBars)
        val id = String.format(
            Locale.US,
            "BAND_%s_%.2f_%.2f",
            idSuffix,
            safeLow,
            safeHigh
        )

        return PriceBandZone(
            id = id,
            lowPrice = safeLow,
            highPrice = safeHigh,
            midpoint = midpoint,
            highTouchCount = highTouchCount,
            lowTouchCount = lowTouchCount,
            totalTouches = totalTouches,
            firstTouchDate = firstTouchDate,
            lastTouchDate = lastTouchDate,
            distancePctFromClose = distancePct,
            isAbovePrice = isAbovePrice,
            polarityFlip = polarityFlip,
            isSqueezeBand = isSqueezeBand
        )
    }

    private fun evaluatePolarityFlip(
        lowPrice: Double,
        highPrice: Double,
        recentBars: List<ZoneBarInput>
    ): BandPolarityFlip {
        val n = recentBars.size
        if (n < 2) return BandPolarityFlip.NONE
        val recent42Start = maxOf(0, n - POLARITY_LOOKBACK_SESSIONS)
        val latestClose = recentBars.last().close

        // Track most recent breakdown below lowPrice after a prior close above highPrice.
        var seenAbove = false
        var breakdownBar: ZoneBarInput? = null
        var breakdownIdx = -1

        // Track most recent breakout above highPrice after a prior close below lowPrice.
        var seenBelow = false
        var breakoutBar: ZoneBarInput? = null
        var breakoutIdx = -1

        for (i in 0 until n) {
            val bar = recentBars[i]
            val c = bar.close
            if (c > highPrice) {
                seenAbove = true
                breakdownBar = null
                breakdownIdx = -1

                if (seenBelow && breakoutBar == null) {
                    breakoutBar = bar
                    breakoutIdx = i
                }
            } else if (c < lowPrice) {
                seenBelow = true
                breakoutBar = null
                breakoutIdx = -1

                if (seenAbove && breakdownBar == null) {
                    breakdownBar = bar
                    breakdownIdx = i
                }
            }
        }

        if (breakdownBar != null && breakdownIdx >= recent42Start) {
            if (latestClose < lowPrice) {
                val summary = String.format(
                    Locale.US,
                    "Former support \u2014 closed below it on %s @ $%.2f",
                    breakdownBar.isoDate,
                    breakdownBar.close
                )
                return BandPolarityFlip(
                    type = BandPolarityFlipType.FORMER_SUPPORT,
                    eventDate = breakdownBar.isoDate,
                    eventClose = breakdownBar.close,
                    reclaimThreshold = highPrice,
                    summary = summary
                )
            }
            if (latestClose in lowPrice..highPrice) {
                val summary = String.format(
                    Locale.US,
                    "Back inside the band after closing below it \u2014 a close above $%.2f reclaims it as support",
                    highPrice
                )
                return BandPolarityFlip(
                    type = BandPolarityFlipType.RECLAIM_IN_PROGRESS,
                    eventDate = breakdownBar.isoDate,
                    eventClose = breakdownBar.close,
                    reclaimThreshold = highPrice,
                    summary = summary
                )
            }
        }

        if (breakoutBar != null && breakoutIdx >= recent42Start && latestClose > highPrice) {
            val summary = String.format(
                Locale.US,
                "Former resistance \u2014 closed above it on %s @ $%.2f",
                breakoutBar.isoDate,
                breakoutBar.close
            )
            return BandPolarityFlip(
                type = BandPolarityFlipType.FORMER_RESISTANCE,
                eventDate = breakoutBar.isoDate,
                eventClose = breakoutBar.close,
                reclaimThreshold = lowPrice,
                summary = summary
            )
        }

        return BandPolarityFlip.NONE
    }

    private fun detectSqueeze(recentBars: List<ZoneBarInput>): NarrowingRangeSqueeze? {
        val squeezeWindow = if (recentBars.size > SQUEEZE_MAX_SESSIONS) {
            recentBars.takeLast(SQUEEZE_MAX_SESSIONS)
        } else {
            recentBars
        }
        val m = squeezeWindow.size
        if (m < SQUEEZE_MIN_SESSIONS) return null

        val lastIdx = m - 1
        val currentClose = squeezeWindow.last().close
        val earliestWedgeEnd = maxOf(
            SQUEEZE_MIN_SESSIONS - 1,
            lastIdx - SQUEEZE_MAX_POST_BREAKOUT_SESSIONS - 1
        )

        for (wedgeEndIdx in lastIdx downTo earliestWedgeEnd) {
            val pivotsW2 = findSqueezePivots(squeezeWindow, wedgeEndIdx, window = 2)
            val pivotsW1 = findSqueezePivots(squeezeWindow, wedgeEndIdx, window = 1)

            val candidate = evaluateWedgeAtEnd(
                bars = squeezeWindow,
                wedgeEndIdx = wedgeEndIdx,
                lastIdx = lastIdx,
                currentClose = currentClose,
                pivots = pivotsW2,
                pivotWindow = 2
            ) ?: evaluateWedgeAtEnd(
                bars = squeezeWindow,
                wedgeEndIdx = wedgeEndIdx,
                lastIdx = lastIdx,
                currentClose = currentClose,
                pivots = pivotsW1,
                pivotWindow = 1
            )

            if (candidate != null) return candidate
        }

        return null
    }

    private fun findSqueezePivots(
        bars: List<ZoneBarInput>,
        endIdxInclusive: Int,
        window: Int
    ): List<PivotPoint> {
        if (endIdxInclusive < 2 * window) return emptyList()
        val pivots = mutableListOf<PivotPoint>()
        for (i in window..(endIdxInclusive - window)) {
            val h = bars[i].high
            var isHigh = true
            var hasLower = false
            for (j in (i - window)..(i + window)) {
                if (bars[j].high > h) {
                    isHigh = false
                    break
                }
                if (bars[j].high < h) hasLower = true
            }
            if (isHigh && hasLower) {
                pivots.add(PivotPoint(i, bars[i].isoDate, h, isHigh = true))
            }

            val l = bars[i].low
            var isLow = true
            var hasHigher = false
            for (j in (i - window)..(i + window)) {
                if (bars[j].low < l) {
                    isLow = false
                    break
                }
                if (bars[j].low > l) hasHigher = true
            }
            if (isLow && hasHigher) {
                pivots.add(PivotPoint(i, bars[i].isoDate, l, isHigh = false))
            }
        }
        return pivots
    }

    private fun evaluateWedgeAtEnd(
        bars: List<ZoneBarInput>,
        wedgeEndIdx: Int,
        lastIdx: Int,
        currentClose: Double,
        pivots: List<PivotPoint>,
        pivotWindow: Int
    ): NarrowingRangeSqueeze? {
        if (pivots.isEmpty()) return null
        val maxStartIdx = wedgeEndIdx - SQUEEZE_MIN_SESSIONS + 1
        if (maxStartIdx < 0) return null

        val allHighs = pivots.filter { it.isHigh }
        val allLows = pivots.filter { !it.isHigh }
        if (allHighs.size < 2 || allLows.size < 2) return null

        for (startIdx in 0..maxStartIdx) {
            val highs = allHighs.filter { it.barIndex >= startIdx + pivotWindow }
            val lows = allLows.filter { it.barIndex >= startIdx + pivotWindow }
            if (highs.size < 2 || lows.size < 2) continue

            // Avoid pulling an unrelated flat/trending prefix into the wedge start width.
            val firstPivotIdx = minOf(highs.first().barIndex, lows.first().barIndex)
            if (firstPivotIdx - startIdx > pivotWindow * 3 + 2) continue

            if (highs.last().price >= highs.first().price) continue
            if (lows.last().price <= lows.first().price) continue

            val upperFit = fitLinearRegression(highs) ?: continue
            val lowerFit = fitLinearRegression(lows) ?: continue
            if (!upperFit.slope.isFinite() || upperFit.slope >= 0.0) continue
            if (!lowerFit.slope.isFinite() || lowerFit.slope <= 0.0) continue

            val upperStart = upperFit.evaluate(startIdx)
            val lowerStart = lowerFit.evaluate(startIdx)
            val upperEnd = upperFit.evaluate(wedgeEndIdx)
            val lowerEnd = lowerFit.evaluate(wedgeEndIdx)

            if (!upperStart.isFinite() || !lowerStart.isFinite()) continue
            if (!upperEnd.isFinite() || !lowerEnd.isFinite()) continue
            if (upperStart <= 0.0 || lowerStart <= 0.0 || upperEnd <= 0.0 || lowerEnd <= 0.0) continue
            if (upperEnd < lowerEnd) continue

            val startingWidth = upperStart - lowerStart
            if (!startingWidth.isFinite() || startingWidth <= 0.0) continue

            val currentWidth = upperEnd - lowerEnd
            val contractionRatio = currentWidth / startingWidth
            if (!contractionRatio.isFinite() || contractionRatio > SQUEEZE_CONTRACTION_THRESHOLD) continue

            val sqLowEnd = minOf(lowerEnd, upperEnd)
            val sqHighEnd = maxOf(lowerEnd, upperEnd)
            val endClose = bars[wedgeEndIdx].close

            if (wedgeEndIdx == lastIdx) {
                if (currentClose < sqLowEnd || currentClose > sqHighEnd) continue
                val mid = (upperEnd + lowerEnd) / 2.0
                if (!mid.isFinite() || mid <= 0.0) continue
                return NarrowingRangeSqueeze(
                    isActive = true,
                    startDate = bars[startIdx].isoDate,
                    upperStart = upperStart,
                    upperNow = upperEnd,
                    lowerStart = lowerStart,
                    lowerNow = lowerEnd,
                    contractionRatio = contractionRatio,
                    breakoutDirection = null,
                    sessionsSinceBreakout = 0,
                    squeezeMidPrice = mid
                )
            } else {
                // Wedge must still contain price at wedgeEndIdx right before breakout at wedgeEndIdx + 1.
                if (endClose < sqLowEnd || endClose > sqHighEnd) continue

                val breakoutIdx = wedgeEndIdx + 1
                val sessionsSinceBreakout = lastIdx - breakoutIdx
                if (sessionsSinceBreakout !in 0..SQUEEZE_MAX_POST_BREAKOUT_SESSIONS) continue

                val upperAtBreak = upperFit.evaluate(breakoutIdx)
                val lowerAtBreak = lowerFit.evaluate(breakoutIdx)
                if (!upperAtBreak.isFinite() || !lowerAtBreak.isFinite()) continue

                val breakoutClose = bars[breakoutIdx].close
                val direction: String
                val brokenLine: Double
                when {
                    breakoutClose > upperAtBreak -> {
                        direction = "UP"
                        brokenLine = upperAtBreak
                    }
                    breakoutClose < lowerAtBreak -> {
                        direction = "DOWN"
                        brokenLine = lowerAtBreak
                    }
                    else -> continue
                }

                if (!brokenLine.isFinite() || brokenLine <= 0.0) continue
                val pctFromBrokenLine = abs(currentClose - brokenLine) / brokenLine
                if (!pctFromBrokenLine.isFinite() || pctFromBrokenLine > SQUEEZE_MAX_POST_BREAKOUT_DRIFT) {
                    continue
                }

                val mid = (upperEnd + lowerEnd) / 2.0
                if (!mid.isFinite() || mid <= 0.0) continue

                return NarrowingRangeSqueeze(
                    isActive = true,
                    startDate = bars[startIdx].isoDate,
                    upperStart = upperStart,
                    upperNow = upperEnd,
                    lowerStart = lowerStart,
                    lowerNow = lowerEnd,
                    contractionRatio = contractionRatio,
                    breakoutDirection = direction,
                    sessionsSinceBreakout = sessionsSinceBreakout,
                    squeezeMidPrice = mid
                )
            }
        }
        return null
    }

    private fun fitLinearRegression(points: List<PivotPoint>): LinearFit? {
        val k = points.size
        if (k < 2) return null
        var sumX = 0.0
        var sumY = 0.0
        for (p in points) {
            sumX += p.barIndex.toDouble()
            sumY += p.price
        }
        val meanX = sumX / k
        val meanY = sumY / k
        var denom = 0.0
        var numer = 0.0
        for (p in points) {
            val dx = p.barIndex.toDouble() - meanX
            val dy = p.price - meanY
            denom += dx * dx
            numer += dx * dy
        }
        if (!denom.isFinite() || denom <= 1e-12) return null
        val slope = numer / denom
        val intercept = meanY - slope * meanX
        if (!slope.isFinite() || !intercept.isFinite()) return null
        return LinearFit(slope = slope, intercept = intercept)
    }

    private companion object {
        const val MAX_LOOKBACK_BARS = 504
        const val MIN_BARS_REQUIRED = 5
        const val ATR_PERIOD = 14
        const val ATR_WILDER_MIN_BARS = 15
        const val TRADING_YEAR_BARS = 252
        const val POLARITY_LOOKBACK_SESSIONS = 42
        const val MAX_BANDS_PER_SIDE = 3
        const val SQUEEZE_MIN_SESSIONS = 20
        const val SQUEEZE_MAX_SESSIONS = 120
        const val SQUEEZE_CONTRACTION_THRESHOLD = 0.50
        const val SQUEEZE_MAX_POST_BREAKOUT_SESSIONS = 20
        const val SQUEEZE_MAX_POST_BREAKOUT_DRIFT = 0.20
    }
}
