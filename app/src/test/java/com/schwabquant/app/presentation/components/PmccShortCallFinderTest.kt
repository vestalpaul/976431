package com.schwabquant.app.presentation.components

import com.schwabquant.app.core.handoff.GeminiHandoffManager
import com.schwabquant.app.core.handoff.HandoffResult
import com.schwabquant.app.core.handoff.HandoffTarget
import com.schwabquant.app.core.handoff.PmccShortCallHandoffFormatter
import com.schwabquant.app.core.quant.ParsedOptionChain
import com.schwabquant.app.core.quant.ParsedOptionContract
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.OptionChainResult
import com.schwabquant.app.domain.model.OrderSide
import com.schwabquant.app.domain.model.OrderStrategyCategory
import com.schwabquant.app.domain.model.PmccBasisMode
import com.schwabquant.app.domain.model.PmccOptionLeg
import com.schwabquant.app.domain.model.PmccPair
import com.schwabquant.app.domain.model.PmccValidationReport
import com.schwabquant.app.domain.model.PortfolioDataSource
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.ShortCallDeltaPreset
import com.schwabquant.app.domain.model.ShortCallDtePreset
import com.schwabquant.app.domain.model.ShortCallFilterConfig
import com.schwabquant.app.domain.model.StagedOrderHolder
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.usecase.EvaluateOptimalShortCallsUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.LocalDate

@OptIn(ExperimentalCoroutinesApi::class)
class PmccShortCallFinderTest {

    private lateinit var testScheduler: TestCoroutineScheduler
    private lateinit var testDispatcher: CoroutineDispatcher
    private lateinit var marketDataRepository: MarketDataRepository
    private lateinit var geminiHandoffManager: GeminiHandoffManager
    private lateinit var stagedOrderHolder: StagedOrderHolder

    private val leaps85 = PmccOptionLeg(
        symbol = "NVDA  280121C00085000",
        underlying = "NVDA",
        strike = 85.0,
        dte = 422,
        quantity = 1.0,
        avgCost = 71.91,
        mark = 73.00,
        delta = 0.88,
        isCall = true,
        expirationIsoDate = "2028-01-21"
    )

    @BeforeEach
    fun setUp() {
        testScheduler = TestCoroutineScheduler()
        testDispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(testDispatcher)
        marketDataRepository = mockk(relaxed = true)
        geminiHandoffManager = mockk(relaxed = true)
        stagedOrderHolder = spyk(StagedOrderHolder())
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createFinder(dispatcher: CoroutineDispatcher = testDispatcher): PmccShortCallFinder =
        PmccShortCallFinder(
            marketDataRepository = marketDataRepository,
            evaluateOptimalShortCallsUseCase = EvaluateOptimalShortCallsUseCase(),
            pmccShortCallHandoffFormatter = PmccShortCallHandoffFormatter(),
            geminiHandoffManager = geminiHandoffManager,
            stagedOrderHolder = stagedOrderHolder,
            defaultDispatcher = dispatcher
        )

    private fun runFinderTest(
        block: suspend TestScope.(finder: PmccShortCallFinder, sessionScope: CoroutineScope) -> Unit
    ) = runTest(testDispatcher) {
        val sessionScope = CoroutineScope(SupervisorJob() + testDispatcher)
        try {
            block(createFinder(testDispatcher), sessionScope)
        } finally {
            sessionScope.cancel()
        }
    }

    @Test
    fun `LIVE mode fails closed when repository fails or returns non-live demo chain`() = runFinderTest { finder, sessionScope ->
        var callIndex = 0
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            if (callIndex++ == 0) {
                Result.failure(RuntimeException("503 upstream down"))
            } else {
                Result.success(
                    OptionChainResult(
                        symbol = "NVDA",
                        chain = sampleParsedChain(),
                        origin = MarketDataOrigin.DEMO_FALLBACK
                    )
                )
            }
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })

        // 1. Repository failure -> error state, null result, not demo
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_ACCT_HASH"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val failedSheet = session.sheetState.value
        assertNotNull(failedSheet)
        assertFalse(failedSheet!!.isLoading)
        assertNull(failedSheet.result)
        assertFalse(failedSheet.isDemoChain)
        assertEquals("503 upstream down", failedSheet.errorMessage)

        // 2. Misbehaving repository returning DEMO_FALLBACK in LIVE mode -> fail closed
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_ACCT_HASH"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val demoBlockedSheet = session.sheetState.value
        assertNotNull(demoBlockedSheet)
        assertNull(demoBlockedSheet!!.result)
        assertFalse(demoBlockedSheet.isDemoChain)
        assertNotNull(demoBlockedSheet.errorMessage)
        assertNotNull(demoBlockedSheet.stagingBlockedReason)
    }

    @Test
    fun `SHADOW mode demo fallback sets isDemoChain true and allows staging`() = runFinderTest { finder, sessionScope ->
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.DEMO_FALLBACK
                )
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.SHADOW,
                    selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                    accountHash = "SHADOW_PAPER"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val sheet = session.sheetState.value
        assertNotNull(sheet)
        assertTrue(sheet!!.isDemoChain)
        assertNull(sheet.stagingBlockedReason)
        assertNull(sheet.errorMessage)
        assertTrue(sheet.result?.candidates?.isNotEmpty() == true)

        val cand = sheet.result!!.candidates.first()
        val outcome = session.stage(cand) {
            PmccFinderContext(
                executionMode = ExecutionMode.SHADOW,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER"
            )
        }
        assertTrue(outcome is PmccStageOutcome.Staged)
        assertNotNull(stagedOrderHolder.activeOrderDraft.value)
        assertEquals(OrderStrategyCategory.SINGLE_OPTION, stagedOrderHolder.activeOrderDraft.value!!.strategyCategory)
        assertEquals(OrderSide.SELL_TO_OPEN, stagedOrderHolder.activeOrderDraft.value!!.legs.single().side)
    }

    @Test
    fun `SHADOW to LIVE purgeForLiveMode clears shadow cache and respects clearSheet flag`() = runFinderTest { finder, sessionScope ->
        var nowMs = 10_000L
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.DEMO
                )
            )
        }
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(fetchedAtEpochMs = 20_000L),
                    origin = MarketDataOrigin.LIVE
                )
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { nowMs })
        session.open(
            leapsLeg = leaps85,
            contextProvider = { PmccFinderContext(executionMode = ExecutionMode.SHADOW) }
        )
        testScheduler.advanceUntilIdle()
        assertTrue(session.sheetState.value?.isDemoChain == true)

        // Purge with clearSheet = true wipes shadow cache and sheet
        nowMs = 20_000L
        session.purgeForLiveMode(clearSheet = true)
        assertNull(session.sheetState.value)

        // Re-opening within 60s TTL in LIVE mode must hit LIVE repository (not SHADOW cache)
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_HASH_1"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val liveSheet = session.sheetState.value
        assertNotNull(liveSheet)
        assertFalse(liveSheet!!.isDemoChain)
        assertTrue(liveSheet.result?.candidates?.isNotEmpty() == true)
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        }

        // purgeForLiveMode(clearSheet = false) preserves open LIVE sheet
        session.purgeForLiveMode(clearSheet = false)
        assertNotNull(session.sheetState.value)
        assertFalse(session.sheetState.value!!.isDemoChain)
    }

    @Test
    fun `computeStagingBlockedReason and stage block LIVE with demo chain or SHADOW_PAPER sources`() = runFinderTest { finder, sessionScope ->
        assertNull(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.SHADOW,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER",
                isDemoChain = true
            )
        )
        assertTrue(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH",
                isDemoChain = true
            )?.contains("demo", ignoreCase = true) == true
        )
        assertTrue(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER",
                isDemoChain = true
            )?.contains("demo", ignoreCase = true) == true
        )
        assertNotNull(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "LIVE_HASH",
                isDemoChain = false
            )
        )
        assertNotNull(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "  shadow_paper ",
                isDemoChain = false
            )
        )
        assertNotNull(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "SHADOW",
                isDemoChain = false
            )
        )
        assertNull(
            finder.computeStagingBlockedReason(
                mode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH",
                isDemoChain = false
            )
        )

        // End-to-end stage() re-verification: open as SHADOW demo, then stage() sees LIVE mode -> Blocked with demo msg
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.SHADOW, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.DEMO_FALLBACK
                )
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        session.open(
            leapsLeg = leaps85,
            contextProvider = { PmccFinderContext(executionMode = ExecutionMode.SHADOW) }
        )
        testScheduler.advanceUntilIdle()
        val cand = session.sheetState.value!!.result!!.candidates.first()

        val outcome1 = session.stage(cand) {
            PmccFinderContext(
                executionMode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER"
            )
        }
        assertTrue(outcome1 is PmccStageOutcome.Blocked)
        assertTrue((outcome1 as PmccStageOutcome.Blocked).reason.contains("demo", ignoreCase = true))
        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }

        // Open as LIVE real chain, then stage() sees SHADOW_PAPER hash -> Blocked
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.LIVE
                )
            )
        }
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_HASH"
                )
            }
        )
        testScheduler.advanceUntilIdle()
        val liveCand = session.sheetState.value!!.result!!.candidates.first()

        val outcome2 = session.stage(liveCand) {
            PmccFinderContext(
                executionMode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.SHADOW_PAPER_LEDGER,
                accountHash = "SHADOW_PAPER"
            )
        }
        assertTrue(outcome2 is PmccStageOutcome.Blocked)
        assertNotNull(session.sheetState.value?.stagingBlockedReason)
        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }
    }

    @Test
    fun `stage requireCandidateInActiveChain rejects forged or absent candidate and accepts verified live candidate`() = runFinderTest { finder, sessionScope ->
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.LIVE
                )
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_HASH_999"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val realCand = session.sheetState.value!!.result!!.candidates.first()
        val forgedCand = realCand.copy(occSymbol = "NVDA  261225C00999000", strike = 999.0)

        // 1. Forged symbol not in result.candidates -> Ignored
        val forgedOutcome = session.stage(forgedCand, requireCandidateInActiveChain = true) {
            PmccFinderContext(
                executionMode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH_999"
            )
        }
        assertEquals(PmccStageOutcome.Ignored, forgedOutcome)
        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }

        // 2. Candidate missing from refreshed preferredChain -> Blocked
        val prunedChain = sampleParsedChain().copy(
            contracts = sampleParsedChain().contracts.filterNot { it.symbol == realCand.occSymbol }
        )
        val absentOutcome = session.stage(realCand, requireCandidateInActiveChain = true) {
            PmccFinderContext(
                executionMode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH_999",
                preferredChain = prunedChain,
                preferredChainIsDemo = false
            )
        }
        assertTrue(absentOutcome is PmccStageOutcome.Blocked)
        verify(exactly = 0) { stagedOrderHolder.stageDraft(any()) }

        // 3. Verified candidate in active chain -> Staged
        val validOutcome = session.stage(realCand, requireCandidateInActiveChain = true) {
            PmccFinderContext(
                executionMode = ExecutionMode.LIVE,
                selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                accountHash = "LIVE_HASH_999"
            )
        }
        assertTrue(validOutcome is PmccStageOutcome.Staged)
        assertEquals(realCand.occSymbol, stagedOrderHolder.activeOrderDraft.value!!.legs.single().symbol)
        assertNull(session.sheetState.value)
    }

    @Test
    fun `retry forces forceRefresh true and invokes onChainFetched upon recovery`() = runFinderTest { finder, sessionScope ->
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.failure(RuntimeException("timeout"))
        }
        val liveResult = OptionChainResult(
            symbol = "NVDA",
            chain = sampleParsedChain(),
            origin = MarketDataOrigin.LIVE
        )
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, true, true, any())
        } coAnswers {
            Result.success(liveResult)
        }

        val fetchedCallbacks = mutableListOf<OptionChainResult>()
        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        val ctx = PmccFinderContext(
            executionMode = ExecutionMode.LIVE,
            selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
            accountHash = "LIVE_HASH_1"
        )

        session.open(
            leapsLeg = leaps85,
            contextProvider = { ctx },
            onChainFetched = { fetchedCallbacks += it }
        )
        testScheduler.advanceUntilIdle()
        assertEquals("timeout", session.sheetState.value?.errorMessage)
        assertTrue(fetchedCallbacks.isEmpty())

        session.retry(
            contextProvider = { ctx },
            onChainFetched = { fetchedCallbacks += it }
        )
        testScheduler.advanceUntilIdle()

        val recovered = session.sheetState.value
        assertNotNull(recovered?.result)
        assertNull(recovered?.errorMessage)
        assertEquals(1, fetchedCallbacks.size)
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, true, true, any())
        }
    }

    @Test
    fun `updateFilter re-evaluates from 60s cache without extra network call and refetches after expiry`() = runFinderTest { finder, sessionScope ->
        var nowMs = 100_000L
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult(
                    symbol = "NVDA",
                    chain = sampleParsedChain(),
                    origin = MarketDataOrigin.LIVE
                )
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { nowMs })
        val ctx = PmccFinderContext(
            executionMode = ExecutionMode.LIVE,
            selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
            accountHash = "LIVE_HASH_1"
        )

        session.open(leapsLeg = leaps85, contextProvider = { ctx })
        testScheduler.advanceUntilIdle()
        val initialStrikes = session.sheetState.value!!.result!!.candidates.map { it.strike }
        assertFalse(170.0 in initialStrikes)

        // Update filter at +15s (within 60s TTL) -> zero extra repo call
        nowMs = 115_000L
        session.updateFilter(
            config = ShortCallFilterConfig(
                dtePreset = ShortCallDtePreset.ALL,
                deltaPreset = ShortCallDeltaPreset.WIDE,
                strictBasisSafeOnly = false
            ),
            contextProvider = { ctx }
        )
        testScheduler.advanceUntilIdle()
        val wideStrikes = session.sheetState.value!!.result!!.candidates.map { it.strike }
        assertTrue(170.0 in wideStrikes)
        coVerify(exactly = 1) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        }

        // Advance past 60s TTL (+65s from fetch) -> updateFilter fetches fresh chain
        nowMs = 165_001L
        session.updateFilter(
            config = ShortCallFilterConfig(deltaPreset = ShortCallDeltaPreset.RECOVERY),
            contextProvider = { ctx }
        )
        testScheduler.advanceUntilIdle()
        coVerify(exactly = 2) {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        }
    }

    @Test
    fun `stale request generation and dismiss cancel in-flight fetch without mutating state`() = runFinderTest { finder, sessionScope ->
        val gate1 = CompletableDeferred<Result<OptionChainResult>>()
        val gate2 = CompletableDeferred<Result<OptionChainResult>>()
        var calls = 0
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            calls++
            if (calls == 1) gate1.await() else gate2.await()
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        val ctx = PmccFinderContext(
            executionMode = ExecutionMode.LIVE,
            selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
            accountHash = "LIVE_HASH"
        )

        // Start request #1, then supersede with updateFilter #2
        session.open(leapsLeg = leaps85, contextProvider = { ctx })
        testScheduler.runCurrent()

        session.updateFilter(
            config = ShortCallFilterConfig(deltaPreset = ShortCallDeltaPreset.WIDE),
            contextProvider = { ctx }
        )
        testScheduler.runCurrent()

        // Complete #2 first, then stale #1
        gate2.complete(
            Result.success(
                OptionChainResult("NVDA", sampleParsedChain(), MarketDataOrigin.LIVE)
            )
        )
        testScheduler.runCurrent()
        gate1.complete(Result.failure(RuntimeException("stale failure")))
        testScheduler.runCurrent()

        val afterRace = session.sheetState.value
        assertNotNull(afterRace)
        assertEquals(ShortCallDeltaPreset.WIDE, afterRace!!.filterConfig.deltaPreset)
        assertNull(afterRace.errorMessage)
        assertNotNull(afterRace.result)

        // Dismiss cancels active request cleanly and keeps sheet null
        val gate3 = CompletableDeferred<Result<OptionChainResult>>()
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, true, true, any())
        } coAnswers { gate3.await() }

        session.retry(contextProvider = { ctx })
        testScheduler.runCurrent()
        assertTrue(session.sheetState.value?.isLoading == true)

        session.dismiss()
        gate3.complete(
            Result.success(
                OptionChainResult("NVDA", sampleParsedChain(), MarketDataOrigin.LIVE)
            )
        )
        testScheduler.runCurrent()
        assertNull(session.sheetState.value)
    }

    @Test
    fun `copyAiPacket redacts sensitive values and delegates to GeminiHandoffManager`() = runFinderTest { finder, sessionScope ->
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, any())
        } coAnswers {
            Result.success(
                OptionChainResult("NVDA", sampleParsedChain(), MarketDataOrigin.LIVE)
            )
        }
        val promptSlot = slot<String>()
        val sensitiveSlot = slot<Collection<String>>()
        every {
            geminiHandoffManager.handoffPrompt(
                prompt = capture(promptSlot),
                subject = any(),
                sensitiveValuesToRedact = capture(sensitiveSlot)
            )
        } returns HandoffResult(
            copiedToClipboard = true,
            target = HandoffTarget.CLIPBOARD_ONLY,
            message = "Copied NVDA short call packet"
        )

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        assertNull(session.copyAiPacket())

        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "SECRET_HASH_9876"
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val msg = session.copyAiPacket(
            spotPrice = 150.25,
            sensitiveValuesToRedact = listOf("SECRET_HASH_9876")
        )
        assertEquals("Copied NVDA short call packet", msg)
        assertTrue(promptSlot.captured.contains("NVDA"))
        assertTrue(promptSlot.captured.contains("$150.25"))
        assertFalse(promptSlot.captured.contains("SECRET_HASH_9876"))
        assertTrue(sensitiveSlot.captured.contains("SECRET_HASH_9876"))
    }

    @Test
    fun `resolves roll context from pmccReport and extracts exDivDate divAmount and divYield from positions`() = runFinderTest { finder, sessionScope ->
        val currentShort = PmccOptionLeg(
            symbol = "NVDA  261211C00150000",
            underlying = "NVDA",
            strike = 150.0,
            dte = 16,
            quantity = -2.0,
            avgCost = 4.00,
            mark = 2.50,
            delta = 0.45,
            isCall = true,
            expirationIsoDate = "2026-12-11"
        )
        val pmccReport = PmccValidationReport(
            pairs = listOf(
                PmccPair(
                    underlying = "NVDA",
                    longLeg = leaps85.copy(quantity = 2.0),
                    shortLeg = currentShort,
                    contracts = 2,
                    strikeWidth = 65.0,
                    netDebitBasis = 67.91,
                    basisMode = PmccBasisMode.OPEN_LEG_COST,
                    widthBufferBasis = -2.91,
                    widthBufferMark = 0.0,
                    netDelta = 0.43,
                    passed = true
                )
            ),
            findings = emptyList(),
            passed = true
        )
        val exDivPosition = Position(
            symbol = "NVDA",
            underlyingSymbol = "NVDA",
            category = AssetCategory.EQUITY,
            quantity = BigDecimal("100"),
            averageCost = BigDecimal("140.00"),
            markPrice = BigDecimal("150.00"),
            marketValue = BigDecimal("15000.00"),
            unrealizedPnl = BigDecimal("1000.00"),
            unrealizedPnlPercent = 7.14,
            underlyingSpot = 150.0,
            divDate = "2026-12-10",
            divAmount = 6.00,
            divYield = 0.004
        )
        coEvery {
            marketDataRepository.getSingleTickerOptionChain("NVDA", ExecutionMode.LIVE, false, true, 0.004)
        } coAnswers {
            Result.success(
                OptionChainResult("NVDA", sampleParsedChain(), MarketDataOrigin.LIVE)
            )
        }

        val session = finder.createSession(sessionScope, nowProvider = { 10_000L })
        session.open(
            leapsLeg = leaps85,
            contextProvider = {
                PmccFinderContext(
                    executionMode = ExecutionMode.LIVE,
                    selectedSource = PortfolioDataSource.LIVE_SCHWAB_READ_ONLY,
                    accountHash = "LIVE_HASH_1",
                    pmccReport = pmccReport,
                    positions = listOf(exDivPosition),
                    closedRollCreditsPerShare = 3.50
                )
            }
        )
        testScheduler.advanceUntilIdle()

        val sheet = session.sheetState.value
        assertNotNull(sheet)
        assertEquals(currentShort.symbol, sheet!!.currentShortLeg?.symbol)
        assertEquals(2, sheet.availableUncoveredLots)
        val result = sheet.result!!
        assertEquals(3.50, result.closedRollCreditsPerShare, 1e-6)
        assertTrue(result.candidates.all { it.exDivAssignmentRisk })
    }

    private fun sampleParsedChain(fetchedAtEpochMs: Long = 10_000L): ParsedOptionChain {
        val exp30 = LocalDate.of(2026, 12, 25)
        return ParsedOptionChain(
            symbol = "NVDA",
            underlyingPrice = 150.0,
            chainVolatility = 0.42,
            riskFreeRate = 0.045,
            atm30DayIv = 0.42,
            fetchedAtEpochMs = fetchedAtEpochMs,
            contracts = listOf(
                makeCall("NVDA  261225C00160000", 160.0, exp30, 30, 5.40, 5.60, 0.27, 1400),
                makeCall("NVDA  261225C00170000", 170.0, exp30, 30, 2.40, 2.50, 0.16, 1200),
                makeCall("NVDA  261225C00148000", 148.0, exp30, 30, 8.90, 9.10, 0.48, 1800)
            )
        )
    }

    private fun makeCall(
        symbol: String,
        strike: Double,
        expDate: LocalDate,
        dte: Int,
        bid: Double,
        ask: Double,
        delta: Double,
        oi: Int
    ): ParsedOptionContract {
        val mid = (bid + ask) * 0.5
        return ParsedOptionContract(
            symbol = symbol,
            isCall = true,
            strike = strike,
            expirationDate = expDate,
            dte = dte,
            bid = bid,
            ask = ask,
            mid = mid,
            last = mid,
            openInterest = oi,
            volume = oi / 3,
            iv = 0.42,
            delta = delta,
            gamma = 0.018,
            thetaPerDay = -0.14,
            vegaPer1Pct = 0.22,
            rhoPer1Pct = 0.05,
            intrinsicValue = 0.0,
            extrinsicValue = mid,
            spreadWidthPct = (ask - bid) / mid,
            greeksFromBlackScholesFallback = false
        )
    }
}
