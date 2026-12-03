package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class NewsArticleAggregatorTest {

    private val aggregator = NewsArticleAggregator()

    @Test
    fun `deduplicatesByCanonicalUrlRetainingHigherPrioritySource`() {
        val baseTime = 1_796_300_000_000L
        val rssDuplicate = newsItem(
            id = "rss-1",
            headline = "NVDA expands data center partnerships",
            category = NewsSourceCategory.RSS_PUBLISHER,
            publishedEpochMillis = baseTime + 5_000L,
            url = "HTTPS://Finance.Example.com/news/nvda-story/?utm_source=rss&utm_medium=feed&fbclid=abc123"
        )
        val finnhubWinner = newsItem(
            id = "fh-1",
            headline = "NVDA expands data center partnerships",
            category = NewsSourceCategory.FINNHUB,
            publishedEpochMillis = baseTime,
            url = "https://finance.example.com/news/nvda-story"
        )
        val secFiling = newsItem(
            id = "sec-1",
            headline = "NVDA Form 8-K",
            category = NewsSourceCategory.SEC_EDGAR,
            publishedEpochMillis = baseTime + 10_000L,
            url = "https://www.sec.gov/Archives/edgar/data/1045810/000104581026000010/nvda-8k.htm"
        )

        val merged = aggregator.mergeAndDeduplicate(listOf(rssDuplicate, finnhubWinner, secFiling))

        assertEquals(2, merged.size)
        assertEquals("sec-1", merged[0].id)
        assertEquals("fh-1", merged[1].id)
    }

    @Test
    fun `deduplicatesSimilarSyndicatedHeadlinesWithin24hAndKeepsOlderDistinctArticles`() {
        val baseTime = 1_796_300_000_000L
        val rssSyndicated = newsItem(
            id = "rss-syndicated",
            headline = "Nvidia beats third quarter revenue estimates on AI chip demand - Reuters",
            category = NewsSourceCategory.RSS_PUBLISHER,
            publishedEpochMillis = baseTime + 3_600_000L,
            url = "https://rss.example.com/articles/101"
        )
        val finnhubOriginal = newsItem(
            id = "fh-original",
            headline = "Nvidia beats third quarter revenue estimates on AI chip demand",
            category = NewsSourceCategory.FINNHUB,
            publishedEpochMillis = baseTime,
            url = "https://finnhub.io/api/news/202"
        )
        val olderSeparateCycle = newsItem(
            id = "rss-older",
            headline = "Nvidia beats third quarter revenue estimates on AI chip demand",
            category = NewsSourceCategory.RSS_PUBLISHER,
            publishedEpochMillis = baseTime - 90_000_000L, // > 24h earlier
            url = "https://rss.example.com/articles/099"
        )
        val newerRssTie = newsItem(
            id = "rss-tie-newer",
            headline = "Apple unveils custom modem roadmap for 2027",
            category = NewsSourceCategory.RSS_PUBLISHER,
            publishedEpochMillis = baseTime + 7_200_000L,
            url = "https://rss.example.com/aapl-new?gclid=xyz"
        )
        val olderRssTie = newsItem(
            id = "rss-tie-older",
            headline = "Apple unveils custom modem roadmap for 2027",
            category = NewsSourceCategory.RSS_PUBLISHER,
            publishedEpochMillis = baseTime + 1_000_000L,
            url = "https://rss.example.com/aapl-new/"
        )
        val unsafeItem = newsItem(
            id = "bad-url",
            headline = "Malicious payload",
            category = NewsSourceCategory.FINNHUB,
            publishedEpochMillis = baseTime + 99_000_000L,
            url = "javascript:alert(1)"
        )

        val merged = aggregator.mergeAndDeduplicate(
            listOf(rssSyndicated, finnhubOriginal, olderSeparateCycle, olderRssTie, newerRssTie, unsafeItem)
        )

        assertEquals(3, merged.size)
        assertEquals(listOf("rss-tie-newer", "fh-original", "rss-older"), merged.map { it.id })
    }

    @Test
    fun `sortsDescendingByPublishedTimeAndAppliesMaxItemsCap`() {
        val items = (1..5).map { idx ->
            newsItem(
                id = "item-$idx",
                headline = "Unique market headline number $idx",
                category = NewsSourceCategory.RSS_PUBLISHER,
                publishedEpochMillis = 1_796_300_000_000L + idx * 10_000L,
                url = "https://news.example.com/story-$idx"
            )
        }

        val capped = aggregator.mergeAndDeduplicate(items, maxItems = 3)

        assertEquals(listOf("item-5", "item-4", "item-3"), capped.map { it.id })
    }

    private fun newsItem(
        id: String,
        headline: String,
        category: NewsSourceCategory,
        publishedEpochMillis: Long,
        url: String
    ): MarketNewsItem = MarketNewsItem(
        id = id,
        symbol = "NVDA",
        headline = headline,
        summary = null,
        sourceName = category.name,
        category = category,
        publishedEpochMillis = publishedEpochMillis,
        url = url,
        isTickerSpecific = true
    )
}
