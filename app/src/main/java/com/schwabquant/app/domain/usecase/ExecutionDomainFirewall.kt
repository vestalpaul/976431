package com.schwabquant.app.domain.usecase

import com.schwabquant.app.domain.model.ExecutionAccount
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.PortfolioDataSource
import java.util.Locale

object ExecutionDomainFirewall {
    const val SHADOW_ACCOUNT_HASH: String = "SHADOW_PAPER"
    const val LEGACY_SHADOW_ACCOUNT_HASH: String = "SHADOW"
    const val SHADOW_ORDER_PREFIX: String = "SHADOW-"
    const val LIVE_SHADOW_LEDGER_STAGING_BLOCKED_REASON: String =
        "Live staging blocked while viewing Shadow Paper Ledger. Switch to Live Account or Shadow Mode."

    /** True iff trimmed hash equals "SHADOW_PAPER" or "SHADOW" (case-insensitive). */
    fun isShadowAccountHash(accountHash: String?): Boolean {
        val trimmed = accountHash?.trim() ?: return false
        return trimmed.equals(SHADOW_ACCOUNT_HASH, ignoreCase = true) ||
            trimmed.equals(LEGACY_SHADOW_ACCOUNT_HASH, ignoreCase = true)
    }

    /** True iff non-blank and NOT a shadow account hash. */
    fun isLiveAccountHash(accountHash: String?): Boolean {
        val trimmed = accountHash?.trim().orEmpty()
        return trimmed.isNotEmpty() && !isShadowAccountHash(trimmed)
    }

    /** Returns trimmed non-shadow hash, or null if blank or shadow. */
    fun normalizeLiveAccountHashOrNull(accountHash: String?): String? {
        val trimmed = accountHash?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return trimmed.takeUnless { isShadowAccountHash(it) }
    }

    /** True iff trimmed orderId starts with "SHADOW-" (case-insensitive). */
    fun isShadowOrderId(orderId: String?): Boolean {
        val trimmed = orderId?.trim() ?: return false
        return trimmed.startsWith(SHADOW_ORDER_PREFIX, ignoreCase = true)
    }

    /** Classifies any raw accountHash into ShadowPaper, LiveBrokerage, or null if blank. */
    fun classifyAccount(accountHash: String?): ExecutionAccount? {
        val trimmed = accountHash?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return if (isShadowAccountHash(trimmed)) {
            ExecutionAccount.ShadowPaper
        } else {
            ExecutionAccount.LiveBrokerage(trimmed)
        }
    }

    /**
     * Strict mode-to-account validator.
     * - SHADOW: accepts null/blank/shadow hashes -> ShadowPaper; throws IllegalArgumentException on live hashes.
     * - LIVE: accepts trimmed non-shadow hashes -> LiveBrokerage(trimmed); throws IllegalArgumentException on blank or shadow hashes.
     */
    fun requireAccountAllowedForMode(mode: ExecutionMode, accountHash: String?): ExecutionAccount {
        val trimmed = accountHash?.trim().orEmpty()
        return when (mode) {
            ExecutionMode.SHADOW -> {
                require(trimmed.isEmpty() || isShadowAccountHash(trimmed)) {
                    "Refusing to use live account hash '$trimmed' in SHADOW mode."
                }
                ExecutionAccount.ShadowPaper
            }
            ExecutionMode.LIVE -> {
                require(trimmed.isNotEmpty()) {
                    "LIVE mode requires a non-blank Schwab brokerage account hash."
                }
                require(!isShadowAccountHash(trimmed)) {
                    "Cannot use Shadow Paper accountHash '${trimmed.uppercase(Locale.US)}' in LIVE mode."
                }
                ExecutionAccount.LiveBrokerage(trimmed)
            }
        }
    }

    /**
     * Non-throwing resolution for UI/Coordinator workflows:
     * - SHADOW -> ExecutionAccount.ShadowPaper
     * - LIVE -> ExecutionAccount.LiveBrokerage(trimmed) if valid live hash, else null (fail closed).
     */
    fun resolveAccountForModeOrNull(mode: ExecutionMode, rawAccountHash: String?): ExecutionAccount? =
        when (mode) {
            ExecutionMode.SHADOW -> ExecutionAccount.ShadowPaper
            ExecutionMode.LIVE -> normalizeLiveAccountHashOrNull(rawAccountHash)
                ?.let { ExecutionAccount.LiveBrokerage(it) }
        }

    /**
     * Strict live brokerage account resolver for OrderRepositoryImpl & live REST endpoints.
     * Throws IllegalStateException if:
     * - explicitHash is shadow ("SHADOW_PAPER" or "SHADOW", case-insensitive), OR
     * - explicitHash is blank AND fallbackVaultHash is shadow or blank.
     * Error message MUST include the offending shadow hash token (e.g. "SHADOW_PAPER" / "SHADOW") when rejected.
     */
    fun resolveLiveAccountHashOrThrow(
        explicitHash: String?,
        fallbackVaultHash: String? = null
    ): String {
        val explicitTrimmed = explicitHash?.trim().orEmpty()
        if (explicitTrimmed.isNotEmpty()) {
            check(!isShadowAccountHash(explicitTrimmed)) {
                "Refusing live brokerage operation with shadow accountHash '${explicitTrimmed.uppercase(Locale.US)}'."
            }
            return explicitTrimmed
        }
        val fallbackTrimmed = fallbackVaultHash?.trim().orEmpty()
        check(fallbackTrimmed.isNotEmpty()) {
            "No Schwab live brokerage account hash available."
        }
        check(!isShadowAccountHash(fallbackTrimmed)) {
            "Refusing live brokerage operation with shadow vault accountHash '${fallbackTrimmed.uppercase(Locale.US)}'."
        }
        return fallbackTrimmed
    }

    /**
     * Safe accountHash string for ticket/draft staging helpers:
     * - SHADOW -> "SHADOW_PAPER"
     * - LIVE -> trimmed non-shadow hash, or "" if unavailable/shadow.
     */
    fun resolveSafeTicketAccountHash(mode: ExecutionMode, rawAccountHash: String?): String =
        when (mode) {
            ExecutionMode.SHADOW -> SHADOW_ACCOUNT_HASH
            ExecutionMode.LIVE -> normalizeLiveAccountHashOrNull(rawAccountHash).orEmpty()
        }

    /**
     * Single source of truth for live staging guards (DashboardViewModel, MarketDetailViewModel, PmccShortCallFinder).
     * Returns null when allowed, or human-readable block reason when LIVE mode views Shadow ledger or lacks live account hash.
     * Preserve exact UX semantics from PmccShortCallFinder.computeStagingBlockedReason!
     */
    fun computeStagingBlockedReason(
        executionMode: ExecutionMode,
        dataSource: PortfolioDataSource,
        accountHash: String?
    ): String? {
        if (executionMode != ExecutionMode.LIVE) return null
        if (dataSource == PortfolioDataSource.SHADOW_PAPER_LEDGER || isShadowAccountHash(accountHash)) {
            return LIVE_SHADOW_LEDGER_STAGING_BLOCKED_REASON
        }
        return null
    }

    /**
     * Filters sensitive values for AI prompt redaction (GeminiHandoffManager):
     * trims, requires length >= minLength (default 6), excludes shadow hashes ("SHADOW_PAPER" AND "SHADOW"), deduplicates.
     */
    fun filterSensitiveValuesForRedaction(
        values: Collection<String>,
        minLength: Int = 6
    ): List<String> {
        val safeMinLength = minLength.coerceAtLeast(1)
        return values
            .asSequence()
            .map { it.trim() }
            .filter { it.length >= safeMinLength && !isShadowAccountHash(it) }
            .distinct()
            .toList()
    }
}
