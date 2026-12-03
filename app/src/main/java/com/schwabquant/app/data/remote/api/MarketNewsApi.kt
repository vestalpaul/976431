package com.schwabquant.app.data.remote.api

import kotlinx.serialization.Serializable

@Serializable
data class FinnhubNewsItemDto(
    val id: Long? = null,
    val category: String? = null,
    val datetime: Long? = null,
    val headline: String? = null,
    val related: String? = null,
    val source: String? = null,
    val summary: String? = null,
    val url: String? = null
)

data class CuratedRssSourceSpec(
    val sourceName: String,
    val urlTemplate: String,
    val forceTickerSpecific: Boolean
)

object MarketNewsEndpoints {
    const val SEC_USER_AGENT = "SchwabQuantAndroid/2.5 (personal-research-client)"
    const val HEADER_FINNHUB_TOKEN = "X-Finnhub-Token"

    const val SEC_COMPANY_TICKERS_URL = "https://www.sec.gov/files/company_tickers.json"
    const val SEC_SUBMISSIONS_BASE_URL = "https://data.sec.gov/submissions/"
    const val FINNHUB_COMPANY_NEWS_URL = "https://finnhub.io/api/v1/company-news"

    val DEFAULT_RSS_SOURCES: List<CuratedRssSourceSpec> = listOf(
        CuratedRssSourceSpec(
            sourceName = "Nasdaq",
            urlTemplate = "https://www.nasdaq.com/feed/rssoutbound?symbol={SYMBOL}",
            forceTickerSpecific = true
        ),
        CuratedRssSourceSpec(
            sourceName = "CNBC Finance",
            urlTemplate = "https://search.cnbc.com/rs/search/combinedcms/view.xml?partnerId=wrss01&id=10000664",
            forceTickerSpecific = false
        ),
        CuratedRssSourceSpec(
            sourceName = "MarketWatch",
            urlTemplate = "https://feeds.content.dowjones.io/public/rss/mw_topstories",
            forceTickerSpecific = false
        )
    )
}
