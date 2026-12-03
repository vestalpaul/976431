package com.schwabquant.app.core.quant

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class SanitizableBar(
    val timestampMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long
)

data class SanitizedCandleResult<T>(
    val candles: List<T>,
    val sanitizedCount: Int
)

/**
 * Pure-JVM intraday candle sanitizer that detects and clamps isolated single-bar off-exchange
 * wick glitches and single-bar full-price print spikes while preserving genuine gaps and selloffs.
 */
object IntradayCandleSanitizer {

    private const val MIN_BARS_REQUIRED = 5
    private const val NEIGHBOR_RADIUS = 5
    private const val MIN_VALID_NEIGHBORS = 3
    private const val MIN_PCT_DEVIATION = 0.03
    private const val LOCAL_SCALE_MULTIPLIER = 8.0
    private const val NEIGHBOR_CONTINUITY_PCT = 0.015
    private const val MIN_WICK_PAD_PCT = 0.001
    private const val MIN_SAFE_PRICE = 0.0001

    fun sanitizeIntradayBars(bars: List<SanitizableBar>): SanitizedCandleResult<SanitizableBar> {
        if (bars.size < MIN_BARS_REQUIRED) {
            return SanitizedCandleResult(bars, 0)
        }

        val sanitized = bars.toMutableList()
        var sanitizedCount = 0

        for (i in bars.indices) {
            val bar = bars[i]
            if (!isFinitePositiveOhlc(bar)) continue

            val start = max(0, i - NEIGHBOR_RADIUS)
            val end = min(bars.lastIndex, i + NEIGHBOR_RADIUS)
            val neighbors = ArrayList<SanitizableBar>(end - start)
            for (j in start..end) {
                if (j == i) continue
                val candidate = bars[j]
                if (isFinitePositiveOhlc(candidate)) {
                    neighbors.add(candidate)
                }
            }
            if (neighbors.size < MIN_VALID_NEIGHBORS) continue

            val medianClose = median(neighbors.map { it.close })
            val medianRange = median(neighbors.map { (it.high - it.low).coerceAtLeast(0.0) })
            val madClose = median(neighbors.map { abs(it.close - medianClose) })
            val localScale = maxOf(medianRange, madClose)
            val maxDeviation = maxOf(MIN_PCT_DEVIATION * medianClose, LOCAL_SCALE_MULTIPLIER * localScale)
            if (!maxDeviation.isFinite() || maxDeviation <= 0.0) continue

            val prev = bars.getOrNull(i - 1)
            val next = bars.getOrNull(i + 1)

            val isBodyNormal = abs(bar.open - medianClose) <= maxDeviation &&
                abs(bar.close - medianClose) <= maxDeviation
            val neighborsNormal = (prev == null || isCloseNormal(prev, medianClose, maxDeviation)) &&
                (next == null || isCloseNormal(next, medianClose, maxDeviation))
            val hasOutlierWick = bar.low < medianClose - maxDeviation || bar.high > medianClose + maxDeviation

            if (isBodyNormal && neighborsNormal && hasOutlierWick) {
                val wickPad = maxOf(medianRange, MIN_WICK_PAD_PCT * medianClose)
                val bodyLow = minOf(bar.open, bar.close)
                val bodyHigh = maxOf(bar.open, bar.close)
                val newLow = if (bar.low < medianClose - maxDeviation) {
                    (bodyLow - wickPad).coerceAtLeast(MIN_SAFE_PRICE)
                } else {
                    bar.low
                }
                val newHigh = if (bar.high > medianClose + maxDeviation) {
                    bodyHigh + wickPad
                } else {
                    bar.high
                }
                val finalLow = minOf(newLow, bodyLow)
                val finalHigh = maxOf(newHigh, bodyHigh)
                if (finalLow != bar.low || finalHigh != bar.high) {
                    sanitized[i] = bar.copy(low = finalLow, high = finalHigh)
                    sanitizedCount++
                }
            } else if (
                prev != null &&
                next != null &&
                prev.close.isFinite() &&
                prev.close > 0.0 &&
                next.close.isFinite() &&
                next.close > 0.0 &&
                abs(bar.close - prev.close) > maxDeviation &&
                abs(bar.close - next.close) > maxDeviation &&
                abs(next.close - prev.close) <= NEIGHBOR_CONTINUITY_PCT * medianClose
            ) {
                val interpOpen = prev.close
                val interpClose = (prev.close + next.close) / 2.0
                val wickPad = maxOf(medianRange, MIN_WICK_PAD_PCT * medianClose)
                val interpHigh = maxOf(interpOpen, interpClose) + wickPad
                val interpLow = (minOf(interpOpen, interpClose) - wickPad).coerceAtLeast(MIN_SAFE_PRICE)
                val clamped = bar.copy(
                    open = interpOpen,
                    high = interpHigh,
                    low = interpLow,
                    close = interpClose
                )
                if (clamped != bar) {
                    sanitized[i] = clamped
                    sanitizedCount++
                }
            }
        }

        return if (sanitizedCount == 0) {
            SanitizedCandleResult(bars, 0)
        } else {
            SanitizedCandleResult(sanitized, sanitizedCount)
        }
    }

    fun sanitizeChartCandles(candles: List<ChartCandle>): SanitizedCandleResult<ChartCandle> {
        if (candles.size < MIN_BARS_REQUIRED) {
            return SanitizedCandleResult(candles, 0)
        }

        val bars = candles.map { candle ->
            SanitizableBar(
                timestampMs = candle.epochSeconds * 1000L,
                open = candle.open,
                high = candle.high,
                low = candle.low,
                close = candle.close,
                volume = candle.volume
            )
        }
        val result = sanitizeIntradayBars(bars)
        if (result.sanitizedCount == 0) {
            return SanitizedCandleResult(candles, 0)
        }

        val mapped = result.candles.mapIndexed { index, bar ->
            ChartCandle(
                epochSeconds = candles[index].epochSeconds,
                open = bar.open,
                high = bar.high,
                low = bar.low,
                close = bar.close,
                volume = bar.volume
            )
        }
        return SanitizedCandleResult(mapped, result.sanitizedCount)
    }

    private fun isFinitePositiveOhlc(bar: SanitizableBar): Boolean =
        bar.open.isFinite() && bar.open > 0.0 &&
            bar.high.isFinite() && bar.high > 0.0 &&
            bar.low.isFinite() && bar.low > 0.0 &&
            bar.close.isFinite() && bar.close > 0.0

    private fun isCloseNormal(
        bar: SanitizableBar,
        medianClose: Double,
        maxDeviation: Double
    ): Boolean = bar.close.isFinite() && bar.close > 0.0 && abs(bar.close - medianClose) <= maxDeviation

    private fun median(values: List<Double>): Double {
        val sorted = values.sorted()
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) {
            sorted[mid]
        } else {
            (sorted[mid - 1] + sorted[mid]) / 2.0
        }
    }
}
