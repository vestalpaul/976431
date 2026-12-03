package com.schwabquant.app.data.repository

import com.schwabquant.app.core.network.NewsArticleAggregator
import com.schwabquant.app.core.network.RssFeedParser
import com.schwabquant.app.core.network.SecEdgarParser
import com.schwabquant.app.core.security.CredentialVault
import com.schwabquant.app.data.remote.api.CuratedRssSourceSpec
import com.schwabquant.app.data.remote.api.FinnhubNewsItemDto
import com.schwabquant.app.data.remote.api.MarketNewsEndpoints
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.di.NewsOkHttpClient
import com.schwabquant.app.domain.model.MarketNewsFeedResult
import com.schwabquant.app.domain.model.MarketNewsItem
import com.schwabquant.app.domain.model.NewsSourceCategory
import com.schwabquant.app.domain.model.isSafeExternalNewsUrl
import com.schwabquant.app.domain.repository.MarketNewsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Enforces <= 5 req/sec spacing for SEC EDGAR REST calls.
 */
class SecEdgarRateLimiter(
    private val minIntervalMs: Long = 210L,
    private val nowProvider: () -> Long = System::currentTimeMillis
) {
    private val mutex = Mutex()
    private var lastRequestAtMs: Long = Long.MIN_VALUE

    suspend fun acquire() {
        mutex.withLock {
            val now = nowProvider()
            if (lastRequestAtMs != Long.MIN_VALUE) {
                val elapsed = now - lastRequestAtMs
                val waitMs = minIntervalMs - elapsed
                if (waitMs > 0L) {
                    delay(waitMs)
                }
            }
            lastRequestAtMs = nowProvider()
        }
    }
}

@Singleton
class MarketNewsRepositoryImpl internal constructor(
    private val okHttpClient: OkHttpClient,
    private val credentialVault: CredentialVault,
    private val json: Json,
    private val rssFeedParser: RssFeedParser,
    private val secEdgarParser: SecEdgarParser,
    private val newsArticleAggregator: NewsArticleAggregator,
    private val secCompanyTickersUrl: String = MarketNewsEndpoints.SEC_COMPANY_TICKERS_URL,
    private val secSubmissionsBaseUrl: String = MarketNewsEndpoints.SEC_SUBMISSIONS_BASE_URL,
    private val finnhubCompanyNewsUrl: String = MarketNewsEndpoints.FINNHUB_COMPANY_NEWS_URL,
    private val rssSources: List<CuratedRssSourceSpec> = MarketNewsEndpoints.DEFAULT_RSS_SOURCES,
    private val rateLimiter: SecEdgarRateLimiter = SecEdgarRateLimiter(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val nowEpochMsProvider: () -> Long = System::currentTimeMillis
) : MarketNewsRepository {

    @Inject
    constructor(
        @NewsOkHttpClient okHttpClient: OkHttpClient,
        credentialVault: CredentialVault,
        json: Json,
        rssFeedParser: RssFeedParser,
        secEdgarParser: SecEdgarParser,
        newsArticleAggregator: NewsArticleAggregator
    ) : this(
        okHttpClient = okHttpClient,
        credentialVault = credentialVault,
        json = json,
        rssFeedParser = rssFeedParser,
        secEdgarParser = secEdgarParser,
        newsArticleAggregator = newsArticleAggregator,
        secCompanyTickersUrl = MarketNewsEndpoints.SEC_COMPANY_TICKERS_URL,
        secSubmissionsBaseUrl = MarketNewsEndpoints.SEC_SUBMISSIONS_BASE_URL,
        finnhubCompanyNewsUrl = MarketNewsEndpoints.FINNHUB_COMPANY_NEWS_URL,
        rssSources = MarketNewsEndpoints.DEFAULT_RSS_SOURCES,
        rateLimiter = SecEdgarRateLimiter(),
        ioDispatcher = Dispatchers.IO,
        nowEpochMsProvider = System::currentTimeMillis
    )

    private data class CachedTickers(
        val tickerToCik: Map<String, String>,
        val fetchedAtEpochMs: Long
    )

    private val tickerMapMutex = Mutex()

    @Volatile
    private var cachedTickers: CachedTickers? = null

    private val symbolNewsCache = ConcurrentHashMap<String, MarketNewsFeedResult>()

    override suspend fun getNewsForSymbol(
        symbol: String,
        forceRefresh: Boolean
    ): MarketNewsFeedResult {
        val cleanSymbol = normalizeSymbol(symbol)
        val nowMs = nowEpochMsProvider()
        val finnhubKey = credentialVault.getFinnhubApiKey()?.trim()?.takeIf { it.isNotEmpty() }
        val finnhubConfigured = finnhubKey != null

        if (!forceRefresh) {
            val cached = symbolNewsCache[cleanSymbol]
            if (cached != null &&
                cached.finnhubConfigured == finnhubConfigured &&
                (nowMs - cached.fetchedAtEpochMillis) <= NEWS_CACHE_TTL_MS
            ) {
                return cached
            }
        }

        val warnings = Collections.synchronizedList(mutableListOf<String>())
        val collected = coroutineScope {
            val secDeferred = async {
                fetchSecEdgarFilings(cleanSymbol, warnings)
            }
            val rssDeferreds = rssSources.map { spec ->
                async {
                    fetchRssSource(cleanSymbol, spec, nowMs, warnings)
                }
            }
            val finnhubDeferred = if (finnhubKey != null) {
                async {
                    fetchFinnhubNews(cleanSymbol, finnhubKey, nowMs, warnings)
                }
            } else {
                null
            }

            val combined = ArrayList<MarketNewsItem>()
            combined.addAll(secDeferred.await())
            rssDeferreds.awaitAll().forEach { combined.addAll(it) }
            if (finnhubDeferred != null) {
                combined.addAll(finnhubDeferred.await())
            }
            combined
        }

        val merged = newsArticleAggregator.mergeAndDeduplicate(collected, maxItems = MAX_MERGED_ITEMS)
        val result = MarketNewsFeedResult(
            symbol = cleanSymbol,
            items = merged,
            finnhubConfigured = finnhubConfigured,
            sourceWarnings = warnings.toList().distinct(),
            fetchedAtEpochMillis = nowEpochMsProvider()
        )
        symbolNewsCache[cleanSymbol] = result
        return result
    }

    private suspend fun fetchSecEdgarFilings(
        symbol: String,
        warnings: MutableList<String>
    ): List<MarketNewsItem> {
        return try {
            val tickerMap = loadOrRefreshTickerMap()
            val cik10 = tickerMap[symbol] ?: return emptyList()
            rateLimiter.acquire()
            val base = secSubmissionsBaseUrl.trimEnd('/')
            val url = "$base/CIK$cik10.json"
            val body = executeGet(
                url = url,
                headers = mapOf(
                    "User-Agent" to MarketNewsEndpoints.SEC_USER_AGENT,
                    "Accept" to "application/json"
                )
            )
            secEdgarParser.parseSubmissionsJson(symbol = symbol, cik10 = cik10, rawJson = body)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            warnings += "SEC EDGAR unavailable (${t.message?.take(60) ?: "network error"})"
            emptyList()
        }
    }

    private suspend fun loadOrRefreshTickerMap(): Map<String, String> {
        val now = nowEpochMsProvider()
        cachedTickers?.let { cached ->
            if ((now - cached.fetchedAtEpochMs) <= TICKERS_CACHE_TTL_MS && cached.tickerToCik.isNotEmpty()) {
                return cached.tickerToCik
            }
        }
        return tickerMapMutex.withLock {
            val recheckNow = nowEpochMsProvider()
            cachedTickers?.let { cached ->
                if ((recheckNow - cached.fetchedAtEpochMs) <= TICKERS_CACHE_TTL_MS &&
                    cached.tickerToCik.isNotEmpty()
                ) {
                    return@withLock cached.tickerToCik
                }
            }
            rateLimiter.acquire()
            val rawJson = executeGet(
                url = secCompanyTickersUrl,
                headers = mapOf(
                    "User-Agent" to MarketNewsEndpoints.SEC_USER_AGENT,
                    "Accept" to "application/json"
                )
            )
            val parsed = secEdgarParser.parseCompanyTickersJson(rawJson)
            if (parsed.isNotEmpty()) {
                cachedTickers = CachedTickers(parsed, nowEpochMsProvider())
            }
            parsed
        }
    }

    private suspend fun fetchRssSource(
        symbol: String,
        spec: CuratedRssSourceSpec,
        nowMs: Long,
        warnings: MutableList<String>
    ): List<MarketNewsItem> {
        return try {
            val encodedSymbol = URLEncoder.encode(symbol, StandardCharsets.UTF_8.name())
            val url = spec.urlTemplate.replace("{SYMBOL}", encodedSymbol)
            val xml = executeGet(
                url = url,
                headers = mapOf(
                    "User-Agent" to MarketNewsEndpoints.SEC_USER_AGENT,
                    "Accept" to "application/rss+xml, application/atom+xml, application/xml, text/xml"
                )
            )
            rssFeedParser.parse(
                xmlPayload = xml,
                symbol = symbol,
                sourceName = spec.sourceName,
                forceTickerSpecific = spec.forceTickerSpecific,
                nowEpochMs = nowMs
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            warnings += "${spec.sourceName} RSS unavailable (${t.message?.take(60) ?: "network error"})"
            emptyList()
        }
    }

    private suspend fun fetchFinnhubNews(
        symbol: String,
        apiKey: String,
        nowMs: Long,
        warnings: MutableList<String>
    ): List<MarketNewsItem> {
        return try {
            val today = Instant.ofEpochMilli(nowMs).atZone(ZoneOffset.UTC).toLocalDate()
            val fromDate = today.minusDays(FINNHUB_LOOKBACK_DAYS)
            val parsedBase = finnhubCompanyNewsUrl.toHttpUrlOrNull()
                ?: error("Invalid Finnhub base URL")
            val url = parsedBase.newBuilder()
                .addQueryParameter("symbol", symbol)
                .addQueryParameter("from", fromDate.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .addQueryParameter("to", today.format(DateTimeFormatter.ISO_LOCAL_DATE))
                .build()
                .toString()

            val body = executeGet(
                url = url,
                headers = mapOf(
                    MarketNewsEndpoints.HEADER_FINNHUB_TOKEN to apiKey,
                    "Accept" to "application/json"
                )
            )
            val dtos = json.decodeFromString(ListSerializer(FinnhubNewsItemDto.serializer()), body)
            dtos.mapNotNull { dto ->
                val urlStr = dto.url?.trim().orEmpty()
                val headline = dto.headline?.trim().orEmpty()
                if (headline.isEmpty() || !isSafeExternalNewsUrl(urlStr)) {
                    return@mapNotNull null
                }
                val publishedMs = (dto.datetime ?: 0L).let { sec ->
                    if (sec > 100_000_000_000L) sec else if (sec > 0L) sec * 1_000L else nowMs
                }
                MarketNewsItem(
                    id = "finnhub_${symbol}_${dto.id ?: urlStr.hashCode()}",
                    symbol = symbol,
                    headline = headline,
                    summary = dto.summary?.trim()?.takeIf { it.isNotEmpty() },
                    sourceName = dto.source?.trim()?.takeIf { it.isNotEmpty() } ?: "Finnhub",
                    category = NewsSourceCategory.FINNHUB,
                    publishedEpochMillis = publishedMs,
                    url = urlStr,
                    isTickerSpecific = true,
                    filingFormType = null
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            warnings += "Finnhub unavailable (${t.message?.take(60) ?: "network error"})"
            emptyList()
        }
    }

    private suspend fun executeGet(
        url: String,
        headers: Map<String, String>
    ): String = withContext(ioDispatcher) {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val request = builder.build()
        okHttpClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                error("HTTP ${response.code}")
            }
            response.body?.string().orEmpty()
        }
    }

    private fun normalizeSymbol(rawSymbol: String): String {
        val cleaned = SchwabSymbolNormalizer.toDisplaySymbol(rawSymbol)
            .uppercase(Locale.US)
            .filter { it.isLetterOrDigit() || it == '.' || it == '-' }
        return cleaned.ifEmpty { "SPY" }
    }

    companion object {
        private const val TICKERS_CACHE_TTL_MS = 24L * 60L * 60L * 1_000L
        private const val NEWS_CACHE_TTL_MS = 5L * 60L * 1_000L
        private const val FINNHUB_LOOKBACK_DAYS = 14L
        private const val MAX_MERGED_ITEMS = 60
    }
}
