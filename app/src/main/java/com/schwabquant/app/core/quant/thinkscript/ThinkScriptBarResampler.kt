package com.schwabquant.app.core.quant.thinkscript

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Pure-JVM, `America/New_York`-locked OHLCV resampler and enclosing-bar projector.
 *
 * Intraday higher-timeframe buckets (`1h`, `2h`, `4h`, and sub-hour intervals) are anchored to
 * `09:30 America/New_York` (RTH open) rather than raw UTC epoch boundaries so bar boundaries
 * match Desktop thinkorswim.
 */
internal object ThinkScriptBarResampler {

    val NY_ZONE: ZoneId = ZoneId.of("America/New_York")
    private val RTH_OPEN_TIME: LocalTime = LocalTime.of(9, 30, 0)

    internal fun zoneForSeries(epochMs: Long, seriesPeriodMs: Long): ZoneId =
        if (seriesPeriodMs >= ThinkScriptEnums.DAY_MS && epochMs % ThinkScriptEnums.DAY_MS == 0L) {
            ZoneOffset.UTC
        } else {
            NY_ZONE
        }

    fun resample(source: BarSeriesData, targetPeriodMs: Long): BarSeriesData {
        if (source.size == 0) {
            return BarSeriesData(
                timestampsMs = LongArray(0),
                opens = DoubleArray(0),
                highs = DoubleArray(0),
                lows = DoubleArray(0),
                closes = DoubleArray(0),
                volumes = DoubleArray(0),
                aggregationPeriodMs = targetPeriodMs
            )
        }
        if (targetPeriodMs <= source.aggregationPeriodMs && targetPeriodMs > 0L) {
            return BarSeriesData(
                timestampsMs = source.timestampsMs.copyOf(),
                opens = source.opens.copyOf(),
                highs = source.highs.copyOf(),
                lows = source.lows.copyOf(),
                closes = source.closes.copyOf(),
                volumes = source.volumes.copyOf(),
                aggregationPeriodMs = targetPeriodMs
            )
        }

        val n = source.size
        val sourcePeriodMs = source.aggregationPeriodMs
        val bucketStartMs = LongArray(n)
        when (targetPeriodMs) {
            ThinkScriptEnums.TWO_DAYS_MS -> assignMultiDayBuckets(source.timestampsMs, 2, bucketStartMs, sourcePeriodMs)
            ThinkScriptEnums.THREE_DAYS_MS -> assignMultiDayBuckets(source.timestampsMs, 3, bucketStartMs, sourcePeriodMs)
            ThinkScriptEnums.FOUR_DAYS_MS -> assignMultiDayBuckets(source.timestampsMs, 4, bucketStartMs, sourcePeriodMs)
            else -> {
                for (i in 0 until n) {
                    bucketStartMs[i] = computeBucketStartMs(source.timestampsMs[i], targetPeriodMs, sourcePeriodMs)
                }
            }
        }

        // Source is expected chronologically ordered, but use LinkedHashMap to handle any duplicate/unsorted edges cleanly.
        val bucketIndices = LinkedHashMap<Long, MutableList<Int>>()
        for (i in 0 until n) {
            bucketIndices.getOrPut(bucketStartMs[i]) { mutableListOf() }.add(i)
        }

        val sortedBuckets = bucketIndices.entries.sortedBy { it.key }
        val outCount = sortedBuckets.size
        val outTs = LongArray(outCount)
        val outO = DoubleArray(outCount)
        val outH = DoubleArray(outCount)
        val outL = DoubleArray(outCount)
        val outC = DoubleArray(outCount)
        val outV = DoubleArray(outCount)

        for ((bIdx, entry) in sortedBuckets.withIndex()) {
            val indices = entry.value
            val firstIdx = indices.first()
            val lastIdx = indices.last()
            var open = source.opens[firstIdx]
            var close = source.closes[lastIdx]
            var high = Double.NEGATIVE_INFINITY
            var low = Double.POSITIVE_INFINITY
            var vol = 0.0
            for (idx in indices) {
                val h = source.highs[idx]
                val l = source.lows[idx]
                val v = source.volumes[idx]
                if (h.isFinite() && h > high) high = h
                if (l.isFinite() && l < low) low = l
                if (v.isFinite() && v > 0.0) vol += v
                if (!open.isFinite() && source.opens[idx].isFinite()) open = source.opens[idx]
                if (source.closes[idx].isFinite()) close = source.closes[idx]
            }
            if (open.isFinite()) {
                if (!high.isFinite() || open > high) high = open
                if (!low.isFinite() || open < low) low = open
            }
            if (close.isFinite()) {
                if (!high.isFinite() || close > high) high = close
                if (!low.isFinite() || close < low) low = close
            }
            outTs[bIdx] = entry.key
            outO[bIdx] = open
            outH[bIdx] = if (high.isFinite()) high else Double.NaN
            outL[bIdx] = if (low.isFinite()) low else Double.NaN
            outC[bIdx] = close
            outV[bIdx] = vol
        }

        return BarSeriesData(
            timestampsMs = outTs,
            opens = outO,
            highs = outH,
            lows = outL,
            closes = outC,
            volumes = outV,
            aggregationPeriodMs = targetPeriodMs
        )
    }

    /**
     * Projects secondary bar values onto primary timestamps via enclosing-bar alignment
     * (never looking ahead to future secondary bars).
     */
    fun projectSecondaryToPrimary(
        secondaryTimestampsMs: LongArray,
        secondaryValues: DoubleArray,
        primaryTimestampsMs: LongArray,
        secondaryPeriodMs: Long,
        primaryPeriodMs: Long = ThinkScriptEnums.MIN_MS
    ): DoubleArray {
        val priSize = primaryTimestampsMs.size
        val secSize = minOf(secondaryTimestampsMs.size, secondaryValues.size)
        val out = DoubleArray(priSize) { Double.NaN }
        if (priSize == 0 || secSize == 0) return out

        if (secondaryPeriodMs >= ThinkScriptEnums.DAY_MS) {
            val secKeys = LongArray(secSize) { i ->
                calendarProjectionKey(secondaryTimestampsMs[i], secondaryPeriodMs, secondaryPeriodMs)
            }
            val priKeys = LongArray(priSize) { i ->
                calendarProjectionKey(primaryTimestampsMs[i], secondaryPeriodMs, primaryPeriodMs)
            }
            var secPtr = -1
            for (i in 0 until priSize) {
                val pKey = priKeys[i]
                while (secPtr + 1 < secSize && secKeys[secPtr + 1] <= pKey) {
                    secPtr++
                }
                if (secPtr >= 0) {
                    out[i] = secondaryValues[secPtr]
                }
            }
        } else {
            var secPtr = -1
            for (i in 0 until priSize) {
                val pTs = primaryTimestampsMs[i]
                while (secPtr + 1 < secSize && secondaryTimestampsMs[secPtr + 1] <= pTs) {
                    secPtr++
                }
                if (secPtr >= 0) {
                    out[i] = secondaryValues[secPtr]
                }
            }
        }
        return out
    }

    fun computeBucketStartMs(
        epochMs: Long,
        periodMs: Long,
        sourcePeriodMs: Long = periodMs
    ): Long {
        if (periodMs < ThinkScriptEnums.DAY_MS) {
            val zdt = Instant.ofEpochMilli(epochMs).atZone(NY_ZONE)
            val rthOpenMs = ZonedDateTime.of(zdt.toLocalDate(), RTH_OPEN_TIME, NY_ZONE)
                .toInstant()
                .toEpochMilli()
            val diff = epochMs - rthOpenMs
            val bucketIdx = Math.floorDiv(diff, periodMs)
            return rthOpenMs + bucketIdx * periodMs
        }
        val zone = zoneForSeries(epochMs, sourcePeriodMs)
        val zdt = Instant.ofEpochMilli(epochMs).atZone(zone)
        return when {
            periodMs == ThinkScriptEnums.DAY_MS ->
                zdt.toLocalDate().atStartOfDay(zone).toInstant().toEpochMilli()
            periodMs == ThinkScriptEnums.WEEK_MS ->
                zdt.toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                    .atStartOfDay(zone).toInstant().toEpochMilli()
            periodMs == ThinkScriptEnums.MONTH_MS || periodMs == ThinkScriptEnums.OPT_EXP_MS ->
                zdt.toLocalDate().withDayOfMonth(1)
                    .atStartOfDay(zone).toInstant().toEpochMilli()
            periodMs == ThinkScriptEnums.QUARTER_MS -> {
                val qMonth = ((zdt.monthValue - 1) / 3) * 3 + 1
                zdt.toLocalDate().withMonth(qMonth).withDayOfMonth(1)
                    .atStartOfDay(zone).toInstant().toEpochMilli()
            }
            periodMs == ThinkScriptEnums.YEAR_MS ->
                zdt.toLocalDate().withDayOfYear(1)
                    .atStartOfDay(zone).toInstant().toEpochMilli()
            else -> {
                val days = (periodMs / ThinkScriptEnums.DAY_MS).coerceAtLeast(1L)
                val epochDay = zdt.toLocalDate().toEpochDay()
                val bucketDay = Math.floorDiv(epochDay, days) * days
                java.time.LocalDate.ofEpochDay(bucketDay).atStartOfDay(zone).toInstant().toEpochMilli()
            }
        }
    }

    private fun assignMultiDayBuckets(
        timestampsMs: LongArray,
        dayGroupSize: Int,
        outBucketStartMs: LongArray,
        sourcePeriodMs: Long
    ) {
        var currentDay = Long.MIN_VALUE
        var distinctDayCount = 0
        var groupStartMs = 0L
        for (i in timestampsMs.indices) {
            val zone = zoneForSeries(timestampsMs[i], sourcePeriodMs)
            val localDate = Instant.ofEpochMilli(timestampsMs[i]).atZone(zone).toLocalDate()
            val epochDay = localDate.toEpochDay()
            if (epochDay != currentDay) {
                currentDay = epochDay
                if (distinctDayCount % dayGroupSize == 0) {
                    groupStartMs = localDate.atStartOfDay(zone).toInstant().toEpochMilli()
                }
                distinctDayCount++
            }
            outBucketStartMs[i] = groupStartMs
        }
    }

    private fun calendarProjectionKey(
        epochMs: Long,
        targetBucketPeriodMs: Long,
        sourceSeriesPeriodMs: Long
    ): Long {
        val zone = zoneForSeries(epochMs, sourceSeriesPeriodMs)
        val date = Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate()
        return when (targetBucketPeriodMs) {
            ThinkScriptEnums.WEEK_MS -> date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).toEpochDay()
            ThinkScriptEnums.MONTH_MS, ThinkScriptEnums.OPT_EXP_MS ->
                date.year.toLong() * 12L + (date.monthValue - 1).toLong()
            ThinkScriptEnums.QUARTER_MS ->
                date.year.toLong() * 4L + ((date.monthValue - 1) / 3).toLong()
            ThinkScriptEnums.YEAR_MS ->
                date.year.toLong()
            else -> date.toEpochDay()
        }
    }
}
