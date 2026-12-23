package com.schwabquant.app.core.quant.shortdte

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.Month
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-JVM NYSE holiday-aware trading calendar pinned strictly to America/New_York.
 * Covers all regular NYSE market closures (New Year's Day, MLK Day, Presidents' Day,
 * Good Friday, Memorial Day, Juneteenth, Independence Day, Labor Day, Thanksgiving, Christmas)
 * with NYSE Rule 7.2 weekend-observed adjustments.
 */
object ShortDteTradingCalendar {

    val NEW_YORK_ZONE: ZoneId = ZoneId.of("America/New_York")
    val RTH_OPEN: LocalTime = LocalTime.of(9, 30, 0)
    val RTH_CLOSE: LocalTime = LocalTime.of(16, 0, 0)

    const val TRADING_DAYS_PER_YEAR: Double = 252.0
    const val RTH_OPEN_MINUTES: Double = 9.5 * 60.0
    const val RTH_CLOSE_MINUTES: Double = 16.0 * 60.0
    const val RTH_MINUTES_PER_DAY: Double = 390.0

    private val holidayCache = ConcurrentHashMap<Int, Set<LocalDate>>()

    fun nyseHolidays(year: Int): Set<LocalDate> =
        holidayCache.computeIfAbsent(year) { computeNyseHolidays(it) }

    fun isTradingDay(date: LocalDate): Boolean {
        val dow = date.dayOfWeek
        if (dow == DayOfWeek.SATURDAY || dow == DayOfWeek.SUNDAY) return false
        return !nyseHolidays(date.year).contains(date)
    }

    /**
     * Counts strictly positive NYSE trading sessions from [asOfDate] (exclusive) to
     * [expirationDate] (inclusive).
     * - Returns -1 if [expirationDate] is before [asOfDate].
     * - Returns 0 if [expirationDate] == [asOfDate].
     * - Friday -> Monday = 1; Friday -> Tuesday after a Monday NYSE holiday = 1.
     */
    fun tradingSessionDte(asOfDate: LocalDate, expirationDate: LocalDate): Int {
        if (expirationDate.isBefore(asOfDate)) return -1
        if (expirationDate == asOfDate) return 0
        var count = 0
        var cursor = asOfDate.plusDays(1)
        while (!cursor.isAfter(expirationDate)) {
            if (isTradingDay(cursor)) {
                count++
            }
            cursor = cursor.plusDays(1)
        }
        return count
    }

    /**
     * Advances [startDate] forward by [tradingDays] NYSE trading sessions.
     */
    fun addTradingDays(startDate: LocalDate, tradingDays: Int): LocalDate {
        require(tradingDays >= 0) { "tradingDays must be >= 0, got $tradingDays" }
        var remaining = tradingDays
        var cursor = startDate
        while (remaining > 0) {
            cursor = cursor.plusDays(1)
            if (isTradingDay(cursor)) {
                remaining--
            }
        }
        return cursor
    }

    /**
     * Continuous remaining RTH trading days until 16:00 ET on [expirationDate].
     */
    fun tradingDaysToExpiry(asOfEpochSeconds: Long, expirationDate: LocalDate): Double {
        val zdt = toEtZonedDateTime(asOfEpochSeconds)
        val curDate = zdt.toLocalDate()
        if (curDate.isAfter(expirationDate)) return 0.0

        val minuteOfDay = minuteOfDay(zdt)
        val todayRem = if (isTradingDay(curDate)) {
            when {
                minuteOfDay <= RTH_OPEN_MINUTES -> 1.0
                minuteOfDay >= RTH_CLOSE_MINUTES -> 0.0
                else -> (RTH_CLOSE_MINUTES - minuteOfDay) / RTH_MINUTES_PER_DAY
            }
        } else {
            0.0
        }

        if (curDate == expirationDate) return todayRem

        var futureSessions = 0
        var cursor = curDate.plusDays(1)
        while (!cursor.isAfter(expirationDate)) {
            if (isTradingDay(cursor)) {
                futureSessions++
            }
            cursor = cursor.plusDays(1)
        }
        return todayRem + futureSessions.toDouble()
    }

    /**
     * Counts elapsed RTH minutes strictly within [09:30, 16:00) America/New_York on NYSE trading days.
     */
    fun rthMinutesBetween(startEpochSeconds: Long, endEpochSeconds: Long): Double {
        if (endEpochSeconds <= startEpochSeconds) return 0.0

        val startZdt = toEtZonedDateTime(startEpochSeconds)
        val endZdt = toEtZonedDateTime(endEpochSeconds)
        val startDate = startZdt.toLocalDate()
        val endDate = endZdt.toLocalDate()

        if (startDate == endDate) {
            if (!isTradingDay(startDate)) return 0.0
            val lo = max(RTH_OPEN_MINUTES, minuteOfDay(startZdt))
            val hi = min(RTH_CLOSE_MINUTES, minuteOfDay(endZdt))
            return max(0.0, hi - lo)
        }

        val startRem = if (isTradingDay(startDate)) {
            max(0.0, RTH_CLOSE_MINUTES - max(RTH_OPEN_MINUTES, minuteOfDay(startZdt)))
        } else {
            0.0
        }

        val endElapsed = if (isTradingDay(endDate)) {
            max(0.0, min(RTH_CLOSE_MINUTES, minuteOfDay(endZdt)) - RTH_OPEN_MINUTES)
        } else {
            0.0
        }

        var fullMidDays = 0
        var cursor = startDate.plusDays(1)
        while (cursor.isBefore(endDate)) {
            if (isTradingDay(cursor)) {
                fullMidDays++
            }
            cursor = cursor.plusDays(1)
        }

        return startRem + fullMidDays * RTH_MINUTES_PER_DAY + endElapsed
    }

    fun toEtZonedDateTime(epochSeconds: Long): ZonedDateTime =
        Instant.ofEpochSecond(epochSeconds).atZone(NEW_YORK_ZONE)

    fun toEpochSeconds(date: LocalDate, time: LocalTime): Long =
        ZonedDateTime.of(date, time, NEW_YORK_ZONE).toEpochSecond()

    fun parseLocalTime(raw: String): LocalTime {
        val parts = raw.trim().split(":")
        require(parts.size in 2..3) { "Invalid HH:mm[:ss] time string: '$raw'" }
        val hour = parts[0].toInt()
        val minute = parts[1].toInt()
        val second = if (parts.size == 3) parts[2].toInt() else 0
        return LocalTime.of(hour, minute, second)
    }

    fun parseEtTimestamp(raw: String): ZonedDateTime {
        val trimmed = raw.trim()
        runCatching { return OffsetDateTime.parse(trimmed).atZoneSameInstant(NEW_YORK_ZONE) }
        runCatching { return ZonedDateTime.parse(trimmed).withZoneSameInstant(NEW_YORK_ZONE) }
        val normalized = trimmed.replace(' ', 'T')
        val ldt = LocalDateTime.parse(normalized)
        return ldt.atZone(NEW_YORK_ZONE)
    }

    fun isWithinRth(time: LocalTime): Boolean =
        !time.isBefore(RTH_OPEN) && time.isBefore(RTH_CLOSE)

    /**
     * Monthly equity OpEx date: 3rd Friday of [year]/[month], shifted backward to the immediately
     * preceding NYSE trading day when that Friday is an NYSE holiday (e.g., Good Friday, Juneteenth).
     */
    fun monthlyOpExDate(year: Int, month: Int): LocalDate {
        require(month in 1..12) { "month must be in 1..12, got $month" }
        var candidate = LocalDate.of(year, month, 1)
            .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.FRIDAY))
        while (!isTradingDay(candidate)) {
            candidate = candidate.minusDays(1)
        }
        return candidate
    }

    /**
     * Returns dynamic monthly OpEx dates from -1 month through +14 months relative to [asOfDate].
     */
    fun dynamicOpExDatesAround(asOfDate: LocalDate): Set<LocalDate> {
        val base = YearMonth.from(asOfDate)
        val result = LinkedHashSet<LocalDate>(16)
        for (offset in -1L..14L) {
            val ym = base.plusMonths(offset)
            result.add(monthlyOpExDate(ym.year, ym.monthValue))
        }
        return result
    }

    /**
     * Returns calendar days from [asOfDate] until the latest scheduled catalyst date, or null
     * when [catalysts] has no parseable timestamps.
     */
    fun daysUntilLatestScheduledCatalyst(
        asOfDate: LocalDate,
        catalysts: List<MacroCatalyst>
    ): Long? {
        val latestDate = catalysts
            .mapNotNull { cat -> runCatching { parseEtTimestamp(cat.timestampEt).toLocalDate() }.getOrNull() }
            .maxOrNull()
            ?: return null
        return ChronoUnit.DAYS.between(asOfDate, latestDate)
    }

    private fun minuteOfDay(zdt: ZonedDateTime): Double =
        zdt.hour * 60.0 + zdt.minute + zdt.second / 60.0 + zdt.nano / 60_000_000_000.0

    private fun computeNyseHolidays(year: Int): Set<LocalDate> {
        val holidays = HashSet<LocalDate>(12)

        // New Year's Day (Jan 1): per NYSE Rule 7.2, if Jan 1 falls on Sunday -> observed Mon Jan 2.
        // If Jan 1 falls on Saturday, NYSE does NOT close the preceding Friday Dec 31.
        val newYears = LocalDate.of(year, Month.JANUARY, 1)
        when (newYears.dayOfWeek) {
            DayOfWeek.SUNDAY -> holidays.add(newYears.plusDays(1))
            DayOfWeek.SATURDAY -> Unit
            else -> holidays.add(newYears)
        }

        // Martin Luther King Jr. Day: 3rd Monday in January (NYSE observed since 1998)
        if (year >= 1998) {
            holidays.add(
                LocalDate.of(year, Month.JANUARY, 1)
                    .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.MONDAY))
            )
        }

        // Presidents' Day (Washington's Birthday): 3rd Monday in February
        holidays.add(
            LocalDate.of(year, Month.FEBRUARY, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(3, DayOfWeek.MONDAY))
        )

        // Good Friday: 2 days before Gregorian Easter Sunday
        holidays.add(easterSunday(year).minusDays(2))

        // Memorial Day: Last Monday in May
        holidays.add(
            LocalDate.of(year, Month.MAY, 1)
                .with(TemporalAdjusters.lastInMonth(DayOfWeek.MONDAY))
        )

        // Juneteenth National Independence Day: June 19 (NYSE observed since 2022)
        if (year >= 2022) {
            holidays.add(observedFixedHoliday(LocalDate.of(year, Month.JUNE, 19)))
        }

        // Independence Day: July 4
        holidays.add(observedFixedHoliday(LocalDate.of(year, Month.JULY, 4)))

        // Labor Day: 1st Monday in September
        holidays.add(
            LocalDate.of(year, Month.SEPTEMBER, 1)
                .with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY))
        )

        // Thanksgiving Day: 4th Thursday in November
        holidays.add(
            LocalDate.of(year, Month.NOVEMBER, 1)
                .with(TemporalAdjusters.dayOfWeekInMonth(4, DayOfWeek.THURSDAY))
        )

        // Christmas Day: December 25
        holidays.add(observedFixedHoliday(LocalDate.of(year, Month.DECEMBER, 25)))

        return holidays
    }

    private fun observedFixedHoliday(date: LocalDate): LocalDate = when (date.dayOfWeek) {
        DayOfWeek.SATURDAY -> date.minusDays(1)
        DayOfWeek.SUNDAY -> date.plusDays(1)
        else -> date
    }

    /**
     * Anonymous Gregorian (Meeus/Jones/Butcher) algorithm for Easter Sunday.
     */
    internal fun easterSunday(year: Int): LocalDate {
        val a = year % 19
        val b = year / 100
        val c = year % 100
        val d = b / 4
        val e = b % 4
        val f = (b + 8) / 25
        val g = (b - f + 1) / 3
        val h = (19 * a + b - d - g + 15) % 30
        val i = c / 4
        val k = c % 4
        val l = (32 + 2 * e + 2 * i - h - k) % 7
        val m = (a + 11 * h + 22 * l) / 451
        val month = (h + l - 7 * m + 114) / 31
        val day = ((h + l - 7 * m + 114) % 31) + 1
        return LocalDate.of(year, month, day)
    }
}
