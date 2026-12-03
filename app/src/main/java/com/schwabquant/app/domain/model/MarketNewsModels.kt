package com.schwabquant.app.domain.model

import kotlinx.serialization.Serializable
import java.net.URI

@Serializable
enum class NewsSourceCategory {
    SEC_EDGAR,
    RSS_PUBLISHER,
    FINNHUB
}

@Serializable
data class MarketNewsItem(
    val id: String,
    val symbol: String,
    val headline: String,
    val summary: String?,
    val sourceName: String,
    val category: NewsSourceCategory,
    val publishedEpochMillis: Long,
    val url: String,
    val isTickerSpecific: Boolean,
    val filingFormType: String? = null
)

@Serializable
data class MarketNewsFeedResult(
    val symbol: String,
    val items: List<MarketNewsItem>,
    val finnhubConfigured: Boolean,
    val sourceWarnings: List<String> = emptyList(),
    val fetchedAtEpochMillis: Long
)

/**
 * Validates that [rawUrl] is a safe, well-formed external HTTPS URL with no embedded userinfo,
 * whitespace, or control characters. Rejects http://, javascript:, file:, data:, intent:,
 * content:, empty/blank strings, and malformed URIs.
 */
fun isSafeExternalNewsUrl(rawUrl: String?): Boolean {
    if (rawUrl.isNullOrBlank()) return false
    val trimmed = rawUrl.trim()
    if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false

    val uri = try {
        URI(trimmed)
    } catch (_: Exception) {
        return false
    }

    if (uri.isOpaque) return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    if (uri.userInfo != null || uri.rawUserInfo != null) return false

    val host = uri.host?.trim()?.lowercase() ?: return false
    if (host.isBlank()) return false
    if (!host.contains('.')) return false
    if (host.startsWith('.') || host.endsWith('.') || host.contains("..")) return false

    val labels = host.split('.')
    if (labels.any { it.isBlank() }) return false

    return true
}
