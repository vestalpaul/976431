package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Deterministic offline OHLCV candle generator for every ChartTimeframe so Interactive Webull Charts
 * work seamlessly even without Schwab OAuth credentials.
 */
@Singleton
class DemoChartCandleProvider @Inject constructor(
    private val demoOptionChainProvider: DemoOptionChainProvider
) {

    constructor() : this(DemoOptionChainProvider())

    fun buildDemoCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        nowEpochMs: Long = DEFAULT_AS_OF_EPOCH_MS
    ): List<ChartCandle> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        if (SchwabSymbolNormalizer.isSignedInternalSymbol(displaySym)) {
            return buildSignedInternalDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                anchorEndEpochSeconds = null,
                minBars = 0
            )
        }
        if (SchwabSymbolNormalizer.isVixIndexSymbol(displaySym)) {
            return buildVixIndexDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                anchorEndEpochSeconds = null,
                minBars = 0
            )
        }
        val demoData = demoOptionChainProvider.buildDemoData(displaySym, nowEpochMs = nowEpochMs)
        val targetSpot = demoData.chain.underlyingPrice.coerceAtLeast(1.0)
        val atmIv = (demoData.chain.atm30DayIv ?: 0.25).coerceIn(0.12, 0.90)

        if (timeframe == ChartTimeframe.H1) {
            val thirtyMinBars = buildBaseSeries(
                symbol = displaySym,
                targetClose = targetSpot,
                annualIv = atmIv,
                count = 240,
                stepSeconds = 1_800L,
                isIntraday = true
            )
            return ChartTimeframeMapper.aggregateToHourlyCandles(thirtyMinBars)
        }

        val (count, stepSeconds) = when (timeframe) {
            ChartTimeframe.M1 -> 240 to 60L
            ChartTimeframe.M5 -> 240 to 300L
            ChartTimeframe.M15 -> 220 to 900L
            ChartTimeframe.M30 -> 200 to 1_800L
            ChartTimeframe.H1 -> 240 to 1_800L
            ChartTimeframe.D1 -> 756 to 86_400L
            ChartTimeframe.W1 -> 520 to 7L * 86_400L
            ChartTimeframe.MO1 -> 180 to 30L * 86_400L
        }

        return buildBaseSeries(
            symbol = displaySym,
            targetClose = targetSpot,
            annualIv = atmIv,
            count = count,
            stepSeconds = stepSeconds,
            isIntraday = timeframe.isIntraday
        )
    }

    /**
     * Generates deterministic demo candles aligned to [anchorEndEpochSeconds] with sufficient bar
     * depth ([minBars]) for multi-timeframe thinkScript warmup in offline Demo mode.
     */
    fun buildAlignedDemoCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        anchorEndEpochSeconds: Long? = null,
        minBars: Int = 0,
        nowEpochMs: Long = DEFAULT_AS_OF_EPOCH_MS
    ): List<ChartCandle> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        if (SchwabSymbolNormalizer.isSignedInternalSymbol(displaySym)) {
            return buildSignedInternalDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                anchorEndEpochSeconds = anchorEndEpochSeconds,
                minBars = minBars
            )
        }
        if (SchwabSymbolNormalizer.isVixIndexSymbol(displaySym)) {
            return buildVixIndexDemoCandles(
                symbol = displaySym,
                timeframe = timeframe,
                anchorEndEpochSeconds = anchorEndEpochSeconds,
                minBars = minBars
            )
        }
        val demoData = demoOptionChainProvider.buildDemoData(displaySym, nowEpochMs = nowEpochMs)
        val targetSpot = demoData.chain.underlyingPrice.coerceAtLeast(1.0)
        val atmIv = (demoData.chain.atm30DayIv ?: 0.25).coerceIn(0.12, 0.90)

        if (timeframe == ChartTimeframe.H1) {
            val thirtyMinBars = buildBaseSeries(
                symbol = displaySym,
                targetClose = targetSpot,
                annualIv = atmIv,
                count = maxOf(240, minBars * 2),
                stepSeconds = 1_800L,
                isIntraday = true,
                anchorEndEpochSeconds = anchorEndEpochSeconds
            )
            return ChartTimeframeMapper.aggregateToHourlyCandles(thirtyMinBars)
        }

        val (defaultCount, stepSeconds) = when (timeframe) {
            ChartTimeframe.M1 -> 240 to 60L
            ChartTimeframe.M5 -> 240 to 300L
            ChartTimeframe.M15 -> 220 to 900L
            ChartTimeframe.M30 -> 240 to 1_800L
            ChartTimeframe.H1 -> 240 to 1_800L
            ChartTimeframe.D1 -> 756 to 86_400L
            ChartTimeframe.W1 -> 520 to 7L * 86_400L
            ChartTimeframe.MO1 -> 180 to 30L * 86_400L
        }

        return buildBaseSeries(
            symbol = displaySym,
            targetClose = targetSpot,
            annualIv = atmIv,
            count = maxOf(defaultCount, minBars),
            stepSeconds = stepSeconds,
            isIntraday = timeframe.isIntraday,
            anchorEndEpochSeconds = anchorEndEpochSeconds
        )
    }

    /**
     * Generates 504 deterministic weekday daily bars (~2 trading years) for offline Shadow Mode
     * Stock Analyzer inspection.
     */
    fun buildTwoYearDailyDemoBars(
        symbol: String,
        nowEpochMs: Long = DEFAULT_AS_OF_EPOCH_MS
    ): List<ChartCandle> {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val demoData = demoOptionChainProvider.buildDemoData(displaySym, nowEpochMs = nowEpochMs)
        val targetSpot = demoData.chain.underlyingPrice.coerceAtLeast(1.0)
        val atmIv = (demoData.chain.atm30DayIv ?: 0.25).coerceIn(0.12, 0.90)
        val rawSeries = buildBaseSeries(
            symbol = displaySym,
            targetClose = targetSpot,
            annualIv = atmIv,
            count = TWO_YEAR_TRADING_BARS,
            stepSeconds = 86_400L,
            isIntraday = false
        )
        val nyZone = ZoneId.of("America/New_York")
        var endDate = Instant.ofEpochMilli(nowEpochMs).atZone(nyZone).toLocalDate()
        while (endDate.dayOfWeek == DayOfWeek.SATURDAY || endDate.dayOfWeek == DayOfWeek.SUNDAY) {
            endDate = endDate.minusDays(1)
        }
        val dates = ArrayList<LocalDate>(rawSeries.size)
        var cursor = endDate
        repeat(rawSeries.size) {
            dates.add(cursor)
            cursor = cursor.minusDays(1)
            while (cursor.dayOfWeek == DayOfWeek.SATURDAY || cursor.dayOfWeek == DayOfWeek.SUNDAY) {
                cursor = cursor.minusDays(1)
            }
        }
        dates.reverse()
        return rawSeries.mapIndexed { idx, bar ->
            val closeEpoch = dates[idx].atTime(16, 0).atZone(nyZone).toEpochSecond()
            bar.copy(epochSeconds = closeEpoch)
        }
    }

    private fun buildBaseSeries(
        symbol: String,
        targetClose: Double,
        annualIv: Double,
        count: Int,
        stepSeconds: Long,
        isIntraday: Boolean,
        anchorEndEpochSeconds: Long? = null
    ): List<ChartCandle> {
        val seed = abs(symbol.hashCode()) % 97
        val closes = DoubleArray(count)
        val barSigma = if (isIntraday) {
            annualIv / kotlin.math.sqrt(252.0 * 78.0) * kotlin.math.sqrt(stepSeconds / 300.0)
        } else {
            annualIv / kotlin.math.sqrt(252.0) * kotlin.math.sqrt(stepSeconds / 86_400.0)
        }.coerceIn(0.0008, 0.035)

        closes[count - 1] = targetClose
        for (i in (count - 2) downTo 0) {
            val wave = sin((i + seed) * 0.19) * 0.85 + sin((i * 0.045) + seed) * 0.55 + 0.04
            val ret = barSigma * wave
            closes[i] = (closes[i + 1] / (1.0 + ret)).coerceAtLeast(1.0)
        }

        val nyZone = ZoneId.of("America/New_York")
        val anchorEnd = anchorEndEpochSeconds ?: ZonedDateTime.of(2026, 11, 19, 16, 0, 0, 0, nyZone)
            .toEpochSecond()
        val anchorDayOpen = Instant.ofEpochSecond(anchorEnd).atZone(nyZone)
            .toLocalDate()
            .atTime(9, 30)
            .atZone(nyZone)
        val barsPerDay = (6.5 * 3600 / stepSeconds).toInt().coerceAtLeast(1)
        val totalDays = ((count - 1) / barsPerDay) + 1
        val candles = ArrayList<ChartCandle>(count)
        for (i in 0 until count) {
            val c = round2(closes[i])
            val prev = if (i == 0) round2(c * (1.0 - barSigma * 0.25)) else candles[i - 1].close
            val open = prev
            val wickPad = max(0.01, round2(c * barSigma * (0.65 + (abs(sin(i + seed * 1.1)) * 0.7))))
            val high = round2(max(open, c) + wickPad)
            val low = max(0.01, round2(min(open, c) - wickPad))
            val volBase = if (isIntraday) 45_000L else 3_200_000L
            val volWave = (1.0 + abs(sin((i + seed) * 0.37)) * 1.6)
            val vol = (volBase * volWave).toLong().coerceAtLeast(1_000L)
            val epochSeconds = if (isIntraday) {
                val tradingDayIdx = i / barsPerDay
                val intraSlot = i % barsPerDay
                val daysBack = (totalDays - 1 - tradingDayIdx).toLong()
                val dayStart = anchorDayOpen.minusDays(daysBack).toEpochSecond()
                dayStart + intraSlot * stepSeconds
            } else {
                anchorEnd - ((count - 1 - i) * stepSeconds)
            }
            val safeEpoch = if (candles.isNotEmpty() && epochSeconds <= candles.last().epochSeconds) {
                candles.last().epochSeconds + stepSeconds
            } else {
                epochSeconds
            }
            candles.add(
                ChartCandle(
                    epochSeconds = safeEpoch,
                    open = open,
                    high = maxOf(high, open, c),
                    low = minOf(low, open, c),
                    close = c,
                    volume = vol
                )
            )
        }
        return candles
    }

    private fun buildSignedInternalDemoCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        anchorEndEpochSeconds: Long?,
        minBars: Int
    ): List<ChartCandle> {
        if (timeframe == ChartTimeframe.H1) {
            val thirtyMinCount = maxOf(240, minBars * 2 + 2)
            val thirtyMinBars = buildSignedInternalSeries(
                symbol = symbol,
                timeframe = ChartTimeframe.M30,
                count = thirtyMinCount,
                anchorEndEpochSeconds = anchorEndEpochSeconds
            )
            return ChartTimeframeMapper.aggregateToHourlyCandles(thirtyMinBars)
        }
        val count = maxOf(defaultCountForTimeframe(timeframe), minBars)
        return buildSignedInternalSeries(
            symbol = symbol,
            timeframe = timeframe,
            count = count,
            anchorEndEpochSeconds = anchorEndEpochSeconds
        )
    }

    private fun buildVixIndexDemoCandles(
        symbol: String,
        timeframe: ChartTimeframe,
        anchorEndEpochSeconds: Long?,
        minBars: Int
    ): List<ChartCandle> {
        if (timeframe == ChartTimeframe.H1) {
            val thirtyMinCount = maxOf(240, minBars * 2 + 2)
            val thirtyMinBars = buildVixIndexSeries(
                symbol = symbol,
                timeframe = ChartTimeframe.M30,
                count = thirtyMinCount,
                anchorEndEpochSeconds = anchorEndEpochSeconds
            )
            return ChartTimeframeMapper.aggregateToHourlyCandles(thirtyMinBars)
        }
        val count = maxOf(defaultCountForTimeframe(timeframe), minBars)
        return buildVixIndexSeries(
            symbol = symbol,
            timeframe = timeframe,
            count = count,
            anchorEndEpochSeconds = anchorEndEpochSeconds
        )
    }

    private fun buildSignedInternalSeries(
        symbol: String,
        timeframe: ChartTimeframe,
        count: Int,
        anchorEndEpochSeconds: Long?
    ): List<ChartCandle> {
        val epochs = buildRthWeekdayTimestamps(
            timeframe = timeframe,
            count = count,
            anchorEndEpochSeconds = anchorEndEpochSeconds
        )
        val phaseOffset = (abs(symbol.hashCode()) % 17) * 0.13
        val candles = ArrayList<ChartCandle>(count)
        for (i in 0 until count) {
            val t = i * 0.24 + phaseOffset
            val rawClose = 35.0 + 490.0 * sin(t) + 55.0 * sin(t * 2.3 + 0.5)
            val close = round2(rawClose.coerceIn(-520.0, 585.0))
            val open = if (i == 0) {
                round2((rawClose - 25.0).coerceIn(-520.0, 585.0))
            } else {
                candles[i - 1].close
            }
            val wickPad = round2(18.0 + 17.0 * abs(sin(i * 0.71 + phaseOffset)))
            val high = round2((max(open, close) + wickPad).coerceAtMost(620.0))
            val low = round2((min(open, close) - wickPad).coerceAtLeast(-550.0))
            candles.add(
                ChartCandle(
                    epochSeconds = epochs[i],
                    open = open,
                    high = maxOf(high, open, close),
                    low = minOf(low, open, close),
                    close = close,
                    volume = 0L
                )
            )
        }
        return candles
    }

    private fun buildVixIndexSeries(
        symbol: String,
        timeframe: ChartTimeframe,
        count: Int,
        anchorEndEpochSeconds: Long?
    ): List<ChartCandle> {
        val epochs = buildRthWeekdayTimestamps(
            timeframe = timeframe,
            count = count,
            anchorEndEpochSeconds = anchorEndEpochSeconds
        )
        val phaseOffset = (abs(symbol.hashCode()) % 17) * 0.19
        val candles = ArrayList<ChartCandle>(count)
        for (i in 0 until count) {
            val rawClose = 18.75 + 2.25 * sin(i * 0.14 + phaseOffset) + 0.55 * sin(i * 0.37 + phaseOffset * 0.7)
            val close = round2(rawClose.coerceIn(15.80, 21.70))
            val open = if (i == 0) {
                round2((rawClose - 0.12).coerceIn(15.80, 21.70))
            } else {
                candles[i - 1].close
            }
            val wickPad = round2(0.08 + 0.18 * abs(sin(i * 0.63 + phaseOffset)))
            val high = round2((max(open, close) + wickPad).coerceAtMost(22.0))
            val low = round2((min(open, close) - wickPad).coerceAtLeast(15.5))
            candles.add(
                ChartCandle(
                    epochSeconds = epochs[i],
                    open = open,
                    high = maxOf(high, open, close),
                    low = minOf(low, open, close),
                    close = close,
                    volume = 0L
                )
            )
        }
        return candles
    }

    private fun buildRthWeekdayTimestamps(
        timeframe: ChartTimeframe,
        count: Int,
        anchorEndEpochSeconds: Long?
    ): LongArray {
        val nyZone = ChartTimeframeMapper.NEW_YORK_ZONE
        val anchorZdt = if (anchorEndEpochSeconds != null) {
            Instant.ofEpochSecond(anchorEndEpochSeconds).atZone(nyZone)
        } else {
            ZonedDateTime.of(2026, 11, 19, 16, 0, 0, 0, nyZone)
        }
        val epochs = LongArray(count)
        if (timeframe.isIntraday) {
            val stepSeconds = when (timeframe) {
                ChartTimeframe.M1 -> 60L
                ChartTimeframe.M5 -> 300L
                ChartTimeframe.M15 -> 900L
                ChartTimeframe.M30, ChartTimeframe.H1 -> 1_800L
                else -> 300L
            }
            val barsPerDay = (RTH_DURATION_SECONDS / stepSeconds).toInt().coerceAtLeast(1)
            var currentDate = anchorZdt.toLocalDate()
            var lastSlot: Int
            if (isWeekend(currentDate)) {
                currentDate = rollBackToWeekday(currentDate)
                lastSlot = barsPerDay - 1
            } else {
                val dayOpenEpoch = currentDate.atTime(9, 30).atZone(nyZone).toEpochSecond()
                val anchorEpoch = anchorZdt.toEpochSecond()
                if (anchorEpoch < dayOpenEpoch) {
                    currentDate = previousWeekday(currentDate)
                    lastSlot = barsPerDay - 1
                } else {
                    lastSlot = ((anchorEpoch - dayOpenEpoch) / stepSeconds).toInt().coerceIn(0, barsPerDay - 1)
                }
            }
            var currentDayOpen = currentDate.atTime(9, 30).atZone(nyZone).toEpochSecond()
            var slot = lastSlot
            for (idx in (count - 1) downTo 0) {
                epochs[idx] = currentDayOpen + slot * stepSeconds
                slot--
                if (slot < 0) {
                    currentDate = previousWeekday(currentDate)
                    currentDayOpen = currentDate.atTime(9, 30).atZone(nyZone).toEpochSecond()
                    slot = barsPerDay - 1
                }
            }
            return epochs
        }

        var cursor = rollBackToWeekday(anchorZdt.toLocalDate())
        for (idx in (count - 1) downTo 0) {
            epochs[idx] = cursor.atTime(16, 0).atZone(nyZone).toEpochSecond()
            cursor = when (timeframe) {
                ChartTimeframe.D1 -> previousWeekday(cursor)
                ChartTimeframe.W1 -> rollBackToWeekday(cursor.minusWeeks(1))
                ChartTimeframe.MO1 -> rollBackToWeekday(cursor.minusMonths(1))
                else -> previousWeekday(cursor)
            }
        }
        return epochs
    }

    private fun defaultCountForTimeframe(timeframe: ChartTimeframe): Int = when (timeframe) {
        ChartTimeframe.M1 -> 240
        ChartTimeframe.M5 -> 240
        ChartTimeframe.M15 -> 220
        ChartTimeframe.M30 -> 200
        ChartTimeframe.H1 -> 240
        ChartTimeframe.D1 -> 756
        ChartTimeframe.W1 -> 520
        ChartTimeframe.MO1 -> 180
    }

    private fun isWeekend(date: LocalDate): Boolean =
        date.dayOfWeek == DayOfWeek.SATURDAY || date.dayOfWeek == DayOfWeek.SUNDAY

    private fun rollBackToWeekday(date: LocalDate): LocalDate {
        var cursor = date
        while (isWeekend(cursor)) {
            cursor = cursor.minusDays(1)
        }
        return cursor
    }

    private fun previousWeekday(date: LocalDate): LocalDate =
        rollBackToWeekday(date.minusDays(1))

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0

    companion object {
        private const val DEFAULT_AS_OF_EPOCH_MS = 1_795_120_000_000L
        private const val TWO_YEAR_TRADING_BARS = 504
        private const val RTH_DURATION_SECONDS = 23_400L
    }
}
