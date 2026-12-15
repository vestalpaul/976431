package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.ExecutionAccount
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.PortfolioDataSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExecutionDomainFirewallTest {

    @Test
    fun `ExecutionAccount ShadowPaper and LiveBrokerage enforce domain invariants`() {
        assertEquals("SHADOW_PAPER", ExecutionAccount.ShadowPaper.rawAccountHash)
        assertTrue(ExecutionAccount.ShadowPaper.isShadow)

        val live = ExecutionAccount.LiveBrokerage("LIVE_HASH_987654")
        assertEquals("LIVE_HASH_987654", live.rawAccountHash)
        assertFalse(live.isShadow)

        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage(" LIVE_HASH_987654 ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("SHADOW_PAPER")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("shadow_paper")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("SHADOW")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionAccount.LiveBrokerage("shadow")
        }
    }

    @Test
    fun `isShadowAccountHash isLiveAccountHash and normalizeLiveAccountHashOrNull classify all edge cases`() {
        val shadowInputs = listOf(
            "SHADOW_PAPER",
            "shadow_paper",
            "  ShAdOw_PaPeR  ",
            "SHADOW",
            "shadow",
            "\tSHADOW\n"
        )
        for (input in shadowInputs) {
            assertTrue(ExecutionDomainFirewall.isShadowAccountHash(input), "Expected shadow for '$input'")
            assertFalse(ExecutionDomainFirewall.isLiveAccountHash(input), "Expected non-live for '$input'")
            assertNull(ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(input), "Expected null live hash for '$input'")
        }

        val blankInputs = listOf(null, "", "   ", "\t\n")
        for (input in blankInputs) {
            assertFalse(ExecutionDomainFirewall.isShadowAccountHash(input))
            assertFalse(ExecutionDomainFirewall.isLiveAccountHash(input))
            assertNull(ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(input))
        }

        val liveInputs = listOf(
            "LIVE_HASH_1" to "LIVE_HASH_1",
            "  A1B2C3D4E5  " to "A1B2C3D4E5",
            "SHADOW_ACCOUNT_REAL" to "SHADOW_ACCOUNT_REAL",
            "SHADOW-123" to "SHADOW-123"
        )
        for ((raw, expected) in liveInputs) {
            assertFalse(ExecutionDomainFirewall.isShadowAccountHash(raw), "Expected non-shadow for '$raw'")
            assertTrue(ExecutionDomainFirewall.isLiveAccountHash(raw), "Expected live for '$raw'")
            assertEquals(expected, ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(raw))
        }
    }

    @Test
    fun `isShadowOrderId matches trimmed case-insensitive SHADOW- prefix only`() {
        assertTrue(ExecutionDomainFirewall.isShadowOrderId("SHADOW-ABCD1234"))
        assertTrue(ExecutionDomainFirewall.isShadowOrderId("shadow-42"))
        assertTrue(ExecutionDomainFirewall.isShadowOrderId("  ShAdOw-99  "))

        assertFalse(ExecutionDomainFirewall.isShadowOrderId(null))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId(""))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId("   "))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId("SHADOW"))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId("SHADOW_PAPER"))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId("90012345"))
        assertFalse(ExecutionDomainFirewall.isShadowOrderId("LIVE-SHADOW-1"))
    }

    @Test
    fun `classifyAccount returns ShadowPaper LiveBrokerage or null`() {
        assertNull(ExecutionDomainFirewall.classifyAccount(null))
        assertNull(ExecutionDomainFirewall.classifyAccount(""))
        assertNull(ExecutionDomainFirewall.classifyAccount("   "))
        assertEquals(ExecutionAccount.ShadowPaper, ExecutionDomainFirewall.classifyAccount("SHADOW_PAPER"))
        assertEquals(ExecutionAccount.ShadowPaper, ExecutionDomainFirewall.classifyAccount("  shadow  "))
        assertEquals(
            ExecutionAccount.LiveBrokerage("REAL_HASH_77"),
            ExecutionDomainFirewall.classifyAccount("  REAL_HASH_77  ")
        )
    }

    @Test
    fun `requireAccountAllowedForMode strictly enforces SHADOW and LIVE domain boundaries`() {
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.SHADOW, null)
        )
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.SHADOW, "   ")
        )
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.SHADOW, "SHADOW_PAPER")
        )
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.SHADOW, "  shadow ")
        )
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.SHADOW, "LIVE_HASH_999")
        }

        assertEquals(
            ExecutionAccount.LiveBrokerage("LIVE_HASH_999"),
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.LIVE, "  LIVE_HASH_999  ")
        )
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.LIVE, null)
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.LIVE, "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.LIVE, "SHADOW_PAPER")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ExecutionDomainFirewall.requireAccountAllowedForMode(ExecutionMode.LIVE, "shadow")
        }
    }

    @Test
    fun `resolveAccountForModeOrNull fails closed in LIVE mode and resolves ShadowPaper in SHADOW mode`() {
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.SHADOW, null)
        )
        assertEquals(
            ExecutionAccount.ShadowPaper,
            ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.SHADOW, "LIVE_HASH_SHOULD_NOT_LEAK")
        )
        assertEquals(
            ExecutionAccount.LiveBrokerage("LIVE_HASH_1"),
            ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.LIVE, "  LIVE_HASH_1 ")
        )
        assertNull(ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.LIVE, null))
        assertNull(ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.LIVE, "  "))
        assertNull(ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.LIVE, "SHADOW_PAPER"))
        assertNull(ExecutionDomainFirewall.resolveAccountForModeOrNull(ExecutionMode.LIVE, "SHADOW"))
    }

    @Test
    fun `resolveLiveAccountHashOrThrow rejects explicit and vault shadow hashes with offending token in message`() {
        assertEquals(
            "LIVE_EXPLICIT_1",
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = "  LIVE_EXPLICIT_1 ",
                fallbackVaultHash = "SHADOW_PAPER"
            )
        )
        assertEquals(
            "LIVE_VAULT_2",
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = "   ",
                fallbackVaultHash = "  LIVE_VAULT_2  "
            )
        )

        val explicitShadowPaperErr = assertThrows(IllegalStateException::class.java) {
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = "  shadow_paper ",
                fallbackVaultHash = "LIVE_VAULT_2"
            )
        }
        assertTrue(explicitShadowPaperErr.message.orEmpty().contains("SHADOW_PAPER"))

        val explicitLegacyShadowErr = assertThrows(IllegalStateException::class.java) {
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = "shadow",
                fallbackVaultHash = "LIVE_VAULT_2"
            )
        }
        assertTrue(explicitLegacyShadowErr.message.orEmpty().contains("SHADOW"))

        val vaultShadowPaperErr = assertThrows(IllegalStateException::class.java) {
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = null,
                fallbackVaultHash = "SHADOW_PAPER"
            )
        }
        assertTrue(vaultShadowPaperErr.message.orEmpty().contains("SHADOW_PAPER"))

        val vaultLegacyShadowErr = assertThrows(IllegalStateException::class.java) {
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = "",
                fallbackVaultHash = "  SHADOW  "
            )
        }
        assertTrue(vaultLegacyShadowErr.message.orEmpty().contains("SHADOW"))

        assertThrows(IllegalStateException::class.java) {
            ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(
                explicitHash = null,
                fallbackVaultHash = "   "
            )
        }
    }

    @Test
    fun `resolveSafeTicketAccountHash returns SHADOW_PAPER in SHADOW and strips shadow hashes in LIVE`() {
        assertEquals(
            "SHADOW_PAPER",
            ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.SHADOW, "SECRET_LIVE_HASH")
        )
        assertEquals(
            "SHADOW_PAPER",
            ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.SHADOW, null)
        )
        assertEquals(
            "LIVE_HASH_42",
            ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.LIVE, "  LIVE_HASH_42  ")
        )
        assertEquals("", ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.LIVE, null))
        assertEquals("", ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.LIVE, "   "))
        assertEquals("", ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.LIVE, "SHADOW_PAPER"))
        assertEquals("", ExecutionDomainFirewall.resolveSafeTicketAccountHash(ExecutionMode.LIVE, "SHADOW"))
    }

    @Test
    fun `computeStagingBlockedReason blocks LIVE mode on Shadow ledger or shadow account hash`() {
        assertNull(
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.SHADOW,
                dataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER"
            )
        )
        assertEquals(
            ExecutionDomainFirewall.LIVE_SHADOW_LEDGER_STAGING_BLOCKED_REASON,
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "LIVE_HASH_1"
            )
        )
        assertEquals(
            ExecutionDomainFirewall.LIVE_SHADOW_LEDGER_STAGING_BLOCKED_REASON,
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = null
            )
        )
        assertNotNull(
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "  shadow_paper "
            )
        )
        assertNotNull(
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "SHADOW"
            )
        )
        assertNull(
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH_1"
            )
        )
        assertNull(
            ExecutionDomainFirewall.computeStagingBlockedReason(
                executionMode = ExecutionMode.LIVE,
                dataSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = null
            )
        )
    }

    @Test
    fun `filterSensitiveValuesForRedaction excludes SHADOW and SHADOW_PAPER while keeping live secrets`() {
        val filtered = ExecutionDomainFirewall.filterSensitiveValuesForRedaction(
            listOf(
                "  SHADOW  ",
                "shadow",
                "SHADOW_PAPER",
                "shadow_paper",
                "short",
                "  ",
                "  LIVE_SECRET_ABC123  ",
                "LIVE_SECRET_ABC123",
                "SECOND_SECRET_999"
            )
        )
        assertEquals(listOf("LIVE_SECRET_ABC123", "SECOND_SECRET_999"), filtered)

        // End-to-end prompt redaction check: literal "SHADOW" must remain intact while live hash is redacted
        var prompt = "Mode: SHADOW | Account: LIVE_SECRET_ABC123 | Ledger: SHADOW_PAPER"
        filtered.forEach { secret ->
            prompt = prompt.replace(secret, "[REDACTED]")
        }
        assertTrue(prompt.contains("Mode: SHADOW"))
        assertTrue(prompt.contains("Ledger: SHADOW_PAPER"))
        assertFalse(prompt.contains("LIVE_SECRET_ABC123"))
        assertTrue(prompt.contains("Account: [REDACTED]"))

        // Non-positive minLength never leaks empty string into redaction list
        assertEquals(
            listOf("ABC"),
            ExecutionDomainFirewall.filterSensitiveValuesForRedaction(listOf("", "   ", "ABC", "SHADOW"), minLength = 0)
        )
    }
}
