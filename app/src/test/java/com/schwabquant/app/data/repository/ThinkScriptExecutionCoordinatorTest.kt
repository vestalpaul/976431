package com.schwabquant.app.data.repository

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.thinkscript.CustomThinkScriptStudy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEnums
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvaluator
import com.schwabquant.app.domain.repository.MarketDataRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.ZoneId
import java.time.ZonedDateTime

@OptIn(ExperimentalCoroutinesApi::class)
class ThinkScriptExecutionCoordinatorTest {

    @Test
    fun `baseTimeframeForPeriod routes month opt_exp quarter and year to MO1`() {
        assertEquals(ChartTimeframe.MO1, ThinkScriptExecutionCoordinator.baseTimeframeForPeriod(ThinkScriptEnums.MONTH_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptExecutionCoordinator.baseTimeframeForPeriod(ThinkScriptEnums.OPT_EXP_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptExecutionCoordinator.baseTimeframeForPeriod(ThinkScriptEnums.QUARTER_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptExecutionCoordinator.baseTimeframeForPeriod(ThinkScriptEnums.YEAR_MS))
    }

    @Test
    fun `evaluateScripts on H1 reuses primarySeries for 2H and 4H without fetching M30`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val marketDataRepo = mockk<MarketDataRepository>(relaxed = true)
        coEvery { marketDataRepo.getChartCandles(any(), any(), any()) } returns Result.success(emptyList())

        val coordinator = ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepo,
            demoChartCandleProvider = DemoChartCandleProvider(),
            evaluator = ThinkScriptEvaluator(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        val nyZone = ZoneId.of("America/New_York")
        val dayOpen = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val h1Candles = (0 until 24).map { idx ->
            val day = idx / 6
            val slot = idx % 6
            val t = dayOpen + day * 86_400L + slot * 3_600L
            ChartCandle(t, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx, 10_000L)
        }
        val script = CustomThinkScriptStudy(
            id = "mtf_2h_4h",
            name = "MTF 2H 4H",
            sourceCode = """
                declare lower;
                plot c2h = close(period = AggregationPeriod.TWO_HOURS);
                plot c4h = close(period = AggregationPeriod.FOUR_HOURS);
            """.trimIndent(),
            isEnabled = true
        )

        val result = coordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.H1,
            primaryCandles = h1Candles,
            isDemoMode = false,
            scripts = listOf(script)
        )

        assertEquals(1, result.outputs.size)
        assertFalse(result.outputs.single().result.hasErrors)
        assertTrue(result.outputs.single().result.plots.any { p -> p.values.any { it != null && it.isFinite() } })
        coVerify(exactly = 0) {
            marketDataRepo.getChartCandles("SPY", ChartTimeframe.M30, any())
        }
    }

    @Test
    fun `cancelling evaluateScripts during dependency analysis propagates CancellationException with zero fetches`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val marketDataRepo = mockk<MarketDataRepository>(relaxed = true)
        coEvery { marketDataRepo.getChartCandles(any(), any(), any()) } returns Result.success(emptyList())

        val coordinator = ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepo,
            demoChartCandleProvider = DemoChartCandleProvider(),
            evaluator = ThinkScriptEvaluator(),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        val nyZone = ZoneId.of("America/New_York")
        val dayOpen = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone).toEpochSecond()
        val candles = (0 until 10).map { idx ->
            ChartCandle(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx, 10_000L)
        }
        val script = CustomThinkScriptStudy(
            id = "cancel_mtf",
            name = "Cancel MTF",
            sourceCode = """
                declare lower;
                plot d = close(period = AggregationPeriod.DAY);
            """.trimIndent(),
            isEnabled = true
        )

        val deferred = async {
            coordinator.evaluateScripts(
                symbol = "SPY",
                timeframe = ChartTimeframe.M5,
                primaryCandles = candles,
                isDemoMode = false,
                scripts = listOf(script)
            )
        }
        deferred.cancel()
        advanceUntilIdle()

        assertThrows<CancellationException> {
            deferred.await()
        }
        coVerify(exactly = 0) {
            marketDataRepo.getChartCandles(any(), any(), any())
        }
    }
}
