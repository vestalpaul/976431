package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.time.Instant

class RssFeedParserTest {

    private val parser = RssFeedParser()

    @Test
    fun `parsesRss20FeedStripsHtmlUnescapesEntitiesAndParsesRfc1123Date`() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Market Feed</title>
                <item>
                  <title><![CDATA[NVDA &amp; AMD&#39;s AI Boom]]></title>
                  <link>https://news.example.com/articles/nvda-ai</link>
                  <description><![CDATA[<p>Chips rally &nbsp; after Q3&mdash;beat.</p><p>Guidance raised.</p>]]></description>
                  <pubDate>Thu, 03 Dec 2026 15:30:00 GMT</pubDate>
                  <guid>guid-nvda-1</guid>
                </item>
              </channel>
            </rss>
        """.trimIndent()

        val items = parser.parse(
            xmlPayload = xml,
            symbol = "nvda",
            sourceName = "Yahoo Finance",
            nowEpochMs = 1_700_000_000_000L
        )

        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("NVDA", item.symbol)
        assertEquals("NVDA & AMD's AI Boom", item.headline)
        assertEquals("Chips rally after Q3\u2014beat. Guidance raised.", item.summary)
        assertEquals("Yahoo Finance", item.sourceName)
        assertEquals(NewsSourceCategory.RSS_PUBLISHER, item.category)
        assertEquals(Instant.parse("2026-12-03T15:30:00Z").toEpochMilli(), item.publishedEpochMillis)
        assertEquals("https://news.example.com/articles/nvda-ai", item.url)
        assertTrue(item.isTickerSpecific)
    }

    @Test
    fun `parsesAtomFeedPreferringAlternateHrefAndIso8601Timestamp`() {
        val atomXml = """
            <?xml version="1.0" encoding="utf-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Atom Market Feed</title>
              <entry>
                <id>tag:example.com,2026:atom-1</id>
                <title>Broad Semiconductor Demand Strengthens</title>
                <link rel="self" href="https://feeds.example.com/atom.xml" />
                <link rel="alternate" href="https://news.example.com/atom/semis-1" />
                <updated>2026-12-03T18:45:00Z</updated>
                <summary type="html">&lt;b&gt;NVDA&lt;/b&gt; leads data-center demand.</summary>
              </entry>
            </feed>
        """.trimIndent()

        val items = parser.parse(
            xmlPayload = atomXml,
            symbol = "NVDA",
            sourceName = "AtomWire",
            nowEpochMs = 1_700_000_000_000L
        )

        assertEquals(1, items.size)
        val item = items.single()
        assertEquals("Broad Semiconductor Demand Strengthens", item.headline)
        assertEquals("NVDA leads data-center demand.", item.summary)
        assertEquals("https://news.example.com/atom/semis-1", item.url)
        assertEquals(Instant.parse("2026-12-03T18:45:00Z").toEpochMilli(), item.publishedEpochMillis)
        assertTrue(item.isTickerSpecific)
    }

    @Test
    fun `rejectsXxeDoctypePayloadsWithoutFileAccessOrCrash`() {
        val secretFile = Files.createTempFile("xxe_secret", ".txt")
        try {
            secretFile.toFile().writeText("TOP_SECRET_CREDENTIAL")
            val fileUri = secretFile.toUri().toString()
            val xxeEtcPasswd = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
                <rss version="2.0"><channel><item>
                  <title>&xxe;</title>
                  <link>https://news.example.com/xxe</link>
                </item></channel></rss>
            """.trimIndent()

            val xxeTempFile = """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE foo [ <!ENTITY xxe SYSTEM "$fileUri"> ]>
                <rss version="2.0"><channel><item>
                  <title>&xxe;</title>
                  <link>https://news.example.com/xxe-temp</link>
                </item></channel></rss>
            """.trimIndent()

            assertTrue(parser.parse(xxeEtcPasswd, "NVDA", "EvilFeed").isEmpty())
            assertTrue(parser.parse(xxeTempFile, "NVDA", "EvilFeed").isEmpty())
        } finally {
            Files.deleteIfExists(secretFile)
        }
    }

    @Test
    fun `filtersUnsafeLinksAndValidatesSafeExternalUrls`() {
        val xml = """
            <rss version="2.0"><channel>
              <item>
                <title>XSS Link</title>
                <link>javascript:alert(1)</link>
              </item>
              <item>
                <title>Plaintext HTTP Link</title>
                <link>http://insecure.example.com/news</link>
              </item>
              <item>
                <title>File Link</title>
                <link>file:///etc/passwd</link>
              </item>
              <item>
                <title>UserInfo Link</title>
                <link>https://user:pass@example.com/news</link>
              </item>
              <item>
                <title>Valid HTTPS Article</title>
                <link>https://safe.example.com/markets/nvda</link>
              </item>
            </channel></rss>
        """.trimIndent()

        val fallbackNow = 1_796_311_800_000L
        val items = parser.parse(xml, "NVDA", "Feed", nowEpochMs = fallbackNow)

        assertEquals(1, items.size)
        assertEquals("https://safe.example.com/markets/nvda", items.single().url)
        assertEquals(fallbackNow, items.single().publishedEpochMillis)

        assertFalse(isSafeExternalNewsUrl(null))
        assertFalse(isSafeExternalNewsUrl("   "))
        assertFalse(isSafeExternalNewsUrl("http://example.com/news"))
        assertFalse(isSafeExternalNewsUrl("javascript:alert(1)"))
        assertFalse(isSafeExternalNewsUrl("file:///etc/passwd"))
        assertFalse(isSafeExternalNewsUrl("data:text/html,<script>alert(1)</script>"))
        assertFalse(isSafeExternalNewsUrl("intent://scan/#Intent;scheme=zxing;end"))
        assertFalse(isSafeExternalNewsUrl("content://com.example.provider/item"))
        assertFalse(isSafeExternalNewsUrl("https://localhost/news"))
        assertFalse(isSafeExternalNewsUrl("https://example.com/has space"))
        assertTrue(isSafeExternalNewsUrl("https://www.sec.gov/Archives/edgar/data/1045810/001/a.htm"))
    }

    @Test
    fun `enforcesWordBoundaryAndCaseSensitiveShortTickerMatching`() {
        val xml = """
            <rss version="2.0"><channel>
              <item>
                <title>Chip stocks climb based on earnings</title>
                <link>https://news.example.com/1</link>
              </item>
              <item>
                <title>ON Semiconductor (ON) posts beat</title>
                <link>https://news.example.com/2</link>
              </item>
              <item>
                <title>Analyst upgrades ${'$'}ON ahead of cycle</title>
                <link>https://news.example.com/3</link>
              </item>
              <item>
                <title>Guidance raised by (NASDAQ: ON) today</title>
                <link>https://news.example.com/4</link>
              </item>
            </channel></rss>
        """.trimIndent()

        val onItems = parser.parse(xml, symbol = "ON", sourceName = "News")
        assertEquals(4, onItems.size)
        assertFalse(onItems[0].isTickerSpecific, "Lowercase 'on' must not false-positive")
        assertTrue(onItems[1].isTickerSpecific)
        assertTrue(onItems[2].isTickerSpecific)
        assertTrue(onItems[3].isTickerSpecific)

        val nvdaXml = """
            <rss version="2.0"><channel>
              <item>
                <title>NVDA rallies after keynote</title>
                <link>https://news.example.com/nvda-1</link>
              </item>
              <item>
                <title>NVDAA ETF flows hit record</title>
                <link>https://news.example.com/nvda-2</link>
              </item>
            </channel></rss>
        """.trimIndent()
        val nvdaItems = parser.parse(nvdaXml, symbol = "NVDA", sourceName = "News")
        assertEquals(2, nvdaItems.size)
        assertTrue(nvdaItems[0].isTickerSpecific)
        assertFalse(nvdaItems[1].isTickerSpecific, "Partial superstring NVDAA must not match NVDA")
    }
}
