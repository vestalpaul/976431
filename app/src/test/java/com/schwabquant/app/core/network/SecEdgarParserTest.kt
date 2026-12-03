package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.NewsSourceCategory
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.ZoneOffset

class SecEdgarParserTest {

    private val parser = SecEdgarParser()

    @Test
    fun `parsesCompanyTickersJsonAndZeroPadsCikToTenDigits`() {
        val rawJson = """
            {
              "0": {"cik_str": 1045810, "ticker": "nvda", "title": "NVIDIA CORP"},
              "1": {"cik_str": "320193", "ticker": "AAPL", "title": "Apple Inc."},
              "2": {"cik_str": 789019, "ticker": " MSFT ", "title": "MICROSOFT CORP"}
            }
        """.trimIndent()

        val mapping = parser.parseCompanyTickersJson(rawJson)

        assertEquals(3, mapping.size)
        assertEquals("0001045810", mapping["NVDA"])
        assertEquals("0000320193", mapping["AAPL"])
        assertEquals("0000789019", mapping["MSFT"])
        assertTrue(parser.parseCompanyTickersJson("{bad json").isEmpty())
    }

    @Test
    fun `parsesSubmissionsJsonFiltersSupportedFormsAndBuildsExactSecUrls`() {
        val submissionsJson = """
            {
              "cik": "0001045810",
              "name": "NVIDIA CORP",
              "filings": {
                "recent": {
                  "accessionNumber": [
                    "0001045810-26-000010",
                    "0001045810-26-000009",
                    "0001045810-26-000008",
                    "0001045810-26-000007",
                    "0001045810-26-000006",
                    "0001045810-26-000005"
                  ],
                  "filingDate": [
                    "2026-11-19",
                    "2026-11-15",
                    "2026-10-01",
                    "2026-08-28",
                    "2026-03-20",
                    "2026-01-10"
                  ],
                  "reportDate": [
                    "2026-10-25",
                    "2026-11-14",
                    "2026-10-01",
                    "2026-07-27",
                    "2026-01-25",
                    "2026-01-10"
                  ],
                  "form": [
                    "8-K",
                    "4",
                    "S-3",
                    "10-Q",
                    "10-K",
                    "8-K"
                  ],
                  "primaryDocument": [
                    "nvda-20261119.htm",
                    "xslF345X05/wk-form4.xml",
                    "prospectus.htm",
                    "nvda-2026q3.htm",
                    "nvda-202610k.htm",
                    "../traversal.htm"
                  ],
                  "primaryDocDescription": [
                    "Current report item 2.02",
                    "Statement of changes in beneficial ownership",
                    "Registration statement",
                    "Quarterly report",
                    "Annual report",
                    "Invalid path"
                  ]
                }
              }
            }
        """.trimIndent()

        val items = parser.parseSubmissionsJson(
            symbol = "nvda",
            cik10 = "0001045810",
            rawJson = submissionsJson,
            maxFilings = 20
        )

        assertEquals(4, items.size)

        val form8k = items[0]
        assertEquals("NVDA", form8k.symbol)
        assertEquals("8-K", form8k.filingFormType)
        assertEquals(NewsSourceCategory.SEC_EDGAR, form8k.category)
        assertEquals("SEC EDGAR", form8k.sourceName)
        assertTrue(form8k.isTickerSpecific)
        assertEquals(
            "https://www.sec.gov/Archives/edgar/data/1045810/000104581026000010/nvda-20261119.htm",
            form8k.url
        )
        assertEquals(
            LocalDate.of(2026, 11, 19).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            form8k.publishedEpochMillis
        )

        assertEquals("4", items[1].filingFormType)
        assertEquals(
            "https://www.sec.gov/Archives/edgar/data/1045810/000104581026000009/xslF345X05/wk-form4.xml",
            items[1].url
        )
        assertEquals("10-Q", items[2].filingFormType)
        assertEquals("10-K", items[3].filingFormType)

        val capped = parser.parseSubmissionsJson(
            symbol = "NVDA",
            cik10 = "0001045810",
            rawJson = submissionsJson,
            maxFilings = 2
        )
        assertEquals(2, capped.size)
    }
}
