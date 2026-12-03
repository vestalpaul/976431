package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.NewsArticleAggregator
import com.schwabquant.app.core.network.RssFeedParser
import com.schwabquant.app.core.network.SecEdgarParser
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.remote.api.CuratedRssSourceSpec
import com.schwabquant.app.data.remote.api.MarketNewsEndpoints
import com.schwabquant.app.domain.model.NewsSourceCategory
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@OptIn(ExperimentalCoroutinesApi::class)
class MarketNewsRepositoryImplTest {

    private lateinit var server: MockWebServer

    @BeforeEach
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @AfterEach
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun `sends SEC User-Agent and X-Finnhub-Token header without URL leakage or Schwab Auth`() = runTest {
        val recordedRequests = mutableListOf<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                synchronized(recordedRequests) {
                    recordedRequests += request
                }
                val path = request.path.orEmpty()
                return when {
                    path.startsWith("/sec/tickers.json") -> MockResponse().setBody(
                        """{"0":{"cik_str":1045810,"ticker":"NVDA","title":"NVIDIA CORP"}}"""
                    )
                    path.startsWith("/sec/submissions/CIK0001045810.json") -> MockResponse().setBody(
                        """
                        {
                          "name":"NVIDIA CORP",
                          "filings":{
                            "recent":{
                              "accessionNumber":["0001045810-26-000012"],
                              "filingDate":["2026-12-01"],
                              "reportDate":["2026-12-01"],
                              "form":["8-K"],
                              "primaryDocument":["nvda8k.htm"],
                              "primaryDocDescription":["Current Report"]
                            }
                          }
                        }
                        """.trimIndent()
                    )
                    path.startsWith("/rss/nasdaq") -> MockResponse().setBody(
                        """
                        <rss version="2.0"><channel>
                          <item>
                            <title>NVDA unveils next-gen data center roadmap</title>
                            <link>https://www.nasdaq.com/articles/nvda-roadmap</link>
                            <pubDate>Tue, 02 Dec 2026 14:30:00 GMT</pubDate>
                          </item>
                        </channel></rss>
                        """.trimIndent()
                    )
                    path.startsWith("/rss/failing") -> MockResponse().setResponseCode(503)
                    path.startsWith("/finnhub/company-news") -> MockResponse().setBody(
                        """
                        [
                          {
                            "id": 9001,
                            "datetime": 1796295600,
                            "headline": "NVDA tops analyst Q4 estimates",
                            "source": "FinnhubWire",
                            "summary": "Strong datacenter demand.",
                            "url": "https://finnhub.io/news/nvda-q4"
                          }
                        ]
                        """.trimIndent()
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val vault = mockk<CredentialVault>(relaxed = true) {
            coEvery { getFinnhubApiKey() } returns "secret_finnhub_key_999"
        }

        val repo = MarketNewsRepositoryImpl(
            okHttpClient = OkHttpClient(),
            credentialVault = vault,
            json = Json { ignoreUnknownKeys = true; isLenient = true },
            rssFeedParser = RssFeedParser(),
            secEdgarParser = SecEdgarParser(),
            newsArticleAggregator = NewsArticleAggregator(),
            secCompanyTickersUrl = server.url("/sec/tickers.json").toString(),
            secSubmissionsBaseUrl = server.url("/sec/submissions/").toString(),
            finnhubCompanyNewsUrl = server.url("/finnhub/company-news").toString(),
            rssSources = listOf(
                CuratedRssSourceSpec("Nasdaq", server.url("/rss/nasdaq?symbol={SYMBOL}").toString(), true),
                CuratedRssSourceSpec("BrokenFeed", server.url("/rss/failing").toString(), false)
            ),
            rateLimiter = SecEdgarRateLimiter(minIntervalMs = 0L),
            ioDispatcher = Dispatchers.IO,
            nowEpochMsProvider = { 1_796_300_000_000L }
        )

        val result = repo.getNewsForSymbol("NVDA", forceRefresh = true)

        assertEquals("NVDA", result.symbol)
        assertTrue(result.finnhubConfigured)
        assertEquals(3, result.items.size)
        assertTrue(result.items.any { it.category == NewsSourceCategory.SEC_EDGAR && it.filingFormType == "8-K" })
        assertTrue(result.items.any { it.category == NewsSourceCategory.RSS_PUBLISHER })
        assertTrue(result.items.any { it.category == NewsSourceCategory.FINNHUB })
        assertTrue(result.sourceWarnings.any { it.contains("BrokenFeed") })

        val secReq = recordedRequests.first { it.path.orEmpty().startsWith("/sec/submissions") }
        assertEquals(MarketNewsEndpoints.SEC_USER_AGENT, secReq.getHeader("User-Agent"))
        assertNull(secReq.getHeader("Authorization"))

        val finnhubReq = recordedRequests.first { it.path.orEmpty().startsWith("/finnhub/company-news") }
        assertEquals("secret_finnhub_key_999", finnhubReq.getHeader(MarketNewsEndpoints.HEADER_FINNHUB_TOKEN))
        assertFalse(finnhubReq.path.orEmpty().contains("secret_finnhub_key_999"))
        assertFalse(finnhubReq.path.orEmpty().contains("token="))
        assertNull(finnhubReq.getHeader("Authorization"))
    }

    @Test
    fun `rethrows CancellationException instead of swallowing into sourceWarnings`() = runTest {
        val vault = mockk<CredentialVault>(relaxed = true) {
            coEvery { getFinnhubApiKey() } throws CancellationException("parent job cancelled")
        }
        val repo = MarketNewsRepositoryImpl(
            okHttpClient = OkHttpClient(),
            credentialVault = vault,
            json = Json { ignoreUnknownKeys = true; isLenient = true },
            rssFeedParser = RssFeedParser(),
            secEdgarParser = SecEdgarParser(),
            newsArticleAggregator = NewsArticleAggregator(),
            rateLimiter = SecEdgarRateLimiter(minIntervalMs = 0L),
            ioDispatcher = Dispatchers.IO
        )

        assertThrows<CancellationException> {
            repo.getNewsForSymbol("SPY", forceRefresh = true)
        }
    }
}
