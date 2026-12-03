package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pure-JVM parser for SEC EDGAR company_tickers.json and submissions/CIK{cik10}.json endpoints.
 */
@Singleton
class SecEdgarParser @Inject constructor() {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun parseCompanyTickersJson(rawJson: String): Map<String, String> {
        if (rawJson.isBlank()) return emptyMap()
        val root = try {
            json.parseToJsonElement(rawJson)
        } catch (_: Exception) {
            return emptyMap()
        }
        val obj = root as? JsonObject ?: return emptyMap()
        val result = LinkedHashMap<String, String>(obj.size)
        for (value in obj.values) {
            val entry = value as? JsonObject ?: continue
            val ticker = (entry["ticker"] as? JsonPrimitive)
                ?.contentOrNull
                ?.trim()
                ?.uppercase(Locale.US)
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            val cikRaw = (entry["cik_str"] as? JsonPrimitive)
                ?.contentOrNull
                ?.trim()
                ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
                ?: continue
            val cik10 = cikRaw.padStart(10, '0')
            result.putIfAbsent(ticker, cik10)
        }
        return result
    }

    fun parseSubmissionsJson(
        symbol: String,
        cik10: String,
        rawJson: String,
        maxFilings: Int = 20
    ): List<MarketNewsItem> {
        if (rawJson.isBlank() || maxFilings <= 0) return emptyList()

        val normalizedSymbol = symbol.trim().uppercase(Locale.US)
        val normalizedCik = cik10.trim().filter(Char::isDigit)
        if (normalizedSymbol.isBlank() || normalizedCik.isBlank()) return emptyList()

        val response = try {
            json.decodeFromString(SecSubmissionsResponse.serializer(), rawJson)
        } catch (_: Exception) {
            return emptyList()
        }

        val recent = response.filings?.recent ?: return emptyList()
        val rowCount = minOf(
            recent.accessionNumber.size,
            recent.filingDate.size,
            recent.form.size,
            recent.primaryDocument.size
        )
        if (rowCount == 0) return emptyList()

        val unpaddedCik = normalizedCik.trimStart('0').ifEmpty { "0" }
        val companyName = response.name?.trim()?.takeIf { it.isNotEmpty() }
        val items = ArrayList<MarketNewsItem>(minOf(rowCount, maxFilings))

        for (index in 0 until rowCount) {
            val formType = recent.form[index]?.trim()?.uppercase(Locale.US) ?: continue
            if (formType !in SUPPORTED_FORMS) continue

            val accession = recent.accessionNumber[index]?.trim()?.takeIf { it.isNotEmpty() } ?: continue
            val accessionNoDashes = accession.replace("-", "")
            if (accessionNoDashes.isBlank() || !accessionNoDashes.all(Char::isLetterOrDigit)) continue

            val primaryDocument = recent.primaryDocument[index]
                ?.trim()
                ?.trimStart('/')
                ?.takeIf { it.isNotEmpty() }
                ?: continue
            if (primaryDocument.contains("..") ||
                primaryDocument.contains('\\') ||
                primaryDocument.any { it.isWhitespace() || it.isISOControl() }
            ) {
                continue
            }

            val filingUrl = "https://www.sec.gov/Archives/edgar/data/$unpaddedCik/$accessionNoDashes/$primaryDocument"
            if (!isSafeExternalNewsUrl(filingUrl)) continue

            val filingDateRaw = recent.filingDate[index]?.trim().orEmpty()
            val publishedEpochMs = parseFilingDateEpochMillis(filingDateRaw)
            val reportDateRaw = recent.reportDate.getOrNull(index)?.trim()?.takeIf { it.isNotEmpty() }
            val description = recent.primaryDocDescription
                .getOrNull(index)
                ?.trim()
                ?.takeIf { it.isNotEmpty() && !it.equals(formType, ignoreCase = true) }

            val headline = if (description != null) {
                "$normalizedSymbol Form $formType — $description"
            } else {
                "$normalizedSymbol Form $formType Filing"
            }

            val summary = buildString {
                append(companyName ?: normalizedSymbol)
                if (filingDateRaw.isNotEmpty()) {
                    append(" • Filed ")
                    append(filingDateRaw)
                }
                if (reportDateRaw != null) {
                    append(" • Period ")
                    append(reportDateRaw)
                }
                append(" • ")
                append(accession)
            }

            items.add(
                MarketNewsItem(
                    id = "sec_${normalizedCik}_$accessionNoDashes",
                    symbol = normalizedSymbol,
                    headline = headline,
                    summary = summary,
                    sourceName = SEC_SOURCE_NAME,
                    category = NewsSourceCategory.SEC_EDGAR,
                    publishedEpochMillis = publishedEpochMs,
                    url = filingUrl,
                    isTickerSpecific = true,
                    filingFormType = formType
                )
            )
        }

        return items
            .sortedByDescending { it.publishedEpochMillis }
            .take(maxFilings)
    }

    private fun parseFilingDateEpochMillis(rawDate: String): Long {
        if (rawDate.isBlank()) return 0L
        return try {
            LocalDate.parse(rawDate, DateTimeFormatter.ISO_LOCAL_DATE)
                .atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
        } catch (_: Exception) {
            0L
        }
    }

    @Serializable
    private data class SecSubmissionsResponse(
        val name: String? = null,
        val filings: SecFilingsEnvelope? = null
    )

    @Serializable
    private data class SecFilingsEnvelope(
        val recent: SecRecentFilings? = null
    )

    @Serializable
    private data class SecRecentFilings(
        val accessionNumber: List<String?> = emptyList(),
        val filingDate: List<String?> = emptyList(),
        val reportDate: List<String?> = emptyList(),
        val form: List<String?> = emptyList(),
        val primaryDocument: List<String?> = emptyList(),
        val primaryDocDescription: List<String?> = emptyList()
    )

    companion object {
        private const val SEC_SOURCE_NAME = "SEC EDGAR"
        private val SUPPORTED_FORMS = setOf("8-K", "10-Q", "10-K", "4")
    }
}
