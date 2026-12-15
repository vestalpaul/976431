package com.schwabquant.app.presentation.components

import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.OptimalShortCallCandidate
import com.schwabquant.app.domain.model.OptimalShortCallSheetState
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccValidationReport
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ShortCallEvaluationResult
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt

data class PmccFinderContext(
    val executionMode: ExecutionMode,
    val selectedSource: PortfolioDataSource? = null,
    val accountHash: String? = null,
    val allowLiveNetwork: Boolean = true,
    val divYield: Double = 0.0,
    val pmccReport: PmccValidationReport? = null,
    val positions: List<Position> = emptyList(),
    val fallbackUnderlyingSpot: Double? = null,
    val closedRollCreditsPerShare: Double? = null,
    val preferredChain: ParsedOptionChain? = null,
    val preferredChainIsDemo: Boolean = false
)

sealed interface PmccStageOutcome {
    data class Staged(val message: String) : PmccStageOutcome
    data class Blocked(val reason: String) : PmccStageOutcome
    data object Ignored : PmccStageOutcome
}

@Singleton
class PmccShortCallFinder(
    private val marketDataRepository: MarketDataRepository,
    private val evaluateOptimalShortCallsUseCase: EvaluateOptimalShortCallsUseCase,
    private val pmccShortCallHandoffFormatter: PmccShortCallHandoffFormatter,
    private val geminiHandoffManager: GeminiHandoffManager,
    private val stagedOrderHolder: StagedOrderHolder,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default
) {

    @Inject
    constructor(
        marketDataRepository: MarketDataRepository,
        evaluateOptimalShortCallsUseCase: EvaluateOptimalShortCallsUseCase,
        pmccShortCallHandoffFormatter: PmccShortCallHandoffFormatter,
        geminiHandoffManager: GeminiHandoffManager,
        stagedOrderHolder: StagedOrderHolder
    ) : this(
        marketDataRepository = marketDataRepository,
        evaluateOptimalShortCallsUseCase = evaluateOptimalShortCallsUseCase,
        pmccShortCallHandoffFormatter = pmccShortCallHandoffFormatter,
        geminiHandoffManager = geminiHandoffManager,
        stagedOrderHolder = stagedOrderHolder,
        defaultDispatcher = Dispatchers.Default
    )

    fun computeStagingBlockedReason(
        mode: ExecutionMode,
        selectedSource: PortfolioDataSource? = null,
        accountHash: String?,
        isDemoChain: Boolean
    ): String? {
        if (mode != ExecutionMode.LIVE) return null
        if (isDemoChain) {
            return LIVE_DEMO_STAGING_BLOCKED_REASON
        }
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        if (selectedSource == PortfolioDataSource.SHADOW_PAPER_LEDGER || isShadowAccount) {
            return "Live staging blocked while viewing Shadow Paper Ledger. Switch to Live Account or Shadow Mode."
        }
        return null
    }

    fun createSession(
        scope: CoroutineScope,
        nowProvider: () -> Long = System::currentTimeMillis
    ): OptimalShortCallSession = OptimalShortCallSession(
        scope = scope,
        nowProvider = nowProvider
    )

    inner class OptimalShortCallSession(
        private val scope: CoroutineScope,
        private val nowProvider: () -> Long
    ) {
        private val _sheetState = MutableStateFlow<OptimalShortCallSheetState?>(null)
        val sheetState: StateFlow<OptimalShortCallSheetState?> = _sheetState.asStateFlow()

        private val chainCache = ConcurrentHashMap<Pair<ExecutionMode, String>, CachedChainEntry>()
        private var activeJob: Job? = null
        private var requestId: Long = 0L
        @Volatile
        private var activeChainForValidation: ParsedOptionChain? = null

        fun open(
            leapsLeg: PmccOptionLeg,
            currentShortLeg: PmccOptionLeg? = null,
            contextProvider: suspend () -> PmccFinderContext,
            onChainFetched: ((OptionChainResult) -> Unit)? = null
        ) {
            activeJob?.cancel()
            activeJob = null
            val myRequestId = ++requestId

            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
            val existingSheet = _sheetState.value
            val filterConfig = existingSheet
                ?.takeIf { it.leapsLeg.symbol == leapsLeg.symbol }
                ?.filterConfig
                ?: ShortCallFilterConfig()

            val job = scope.launch(start = CoroutineStart.LAZY) {
                val initialCtx = contextProvider()
                if (myRequestId != requestId) return@launch

                if (initialCtx.executionMode == ExecutionMode.LIVE) {
                    purgeShadowAndDemoChainCache()
                }

                val (resolvedShortLeg, uncoveredLots) = if (currentShortLeg != null) {
                    currentShortLeg to abs(leapsLeg.quantity).roundToInt().coerceAtLeast(1)
                } else {
                    resolveLeapsRollContext(leapsLeg, initialCtx.pmccReport)
                }

                val reusableEntry = resolveReusableChainEntry(
                    context = initialCtx,
                    cleanUnderlying = cleanUnderlying,
                    nowMs = nowProvider()
                )
                if (reusableEntry != null) {
                    val blockedReason = computeStagingBlockedReason(
                        mode = initialCtx.executionMode,
                        selectedSource = initialCtx.selectedSource,
                        accountHash = initialCtx.accountHash,
                        isDemoChain = reusableEntry.isDemoChain
                    )
                    val evaluated = withContext(defaultDispatcher) {
                        evaluateForContext(
                            leapsLeg = leapsLeg,
                            currentShortLeg = resolvedShortLeg,
                            chain = reusableEntry.chain,
                            config = filterConfig,
                            context = initialCtx
                        )
                    }
                    if (myRequestId != requestId) return@launch
                    activeChainForValidation = reusableEntry.chain
                    _sheetState.value = OptimalShortCallSheetState(
                        leapsLeg = leapsLeg,
                        currentShortLeg = resolvedShortLeg,
                        filterConfig = filterConfig,
                        isLoading = false,
                        errorMessage = null,
                        result = evaluated,
                        availableUncoveredLots = uncoveredLots,
                        stagingBlockedReason = blockedReason,
                        isDemoChain = reusableEntry.isDemoChain
                    )
                    return@launch
                }

                val initialBlockedReason = computeStagingBlockedReason(
                    mode = initialCtx.executionMode,
                    selectedSource = initialCtx.selectedSource,
                    accountHash = initialCtx.accountHash,
                    isDemoChain = false
                )
                _sheetState.value = OptimalShortCallSheetState(
                    leapsLeg = leapsLeg,
                    currentShortLeg = resolvedShortLeg,
                    filterConfig = filterConfig,
                    isLoading = true,
                    errorMessage = null,
                    result = null,
                    availableUncoveredLots = uncoveredLots,
                    stagingBlockedReason = initialBlockedReason,
                    isDemoChain = false
                )

                fetchAndCommit(
                    myRequestId = myRequestId,
                    leapsLeg = leapsLeg,
                    currentShortLeg = resolvedShortLeg,
                    filterConfig = filterConfig,
                    uncoveredLots = uncoveredLots,
                    initialContext = initialCtx,
                    forceRefresh = false,
                    contextProvider = contextProvider,
                    onChainFetched = onChainFetched
                )
            }
            activeJob = job
            job.start()
        }

        fun retry(
            contextProvider: suspend () -> PmccFinderContext,
            onChainFetched: ((OptionChainResult) -> Unit)? = null
        ) {
            val current = _sheetState.value ?: return
            activeJob?.cancel()
            activeJob = null
            val myRequestId = ++requestId

            val job = scope.launch(start = CoroutineStart.LAZY) {
                val initialCtx = contextProvider()
                if (myRequestId != requestId) return@launch
                if (initialCtx.executionMode == ExecutionMode.LIVE) {
                    purgeShadowAndDemoChainCache()
                }
                val initialBlocked = computeStagingBlockedReason(
                    mode = initialCtx.executionMode,
                    selectedSource = initialCtx.selectedSource,
                    accountHash = initialCtx.accountHash,
                    isDemoChain = false
                )
                _sheetState.value = current.copy(
                    isLoading = true,
                    errorMessage = null,
                    stagingBlockedReason = initialBlocked
                )
                fetchAndCommit(
                    myRequestId = myRequestId,
                    leapsLeg = current.leapsLeg,
                    currentShortLeg = current.currentShortLeg,
                    filterConfig = current.filterConfig,
                    uncoveredLots = current.availableUncoveredLots,
                    initialContext = initialCtx,
                    forceRefresh = true,
                    contextProvider = contextProvider,
                    onChainFetched = onChainFetched
                )
            }
            activeJob = job
            job.start()
        }

        fun updateFilter(
            config: ShortCallFilterConfig,
            contextProvider: suspend () -> PmccFinderContext,
            onChainFetched: ((OptionChainResult) -> Unit)? = null
        ) {
            val current = _sheetState.value ?: return
            activeJob?.cancel()
            activeJob = null
            val myRequestId = ++requestId

            val updatedSheet = current.copy(filterConfig = config)
            _sheetState.value = updatedSheet

            val job = scope.launch(start = CoroutineStart.LAZY) {
                val activeCtx = contextProvider()
                if (myRequestId != requestId) return@launch
                if (activeCtx.executionMode == ExecutionMode.LIVE) {
                    purgeShadowAndDemoChainCache()
                }

                val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(updatedSheet.leapsLeg.underlying)
                val reusableEntry = resolveReusableChainEntry(
                    context = activeCtx,
                    cleanUnderlying = cleanUnderlying,
                    nowMs = nowProvider()
                )
                if (reusableEntry != null) {
                    val evaluated = withContext(defaultDispatcher) {
                        evaluateForContext(
                            leapsLeg = updatedSheet.leapsLeg,
                            currentShortLeg = updatedSheet.currentShortLeg,
                            chain = reusableEntry.chain,
                            config = config,
                            context = activeCtx
                        )
                    }
                    val blockedReason = computeStagingBlockedReason(
                        mode = activeCtx.executionMode,
                        selectedSource = activeCtx.selectedSource,
                        accountHash = activeCtx.accountHash,
                        isDemoChain = reusableEntry.isDemoChain
                    )
                    if (myRequestId != requestId) return@launch
                    val latestSheet = _sheetState.value ?: return@launch
                    activeChainForValidation = reusableEntry.chain
                    _sheetState.value = latestSheet.copy(
                        filterConfig = config,
                        isLoading = false,
                        errorMessage = null,
                        result = evaluated,
                        stagingBlockedReason = blockedReason,
                        isDemoChain = reusableEntry.isDemoChain
                    )
                } else {
                    val loadingBlocked = computeStagingBlockedReason(
                        mode = activeCtx.executionMode,
                        selectedSource = activeCtx.selectedSource,
                        accountHash = activeCtx.accountHash,
                        isDemoChain = false
                    )
                    _sheetState.value = updatedSheet.copy(
                        isLoading = true,
                        errorMessage = null,
                        result = null,
                        stagingBlockedReason = loadingBlocked,
                        isDemoChain = false
                    )
                    fetchAndCommit(
                        myRequestId = myRequestId,
                        leapsLeg = updatedSheet.leapsLeg,
                        currentShortLeg = updatedSheet.currentShortLeg,
                        filterConfig = config,
                        uncoveredLots = updatedSheet.availableUncoveredLots,
                        initialContext = activeCtx,
                        forceRefresh = false,
                        contextProvider = contextProvider,
                        onChainFetched = onChainFetched
                    )
                }
            }
            activeJob = job
            job.start()
        }

        suspend fun stage(
            candidate: OptimalShortCallCandidate,
            requireCandidateInActiveChain: Boolean = false,
            contextProvider: suspend () -> PmccFinderContext
        ): PmccStageOutcome {
            val initialSheet = _sheetState.value ?: return PmccStageOutcome.Ignored
            val canonicalCandidate = initialSheet.result?.candidates?.firstOrNull {
                it.occSymbol == candidate.occSymbol
            } ?: return PmccStageOutcome.Ignored

            val activeChainBefore = activeChainForValidation
            val ctx = contextProvider()
            val verifiedSheet = _sheetState.value
            if (verifiedSheet == null || verifiedSheet !== initialSheet) {
                return PmccStageOutcome.Ignored
            }

            if (requireCandidateInActiveChain) {
                val normalizedCandidateOcc = normalizeOcc(canonicalCandidate.occSymbol)
                val inSessionChain = activeChainBefore?.calls?.any { call ->
                    normalizeOcc(call.symbol) == normalizedCandidateOcc
                } == true
                val inContextPreferred = ctx.preferredChain?.let { pref ->
                    pref.calls.any { call -> normalizeOcc(call.symbol) == normalizedCandidateOcc }
                } ?: true
                if (!inSessionChain || !inContextPreferred) {
                    val reason = "Selected contract ${canonicalCandidate.occSymbol} is not in the active option chain."
                    return PmccStageOutcome.Blocked(reason)
                }
            }

            val blocked = computeStagingBlockedReason(
                mode = ctx.executionMode,
                selectedSource = ctx.selectedSource,
                accountHash = ctx.accountHash,
                isDemoChain = verifiedSheet.isDemoChain
            )
            if (blocked != null) {
                _sheetState.value = verifiedSheet.copy(stagingBlockedReason = blocked)
                return PmccStageOutcome.Blocked(blocked)
            }

            val safeAcctHash = evaluateOptimalShortCallsUseCase.resolveSafeAccountHash(
                executionMode = ctx.executionMode,
                accountHash = ctx.accountHash
            )
            val draft = evaluateOptimalShortCallsUseCase.buildOrderDraft(
                candidate = canonicalCandidate,
                leapsLeg = verifiedSheet.leapsLeg,
                currentShortLeg = verifiedSheet.currentShortLeg,
                executionMode = ctx.executionMode,
                accountHash = safeAcctHash,
                availableUncoveredLots = verifiedSheet.availableUncoveredLots
            )
            stagedOrderHolder.stageDraft(draft)
            activeChainForValidation = null
            _sheetState.value = null
            return PmccStageOutcome.Staged(
                "Staged ${canonicalCandidate.occSymbol} (${ctx.executionMode.name}) in Order Ticket."
            )
        }

        fun copyAiPacket(
            spotPrice: Double? = null,
            sensitiveValuesToRedact: List<String> = emptyList()
        ): String? {
            val result = _sheetState.value?.result ?: return null
            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(result.leapsLeg.underlying)
            val resolvedSpot = spotPrice?.takeIf { it.isFinite() && it > 0.0 }
                ?: activeChainForValidation?.underlyingPrice?.takeIf { it.isFinite() && it > 0.0 }
            val prompt = pmccShortCallHandoffFormatter.format(result, spotPrice = resolvedSpot)
            val handoff = geminiHandoffManager.handoffPrompt(
                prompt = prompt,
                subject = "SchwabQuant $cleanUnderlying Optimal Short Call",
                sensitiveValuesToRedact = sensitiveValuesToRedact
            )
            return handoff.message
        }

        fun purgeForLiveMode(clearSheet: Boolean) {
            purgeShadowAndDemoChainCache()
            if (clearSheet) {
                requestId++
                activeJob?.cancel()
                activeJob = null
                activeChainForValidation = null
                _sheetState.value = null
            }
        }

        fun dismiss() {
            requestId++
            activeJob?.cancel()
            activeJob = null
            activeChainForValidation = null
            _sheetState.value = null
        }

        private suspend fun fetchAndCommit(
            myRequestId: Long,
            leapsLeg: PmccOptionLeg,
            currentShortLeg: PmccOptionLeg?,
            filterConfig: ShortCallFilterConfig,
            uncoveredLots: Int,
            initialContext: PmccFinderContext,
            forceRefresh: Boolean,
            contextProvider: suspend () -> PmccFinderContext,
            onChainFetched: ((OptionChainResult) -> Unit)?
        ) {
            val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
            val effectiveYield = resolveEffectiveDivYield(cleanUnderlying, initialContext)
            val fetchResult = marketDataRepository.getSingleTickerOptionChain(
                symbol = cleanUnderlying,
                executionMode = initialContext.executionMode,
                forceRefresh = forceRefresh,
                allowLiveNetwork = initialContext.allowLiveNetwork,
                divYield = effectiveYield
            )
            if (myRequestId != requestId) return

            val commitCtx = contextProvider()
            if (myRequestId != requestId) return

            val chainResult = fetchResult.getOrNull()
            val fetchedChain = chainResult?.chain?.takeIf { it.calls.isNotEmpty() }
            val isDemoChain = chainResult != null && !chainResult.origin.isLive

            if (commitCtx.executionMode == ExecutionMode.LIVE && isDemoChain) {
                purgeShadowAndDemoChainCache()
                if (initialContext.executionMode == ExecutionMode.SHADOW) {
                    activeChainForValidation = null
                    _sheetState.value = null
                } else {
                    val currentSheet = _sheetState.value ?: return
                    val blocked = computeStagingBlockedReason(
                        mode = commitCtx.executionMode,
                        selectedSource = commitCtx.selectedSource,
                        accountHash = commitCtx.accountHash,
                        isDemoChain = true
                    ) ?: LIVE_DEMO_STAGING_BLOCKED_REASON
                    activeChainForValidation = null
                    _sheetState.value = currentSheet.copy(
                        isLoading = false,
                        errorMessage = "Live option chain unavailable — demo data blocked in LIVE mode.",
                        result = null,
                        stagingBlockedReason = blocked,
                        isDemoChain = false
                    )
                }
                return
            }

            if (commitCtx.executionMode == ExecutionMode.LIVE &&
                (chainResult == null || fetchedChain == null || !chainResult.origin.isLive)
            ) {
                purgeShadowAndDemoChainCache()
                val currentSheet = _sheetState.value ?: return
                val commitBlocked = computeStagingBlockedReason(
                    mode = commitCtx.executionMode,
                    selectedSource = commitCtx.selectedSource,
                    accountHash = commitCtx.accountHash,
                    isDemoChain = false
                )
                val errMsg = fetchResult.exceptionOrNull()?.message
                    ?: "Unable to load live $cleanUnderlying option chain."
                activeChainForValidation = null
                _sheetState.value = currentSheet.copy(
                    isLoading = false,
                    errorMessage = errMsg,
                    result = null,
                    availableUncoveredLots = uncoveredLots,
                    stagingBlockedReason = commitBlocked,
                    isDemoChain = false
                )
                return
            }

            if (chainResult == null || fetchedChain == null) {
                val currentSheet = _sheetState.value ?: return
                val commitBlocked = computeStagingBlockedReason(
                    mode = commitCtx.executionMode,
                    selectedSource = commitCtx.selectedSource,
                    accountHash = commitCtx.accountHash,
                    isDemoChain = false
                )
                val errMsg = fetchResult.exceptionOrNull()?.message
                    ?: "Unable to load $cleanUnderlying option chain."
                activeChainForValidation = null
                _sheetState.value = currentSheet.copy(
                    isLoading = false,
                    errorMessage = errMsg,
                    result = null,
                    availableUncoveredLots = uncoveredLots,
                    stagingBlockedReason = commitBlocked,
                    isDemoChain = false
                )
                return
            }

            val fetchTimeMs = nowProvider()
            chainCache[commitCtx.executionMode to cleanUnderlying] = CachedChainEntry(
                chain = fetchedChain,
                fetchedAtEpochMs = fetchTimeMs,
                isDemoChain = isDemoChain
            )
            activeChainForValidation = fetchedChain
            onChainFetched?.invoke(chainResult)
            if (myRequestId != requestId) return

            val currentSheet = _sheetState.value ?: return
            val evaluated = withContext(defaultDispatcher) {
                evaluateForContext(
                    leapsLeg = leapsLeg,
                    currentShortLeg = currentSheet.currentShortLeg ?: currentShortLeg,
                    chain = fetchedChain,
                    config = currentSheet.filterConfig,
                    context = commitCtx
                )
            }
            if (myRequestId != requestId) return

            val commitBlocked = computeStagingBlockedReason(
                mode = commitCtx.executionMode,
                selectedSource = commitCtx.selectedSource,
                accountHash = commitCtx.accountHash,
                isDemoChain = isDemoChain
            )
            val latestSheet = _sheetState.value ?: return
            _sheetState.value = latestSheet.copy(
                isLoading = false,
                errorMessage = null,
                result = evaluated,
                availableUncoveredLots = uncoveredLots,
                stagingBlockedReason = commitBlocked,
                isDemoChain = isDemoChain
            )
        }

        private fun resolveReusableChainEntry(
            context: PmccFinderContext,
            cleanUnderlying: String,
            nowMs: Long
        ): CachedChainEntry? {
            val cacheKey = context.executionMode to cleanUnderlying
            val cached = chainCache[cacheKey]?.takeIf { entry ->
                nowMs - entry.fetchedAtEpochMs < CHAIN_CACHE_TTL_MS &&
                    entry.chain.calls.isNotEmpty() &&
                    !(context.executionMode == ExecutionMode.LIVE && entry.isDemoChain)
            }
            if (cached != null) return cached

            val preferred = context.preferredChain?.takeIf { chain ->
                chain.calls.isNotEmpty() &&
                    SchwabSymbolNormalizer.toDisplaySymbol(chain.symbol) == cleanUnderlying &&
                    !(context.executionMode == ExecutionMode.LIVE && context.preferredChainIsDemo)
            } ?: return null

            val entry = CachedChainEntry(
                chain = preferred,
                fetchedAtEpochMs = preferred.fetchedAtEpochMs.takeIf { it > 0L } ?: nowMs,
                isDemoChain = context.preferredChainIsDemo
            )
            chainCache[cacheKey] = entry
            return entry
        }

        private fun purgeShadowAndDemoChainCache() {
            chainCache.entries.removeIf { entry ->
                entry.key.first == ExecutionMode.SHADOW || entry.value.isDemoChain
            }
        }
    }

    private fun evaluateForContext(
        leapsLeg: PmccOptionLeg,
        currentShortLeg: PmccOptionLeg?,
        chain: ParsedOptionChain,
        config: ShortCallFilterConfig,
        context: PmccFinderContext
    ): ShortCallEvaluationResult {
        val cleanUnderlying = SchwabSymbolNormalizer.toDisplaySymbol(leapsLeg.underlying)
        val closedCredits = context.closedRollCreditsPerShare?.takeIf { it.isFinite() }
        val underlyingPositions = context.positions
            .filter { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
        val exDivDate = underlyingPositions.firstNotNullOfOrNull { pos ->
            pos.divDate?.trim()?.takeIf { it.length >= 10 }?.let { raw ->
                runCatching { LocalDate.parse(raw.substring(0, 10)) }.getOrNull()
            }
        }
        val upcomingDiv = underlyingPositions.firstNotNullOfOrNull { pos ->
            pos.divAmount?.takeIf { amt -> amt.isFinite() && amt > 0.0 }
        }
        val underlyingSpot = chain.underlyingPrice.takeIf { it.isFinite() && it > 0.0 }
            ?: context.fallbackUnderlyingSpot?.takeIf { it.isFinite() && it > 0.0 }
            ?: underlyingPositions.firstNotNullOfOrNull { pos ->
                pos.underlyingSpot?.takeIf { s -> s.isFinite() && s > 0.0 }
            }
        val dividendYield = resolveEffectiveDivYield(cleanUnderlying, context)

        return evaluateOptimalShortCallsUseCase.evaluate(
            leapsLeg = leapsLeg,
            chainCalls = chain.calls,
            currentShortLeg = currentShortLeg,
            closedRollCreditsPerShare = closedCredits,
            config = config,
            exDivDate = exDivDate,
            upcomingDividendAmount = upcomingDiv,
            underlyingSpot = underlyingSpot,
            dividendYield = dividendYield
        )
    }

    private fun resolveEffectiveDivYield(
        cleanUnderlying: String,
        context: PmccFinderContext
    ): Double {
        context.divYield.takeIf { it.isFinite() && it > 0.0 }?.let { return it }
        return context.positions
            .filter { SchwabSymbolNormalizer.toDisplaySymbol(it.underlyingSymbol) == cleanUnderlying }
            .firstNotNullOfOrNull { pos ->
                pos.divYield?.takeIf { d -> d.isFinite() && d >= 0.0 }
            }
            ?: 0.0
    }

    private fun resolveLeapsRollContext(
        leaps: PmccOptionLeg,
        report: PmccValidationReport?
    ): Pair<PmccOptionLeg?, Int> {
        val unhedgedMatch = report?.unhedgedLeaps?.firstOrNull {
            it.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (unhedgedMatch != null && unhedgedMatch.quantity > 0.0) {
            val lots = abs(unhedgedMatch.quantity).roundToInt().coerceAtLeast(1)
            return null to lots
        }
        val matchingPair = report?.pairs?.firstOrNull {
            it.longLeg.symbol.equals(leaps.symbol, ignoreCase = true)
        }
        if (matchingPair != null) {
            return matchingPair.shortLeg to matchingPair.contracts.coerceAtLeast(1)
        }
        val fallbackLots = abs(leaps.quantity).roundToInt().coerceAtLeast(1)
        return null to fallbackLots
    }

    private fun normalizeOcc(symbol: String): String =
        symbol.replace(" ", "").uppercase()

    private data class CachedChainEntry(
        val chain: ParsedOptionChain,
        val fetchedAtEpochMs: Long,
        val isDemoChain: Boolean
    )

    companion object {
        private const val CHAIN_CACHE_TTL_MS = 60_000L
        const val LIVE_DEMO_STAGING_BLOCKED_REASON =
            "Live staging blocked while viewing demo chain data. Refresh live Schwab chain or switch to Shadow Mode."
    }
}
