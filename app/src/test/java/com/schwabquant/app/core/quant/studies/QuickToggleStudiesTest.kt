package com.schwabquant.app.core.quant.studies

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class QuickToggleStudiesTest {

    private val engine = ToSStudyEngine()
    private val nyZone = ZoneId.of("America/New_York")
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private fun bar(
        epochSeconds: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 1_000L
    ) = StudyBarInput(
        epochSeconds = epochSeconds,
        isoDate = "2026-11-18",
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    private fun nyEpoch(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, nyZone).toEpochSecond()

    @Test
    fun `StudyInstance deserializes legacy JSON without customTitle and preserves customTitle on round-trip`() {
        val legacyJson = """
            {
              "instanceId": "legacy_ema",
              "type": "EMA",
              "enabled": true,
              "pane": "UPPER",
              "intParams": {"period": 9}
            }
        """.trimIndent()
        val decoded = json.decodeFromString<StudyInstance>(legacyJson)
        assertNull(decoded.customTitle)
        assertEquals(9, decoded.intParams["period"])

        val withTitle = decoded.copy(customTitle = "EMA9")
        val roundTripped = json.decodeFromString<StudyInstance>(json.encodeToString(withTitle))
        assertEquals("EMA9", roundTripped.customTitle)
    }

    @Test
    fun `mergeWithQuickToggles emits all canonical quick studies in order when activeStudies is empty`() {
        val merged = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = emptyList(),
            quickToggles = QuickToggleStudiesConfig(
                ema9 = true,
                ema21 = true,
                sma50 = true,
                sma200 = true,
                rma = true,
                vwap = true,
                rsiMode = QuickToggleRsiMode.RSI_2,
                rsiAccentColorHex = "#22C55E"
            )
        )

        assertEquals(
            listOf(
                "quick_ema9",
                "quick_ema21",
                "quick_sma50",
                "quick_sma200",
                "quick_rma9",
                "quick_rma21",
                "quick_vwap",
                "quick_rsi_RSI_2"
            ),
            merged.map { it.instanceId }
        )

        val ema9 = merged[0]
        assertEquals(StudyType.EMA, ema9.type)
        assertEquals("EMA9", ema9.customTitle)
        assertEquals(9, ema9.intParams["period"])
        assertEquals("#38BDF8", ema9.plotStyles.single().colorHex)
        assertEquals(2, ema9.plotStyles.single().lineWidth)

        val ema21 = merged[1]
        assertEquals("EMA21", ema21.customTitle)
        assertEquals(21, ema21.intParams["period"])
        assertEquals("#F59E0B", ema21.plotStyles.single().colorHex)

        val sma50 = merged[2]
        assertEquals("SMA50", sma50.customTitle)
        assertEquals(50, sma50.intParams["period"])
        assertEquals("#A78BFA", sma50.plotStyles.single().colorHex)

        val sma200 = merged[3]
        assertEquals("SMA200", sma200.customTitle)
        assertEquals(200, sma200.intParams["period"])
        assertEquals("#EC4899", sma200.plotStyles.single().colorHex)

        val rma9 = merged[4]
        assertEquals("RMA9", rma9.customTitle)
        assertEquals(9, rma9.intParams["period"])
        assertEquals("#2DD4BF", rma9.plotStyles.single().colorHex)

        val rma21 = merged[5]
        assertEquals("RMA21", rma21.customTitle)
        assertEquals(21, rma21.intParams["period"])
        assertEquals("#FB7185", rma21.plotStyles.single().colorHex)

        val vwap = merged[6]
        assertEquals(StudyType.VWAP_BANDS, vwap.type)
        assertEquals("VWAP", vwap.customTitle)
        val vwapStyleByKey = vwap.plotStyles.associateBy { it.plotKey }
        assertTrue(vwapStyleByKey.getValue("vwap").visible)
        assertEquals("#FBBF24", vwapStyleByKey.getValue("vwap").colorHex)
        assertEquals(2, vwapStyleByKey.getValue("vwap").lineWidth)
        assertFalse(vwapStyleByKey.getValue("upper1").visible)
        assertFalse(vwapStyleByKey.getValue("lower1").visible)
        assertFalse(vwapStyleByKey.getValue("upper2").visible)
        assertFalse(vwapStyleByKey.getValue("lower2").visible)

        val rsi = merged[7]
        assertEquals(StudyType.RSI, rsi.type)
        assertEquals(StudyPane.LOWER, rsi.pane)
        assertEquals("RSI(2)", rsi.customTitle)
        assertEquals(2, rsi.intParams["period"])
        assertEquals(90, rsi.intParams["overbought"])
        assertEquals(10, rsi.intParams["oversold"])
        assertEquals("#22C55E", rsi.plotStyles.single().colorHex)
    }

    @Test
    fun `mergeWithQuickToggles deduplicates enabled study types while disabled user studies allow quick toggles`() {
        val active = listOf(
            ToSStudyCatalog.createDefaultInstance(StudyType.EMA, "user_ema"),
            ToSStudyCatalog.createDefaultInstance(StudyType.SMA, "user_sma_disabled").copy(enabled = false),
            ToSStudyCatalog.createDefaultInstance(StudyType.RMA, "user_rma"),
            ToSStudyCatalog.createDefaultInstance(StudyType.VWAP_BANDS, "user_vwap_disabled").copy(enabled = false),
            ToSStudyCatalog.createDefaultInstance(StudyType.RSI, "user_rsi")
        )

        val merged = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = active,
            quickToggles = QuickToggleStudiesConfig(
                ema9 = true,
                ema21 = true,
                sma50 = true,
                sma200 = true,
                rma = true,
                vwap = true,
                rsiMode = QuickToggleRsiMode.RSI_14
            )
        )

        assertEquals(
            listOf(
                "user_ema",
                "user_sma_disabled",
                "user_rma",
                "user_vwap_disabled",
                "user_rsi",
                "quick_sma50",
                "quick_sma200",
                "quick_vwap"
            ),
            merged.map { it.instanceId }
        )
    }

    @Test
    fun `mergeWithQuickToggles enforces lower pane cap across enabled studies and customLowerPaneCount`() {
        val twoLower = listOf(
            ToSStudyCatalog.createDefaultInstance(StudyType.MACD, "l1"),
            ToSStudyCatalog.createDefaultInstance(StudyType.OBV, "l2"),
            ToSStudyCatalog.createDefaultInstance(StudyType.ATR, "l_disabled").copy(enabled = false)
        )
        val config = QuickToggleStudiesConfig(
            ema9 = false,
            ema21 = false,
            vwap = false,
            rsiMode = QuickToggleRsiMode.RSI_14
        )

        // 2 enabled lower + 0 custom < 3 -> quick RSI allowed
        val withRoom = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = twoLower,
            quickToggles = config,
            maxLowerPanes = 3,
            customLowerPaneCount = 0
        )
        assertTrue(withRoom.any { it.instanceId == "quick_rsi_RSI_14" })

        // 2 enabled lower + 1 custom >= 3 -> quick RSI blocked
        val blockedByCustom = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = twoLower,
            quickToggles = config,
            maxLowerPanes = 3,
            customLowerPaneCount = 1
        )
        assertFalse(blockedByCustom.any { it.instanceId == "quick_rsi_RSI_14" })

        // 3 enabled lower + 0 custom >= 3 -> quick RSI blocked
        val threeLower = twoLower + ToSStudyCatalog.createDefaultInstance(StudyType.CMF, "l3")
        val blockedByActive = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = threeLower,
            quickToggles = config,
            maxLowerPanes = 3,
            customLowerPaneCount = 0
        )
        assertFalse(blockedByActive.any { it.instanceId == "quick_rsi_RSI_14" })

        // OFF mode suppresses quick RSI even when room exists
        val offMode = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = emptyList(),
            quickToggles = config.copy(rsiMode = QuickToggleRsiMode.OFF)
        )
        assertTrue(offMode.isEmpty())
    }

    @Test
    fun `ToSStudyEngine evaluates quick toggle overlays VWAP and RSI with exact titles and no VWAP clouds`() {
        val day1Start = nyEpoch(2026, 11, 18, 9, 30)
        // 205 bars across 2 NY trading days (105 on Nov 18, 100 on Nov 19) with deterministic ramp + oscillation
        val bars = (0 until 205).map { idx ->
            val ts = if (idx < 105) {
                day1Start + idx * 60L
            } else {
                nyEpoch(2026, 11, 19, 9, 30) + (idx - 105) * 60L
            }
            val osc = if (idx % 2 == 0) 1.0 else -0.5
            val close = 100.0 + idx * 0.5 + osc
            bar(ts, close - 0.5, close + 1.0, close - 1.0, close, volume = 1_000L)
        }

        val quickStudies = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = emptyList(),
            quickToggles = QuickToggleStudiesConfig(
                ema9 = true,
                ema21 = true,
                sma50 = true,
                sma200 = true,
                rma = true,
                vwap = true,
                rsiMode = QuickToggleRsiMode.RSI_2,
                rsiAccentColorHex = "#38BDF8"
            )
        )

        val intradayOutputs = engine.computeAll(bars, quickStudies, isIntradayTimeframe = true, zoneId = nyZone)
        val byId = intradayOutputs.associateBy { it.instanceId }

        assertEquals("EMA9", byId.getValue("quick_ema9").title)
        assertEquals("EMA21", byId.getValue("quick_ema21").title)
        assertEquals("SMA50", byId.getValue("quick_sma50").title)
        assertEquals("SMA200", byId.getValue("quick_sma200").title)
        assertEquals("RMA9", byId.getValue("quick_rma9").title)
        assertEquals("RMA21", byId.getValue("quick_rma21").title)

        // Ground-truth SMA(200) check at last bar (index 204, window indices 5..204)
        val expectedSma200Last = (5..204).sumOf { bars[it].close } / 200.0
        val actualSma200Last = byId.getValue("quick_sma200").series.single().points.last().value
        assertEquals(expectedSma200Last, actualSma200Last, 1e-9)

        // Ground-truth VWAP check: single series, zero clouds, resets on Nov 19
        val vwapOut = byId.getValue("quick_vwap")
        assertEquals("VWAP", vwapOut.title)
        assertFalse(vwapOut.intradayOnlySkipped)
        assertEquals(1, vwapOut.series.size)
        assertEquals("vwap", vwapOut.series.single().plotKey)
        assertTrue(vwapOut.clouds.isEmpty())
        val nov19FirstBar = bars[105]
        val expectedNov19Tp = (nov19FirstBar.high + nov19FirstBar.low + nov19FirstBar.close) / 3.0
        val nov19VwapPoint = vwapOut.series.single().points.first { it.time == nov19FirstBar.epochSeconds }
        assertEquals(expectedNov19Tp, nov19VwapPoint.value, 1e-9)

        // Ground-truth RSI(2) check: custom title, OB/OS 90/10, bounded [0.0, 100.0]
        val rsiOut = byId.getValue("quick_rsi_RSI_2")
        assertEquals("RSI(2)", rsiOut.title)
        assertEquals(listOf(90.0, 10.0), rsiOut.guideLines.map { it.price })
        val rsiPoints = rsiOut.series.single().points
        assertEquals(203, rsiPoints.size)
        assertTrue(rsiPoints.all { it.value in 0.0..100.0 })

        // Daily timeframe omits quick VWAP via intradayOnlySkipped = true
        val dailyOutputs = engine.computeAll(bars, quickStudies, isIntradayTimeframe = false, zoneId = nyZone)
        val dailyVwap = dailyOutputs.first { it.instanceId == "quick_vwap" }
        assertTrue(dailyVwap.intradayOnlySkipped)
        assertTrue(dailyVwap.series.isEmpty())
        assertTrue(dailyVwap.clouds.isEmpty())
    }
}
