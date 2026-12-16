package com.schwabquant.app.core.quant.thinkscript

import java.util.Locale

internal data class SecondarySeriesKey(
    val symbol: String?,
    val periodMs: Long,
    val priceType: ThinkScriptPriceType = ThinkScriptPriceType.LAST
) {
    companion object {
        fun normalize(
            symbol: String?,
            periodMs: Long,
            priceType: ThinkScriptPriceType = ThinkScriptPriceType.LAST
        ): SecondarySeriesKey = SecondarySeriesKey(
            symbol = symbol?.trim()?.takeIf { it.isNotEmpty() }?.uppercase(Locale.ROOT),
            periodMs = periodMs,
            priceType = priceType
        )
    }
}

internal sealed interface AggregationContext {
    data object Primary : AggregationContext
    data class Secondary(val key: SecondarySeriesKey) : AggregationContext
}

class BarSeriesData(
    val timestampsMs: LongArray,
    val opens: DoubleArray,
    val highs: DoubleArray,
    val lows: DoubleArray,
    val closes: DoubleArray,
    val volumes: DoubleArray,
    val aggregationPeriodMs: Long
) {
    val size: Int
        get() = timestampsMs.size

    /**
     * Retains at most [maxWarmupBarsBeforeStart] bars prior to [evalStartMs] plus all bars at or
     * after [evalStartMs], keeping all six OHLCV+timestamp arrays aligned.
     */
    fun trimForWarmup(
        evalStartMs: Long,
        maxWarmupBarsBeforeStart: Int
    ): BarSeriesData {
        if (maxWarmupBarsBeforeStart < 0 || size <= maxWarmupBarsBeforeStart || evalStartMs == Long.MIN_VALUE) {
            return this
        }
        var startIdx = 0
        while (startIdx < size && timestampsMs[startIdx] < evalStartMs) {
            startIdx++
        }
        val sliceFrom = (startIdx - maxWarmupBarsBeforeStart).coerceAtLeast(0)
        if (sliceFrom <= 0) return this
        return BarSeriesData(
            timestampsMs = timestampsMs.copyOfRange(sliceFrom, size),
            opens = opens.copyOfRange(sliceFrom, size),
            highs = highs.copyOfRange(sliceFrom, size),
            lows = lows.copyOfRange(sliceFrom, size),
            closes = closes.copyOfRange(sliceFrom, size),
            volumes = volumes.copyOfRange(sliceFrom, size),
            aggregationPeriodMs = aggregationPeriodMs
        )
    }

    companion object {
        fun fromThinkScriptBars(
            bars: List<ThinkScriptBar>,
            aggregationPeriodMs: Long
        ): BarSeriesData {
            val n = bars.size
            val timestamps = LongArray(n)
            val opens = DoubleArray(n)
            val highs = DoubleArray(n)
            val lows = DoubleArray(n)
            val closes = DoubleArray(n)
            val volumes = DoubleArray(n)
            for (i in 0 until n) {
                val b = bars[i]
                timestamps[i] = b.epochSeconds * 1_000L
                opens[i] = b.open
                highs[i] = b.high
                lows[i] = b.low
                closes[i] = b.close
                volumes[i] = b.volume.toDouble()
            }
            return BarSeriesData(
                timestampsMs = timestamps,
                opens = opens,
                highs = highs,
                lows = lows,
                closes = closes,
                volumes = volumes,
                aggregationPeriodMs = aggregationPeriodMs
            )
        }

        fun inferPeriodMs(bars: List<ThinkScriptBar>, isIntraday: Boolean): Long {
            if (bars.size >= 2) {
                var minDiffSec = Long.MAX_VALUE
                for (i in 1 until minOf(bars.size, 32)) {
                    val diff = bars[i].epochSeconds - bars[i - 1].epochSeconds
                    if (diff > 0L && diff < minDiffSec) {
                        minDiffSec = diff
                    }
                }
                if (minDiffSec != Long.MAX_VALUE) {
                    val diffMs = minDiffSec * 1_000L
                    return when {
                        diffMs <= ThinkScriptEnums.MIN_MS -> ThinkScriptEnums.MIN_MS
                        diffMs <= ThinkScriptEnums.TWO_MIN_MS -> ThinkScriptEnums.TWO_MIN_MS
                        diffMs <= ThinkScriptEnums.THREE_MIN_MS -> ThinkScriptEnums.THREE_MIN_MS
                        diffMs <= ThinkScriptEnums.FOUR_MIN_MS -> ThinkScriptEnums.FOUR_MIN_MS
                        diffMs <= ThinkScriptEnums.FIVE_MIN_MS -> ThinkScriptEnums.FIVE_MIN_MS
                        diffMs <= ThinkScriptEnums.TEN_MIN_MS -> ThinkScriptEnums.TEN_MIN_MS
                        diffMs <= ThinkScriptEnums.FIFTEEN_MIN_MS -> ThinkScriptEnums.FIFTEEN_MIN_MS
                        diffMs <= ThinkScriptEnums.TWENTY_MIN_MS -> ThinkScriptEnums.TWENTY_MIN_MS
                        diffMs <= ThinkScriptEnums.THIRTY_MIN_MS -> ThinkScriptEnums.THIRTY_MIN_MS
                        diffMs <= ThinkScriptEnums.HOUR_MS -> ThinkScriptEnums.HOUR_MS
                        diffMs <= ThinkScriptEnums.TWO_HOURS_MS -> ThinkScriptEnums.TWO_HOURS_MS
                        diffMs <= ThinkScriptEnums.FOUR_HOURS_MS -> ThinkScriptEnums.FOUR_HOURS_MS
                        diffMs < 20L * 3_600_000L -> if (isIntraday) ThinkScriptEnums.FOUR_HOURS_MS else ThinkScriptEnums.DAY_MS
                        diffMs <= ThinkScriptEnums.DAY_MS -> ThinkScriptEnums.DAY_MS
                        diffMs <= ThinkScriptEnums.TWO_DAYS_MS -> ThinkScriptEnums.TWO_DAYS_MS
                        diffMs <= ThinkScriptEnums.THREE_DAYS_MS -> ThinkScriptEnums.THREE_DAYS_MS
                        diffMs <= ThinkScriptEnums.WEEK_MS -> ThinkScriptEnums.WEEK_MS
                        else -> ThinkScriptEnums.MONTH_MS
                    }
                }
            }
            return if (isIntraday) ThinkScriptEnums.MIN_MS else ThinkScriptEnums.DAY_MS
        }
    }
}

class MultiTimeframeBarContext internal constructor(
    val symbol: String,
    val primary: BarSeriesData,
    val isIntraday: Boolean,
    internal val secondarySeries: Map<SecondarySeriesKey, BarSeriesData> = emptyMap(),
    val tickSize: Double = 0.01,
    val tickValue: Double = 0.01
) {
    constructor(
        symbol: String,
        primary: BarSeriesData,
        isIntraday: Boolean,
        tickSize: Double = 0.01,
        tickValue: Double = 0.01
    ) : this(
        symbol = symbol,
        primary = primary,
        isIntraday = isIntraday,
        secondarySeries = emptyMap(),
        tickSize = tickSize,
        tickValue = tickValue
    )
}
