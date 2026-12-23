package com.schwabquant.app.core.security

import com.schwabquant.app.core.quant.shortdte.InstitutionalShortDteConfig
import com.schwabquant.app.core.quant.shortdte.ShortDteJsonCodec
import com.schwabquant.app.core.quant.shortdte.ShortDteStrategyProfile
import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalTime
import java.time.ZonedDateTime
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Ephemeral, RAM-only live auto-execution authorization lease bound to a specific
 * Schwab brokerage account hash, Short-DTE profile ID, canonical config SHA-256,
 * and current NYSE RTH session ending at 16:15:00 America/New_York.
 *
 * Never persisted to DataStore, Room, or disk.
 */
data class ShortDteLiveExecutionLease(
    val leaseId: String,
    val accountHash: String,
    val profileId: String,
    val configSha256: String,
    val grantedAtEpochMs: Long,
    val expiresAtEpochMs: Long
)

/**
 * Pure-JVM RAM-only lease manager enforcing one-time per-session biometric authorization
 * and fail-closed revocation for live Short-DTE auto-execution.
 */
@Singleton
class ShortDteLiveLeaseManager(
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis
) {
    @Inject
    constructor() : this(System::currentTimeMillis)

    private val lock = Any()
    private val secureRandom = SecureRandom()

    private val _activeLease = MutableStateFlow<ShortDteLiveExecutionLease?>(null)
    val activeLease: StateFlow<ShortDteLiveExecutionLease?> = _activeLease.asStateFlow()

    private val _lastRevokeReason = MutableStateFlow<String?>(null)
    val lastRevokeReason: StateFlow<String?> = _lastRevokeReason.asStateFlow()

    fun computeConfigSha256(config: InstitutionalShortDteConfig): String {
        val canonicalJson = ShortDteJsonCodec.encodeConfig(config)
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(canonicalJson.toByteArray(StandardCharsets.UTF_8))
        return toLowerHex(digest)
    }

    fun computeSessionExpiryEpochMs(nowEpochMs: Long = nowEpochMsProvider()): Result<Long> {
        val nowEt = Instant.ofEpochMilli(nowEpochMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
        val todayEt = nowEt.toLocalDate()
        if (!ShortDteTradingCalendar.isTradingDay(todayEt)) {
            return Result.failure(
                IllegalStateException("Live Short-DTE lease unavailable: $todayEt is not an NYSE trading day.")
            )
        }
        val expiresAtEpochMs = ZonedDateTime.of(
            todayEt,
            LEASE_EXPIRY_TIME_ET,
            ShortDteTradingCalendar.NEW_YORK_ZONE
        ).toInstant().toEpochMilli()
        if (nowEpochMs >= expiresAtEpochMs) {
            return Result.failure(
                IllegalStateException("Live Short-DTE lease unavailable after 16:15:00 ET session cutoff.")
            )
        }
        return Result.success(expiresAtEpochMs)
    }

    fun grantLiveLease(
        rawAccountHash: String?,
        profile: ShortDteStrategyProfile,
        nowEpochMs: Long = nowEpochMsProvider()
    ): Result<ShortDteLiveExecutionLease> = runCatching {
        profile.config.requireValid()
        val liveHash = ExecutionDomainFirewall.resolveLiveAccountHashOrThrow(rawAccountHash)
        val expiresAtEpochMs = computeSessionExpiryEpochMs(nowEpochMs).getOrThrow()
        val configSha256 = computeConfigSha256(profile.config)
        val randomBytes = ByteArray(LEASE_ID_BYTES)
        secureRandom.nextBytes(randomBytes)
        val leaseId = Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes)
        val lease = ShortDteLiveExecutionLease(
            leaseId = leaseId,
            accountHash = liveHash,
            profileId = profile.id,
            configSha256 = configSha256,
            grantedAtEpochMs = nowEpochMs,
            expiresAtEpochMs = expiresAtEpochMs
        )
        synchronized(lock) {
            _activeLease.value = lease
            _lastRevokeReason.value = null
        }
        lease
    }

    fun verifyActiveLease(
        expectedAccountHash: String?,
        currentProfile: ShortDteStrategyProfile,
        nowEpochMs: Long = nowEpochMsProvider()
    ): Result<ShortDteLiveExecutionLease> {
        synchronized(lock) {
            val lease = _activeLease.value
                ?: return Result.failure(
                    IllegalStateException("No active RAM live execution lease. Biometric authorization required.")
                )

            val nowEt = Instant.ofEpochMilli(nowEpochMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
            val grantedEt = Instant.ofEpochMilli(lease.grantedAtEpochMs).atZone(ShortDteTradingCalendar.NEW_YORK_ZONE)
            if (!ShortDteTradingCalendar.isTradingDay(nowEt.toLocalDate()) ||
                nowEt.toLocalDate() != grantedEt.toLocalDate() ||
                nowEpochMs >= lease.expiresAtEpochMs
            ) {
                revokeLocked("Live execution lease expired (16:15:00 ET / session boundary).")
                return Result.failure(
                    IllegalStateException("Live execution lease expired (16:15:00 ET / session boundary).")
                )
            }

            val normalizedExpected = ExecutionDomainFirewall.normalizeLiveAccountHashOrNull(expectedAccountHash)
            if (normalizedExpected == null ||
                !constantTimeEqualsUtf8(normalizedExpected, lease.accountHash)
            ) {
                revokeLocked("Live execution lease revoked: Schwab account hash changed or unavailable.")
                return Result.failure(
                    IllegalStateException("Live execution lease revoked: Schwab account hash mismatch.")
                )
            }

            if (currentProfile.id != lease.profileId) {
                revokeLocked("Live execution lease revoked: active Short-DTE profile changed.")
                return Result.failure(
                    IllegalStateException("Live execution lease revoked: active Short-DTE profile changed.")
                )
            }

            val currentSha = runCatching { computeConfigSha256(currentProfile.config) }.getOrNull()
            if (currentSha == null || !constantTimeEqualsUtf8(currentSha, lease.configSha256)) {
                revokeLocked("Live execution lease revoked: active Short-DTE config modified.")
                return Result.failure(
                    IllegalStateException("Live execution lease revoked: active Short-DTE config modified.")
                )
            }

            return Result.success(lease)
        }
    }

    fun revokeLease(reason: String): Boolean {
        synchronized(lock) {
            return revokeLocked(reason)
        }
    }

    private fun revokeLocked(reason: String): Boolean {
        val hadLease = _activeLease.value != null
        _activeLease.value = null
        if (hadLease) {
            _lastRevokeReason.value = reason.trim().ifBlank { "Live execution lease revoked." }
        }
        return hadLease
    }

    private fun constantTimeEqualsUtf8(left: String, right: String): Boolean =
        MessageDigest.isEqual(
            left.toByteArray(StandardCharsets.UTF_8),
            right.toByteArray(StandardCharsets.UTF_8)
        )

    private fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    companion object {
        val LEASE_EXPIRY_TIME_ET: LocalTime = LocalTime.of(16, 15, 0)
        private const val LEASE_ID_BYTES = 32
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
    }
}
