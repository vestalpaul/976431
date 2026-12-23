package com.schwabquant.app.core.quant.shortdte

import java.time.LocalDate
import java.time.LocalTime
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ShortDteTradingCalendarTest {

    @Test
    fun `recognizes all 2026 NYSE holidays and weekend observed rules`() {
        val holidays2026 = ShortDteTradingCalendar.nyseHolidays(2026)

        // Independent 2026 NYSE calendar ground truth:
        val expected2026 = setOf(
            LocalDate.of(2026, 1, 1),   // New Year's Day (Thu)
            LocalDate.of(2026, 1, 19),  // MLK Day (3rd Mon Jan)
            LocalDate.of(2026, 2, 16),  // Presidents' Day (3rd Mon Feb)
            LocalDate.of(2026, 4, 3),   // Good Friday (Easter 2026-04-05)
            LocalDate.of(2026, 5, 25),  // Memorial Day (Last Mon May)
            LocalDate.of(2026, 6, 19),  // Juneteenth (Fri)
            LocalDate.of(2026, 7, 3),   // Independence Day observed (July 4 is Sat)
            LocalDate.of(2026, 9, 7),   // Labor Day (1st Mon Sep)
            LocalDate.of(2026, 11, 26), // Thanksgiving (4th Thu Nov)
            LocalDate.of(2026, 12, 25)  // Christmas Day (Fri)
        )
        assertEquals(expected2026, holidays2026)
        expected2026.forEach { holiday ->
            assertFalse(ShortDteTradingCalendar.isTradingDay(holiday), "Expected NYSE holiday $holiday")
        }

        // NYSE Rule 7.2: Jan 1 on Sunday (2023) -> Mon Jan 2 closed
        assertFalse(ShortDteTradingCalendar.isTradingDay(LocalDate.of(2023, 1, 2)))
        // NYSE Rule 7.2: Jan 1 on Saturday (2022, 2028) -> Fri Dec 31 remains OPEN
        assertTrue(ShortDteTradingCalendar.isTradingDay(LocalDate.of(2021, 12, 31)))
        assertTrue(ShortDteTradingCalendar.isTradingDay(LocalDate.of(2027, 12, 31)))

        // Good Friday 2025 (April 18) and 2027 (March 26)
        assertFalse(ShortDteTradingCalendar.isTradingDay(LocalDate.of(2025, 4, 18)))
        assertFalse(ShortDteTradingCalendar.isTradingDay(LocalDate.of(2027, 3, 26)))
    }

    @Test
    fun `computes tradingSessionDte and addTradingDays across weekends and Monday holidays`() {
        // Regular Friday -> Monday = 1 trading session DTE
        val friJune5 = LocalDate.of(2026, 6, 5)
        val monJune8 = LocalDate.of(2026, 6, 8)
        assertEquals(1, ShortDteTradingCalendar.tradingSessionDte(friJune5, monJune8))
        assertEquals(monJune8, ShortDteTradingCalendar.addTradingDays(friJune5, 1))

        // Friday before Memorial Day -> Tuesday after Memorial Day = 1 trading session DTE
        val friMay22 = LocalDate.of(2026, 5, 22)
        val tueMay26 = LocalDate.of(2026, 5, 26)
        assertEquals(1, ShortDteTradingCalendar.tradingSessionDte(friMay22, tueMay26))
        assertEquals(tueMay26, ShortDteTradingCalendar.addTradingDays(friMay22, 1))

        // Thursday before Good Friday -> Monday after Easter = 1 trading session DTE
        val thuApr2 = LocalDate.of(2026, 4, 2)
        val monApr6 = LocalDate.of(2026, 4, 6)
        assertEquals(1, ShortDteTradingCalendar.tradingSessionDte(thuApr2, monApr6))
        assertEquals(monApr6, ShortDteTradingCalendar.addTradingDays(thuApr2, 1))

        // Same day = 0, expired = -1
        assertEquals(0, ShortDteTradingCalendar.tradingSessionDte(friJune5, friJune5))
        assertEquals(-1, ShortDteTradingCalendar.tradingSessionDte(monJune8, friJune5))
    }

    @Test
    fun `counts strictly RTH minutes in America New York skipping overnight weekends and holidays`() {
        val day1 = LocalDate.of(2026, 6, 4) // Thursday
        val preOpen = ShortDteTradingCalendar.toEpochSeconds(day1, LocalTime.of(8, 0, 0))
        val afterClose = ShortDteTradingCalendar.toEpochSeconds(day1, LocalTime.of(17, 30, 0))
        assertEquals(390.0, ShortDteTradingCalendar.rthMinutesBetween(preOpen, afterClose), 1e-6)

        // Same-day RTH partial interval: 10:15 to 11:00 = 45 minutes
        val t1015 = ShortDteTradingCalendar.toEpochSeconds(day1, LocalTime.of(10, 15, 0))
        val t1100 = ShortDteTradingCalendar.toEpochSeconds(day1, LocalTime.of(11, 0, 0))
        assertEquals(45.0, ShortDteTradingCalendar.rthMinutesBetween(t1015, t1100), 1e-6)

        // Across Memorial Day weekend: Fri 15:30 ET -> Tue 10:00 ET = 30m (Fri) + 0m (Sat/Sun/Mon) + 30m (Tue) = 60m
        val fri1530 = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 5, 22), LocalTime.of(15, 30, 0))
        val tue1000 = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 5, 26), LocalTime.of(10, 0, 0))
        assertEquals(60.0, ShortDteTradingCalendar.rthMinutesBetween(fri1530, tue1000), 1e-6)

        // Multi-day with 1 full intermediate trading day: Tue 15:00 -> Thu 10:00 = 60 + 390 + 30 = 480m
        val tue1500 = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 2), LocalTime.of(15, 0, 0))
        val thu1000 = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 4), LocalTime.of(10, 0, 0))
        assertEquals(480.0, ShortDteTradingCalendar.rthMinutesBetween(tue1500, thu1000), 1e-6)

        // Reversed timestamps -> 0.0
        assertEquals(0.0, ShortDteTradingCalendar.rthMinutesBetween(thu1000, tue1500), 1e-6)
    }

    @Test
    fun `computes dynamic monthly OpEx with holiday Thursday shift and catalyst horizon`() {
        // Regular 3rd Friday: Dec 2026 -> Dec 18
        assertEquals(LocalDate.of(2026, 12, 18), ShortDteTradingCalendar.monthlyOpExDate(2026, 12))
        // Good Friday shift: April 2025 3rd Friday is Good Friday Apr 18 -> Thu Apr 17
        assertEquals(LocalDate.of(2025, 4, 17), ShortDteTradingCalendar.monthlyOpExDate(2025, 4))
        // Juneteenth shift: June 2026 3rd Friday is Juneteenth Jun 19 -> Thu Jun 18
        assertEquals(LocalDate.of(2026, 6, 18), ShortDteTradingCalendar.monthlyOpExDate(2026, 6))

        // -1 through +14 months = 16 unique monthly OpEx dates
        val window = ShortDteTradingCalendar.dynamicOpExDatesAround(LocalDate.of(2026, 6, 10))
        assertEquals(16, window.size)
        assertTrue(window.contains(LocalDate.of(2026, 5, 15)))
        assertTrue(window.contains(LocalDate.of(2026, 6, 18)))
        assertTrue(window.contains(LocalDate.of(2027, 8, 20)))

        // Catalyst horizon
        val catalysts = listOf(
            MacroCatalyst("2027-01-08T08:30:00-05:00", "NFP"),
            MacroCatalyst("2027-01-27T14:00:00-05:00", "FOMC")
        )
        assertEquals(14L, ShortDteTradingCalendar.daysUntilLatestScheduledCatalyst(LocalDate.of(2027, 1, 13), catalysts))
        assertEquals(13L, ShortDteTradingCalendar.daysUntilLatestScheduledCatalyst(LocalDate.of(2027, 1, 14), catalysts))
        assertEquals(null, ShortDteTradingCalendar.daysUntilLatestScheduledCatalyst(LocalDate.of(2027, 1, 14), emptyList()))
    }
}
