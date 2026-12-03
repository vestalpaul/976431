package com.schwabquant.app.core.quant

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId

class ChartTimezoneCatalogTest {

    private val chicagoZone: ZoneId = ZoneId.of("America/Chicago")
    private val chicagoProvider: () -> ZoneId = { chicagoZone }
    private val winterInstant: Instant = Instant.parse("2026-12-02T18:00:00Z")
    private val summerInstant: Instant = Instant.parse("2026-07-02T18:00:00Z")

    @Test
    fun `null blank whitespace and SYSTEM resolve to systemZoneProvider across winter and summer`() {
        val inputs = listOf(null, "", "   \t ", "SYSTEM", "system", " System ")

        for (raw in inputs) {
            assertEquals(chicagoZone, ChartTimezoneCatalog.resolveZoneId(raw, chicagoProvider))

            val winter = ChartTimezoneCatalog.resolveOption(raw, winterInstant, chicagoProvider)
            assertTrue(winter.isSystemDefault)
            assertEquals(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID, winter.storedId)
            assertEquals("America/Chicago", winter.ianaId)
            assertEquals("CST", winter.shortBadge)
            assertEquals("UTC-06:00", winter.utcOffsetLabel)
            assertEquals("Device Local (America/Chicago · CST)", winter.displayLabel)

            val summer = ChartTimezoneCatalog.resolveOption(raw, summerInstant, chicagoProvider)
            assertTrue(summer.isSystemDefault)
            assertEquals(ChartTimezoneCatalog.SYSTEM_DEFAULT_TIMEZONE_ID, summer.storedId)
            assertEquals("America/Chicago", summer.ianaId)
            assertEquals("CDT", summer.shortBadge)
            assertEquals("UTC-05:00", summer.utcOffsetLabel)
            assertEquals("Device Local (America/Chicago · CDT)", summer.displayLabel)
        }
    }

    @Test
    fun `invalid stored timezone safely falls back to systemZoneProvider without throwing`() {
        val zone = ChartTimezoneCatalog.resolveZoneId("Mars/Olympus", chicagoProvider)
        assertEquals(chicagoZone, zone)

        val option = ChartTimezoneCatalog.resolveOption("Mars/Olympus", winterInstant, chicagoProvider)
        assertTrue(option.isSystemDefault)
        assertEquals("", option.storedId)
        assertEquals("America/Chicago", option.ianaId)
        assertEquals("CST", option.shortBadge)
        assertEquals("UTC-06:00", option.utcOffsetLabel)
    }

    @Test
    fun `explicit timezone resolves as non-system with persisted IANA id`() {
        assertEquals(chicagoZone, ChartTimezoneCatalog.resolveZoneId(" America/Chicago ", chicagoProvider))

        val winter = ChartTimezoneCatalog.resolveOption("America/Chicago", winterInstant, chicagoProvider)
        assertFalse(winter.isSystemDefault)
        assertEquals("America/Chicago", winter.storedId)
        assertEquals("America/Chicago", winter.ianaId)
        assertEquals("Central", winter.displayLabel)
        assertEquals("CST", winter.shortBadge)
        assertEquals("UTC-06:00", winter.utcOffsetLabel)

        val summer = ChartTimezoneCatalog.resolveOption("America/Chicago", summerInstant, chicagoProvider)
        assertFalse(summer.isSystemDefault)
        assertEquals("America/Chicago", summer.storedId)
        assertEquals("CDT", summer.shortBadge)
        assertEquals("UTC-05:00", summer.utcOffsetLabel)

        val tokyo = ChartTimezoneCatalog.resolveOption("Asia/Tokyo", winterInstant, chicagoProvider)
        assertFalse(tokyo.isSystemDefault)
        assertEquals("Asia/Tokyo", tokyo.storedId)
        assertEquals("Tokyo — Asia/Tokyo", tokyo.displayLabel)
        assertEquals("JST", tokyo.shortBadge)
        assertEquals("UTC+09:00", tokyo.utcOffsetLabel)
    }

    @Test
    fun `presetOptions returns all 6 presets in exact order`() {
        val presets = ChartTimezoneCatalog.presetOptions(winterInstant, chicagoProvider)
        assertEquals(6, presets.size)

        assertEquals(
            listOf(
                "",
                "America/New_York",
                "America/Chicago",
                "America/Denver",
                "America/Los_Angeles",
                "UTC"
            ),
            presets.map { it.storedId }
        )

        assertTrue(presets[0].isSystemDefault)
        assertEquals("Device Local (America/Chicago · CST)", presets[0].displayLabel)

        assertFalse(presets[1].isSystemDefault)
        assertEquals("Market Time — Eastern", presets[1].displayLabel)
        assertEquals("EST", presets[1].shortBadge)
        assertEquals("UTC-05:00", presets[1].utcOffsetLabel)

        assertEquals("Central", presets[2].displayLabel)
        assertEquals("Mountain", presets[3].displayLabel)
        assertEquals("Pacific", presets[4].displayLabel)

        assertFalse(presets[5].isSystemDefault)
        assertEquals("UTC", presets[5].displayLabel)
        assertEquals("UTC", presets[5].shortBadge)
        assertEquals("UTC+00:00", presets[5].utcOffsetLabel)
    }

    @Test
    fun `searchableAllIanaOptions filters canonical zones excludes legacy Etc aliases and includes UTC`() {
        val all = ChartTimezoneCatalog.searchableAllIanaOptions("", winterInstant)
        val allIds = all.map { it.ianaId }.toSet()

        assertTrue("UTC" in allIds)
        assertTrue("Asia/Tokyo" in allIds)
        assertTrue("America/Chicago" in allIds)
        assertTrue("Europe/London" in allIds)
        assertFalse("Etc/GMT+5" in allIds)
        assertFalse("EST5EDT" in allIds)
        assertFalse("US/Eastern" in allIds)
        assertFalse("GMT" in allIds)
        assertTrue(all.none { it.isSystemDefault })

        val tokyoResults = ChartTimezoneCatalog.searchableAllIanaOptions("Tokyo", winterInstant)
        assertEquals(listOf("Asia/Tokyo"), tokyoResults.map { it.ianaId })
        assertEquals("Tokyo — Asia/Tokyo", tokyoResults.first().displayLabel)

        val chicagoResults = ChartTimezoneCatalog.searchableAllIanaOptions("Chicago", winterInstant)
        assertTrue(chicagoResults.any { it.ianaId == "America/Chicago" && it.displayLabel == "Central" })

        val londonWinter = ChartTimezoneCatalog.searchableAllIanaOptions("London", winterInstant)
        assertEquals(listOf("Europe/London"), londonWinter.map { it.ianaId })
        assertEquals("London — Europe/London", londonWinter.first().displayLabel)
        assertEquals("UTC+00:00", londonWinter.first().utcOffsetLabel)

        val londonSummer = ChartTimezoneCatalog.searchableAllIanaOptions("London", summerInstant)
        assertEquals("UTC+01:00", londonSummer.first().utcOffsetLabel)

        val utcMinus06 = ChartTimezoneCatalog.searchableAllIanaOptions("UTC-06", winterInstant)
        val utcMinus06Ids = utcMinus06.map { it.ianaId }
        assertTrue("America/Chicago" in utcMinus06Ids)
        assertFalse("America/New_York" in utcMinus06Ids)
        assertFalse("Asia/Tokyo" in utcMinus06Ids)

        val utcQuery = ChartTimezoneCatalog.searchableAllIanaOptions("UTC", winterInstant)
        assertEquals("UTC", utcQuery.first().ianaId)

        val etcQuery = ChartTimezoneCatalog.searchableAllIanaOptions("Etc/GMT+5", winterInstant)
        assertTrue(etcQuery.isEmpty())
    }
}
