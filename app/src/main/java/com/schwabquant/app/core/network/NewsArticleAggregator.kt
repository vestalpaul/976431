package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import java.net.URI
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Pure-JVM aggregator that validates, canonicalizes, deduplicates, prioritizes,
 * and sorts market news items across SEC EDGAR, Finnhub, and RSS sources.
 */
@Singleton
class NewsArticleAggregator @Inject constructor() {

    fun mergeAndDeduplicate(
        items: List<MarketNewsItem>,
        maxItems: Int = 60
    ): List<MarketNewsItem> {
        if (maxItems <= 0 || items.isEmpty()) return emptyList()

        val candidates = items.mapNotNull { item ->
            if (!isSafeExternalNewsUrl(item.url) || item.headline.isBlank()) {
                return@mapNotNull null
            }
            val normHeadline = normalizeHeadline(item.headline)
            CandidateItem(
                item = item,
                priority = categoryPriority(item.category),
                canonicalUrl = canonicalizeUrl(item.url),
                normalizedHeadline = normHeadline,
                headlineTokens = tokenize(normHeadline)
            )
        }.sortedWith(
            compareByDescending<CandidateItem> { it.priority }
                .thenByDescending { it.item.publishedEpochMillis }
                .thenByDescending { it.item.isTickerSpecific }
        )

        val accepted = ArrayList<CandidateItem>(minOf(candidates.size, maxItems))
        for (candidate in candidates) {
            val isDuplicate = accepted.any { existing ->
                if (existing.canonicalUrl == candidate.canonicalUrl) {
                    true
                } else {
                    val withinWindow = abs(
                        existing.item.publishedEpochMillis - candidate.item.publishedEpochMillis
                    ) <= DEDUP_WINDOW_MILLIS
                    withinWindow && areHeadlinesSimilar(existing, candidate)
                }
            }
            if (!isDuplicate) {
                accepted.add(candidate)
            }
        }

        return accepted
            .asSequence()
            .map { it.item }
            .sortedByDescending { it.publishedEpochMillis }
            .take(maxItems)
            .toList()
    }

    private fun categoryPriority(category: NewsSourceCategory): Int = when (category) {
        NewsSourceCategory.SEC_EDGAR -> 3
        NewsSourceCategory.FINNHUB -> 2
        NewsSourceCategory.RSS_PUBLISHER -> 1
    }

    private fun canonicalizeUrl(rawUrl: String): String {
        val uri = try {
            URI(rawUrl.trim())
        } catch (_: Exception) {
            return rawUrl.trim().lowercase(Locale.US)
        }

        val scheme = uri.scheme?.lowercase(Locale.US) ?: "https"
        val host = uri.host?.lowercase(Locale.US) ?: ""
        val portPart = if (uri.port != -1 && uri.port != 443) ":${uri.port}" else ""
        val cleanPath = uri.rawPath.orEmpty().trimEnd('/')

        val rawQuery = uri.rawQuery
        val cleanQuery = if (rawQuery.isNullOrBlank()) {
            ""
        } else {
            rawQuery.split('&')
                .asSequence()
                .filter { it.isNotBlank() }
                .filterNot { param ->
                    val key = param.substringBefore('=').lowercase(Locale.US)
                    key.startsWith("utm_") || key in TRACKING_QUERY_PARAMS
                }
                .joinToString("&")
        }

        return buildString {
            append(scheme)
            append("://")
            append(host)
            append(portPart)
            append(cleanPath)
            if (cleanQuery.isNotEmpty()) {
                append('?')
                append(cleanQuery)
            }
        }
    }

    private fun normalizeHeadline(headline: String): String {
        val lowered = headline.lowercase(Locale.US)
        val stripped = NON_ALPHANUMERIC_REGEX.replace(lowered, " ")
        return WHITESPACE_REGEX.replace(stripped, " ").trim()
    }

    private fun tokenize(normalizedHeadline: String): Set<String> {
        if (normalizedHeadline.isBlank()) return emptySet()
        return normalizedHeadline
            .split(' ')
            .asSequence()
            .filter { it.isNotBlank() }
            .toSet()
    }

    private fun areHeadlinesSimilar(a: CandidateItem, b: CandidateItem): Boolean {
        if (a.normalizedHeadline == b.normalizedHeadline) return true
        val tokensA = a.headlineTokens
        val tokensB = b.headlineTokens
        if (tokensA.isEmpty() || tokensB.isEmpty()) return false

        val intersection = tokensA.count { it in tokensB }
        if (intersection == 0) return false
        val union = tokensA.size + tokensB.size - intersection
        if (union == 0) return false

        val jaccard = intersection.toDouble() / union.toDouble()
        return jaccard >= JACCARD_SIMILARITY_THRESHOLD
    }

    private data class CandidateItem(
        val item: MarketNewsItem,
        val priority: Int,
        val canonicalUrl: String,
        val normalizedHeadline: String,
        val headlineTokens: Set<String>
    )

    companion object {
        private const val DEDUP_WINDOW_MILLIS = 86_400_000L
        private const val JACCARD_SIMILARITY_THRESHOLD = 0.80
        private val TRACKING_QUERY_PARAMS = setOf("fbclid", "gclid", "mc_cid", "mc_eid")
        private val NON_ALPHANUMERIC_REGEX = Regex("[^a-z0-9\\s]")
        private val WHITESPACE_REGEX = Regex("\\s+")
    }
}
