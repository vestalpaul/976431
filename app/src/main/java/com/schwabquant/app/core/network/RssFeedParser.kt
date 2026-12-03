package com.schwabquant.app.core.network

import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import java.io.StringReader
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Pure-JVM, XXE-hardened parser for RSS 2.0 (<item>) and Atom (<entry>) news feeds.
 */
@Singleton
class RssFeedParser @Inject constructor() {

    fun parse(
        xmlPayload: String,
        symbol: String,
        sourceName: String,
        forceTickerSpecific: Boolean = false,
        nowEpochMs: Long = System.currentTimeMillis()
    ): List<MarketNewsItem> {
        val trimmedXml = xmlPayload.trim()
        if (trimmedXml.isBlank()) return emptyList()

        val normalizedSymbol = symbol.trim().uppercase(Locale.US)
        val normalizedSource = sourceName.trim().ifBlank { "RSS" }

        val document = try {
            val (builder, disallowDoctypeApplied) = createHardenedDocumentBuilder()
            if (!disallowDoctypeApplied && DOCTYPE_OR_ENTITY_REGEX.containsMatchIn(trimmedXml)) {
                return emptyList()
            }
            builder.parse(InputSource(StringReader(trimmedXml)))
        } catch (_: Exception) {
            return emptyList()
        }

        val itemElements = collectElementsByLocalName(document.documentElement, "item")
        val rawRecords = if (itemElements.isNotEmpty()) {
            itemElements.map { extractRssItem(it) }
        } else {
            collectElementsByLocalName(document.documentElement, "entry")
                .map { extractAtomEntry(it) }
        }

        return rawRecords.mapNotNull { record ->
            val cleanUrl = record.link.trim()
            if (!isSafeExternalNewsUrl(cleanUrl)) return@mapNotNull null

            val cleanHeadline = cleanHtmlText(record.title)
            if (cleanHeadline.isBlank()) return@mapNotNull null

            val cleanSummary = record.summary
                ?.let { cleanHtmlText(it) }
                ?.takeIf { it.isNotBlank() }

            val publishedMs = parseFeedTimestamp(record.publishedRaw, nowEpochMs)
            val tickerSpecific = forceTickerSpecific ||
                matchesTicker(normalizedSymbol, cleanHeadline, cleanSummary)

            val idBasis = "${normalizedSource}|${normalizedSymbol}|${record.guid ?: cleanUrl}|$cleanUrl"
            MarketNewsItem(
                id = "rss_${sha256Prefix(idBasis)}",
                symbol = normalizedSymbol,
                headline = cleanHeadline,
                summary = cleanSummary,
                sourceName = normalizedSource,
                category = NewsSourceCategory.RSS_PUBLISHER,
                publishedEpochMillis = publishedMs,
                url = cleanUrl,
                isTickerSpecific = tickerSpecific,
                filingFormType = null
            )
        }
    }

    private fun createHardenedDocumentBuilder(): Pair<DocumentBuilder, Boolean> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isCoalescing = true
        factory.isExpandEntityReferences = false
        runCatching { factory.isXIncludeAware = false }

        val disallowDoctypeApplied = runCatching {
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            true
        }.getOrDefault(false)

        runCatching { factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
        runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
        runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalDTD", "") }
        runCatching { factory.setAttribute("http://javax.xml.XMLConstants/property/accessExternalSchema", "") }

        val builder = factory.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> InputSource(StringReader("")) }
        builder.setErrorHandler(SILENT_ERROR_HANDLER)
        return builder to disallowDoctypeApplied
    }

    private fun extractRssItem(item: Element): RawFeedRecord {
        val title = firstChildText(item, "title").orEmpty()
        val link = firstChildText(item, "link").orEmpty()
        val summary = firstChildText(item, "description")
            ?: firstChildText(item, "encoded")
            ?: firstChildText(item, "summary")
        val published = firstChildText(item, "pubDate")
            ?: firstChildText(item, "date")
            ?: firstChildText(item, "published")
            ?: firstChildText(item, "updated")
        val guid = firstChildText(item, "guid")
        return RawFeedRecord(
            title = title,
            link = link,
            summary = summary,
            publishedRaw = published,
            guid = guid
        )
    }

    private fun extractAtomEntry(entry: Element): RawFeedRecord {
        val title = firstChildText(entry, "title").orEmpty()
        val link = extractAtomLink(entry)
        val summary = firstChildText(entry, "summary")
            ?: firstChildText(entry, "content")
        val published = firstChildText(entry, "published")
            ?: firstChildText(entry, "updated")
            ?: firstChildText(entry, "date")
        val id = firstChildText(entry, "id")
        return RawFeedRecord(
            title = title,
            link = link,
            summary = summary,
            publishedRaw = published,
            guid = id
        )
    }

    private fun extractAtomLink(entry: Element): String {
        val linkElements = directChildElements(entry, "link")
        if (linkElements.isEmpty()) return ""

        val alternateHref = linkElements.firstNotNullOfOrNull { el ->
            val rel = el.getAttribute("rel").trim()
            val href = el.getAttribute("href").trim()
            if (href.isNotEmpty() && (rel.isEmpty() || rel.equals("alternate", ignoreCase = true))) {
                href
            } else {
                null
            }
        }
        if (alternateHref != null) return alternateHref

        val anyHref = linkElements.firstNotNullOfOrNull { el ->
            el.getAttribute("href").trim().takeIf { it.isNotEmpty() }
        }
        if (anyHref != null) return anyHref

        return linkElements.firstNotNullOfOrNull { el ->
            el.textContent?.trim()?.takeIf { it.isNotEmpty() }
        }.orEmpty()
    }

    private fun collectElementsByLocalName(root: Element?, targetName: String): List<Element> {
        if (root == null) return emptyList()
        val results = mutableListOf<Element>()
        val queue = ArrayDeque<Element>()
        queue.add(root)
        while (queue.isNotEmpty()) {
            val current = queue.removeFirst()
            if (elementLocalName(current).equals(targetName, ignoreCase = true)) {
                results.add(current)
            }
            val children = current.childNodes
            for (i in 0 until children.length) {
                val child = children.item(i)
                if (child is Element) {
                    queue.add(child)
                }
            }
        }
        return results
    }

    private fun directChildElements(parent: Element, targetName: String): List<Element> {
        val results = mutableListOf<Element>()
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element && elementLocalName(child).equals(targetName, ignoreCase = true)) {
                results.add(child)
            }
        }
        return results
    }

    private fun firstChildText(parent: Element, targetName: String): String? {
        val children = parent.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            if (child is Element && elementLocalName(child).equals(targetName, ignoreCase = true)) {
                val text = child.textContent
                if (!text.isNullOrBlank()) return text
            }
        }
        return null
    }

    private fun elementLocalName(element: Element): String {
        val local = element.localName
        if (!local.isNullOrBlank()) return local
        return element.tagName.substringAfter(':')
    }

    private fun cleanHtmlText(raw: String): String {
        if (raw.isBlank()) return ""
        val withBlockBreaks = BLOCK_BREAK_TAG_REGEX.replace(raw, " ")
        val withoutTags = HTML_TAG_REGEX.replace(withBlockBreaks, "")
        val unescaped = unescapeHtmlEntities(withoutTags)
        return WHITESPACE_REGEX.replace(unescaped, " ").trim()
    }

    private fun unescapeHtmlEntities(input: String): String {
        return HTML_ENTITY_REGEX.replace(input) { match ->
            val entity = match.groupValues[1]
            when {
                entity.startsWith("#x", ignoreCase = true) -> {
                    val codePoint = entity.substring(2).toIntOrNull(16)
                    codePointToString(codePoint) ?: match.value
                }
                entity.startsWith("#") -> {
                    val codePoint = entity.substring(1).toIntOrNull(10)
                    codePointToString(codePoint) ?: match.value
                }
                else -> NAMED_HTML_ENTITIES[entity.lowercase(Locale.US)] ?: match.value
            }
        }
    }

    private fun codePointToString(codePoint: Int?): String? {
        if (codePoint == null || codePoint <= 0 || codePoint > Character.MAX_CODE_POINT) return null
        if (codePoint == 160) return " "
        if (!Character.isValidCodePoint(codePoint)) return null
        return String(Character.toChars(codePoint))
    }

    private fun parseFeedTimestamp(raw: String?, fallbackEpochMs: Long): Long {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return fallbackEpochMs

        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(trimmed, DateTimeFormatter.ISO_OFFSET_DATE_TIME).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(trimmed, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }

        val normalizedRfc = normalizeRfcTimezone(trimmed)
        runCatching { return ZonedDateTime.parse(normalizedRfc, FLEXIBLE_RFC_1123_FORMATTER).toInstant().toEpochMilli() }
        runCatching { return ZonedDateTime.parse(normalizedRfc, RFC_NO_DOW_FORMATTER).toInstant().toEpochMilli() }
        runCatching { return LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME).toInstant(ZoneOffset.UTC).toEpochMilli() }
        runCatching { return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() }

        return fallbackEpochMs
    }

    private fun normalizeRfcTimezone(raw: String): String {
        val parts = raw.trim().split(WHITESPACE_REGEX)
        if (parts.isEmpty()) return raw
        val last = parts.last().uppercase(Locale.US)
        val offset = TZ_ABBREVIATION_OFFSETS[last] ?: return raw
        return (parts.dropLast(1) + offset).joinToString(" ")
    }

    private fun matchesTicker(
        normalizedSymbol: String,
        headline: String,
        summary: String?
    ): Boolean {
        if (normalizedSymbol.isBlank()) return false
        val combined = if (summary.isNullOrBlank()) headline else "$headline $summary"
        val escaped = Regex.escape(normalizedSymbol)
        val regex = if (normalizedSymbol.length <= 2) {
            Regex("(?<![A-Za-z0-9_])\\$?$escaped(?![A-Za-z0-9_])")
        } else {
            Regex("(?<![A-Za-z0-9_])\\$?$escaped(?![A-Za-z0-9_])", RegexOption.IGNORE_CASE)
        }
        return regex.containsMatchIn(combined)
    }

    private fun sha256Prefix(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(input.toByteArray(StandardCharsets.UTF_8))
        return buildString(16) {
            for (i in 0 until 8) {
                val b = digest[i].toInt() and 0xFF
                append(HEX_CHARS[b ushr 4])
                append(HEX_CHARS[b and 0x0F])
            }
        }
    }

    private data class RawFeedRecord(
        val title: String,
        val link: String,
        val summary: String?,
        val publishedRaw: String?,
        val guid: String?
    )

    companion object {
        private val DOCTYPE_OR_ENTITY_REGEX = Regex("<!\\s*(DOCTYPE|ENTITY)\\b", RegexOption.IGNORE_CASE)
        private val BLOCK_BREAK_TAG_REGEX = Regex("<\\s*/?\\s*(br|p|div|li|tr|h[1-6])\\b[^>]*>", RegexOption.IGNORE_CASE)
        private val HTML_TAG_REGEX = Regex("<[^>]*>")
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val HTML_ENTITY_REGEX = Regex("&(#x[0-9a-fA-F]+|#\\d+|[a-zA-Z][a-zA-Z0-9]+);")
        private const val HEX_CHARS = "0123456789abcdef"

        private val NAMED_HTML_ENTITIES = mapOf(
            "amp" to "&",
            "lt" to "<",
            "gt" to ">",
            "quot" to "\"",
            "apos" to "'",
            "nbsp" to " ",
            "ndash" to "\u2013",
            "mdash" to "\u2014",
            "lsquo" to "\u2018",
            "rsquo" to "\u2019",
            "ldquo" to "\u201C",
            "rdquo" to "\u201D",
            "hellip" to "\u2026"
        )

        private val TZ_ABBREVIATION_OFFSETS = mapOf(
            "UTC" to "+0000",
            "UT" to "+0000",
            "GMT" to "+0000",
            "Z" to "+0000",
            "EST" to "-0500",
            "EDT" to "-0400",
            "CST" to "-0600",
            "CDT" to "-0500",
            "MST" to "-0700",
            "MDT" to "-0600",
            "PST" to "-0800",
            "PDT" to "-0700"
        )

        private val FLEXIBLE_RFC_1123_FORMATTER: DateTimeFormatter = DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("[EEE, ]d MMM uuuu HH:mm[:ss] Z")
            .toFormatter(Locale.US)

        private val RFC_NO_DOW_FORMATTER: DateTimeFormatter = DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("d MMM uuuu HH:mm[:ss] Z")
            .toFormatter(Locale.US)

        private val SILENT_ERROR_HANDLER = object : ErrorHandler {
            override fun warning(exception: SAXParseException) = Unit
            override fun error(exception: SAXParseException) {
                throw exception
            }

            override fun fatalError(exception: SAXParseException) {
                throw exception
            }
        }
    }
}
