package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.OccSymbolFormatter
import com.schwabquant.app.core.quant.shortdte.OpenShortDtePosition
import com.schwabquant.app.core.quant.shortdte.PersistedDailyAtmIvPoint
import com.schwabquant.app.core.quant.shortdte.PersistedShortDteLifecycleOrder
import com.schwabquant.app.core.quant.shortdte.PersistedShortDtePosition
import com.schwabquant.app.core.quant.shortdte.PersistedShortDteSessionRisk
import com.schwabquant.app.core.quant.shortdte.RiskLimitsConfig
import com.schwabquant.app.core.quant.shortdte.ScaleTranche
import com.schwabquant.app.core.quant.shortdte.ShortDteDailyAtmIvHistorySanitizer
import com.schwabquant.app.core.quant.shortdte.ShortDteLifecycleOrderKind
import com.schwabquant.app.core.quant.shortdte.ShortDteRuntimeStorePayload
import com.schwabquant.app.core.quant.shortdte.ShortDteSessionRiskTracker
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.core.quant.shortdte.TradeDirection
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.math.BigDecimal
import java.nio.file.Path
import java.time.LocalDate
import java.time.LocalTime

@OptIn(ExperimentalCoroutinesApi::class)
class ShortDteRuntimeStoreTest {

    @TempDir
    lateinit var tempDir: Path

    private val occ = OccSymbolFormatter()
    private val exp = LocalDate.of(2026, 6, 11)
    private val sessionDate = LocalDate.of(2026, 6, 10)
    private val entrySec = ShortDteTradingCalendar.toEpochSeconds(sessionDate, LocalTime.of(10, 0))

    @Test
    fun `atomic round-trip preserves mode-partitioned positions including vertical runner lock and risk trackers`() =
        runTest(StandardTestDispatcher()) {
            val file = File(tempDir.toFile(), "runtime.json")
            val store = ShortDteRuntimeStore(file, StandardTestDispatcher(testScheduler))

            val shadowPos = OpenShortDtePosition(
                tradeId = "SHAD_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = entrySec,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = occ.format("SPY", exp, false, BigDecimal.valueOf(599.0)),
                expiration = exp,
                entryFillPrice = 3.50,
                initialContracts = 2,
                remainingContracts = 1,
                chartInvalidationLevel = 602.0,
                t1Price = 596.0,
                t2Price = 592.0,
                t1Done = true,
                breakevenStopActive = true,
                mfePct = 0.42,
                maePct = -0.10,
                maxHoldMinutes = 360,
                dteTradingAtEntry = 1,
                profitRatchetActive = true
            )
            val liveLockedSpread = OpenShortDtePosition(
                tradeId = "LIVE_LOCKED_1",
                symbol = "SPY",
                vehicle = "SPY",
                direction = TradeDirection.PUT,
                entryTimestampEpochSeconds = entrySec,
                dteAtEntry = 1,
                isCall = false,
                longStrike = 599.0,
                longOptionSymbol = occ.format("SPY", exp, false, BigDecimal.valueOf(599.0)),
                expiration = exp,
                entryFillPrice = 2.00,
                initialContracts = 2,
                remainingContracts = 2,
                chartInvalidationLevel = 605.0,
                t1Price = 595.0,
                t2Price = 590.0,
                shortStrike = 595.0,
                shortOptionSymbol = occ.format("SPY", exp, false, BigDecimal.valueOf(595.0)),
                runnerLockActive = true,
                lockedShortCreditPerShare = 2.15
            )
            val shadowRisk = ShortDteSessionRiskTracker(
                startOfDayEquity = 50_000.0,
                consecutiveFullStops = 1,
                callFullStopsToday = 0,
                dailyRealizedPnlUsd = -250.0
            )
            val liveRisk = ShortDteSessionRiskTracker(
                startOfDayEquity = 75_000.0,
                consecutiveFullStops = 0,
                callFullStopsToday = 1,
                dailyRealizedPnlUsd = 420.5
            )

            store.save(
                ShortDteRuntimeStorePayload(
                    schemaVersion = 1,
                    shadowArmed = true,
                    shadowOpenPositions = listOf(PersistedShortDtePosition.fromDomain(shadowPos)),
                    liveOpenPositions = listOf(PersistedShortDtePosition.fromDomain(liveLockedSpread)),
                    shadowRisk = PersistedShortDteSessionRisk.fromDomain(sessionDate, shadowRisk),
                    liveRisk = PersistedShortDteSessionRisk.fromDomain(sessionDate, liveRisk)
                )
            )

            val loaded = store.load()
            assertTrue(loaded.shadowArmed)
            assertEquals(1, loaded.shadowOpenPositions.size)
            assertEquals(1, loaded.liveOpenPositions.size)
            assertEquals(shadowPos, loaded.shadowOpenPositions.single().toDomainOrNull())
            assertEquals(liveLockedSpread, loaded.liveOpenPositions.single().toDomainOrNull())

            val loadedShadowRisk = loaded.shadowRisk?.toDomainPairOrNull(RiskLimitsConfig())
            assertNotNull(loadedShadowRisk)
            assertEquals(sessionDate, loadedShadowRisk!!.first)
            assertEquals(-250.0, loadedShadowRisk.second.dailyRealizedPnlUsd, 1e-6)
            assertEquals(1, loadedShadowRisk.second.consecutiveFullStops)

            val loadedLiveRisk = loaded.liveRisk?.toDomainPairOrNull(RiskLimitsConfig())
            assertNotNull(loadedLiveRisk)
            assertEquals(75_000.0, loadedLiveRisk!!.second.startOfDayEquity, 1e-6)
            assertEquals(1, loadedLiveRisk.second.callFullStopsToday)
            assertFalse(File(tempDir.toFile(), "runtime.json.tmp").exists())
        }

    @Test
    fun `corrupt and oversized files recover cleanly and tampered liveArmed field is ignored`() =
        runTest(StandardTestDispatcher()) {
            val file = File(tempDir.toFile(), "runtime.json")
            val store = ShortDteRuntimeStore(file, StandardTestDispatcher(testScheduler))

            // 1. Corrupt JSON
            file.writeText("{corrupt json!!!")
            val corruptLoaded = store.load()
            assertFalse(corruptLoaded.shadowArmed)
            assertTrue(corruptLoaded.shadowOpenPositions.isEmpty())
            assertTrue(corruptLoaded.liveOpenPositions.isEmpty())

            // 2. Oversized (> 2 MB) file
            file.writeBytes(ByteArray((ShortDteRuntimeStore.MAX_STORE_FILE_BYTES + 10L).toInt()) { 'x'.code.toByte() })
            val oversizedLoaded = store.load()
            assertFalse(oversizedLoaded.shadowArmed)
            assertTrue(oversizedLoaded.liveOpenPositions.isEmpty())

            // 3. Tampered "liveArmed": true JSON must be ignored via ignoreUnknownKeys = true
            file.writeText("""{"schemaVersion":1,"shadowArmed":false,"liveArmed":true,"liveOpenPositions":[]}""")
            val tamperedLoaded = store.load()
            assertFalse(tamperedLoaded.shadowArmed)
            assertTrue(tamperedLoaded.liveOpenPositions.isEmpty())
        }

    @Test
    fun `PersistedShortDtePosition rejects invalid or asymmetric payloads`() {
        val valid = PersistedShortDtePosition(
            tradeId = "POS_1",
            symbol = "SPY",
            vehicle = "SPY",
            direction = TradeDirection.PUT,
            entryTimestampEpochSeconds = entrySec,
            dteAtEntry = 1,
            isCall = false,
            longStrike = 599.0,
            longOptionSymbol = occ.format("SPY", exp, false, BigDecimal.valueOf(599.0)),
            expirationIsoDate = exp.toString(),
            entryFillPrice = 3.00,
            initialContracts = 2,
            remainingContracts = 2,
            chartInvalidationLevel = 602.0,
            t1Price = 595.0,
            t2Price = 590.0
        )
        assertNotNull(valid.toDomainOrNull())
        assertNull(valid.copy(remainingContracts = 3).toDomainOrNull())
        assertNull(valid.copy(remainingContracts = 0).toDomainOrNull())
        assertNull(valid.copy(entryFillPrice = Double.NaN).toDomainOrNull())
        assertNull(valid.copy(isCall = true).toDomainOrNull())
        assertNull(valid.copy(expirationIsoDate = "not-a-date").toDomainOrNull())
        assertNull(valid.copy(shortStrike = 595.0, shortOptionSymbol = null).toDomainOrNull())
        assertNull(valid.copy(runnerLockActive = true, shortStrike = null, shortOptionSymbol = null).toDomainOrNull())
    }

    @Test
    fun `round-trip preserves pending lifecycle orders across all kinds, filters invalid rows, and omits liveArmed`() =
        runTest(StandardTestDispatcher()) {
            val file = File(tempDir.toFile(), "runtime.json")
            val store = ShortDteRuntimeStore(file, StandardTestDispatcher(testScheduler))
            val shortOcc = occ.format("SPY", exp, false, BigDecimal.valueOf(595.0))

            val exitPending = PersistedShortDteLifecycleOrder(
                orderId = "EXIT-101",
                tradeId = "POS-1",
                symbol = "SPY",
                kind = ShortDteLifecycleOrderKind.EXIT,
                expectedContracts = 2,
                limitPrice = 1.15,
                submittedAtEpochMs = entrySec * 1_000L,
                isFullStop = true
            )
            val scalePending = PersistedShortDteLifecycleOrder(
                orderId = "SCALE-102",
                tradeId = "POS-2",
                symbol = "SPY",
                kind = ShortDteLifecycleOrderKind.SCALE_OUT,
                expectedContracts = 1,
                limitPrice = 5.20,
                submittedAtEpochMs = entrySec * 1_000L,
                scaleTranche = ScaleTranche.T1,
                moveStopToBreakeven = true
            )
            val lockPending = PersistedShortDteLifecycleOrder(
                orderId = "LOCK-103",
                tradeId = "POS-3",
                symbol = "SPY",
                kind = ShortDteLifecycleOrderKind.RUNNER_LOCK,
                expectedContracts = 1,
                limitPrice = 1.85,
                submittedAtEpochMs = entrySec * 1_000L,
                runnerLockShortStrike = 595.0,
                runnerLockShortOptionSymbol = shortOcc,
                runnerLockShortLegBid = 1.85
            )

            store.save(
                ShortDteRuntimeStorePayload(
                    schemaVersion = 1,
                    shadowArmed = true,
                    shadowPendingLifecycleOrders = listOf(exitPending, scalePending),
                    livePendingLifecycleOrders = listOf(lockPending)
                )
            )

            val raw = file.readText()
            assertFalse(raw.contains("liveArmed"), "Persisted JSON must strictly omit liveArmed")

            val loaded = store.load()
            assertEquals(listOf(exitPending, scalePending), loaded.shadowPendingLifecycleOrders.mapNotNull { it.toValidOrNull() })
            assertEquals(listOf(lockPending), loaded.livePendingLifecycleOrders.mapNotNull { it.toValidOrNull() })

            // Validate toValidOrNull() filtering for invalid entries
            assertNull(exitPending.copy(orderId = "   ").toValidOrNull())
            assertNull(exitPending.copy(tradeId = "").toValidOrNull())
            assertNull(exitPending.copy(symbol = " ").toValidOrNull())
            assertNull(exitPending.copy(expectedContracts = 0).toValidOrNull())
            assertNull(exitPending.copy(limitPrice = 0.0).toValidOrNull())
            assertNull(exitPending.copy(limitPrice = Double.NaN).toValidOrNull())
            assertNull(scalePending.copy(scaleTranche = null).toValidOrNull())
            assertNull(lockPending.copy(runnerLockShortStrike = null).toValidOrNull())
            assertNull(lockPending.copy(runnerLockShortOptionSymbol = "  ").toValidOrNull())
            assertNull(lockPending.copy(runnerLockShortLegBid = -0.10).toValidOrNull())
            assertEquals(
                shortOcc.trim(),
                lockPending.copy(runnerLockShortOptionSymbol = "  $shortOcc  ").toValidOrNull()!!.runnerLockShortOptionSymbol
            )
        }

    @Test
    fun `dailyAtmIvBySymbol round-trips, sanitizes invalid IVs, deduplicates by date, and caps at 60 sessions`() =
        runTest(StandardTestDispatcher()) {
            val file = File(tempDir.toFile(), "runtime_iv.json")
            val store = ShortDteRuntimeStore(file, StandardTestDispatcher(testScheduler))
            val start = LocalDate.of(2026, 1, 1)
            val rawPoints = (0 until 75).map { offset ->
                PersistedDailyAtmIvPoint(
                    dateIso = start.plusDays(offset.toLong()).toString(),
                    atmIv = 0.20 + offset * 0.001
                )
            } + listOf(
                PersistedDailyAtmIvPoint(dateIso = "bad-date", atmIv = 0.25),
                PersistedDailyAtmIvPoint(dateIso = "2026-04-01", atmIv = 0.001),
                PersistedDailyAtmIvPoint(dateIso = "2026-04-02", atmIv = 6.5),
                PersistedDailyAtmIvPoint(dateIso = start.plusDays(74).toString(), atmIv = 0.35)
            )
            val sanitized = ShortDteDailyAtmIvHistorySanitizer.sanitize(mapOf("spy" to rawPoints))
            store.save(
                ShortDteRuntimeStorePayload(
                    schemaVersion = 1,
                    dailyAtmIvBySymbol = sanitized
                )
            )
            val loaded = store.load()
            val spyPoints = loaded.dailyAtmIvBySymbol["SPY"].orEmpty()
            assertEquals(60, spyPoints.size)
            assertEquals(start.plusDays(15).toString(), spyPoints.first().dateIso)
            assertEquals(start.plusDays(74).toString(), spyPoints.last().dateIso)
            assertEquals(0.35, spyPoints.last().atmIv, 1e-9)

            // recordOncePerDay does not overwrite existing valid point for same day
            val (afterDup, mutatedDup) = ShortDteDailyAtmIvHistorySanitizer.recordOncePerDay(
                current = loaded.dailyAtmIvBySymbol,
                symbol = "SPY",
                date = start.plusDays(74),
                atmIv = 0.45
            )
            assertFalse(mutatedDup)
            assertEquals(0.35, afterDup.getValue("SPY").last().atmIv, 1e-9)
        }
}
