package com.schwabquant.app.core.security

import com.schwabquant.app.core.quant.shortdte.ShortDtePresetCatalog
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime

class ShortDteLiveLeaseManagerTest {

    private val tradingWed = LocalDate.of(2026, 6, 10)
    private val juneteenthHoliday = LocalDate.of(2026, 6, 19)
    private val july4Observed = LocalDate.of(2026, 7, 3)
    private val saturday = LocalDate.of(2026, 6, 13)
    private val sunday = LocalDate.of(2026, 6, 14)

    private val baseProfile = ShortDteStrategyProfile(
        id = "custom_test_1",
        name = "Test Config 9",
        isBuiltIn = false,
        updatedAtEpochMillis = 0L,
        config = ShortDtePresetCatalog.CONFIG9_TIER13
    )

    private fun epochMsEt(date: LocalDate, time: LocalTime): Long =
        ZonedDateTime.of(date, time, ShortDteTradingCalendar.NEW_YORK_ZONE).toInstant().toEpochMilli()

    @Test
    fun `grantLiveLease rejects blank and shadow account hashes`() {
        val nowMs = epochMsEt(tradingWed, LocalTime.of(10, 0))
        val mgr = ShortDteLiveLeaseManager(nowEpochMsProvider = { nowMs })

        for (badHash in listOf<String?>(null, "", "   ", "SHADOW_PAPER", "SHADOW", "shadow_paper", "shadow")) {
            val res = mgr.grantLiveLease(badHash, baseProfile, nowMs)
            assertTrue(res.isFailure, "Expected grant failure for hash='$badHash'")
            assertNull(mgr.activeLease.value)
        }
    }

    @Test
    fun `grantLiveLease rejects weekends, NYSE holidays, and times at or after 1615 ET`() {
        val mgr = ShortDteLiveLeaseManager()
        val blockedTimes = listOf(
            saturday to LocalTime.of(11, 0),
            sunday to LocalTime.of(11, 0),
            juneteenthHoliday to LocalTime.of(11, 0),
            july4Observed to LocalTime.of(11, 0),
            tradingWed to LocalTime.of(16, 15, 0),
            tradingWed to LocalTime.of(16, 30, 0)
        )
        for ((date, time) in blockedTimes) {
            val ms = epochMsEt(date, time)
            val res = mgr.grantLiveLease("LIVE_HASH_ABC", baseProfile, ms)
            assertTrue(res.isFailure, "Expected grant failure on $date $time ET")
            assertNull(mgr.activeLease.value)
        }
    }

    @Test
    fun `grantLiveLease expires at exact 161500 ET and auto-revokes on boundary`() {
        val grantMs = epochMsEt(tradingWed, LocalTime.of(10, 5))
        val expectedExpiryMs = epochMsEt(tradingWed, LocalTime.of(16, 15, 0))
        var clockMs = grantMs
        val mgr = ShortDteLiveLeaseManager(nowEpochMsProvider = { clockMs })

        val lease = mgr.grantLiveLease("LIVE_HASH_ABC", baseProfile).getOrThrow()
        assertEquals("LIVE_HASH_ABC", lease.accountHash)
        assertEquals(baseProfile.id, lease.profileId)
        assertEquals(expectedExpiryMs, lease.expiresAtEpochMs)
        assertEquals(64, lease.configSha256.length)
        assertTrue(lease.leaseId.length >= 43)

        // 1 ms before cutoff succeeds
        clockMs = expectedExpiryMs - 1L
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_ABC", baseProfile).isSuccess)

        // Exact cutoff fails and auto-revokes RAM state
        clockMs = expectedExpiryMs
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_ABC", baseProfile).isFailure)
        assertNull(mgr.activeLease.value)
        assertNotNull(mgr.lastRevokeReason.value)
    }

    @Test
    fun `verifyActiveLease fails closed and auto-revokes on account hash mismatch, profile swap, or 1-param config edit`() {
        val nowMs = epochMsEt(tradingWed, LocalTime.of(10, 30))
        val mgr = ShortDteLiveLeaseManager(nowEpochMsProvider = { nowMs })

        // 1. Account hash mismatch
        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_2", baseProfile).isFailure)
        assertNull(mgr.activeLease.value)

        // 2. Profile ID swap (identical config)
        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        val swappedIdProfile = baseProfile.copy(id = "custom_test_2")
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_1", swappedIdProfile).isFailure)
        assertNull(mgr.activeLease.value)

        // 3. Single parameter edit -> SHA-256 mismatch
        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        val editedProfile = baseProfile.copy(
            config = baseProfile.config.copy(
                risk = baseProfile.config.risk.copy(putAllocPct = 0.016)
            )
        )
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_1", editedProfile).isFailure)
        assertNull(mgr.activeLease.value)

        // 4. Manual revoke clears RAM state
        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        assertTrue(mgr.revokeLease("User disarmed"))
        assertNull(mgr.activeLease.value)
        assertEquals("User disarmed", mgr.lastRevokeReason.value)
        assertFalse(mgr.revokeLease("Second revoke"))

        // 5. Sizing mode or max_base_trade_dollars edit changes SHA-256 and revokes active lease
        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        val shaBefore = mgr.computeConfigSha256(baseProfile.config)
        val modeChangedProfile = baseProfile.copy(
            config = baseProfile.config.copy(
                risk = baseProfile.config.risk.copy(
                    sizingMode = com.schwabquant.app.core.quant.shortdte.ShortDteSizingMode.LIVE_BROKERAGE_NLV
                )
            )
        )
        assertTrue(shaBefore != mgr.computeConfigSha256(modeChangedProfile.config))
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_1", modeChangedProfile).isFailure)
        assertNull(mgr.activeLease.value)

        mgr.grantLiveLease("LIVE_HASH_1", baseProfile)
        val capChangedProfile = baseProfile.copy(
            config = baseProfile.config.copy(
                risk = baseProfile.config.risk.copy(maxBaseTradeDollars = 1_500.0)
            )
        )
        assertTrue(shaBefore != mgr.computeConfigSha256(capChangedProfile.config))
        assertTrue(mgr.verifyActiveLease("LIVE_HASH_1", capChangedProfile).isFailure)
        assertNull(mgr.activeLease.value)
    }
}
