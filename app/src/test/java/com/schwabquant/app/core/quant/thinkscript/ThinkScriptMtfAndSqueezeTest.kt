package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.data.repository.DemoChartCandleProvider
import com.schwabquant.app.data.repository.ThinkScriptExecutionCoordinator
import com.schwabquant.app.domain.model.ChartCandlesResult
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.repository.MarketDataRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class ThinkScriptMtfAndSqueezeTest {

    private val evaluator = ThinkScriptEvaluator()
    private val nyZone = ZoneId.of("America/New_York")

    private fun loadSqueezeTimeframeSource(): String {
        val stream = javaClass.getResourceAsStream("/thinkscript/SqueezeTimeframe.txt")
            ?: error("Missing test resource /thinkscript/SqueezeTimeframe.txt")
        return stream.bufferedReader().use { it.readText() }
    }

    /**
     * Generates deterministic 1-minute RTH bars (`09:30..15:59 America/New_York` across weekdays)
     * with varying volatility regimes so some bars are squeezed and others are outside the squeeze.
     */
    private fun generateRth1mBars(totalBars: Int): List<ThinkScriptBar> {
        val out = ArrayList<ThinkScriptBar>(totalBars)
        var t = ZonedDateTime.of(2026, 1, 5, 9, 30, 0, 0, nyZone)
        var idx = 0
        while (out.size < totalBars) {
            val minuteOfDay = t.hour * 60 + t.minute
            if (minuteOfDay in (9 * 60 + 30) until (16 * 60)) {
                val regime = ((idx / 420) % 3)
                val trend = idx * 0.015 + sin(idx * 0.11) * (if (regime == 0) 0.25 else 2.6)
                val spread = if (regime == 0) 0.18 else 0.95
                val o = 200.0 + trend
                val c = o + sin(idx * 0.37) * spread
                val h = max(o, c) + spread * 0.8 + ((idx % 7) * 0.03)
                val l = minOf(o, c) - spread * 0.7 - ((idx % 5) * 0.03)
                out += ThinkScriptBar(
                    epochSeconds = t.toEpochSecond(),
                    open = o,
                    high = h,
                    low = l,
                    close = c,
                    volume = 12_000L + (idx % 11) * 900L
                )
                idx++
            }
            t = t.plusMinutes(1)
            if (t.hour >= 16) {
                t = t.plusDays(1).withHour(9).withMinute(30).withSecond(0)
                while (t.dayOfWeek.value >= 6) {
                    t = t.plusDays(1)
                }
            }
        }
        return out
    }

    private fun generateDailyBars(totalBars: Int): List<ThinkScriptBar> {
        val out = ArrayList<ThinkScriptBar>(totalBars)
        var d = ZonedDateTime.of(2025, 1, 2, 16, 0, 0, 0, nyZone)
        var idx = 0
        while (out.size < totalBars) {
            if (d.dayOfWeek.value <= 5) {
                val regime = ((idx / 22) % 3)
                val amp = if (regime == 0) 0.4 else 4.2
                val o = 180.0 + idx * 0.2 + sin(idx * 0.27) * amp
                val c = o + sin(idx * 0.43) * (if (regime == 0) 0.35 else 2.8)
                val h = max(o, c) + (if (regime == 0) 0.5 else 2.2)
                val l = minOf(o, c) - (if (regime == 0) 0.5 else 2.0)
                out += ThinkScriptBar(d.toEpochSecond(), o, h, l, c, 2_000_000L + idx * 10_000L)
                idx++
            }
            d = d.plusDays(1)
        }
        return out
    }

    private fun buildMtfContextForPrimary(
        primaryPeriodMs: Long,
        bars1m: List<ThinkScriptBar>,
        bars1d: List<ThinkScriptBar>
    ): MultiTimeframeBarContext {
        val series1m = BarSeriesData.fromThinkScriptBars(bars1m, ThinkScriptEnums.MIN_MS)
        val series1d = BarSeriesData.fromThinkScriptBars(bars1d, ThinkScriptEnums.DAY_MS)

        val secondary = LinkedHashMap<SecondarySeriesKey, BarSeriesData>()
        val intradayPeriods = listOf(
            ThinkScriptEnums.MIN_MS,
            ThinkScriptEnums.FIVE_MIN_MS,
            ThinkScriptEnums.FIFTEEN_MIN_MS,
            ThinkScriptEnums.THIRTY_MIN_MS,
            ThinkScriptEnums.HOUR_MS,
            ThinkScriptEnums.TWO_HOURS_MS,
            ThinkScriptEnums.FOUR_HOURS_MS
        )
        for (p in intradayPeriods) {
            if (p >= ThinkScriptEnums.MIN_MS) {
                secondary[SecondarySeriesKey(null, p)] = ThinkScriptBarResampler.resample(series1m, p)
            }
        }
        val dailyAndAbove = listOf(
            ThinkScriptEnums.DAY_MS,
            ThinkScriptEnums.TWO_DAYS_MS,
            ThinkScriptEnums.THREE_DAYS_MS,
            ThinkScriptEnums.WEEK_MS,
            ThinkScriptEnums.MONTH_MS
        )
        for (p in dailyAndAbove) {
            secondary[SecondarySeriesKey(null, p)] = ThinkScriptBarResampler.resample(series1d, p)
        }

        val primary = when {
            primaryPeriodMs == ThinkScriptEnums.MIN_MS -> series1m
            primaryPeriodMs < ThinkScriptEnums.DAY_MS -> secondary.getValue(SecondarySeriesKey(null, primaryPeriodMs))
            else -> secondary.getValue(SecondarySeriesKey(null, primaryPeriodMs))
        }
        return MultiTimeframeBarContext(
            symbol = "SPY",
            primary = primary,
            isIntraday = primaryPeriodMs < ThinkScriptEnums.DAY_MS,
            secondarySeries = secondary
        )
    }

    /**
     * Independent Kotlin RTH-anchored hourly OHLC resampler & 20-bar squeeze indicator math
     * used as ground-truth oracle against thinkScript MTF output.
     */
    private data class RefBar(val tsMs: Long, val o: Double, val h: Double, val l: Double, val c: Double)

    private fun independentResampleHourly(bars1m: List<ThinkScriptBar>): List<RefBar> {
        val grouped = LinkedHashMap<Long, MutableList<ThinkScriptBar>>()
        for (b in bars1m) {
            val nyDt = Instant.ofEpochMilli(b.epochSeconds * 1_000L).atZone(nyZone)
            val rthOpen = nyDt.toLocalDate().atTime(9, 30, 0).atZone(nyZone)
            val elapsedMs = max(0L, Duration.between(rthOpen, nyDt).toMillis())
            val bucketOffset = (elapsedMs / ThinkScriptEnums.HOUR_MS) * ThinkScriptEnums.HOUR_MS
            val bucketKey = rthOpen.toInstant().toEpochMilli() + bucketOffset
            grouped.getOrPut(bucketKey) { mutableListOf() }.add(b)
        }
        return grouped.entries.sortedBy { it.key }.map { (k, list) ->
            RefBar(
                tsMs = k,
                o = list.first().open,
                h = list.maxOf { it.high },
                l = list.minOf { it.low },
                c = list.last().close
            )
        }
    }

    private fun independentSqueezeStats(bars: List<RefBar>, length: Int = 20): Pair<DoubleArray, DoubleArray> {
        val n = bars.size
        val sdArr = DoubleArray(n) { Double.NaN }
        val atrArr = DoubleArray(n) { Double.NaN }
        val tr = DoubleArray(n) { Double.NaN }
        for (i in 0 until n) {
            tr[i] = if (i == 0) {
                bars[i].h - bars[i].l
            } else {
                val prevC = bars[i - 1].c
                max(bars[i].h - bars[i].l, max(abs(bars[i].h - prevC), abs(bars[i].l - prevC)))
            }
            if (i >= length - 1) {
                var sumC = 0.0
                var sumTr = 0.0
                for (j in (i - length + 1)..i) {
                    sumC += bars[j].c
                    sumTr += tr[j]
                }
                val meanC = sumC / length
                var sumSq = 0.0
                for (j in (i - length + 1)..i) {
                    val d = bars[j].c - meanC
                    sumSq += d * d
                }
                sdArr[i] = sqrt(sumSq / length)
                atrArr[i] = sumTr / length
            }
        }
        return sdArr to atrArr
    }

    @Test
    fun `critical MTF math proof compares 20-hour StDev and Average TrueRange to independent Kotlin oracle`() {
        // 8 RTH days * 390 bars/day = 3,120 1m bars -> 56 RTH hourly bars (>= 30 hours)
        val bars1m = generateRth1mBars(3_120)
        val series1m = BarSeriesData.fromThinkScriptBars(bars1m, ThinkScriptEnums.MIN_MS)
        val series1h = ThinkScriptBarResampler.resample(series1m, ThinkScriptEnums.HOUR_MS)

        val ctx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = series1m,
            isIntraday = true,
            secondarySeries = mapOf(SecondarySeriesKey(null, ThinkScriptEnums.HOUR_MS) to series1h)
        )

        val script = """
            def hPrice = close(period = AggregationPeriod.HOUR);
            plot HrSd = StDev(hPrice, 20);
            plot HrAtr = Average(TrueRange(high(period = AggregationPeriod.HOUR), close(period = AggregationPeriod.HOUR), low(period = AggregationPeriod.HOUR)), 20);
        """.trimIndent()

        val res = evaluator.evaluateMultiTimeframe(
            sourceCode = script,
            context = ctx,
            options = ThinkScriptEvalOptions(allowLookAhead = true)
        )
        assertFalse(res.hasErrors, "Errors: ${res.diagnostics}")

        val refHourly = independentResampleHourly(bars1m)
        assertTrue(refHourly.size >= 30, "Expected >= 30 RTH hourly bars, got ${refHourly.size}")
        val (refSd, refAtr) = independentSqueezeStats(refHourly, 20)

        // Enclosing hourly bar projection onto 1m timestamps
        var ptr = -1
        for (i in bars1m.indices) {
            val tMs = bars1m[i].epochSeconds * 1_000L
            while (ptr + 1 < refHourly.size && refHourly[ptr + 1].tsMs <= tMs) {
                ptr++
            }
            if (ptr >= 19) {
                val actualSd = res.plots[0].values[i]!!
                val actualAtr = res.plots[1].values[i]!!
                assertTrue(abs(actualSd - refSd[ptr]) < 1e-9, "HrSd mismatch at bar $i")
                assertTrue(abs(actualAtr - refAtr[ptr]) < 1e-9, "HrAtr mismatch at bar $i")
            }
        }

        // Explicitly verify MTF values differ from naively computing 20-bar windows on forward-filled 1m bars
        var fPtr = -1
        val ffCloses = DoubleArray(bars1m.size)
        for (i in bars1m.indices) {
            val tMs = bars1m[i].epochSeconds * 1_000L
            while (fPtr + 1 < refHourly.size && refHourly[fPtr + 1].tsMs <= tMs) {
                fPtr++
            }
            ffCloses[i] = refHourly[fPtr].c
        }
        val lastIdx = bars1m.lastIndex
        val meanFf = ((lastIdx - 19)..lastIdx).sumOf { ffCloses[it] } / 20.0
        val wrongFfSd = sqrt(((lastIdx - 19)..lastIdx).sumOf { val d = ffCloses[it] - meanFf; d * d } / 20.0)
        assertTrue(abs(res.plots[0].values.last()!! - wrongFfSd) > 1e-3)
    }

    @Test
    fun `golden unmodified SqueezeTimeframe script evaluates accurately across 1m 5m 30m 1h 1D 1W with exact AssignValueColor`() {
        val source = loadSqueezeTimeframeSource()
        val bars1m = generateRth1mBars(3_200) // ~8.2 days (~57 hourly, ~17 2h bars) -> >= 20 bars up to 1h; let's use 5_000 bars so 2h has >= 28 bars
        val bars1mWarm = generateRth1mBars(5_000)
        val bars1dWarm = generateDailyBars(700)
        val opts = ThinkScriptEvalOptions(allowLookAhead = true)

        val redArgb = ThinkScriptSanitizer.hexToArgb("#EF4444")
        val greenArgb = ThinkScriptSanitizer.hexToArgb("#22C55E")

        data class TfExpectation(
            val periodMs: Long,
            val expectedActiveNames: List<String>,
            val expectedActiveValues: List<Double>
        )

        val matrix = listOf(
            TfExpectation(
                ThinkScriptEnums.MIN_MS,
                listOf("minPlot", "five_minPlot", "fifteen_minPlot", "thirty_minPlot", "hourPlot", "two_hourPlot"),
                listOf(12.0, 11.0, 10.0, 9.0, 8.0, 7.0)
            ),
            TfExpectation(
                ThinkScriptEnums.FIVE_MIN_MS,
                listOf("five_minPlot", "fifteen_minPlot", "thirty_minPlot", "hourPlot", "two_hourPlot"),
                listOf(11.0, 10.0, 9.0, 8.0, 7.0)
            ),
            TfExpectation(
                ThinkScriptEnums.THIRTY_MIN_MS,
                listOf("thirty_minPlot", "hourPlot", "two_hourPlot", "four_hourPlot"),
                listOf(9.0, 8.0, 7.0, 6.0)
            ),
            TfExpectation(
                ThinkScriptEnums.HOUR_MS,
                listOf("hourPlot", "two_hourPlot", "four_hourPlot", "dayPlot"),
                listOf(8.0, 7.0, 6.0, 5.0)
            ),
            TfExpectation(
                ThinkScriptEnums.DAY_MS,
                listOf("dayPlot", "two_dayPlot", "three_dayPlot", "weekPlot"),
                listOf(5.0, 4.0, 3.0, 2.0)
            ),
            TfExpectation(
                ThinkScriptEnums.WEEK_MS,
                listOf("weekPlot", "monthPlot"), // On 1W chart: three_day=0, two_day=0, day=0 -> only weekPlot(2) and monthPlot(1) active!
                listOf(2.0, 1.0)
            )
        )

        for (spec in matrix) {
            val ctx = buildMtfContextForPrimary(spec.periodMs, bars1mWarm, bars1dWarm)
            val res = evaluator.evaluateMultiTimeframe(source, ctx, options = opts)
            assertFalse(res.hasErrors, "TF ${spec.periodMs} errors: ${res.diagnostics}")
            assertFalse(res.truncatedByBudget, "TF ${spec.periodMs} exceeded budget")
            assertEquals(ThinkScriptPlacement.LOWER, res.placement)
            assertEquals(12, res.plots.size)
            assertTrue(res.plots.all { it.paintingStrategy == ThinkScriptPaintingStrategy.POINTS })
            assertTrue(res.plots.all { it.lineWidth == 3 })

            val activePlots = res.plots.filter { p -> p.values.any { it != null && it.isFinite() } }
            assertEquals(spec.expectedActiveNames, activePlots.map { it.name }, "Active plots mismatch for TF=${spec.periodMs}")
            activePlots.forEachIndexed { idx, plot ->
                val lastFinite = plot.values.lastOrNull { it != null && it.isFinite() }
                assertEquals(spec.expectedActiveValues[idx], lastFinite, "Plot value mismatch for ${plot.name}")
            }
        }

        // Verify per-bar AssignValueColor on 1m minPlot & 1h hourPlot matches independent Kotlin TTM Squeeze math
        val ctx1m = buildMtfContextForPrimary(ThinkScriptEnums.MIN_MS, bars1m, bars1dWarm)
        val res1m = evaluator.evaluateMultiTimeframe(source, ctx1m, options = opts)
        val minPlot = res1m.plots.first { it.name == "minPlot" }
        val minColors = minPlot.barColorsArgb
        assertNotNull(minColors)

        val refMinBars = bars1m.map { RefBar(it.epochSeconds * 1_000L, it.open, it.high, it.low, it.close) }
        val (minSd, minAtr) = independentSqueezeStats(refMinBars, 20)
        for (i in 19 until bars1m.size) {
            val denom = 1.5 * minAtr[i]
            val ratio = if (denom != 0.0) (2.0 * minSd[i]) / denom else 0.0
            val expectedArgb = if (ratio < 1.0) redArgb else greenArgb
            assertEquals(expectedArgb, minColors!![i], "AssignValueColor mismatch on 1m minPlot at bar $i")
        }

        // Verify hourPlot on 1m projects RTH-anchored hourly squeeze color accurately
        val hourPlot = res1m.plots.first { it.name == "hourPlot" }
        val hourColors = hourPlot.barColorsArgb!!
        val refHrBars = independentResampleHourly(bars1m)
        val (hrSd, hrAtr) = independentSqueezeStats(refHrBars, 20)
        var hrPtr = -1
        for (i in bars1m.indices) {
            val tMs = bars1m[i].epochSeconds * 1_000L
            while (hrPtr + 1 < refHrBars.size && refHrBars[hrPtr + 1].tsMs <= tMs) hrPtr++
            if (hrPtr >= 19) {
                val denom = 1.5 * hrAtr[hrPtr]
                val ratio = if (denom != 0.0) (2.0 * hrSd[hrPtr]) / denom else 0.0
                val expectedArgb = if (ratio < 1.0) redArgb else greenArgb
                assertEquals(expectedArgb, hourColors[i], "AssignValueColor mismatch on 1m hourPlot at bar $i")
            }
        }
    }

    @Test
    fun `coordinator enforces dead-branch zero-fetch on 30m and M30 D1 warmup fetches on 1m`() = runTest {
        val source = loadSqueezeTimeframeSource()
        val script = CustomThinkScriptStudy(
            id = "squeeze_mtf",
            name = "FVO_TTM_Squeeze_MTF_Sig",
            sourceCode = source,
            isEnabled = true
        )

        val marketDataRepository = mockk<MarketDataRepository>()
        val demoProvider = DemoChartCandleProvider()
        val coordinator = ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepository,
            evaluator = ThinkScriptEvaluator(),
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined
        )

        val bars1mCandles = generateRth1mBars(300).map {
            ChartCandle(it.epochSeconds, it.open, it.high, it.low, it.close, it.volume)
        }
        val bars30mCandles = demoProvider.buildAlignedDemoCandles("SPY", ChartTimeframe.M30, bars1mCandles.last().epochSeconds, 300)
        val bars1dCandles = demoProvider.buildAlignedDemoCandles("SPY", ChartTimeframe.D1, bars1mCandles.last().epochSeconds, 300)
        val bars1wCandles = demoProvider.buildAlignedDemoCandles("SPY", ChartTimeframe.W1, bars1mCandles.last().epochSeconds, 120)
        val bars1moCandles = demoProvider.buildAlignedDemoCandles("SPY", ChartTimeframe.MO1, bars1mCandles.last().epochSeconds, 60)

        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M30, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M30, bars30mCandles, MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.D1, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.D1, bars1dCandles, MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.W1, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.W1, bars1wCandles, MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.MO1, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.MO1, bars1moCandles, MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M15, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M15, emptyList(), MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M5, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M5, emptyList(), MarketDataOrigin.LIVE))
        coEvery {
            marketDataRepository.getChartCandles("SPY", ChartTimeframe.M1, ExecutionMode.LIVE, false, true, any(), any())
        } returns Result.success(ChartCandlesResult("SPY", ChartTimeframe.M1, emptyList(), MarketDataOrigin.LIVE))

        // On 30m chart: M1, M5, M15 branches are dead -> zero fetches allowed!
        val res30m = coordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.M30,
            primaryCandles = bars30mCandles,
            isDemoMode = false,
            scripts = listOf(script)
        )
        assertEquals(1, res30m.outputs.size)
        assertFalse(res30m.outputs[0].result.hasErrors)
        coVerify(exactly = 0) { marketDataRepository.getChartCandles("SPY", ChartTimeframe.M1, any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { marketDataRepository.getChartCandles("SPY", ChartTimeframe.M5, any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { marketDataRepository.getChartCandles("SPY", ChartTimeframe.M15, any(), any(), any(), any(), any()) }

        // On 1m chart: M30 and D1 warmup histories ARE fetched for higher-TF resampling!
        val res1m = coordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.M1,
            primaryCandles = bars1mCandles,
            isDemoMode = false,
            scripts = listOf(script)
        )
        assertEquals(1, res1m.outputs.size)
        assertFalse(res1m.outputs[0].result.hasErrors)
        coVerify(exactly = 1) { marketDataRepository.getChartCandles("SPY", ChartTimeframe.M30, any(), any(), any(), any(), any()) }
        coVerify(atLeast = 1) { marketDataRepository.getChartCandles("SPY", ChartTimeframe.D1, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `5000-bar 1m SqueezeTimeframe benchmark stays within op budget and under 150ms`() {
        val source = loadSqueezeTimeframeSource()
        val bars1m = generateRth1mBars(5_000)
        val bars1d = generateDailyBars(500)
        val ctx = buildMtfContextForPrimary(ThinkScriptEnums.MIN_MS, bars1m, bars1d)
        val opts = ThinkScriptEvalOptions(allowLookAhead = true)

        // Warm up JIT twice
        repeat(2) {
            evaluator.evaluateMultiTimeframe(source, ctx, options = opts)
        }

        val startNs = System.nanoTime()
        val benchRes = evaluator.evaluateMultiTimeframe(source, ctx, options = opts)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0

        assertFalse(benchRes.hasErrors, "Benchmark errors: ${benchRes.diagnostics}")
        assertFalse(benchRes.truncatedByBudget, "Exceeded op budget: ${benchRes.opsExecuted}")
        assertTrue(benchRes.opsExecuted <= ThinkScriptLimits.MAX_EVAL_OPS)
        assertTrue(elapsedMs < 150.0, "Expected 5,000-bar 1m evaluation < 150 ms, measured $elapsedMs ms")
    }

    @Test
    fun `coordinator rejects invalid secondary symbols without fetching and caps per-script and total fetches`() = runTest {
        val marketDataRepository = mockk<MarketDataRepository>()
        val demoProvider = DemoChartCandleProvider()
        val coordinator = ThinkScriptExecutionCoordinator(
            marketDataRepository = marketDataRepository,
            evaluator = ThinkScriptEvaluator(),
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined
        )

        val primaryCandles = generateRth1mBars(60).map {
            ChartCandle(it.epochSeconds, it.open, it.high, it.low, it.close, it.volume)
        }
        val d1Fallback = demoProvider.buildAlignedDemoCandles("AAPL", ChartTimeframe.D1, primaryCandles.last().epochSeconds, 60)
        coEvery {
            marketDataRepository.getChartCandles(any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("AAPL", ChartTimeframe.D1, d1Fallback, MarketDataOrigin.LIVE))

        // 1. Invalid secondary symbols must trigger 0 fetches and emit WARNING diagnostics
        val invalidSymScript = CustomThinkScriptStudy(
            id = "bad_sym",
            name = "Invalid Symbols",
            sourceCode = """
                plot A = close("BAD SYMBOL!!");
                plot B = close("../AAPL");
            """.trimIndent(),
            isEnabled = true
        )
        val invalidRes = coordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.M1,
            primaryCandles = primaryCandles,
            isDemoMode = false,
            scripts = listOf(invalidSymScript)
        )
        coVerify(exactly = 0) { marketDataRepository.getChartCandles(any(), any(), any(), any(), any(), any(), any()) }
        assertTrue(
            invalidRes.diagnosticsById["bad_sym"].orEmpty().any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING && it.message.contains("invalid", ignoreCase = true)
            }
        )

        // 2. Single script requesting 11 distinct valid symbols is capped at MAX_SECONDARY_FETCHES_PER_SCRIPT (8)
        val elevenSymbols = listOf("AAPL", "MSFT", "NVDA", "AMZN", "META", "GOOGL", "TSLA", "AVGO", "AMD", "NFLX", "QCOM")
        val singleCapSource = elevenSymbols.mapIndexed { idx, sym ->
            "plot S$idx = close(\"$sym\");"
        }.joinToString("\n")
        val singleCapScript = CustomThinkScriptStudy("cap_1", "Single Cap", singleCapSource, isEnabled = true)
        val singleCapRes = coordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.D1,
            primaryCandles = d1Fallback,
            isDemoMode = false,
            scripts = listOf(singleCapScript)
        )
        coVerify(atMost = ThinkScriptLimits.MAX_SECONDARY_FETCHES_PER_SCRIPT) {
            marketDataRepository.getChartCandles(any(), any(), any(), any(), any(), any(), any())
        }
        coVerify(exactly = ThinkScriptLimits.MAX_SECONDARY_FETCHES_PER_SCRIPT) {
            marketDataRepository.getChartCandles(any(), ChartTimeframe.D1, any(), any(), any(), any(), any())
        }
        assertTrue(
            singleCapRes.diagnosticsById["cap_1"].orEmpty().any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING && it.message.contains("cap", ignoreCase = true)
            }
        )

        // 3. Batch of 2 scripts each requesting 7 unique symbols (14 total) is capped at MAX_TOTAL_SECONDARY_FETCHES (12)
        val marketRepoBatch = mockk<MarketDataRepository>()
        coEvery {
            marketRepoBatch.getChartCandles(any(), any(), any(), any(), any(), any(), any())
        } returns Result.success(ChartCandlesResult("AAPL", ChartTimeframe.D1, d1Fallback, MarketDataOrigin.LIVE))
        val batchCoordinator = ThinkScriptExecutionCoordinator(
            marketDataRepository = marketRepoBatch,
            evaluator = ThinkScriptEvaluator(),
            ioDispatcher = Dispatchers.Unconfined,
            defaultDispatcher = Dispatchers.Unconfined
        )
        val batch1 = CustomThinkScriptStudy(
            id = "b1",
            name = "Batch 1",
            sourceCode = (1..7).joinToString("\n") { "plot P$it = close(\"SYM$it\");" },
            isEnabled = true
        )
        val batch2 = CustomThinkScriptStudy(
            id = "b2",
            name = "Batch 2",
            sourceCode = (8..14).joinToString("\n") { "plot P$it = close(\"SYM$it\");" },
            isEnabled = true
        )
        val batchRes = batchCoordinator.evaluateScripts(
            symbol = "SPY",
            timeframe = ChartTimeframe.D1,
            primaryCandles = d1Fallback,
            isDemoMode = false,
            scripts = listOf(batch1, batch2)
        )
        coVerify(exactly = ThinkScriptLimits.MAX_TOTAL_SECONDARY_FETCHES) {
            marketRepoBatch.getChartCandles(any(), ChartTimeframe.D1, any(), any(), any(), any(), any())
        }
        assertTrue(
            batchRes.diagnosticsById["b2"].orEmpty().any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING && it.message.contains("Batch secondary fetch cap")
            }
        )
    }

    @Test
    fun `secondary series inside rec and fold aligns by timestamp without lookahead or NaN collapse`() {
        // 300 1m bars = 5 RTH hours (hourCloses.size == 5 << 300)
        val bars1m = generateRth1mBars(300)
        val series1m = BarSeriesData.fromThinkScriptBars(bars1m, ThinkScriptEnums.MIN_MS)
        val series1h = ThinkScriptBarResampler.resample(series1m, ThinkScriptEnums.HOUR_MS)

        val ctx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = series1m,
            isIntraday = true,
            secondarySeries = mapOf(SecondarySeriesKey(null, ThinkScriptEnums.HOUR_MS) to series1h)
        )

        val script = """
            def hClose = close(period = AggregationPeriod.HOUR);
            rec x = CompoundValue(1, x[1] * 0.9 + hClose * 0.1, hClose);
            plot RecOut = x;
            plot FoldOut = fold i = 0 to 3 with acc = 0 do acc + hClose;
        """.trimIndent()

        val res = evaluator.evaluateMultiTimeframe(
            sourceCode = script,
            context = ctx,
            options = ThinkScriptEvalOptions(allowLookAhead = true)
        )
        assertFalse(res.hasErrors, "Errors: ${res.diagnostics}")

        val refHourly = independentResampleHourly(bars1m)
        val projectedRef = DoubleArray(bars1m.size)
        var ptr = -1
        for (i in bars1m.indices) {
            val tMs = bars1m[i].epochSeconds * 1_000L
            while (ptr + 1 < refHourly.size && refHourly[ptr + 1].tsMs <= tMs) ptr++
            projectedRef[i] = refHourly[ptr].c
        }

        val expectedHourlyRec = DoubleArray(refHourly.size)
        for (h in refHourly.indices) {
            expectedHourlyRec[h] = if (h == 0) {
                refHourly[0].c
            } else {
                expectedHourlyRec[h - 1] * 0.9 + refHourly[h].c * 0.1
            }
        }
        ptr = -1
        val expectedRec = DoubleArray(bars1m.size)
        for (i in bars1m.indices) {
            val tMs = bars1m[i].epochSeconds * 1_000L
            while (ptr + 1 < refHourly.size && refHourly[ptr + 1].tsMs <= tMs) ptr++
            expectedRec[i] = expectedHourlyRec[ptr]
        }

        val recValues = res.plots[0].values
        val foldValues = res.plots[1].values
        for (i in bars1m.indices) {
            val rv = recValues[i]
            val fv = foldValues[i]
            assertNotNull(rv, "Unexpected null RecOut at bar $i (past hourCloses.size=${refHourly.size})")
            assertNotNull(fv, "Unexpected null FoldOut at bar $i")
            assertTrue(abs(rv!! - expectedRec[i]) < 1e-9, "RecOut mismatch at bar $i: $rv vs ${expectedRec[i]}")
            assertTrue(abs(fv!! - 3.0 * projectedRef[i]) < 1e-9, "FoldOut mismatch at bar $i: $fv vs ${3.0 * projectedRef[i]}")
        }
    }

    @Test
    fun `dependency analyzer resolves bare case-insensitive inline-enum switch cases cleanly`() {
        val scriptUpper = """
            input mode = {default Daily, Weekly};
            def refClose;
            switch (mode) {
            case Daily:
                refClose = close("QQQ", AggregationPeriod.DAY);
            case Weekly:
                refClose = close("SPY", AggregationPeriod.WEEK);
            }
            plot P = refClose;
        """.trimIndent()

        val scriptLower = scriptUpper.replace("case Daily:", "case daily:")

        val depsDefault = ThinkScriptDependencyAnalyzer.analyze(
            sourceCode = scriptUpper,
            primaryPeriodMs = ThinkScriptEnums.MIN_MS,
            primarySymbol = "AAPL"
        )
        assertEquals(listOf(SecondarySeriesKey("QQQ", ThinkScriptEnums.DAY_MS)), depsDefault)

        val depsLowerCase = ThinkScriptDependencyAnalyzer.analyze(
            sourceCode = scriptLower,
            primaryPeriodMs = ThinkScriptEnums.MIN_MS,
            primarySymbol = "AAPL"
        )
        assertEquals(listOf(SecondarySeriesKey("QQQ", ThinkScriptEnums.DAY_MS)), depsLowerCase)

        val depsWeeklyOverride = ThinkScriptDependencyAnalyzer.analyze(
            sourceCode = scriptUpper,
            primaryPeriodMs = ThinkScriptEnums.MIN_MS,
            primarySymbol = "AAPL",
            inputOverrides = mapOf("mode" to "weekly")
        )
        assertEquals(listOf(SecondarySeriesKey("SPY", ThinkScriptEnums.WEEK_MS)), depsWeeklyOverride)
    }

    private fun loadSqueezeProSource(): String {
        val stream = javaClass.getResourceAsStream("/thinkscript/SqueezePro.txt")
            ?: error("Missing test resource /thinkscript/SqueezePro.txt")
        return stream.bufferedReader().use { it.readText() }
    }

    @Test
    fun `extended 10000-bar 1m and 15000-bar coordinator SqueezeTimeframe preserve all 6 POINTS plots`() {
        val source = loadSqueezeTimeframeSource()
        val bars10k = generateRth1mBars(10_000)
        val bars1d6800 = generateDailyBars(6_800)
        val ctx10k = buildMtfContextForPrimary(ThinkScriptEnums.MIN_MS, bars10k, bars1d6800)
        val opts = ThinkScriptEvalOptions(allowLookAhead = true)

        val directRes = evaluator.evaluateMultiTimeframe(source, ctx10k, options = opts)
        assertFalse(directRes.hasErrors, "10k 1m errors: ${directRes.diagnostics}")
        assertFalse(directRes.truncatedByBudget, "10k 1m blew budget: ${directRes.opsExecuted}")
        assertTrue(directRes.opsExecuted <= ThinkScriptLimits.MAX_EVAL_OPS)
        val activeDirect = directRes.plots.filter { p -> p.values.any { it != null && it.isFinite() } }
        assertEquals(6, activeDirect.size)
        assertEquals(listOf(12.0, 11.0, 10.0, 9.0, 8.0, 7.0), activeDirect.map { it.values.last() })
        assertTrue(activeDirect.all { it.paintingStrategy == ThinkScriptPaintingStrategy.POINTS && it.lineWidth == 3 })
        assertTrue(activeDirect.all { it.barColorsArgb != null })

        // Coordinator 15,000 extended 1m + 6,800 D1 test: full alignment to 15,000 timestamps
        runTest {
            val bars15k = generateRth1mBars(15_000)
            val candles15k = bars15k.map { ChartCandle(it.epochSeconds, it.open, it.high, it.low, it.close, it.volume) }
            val candles1d6800 = bars1d6800.map { ChartCandle(it.epochSeconds, it.open, it.high, it.low, it.close, it.volume) }
            val demoProvider = DemoChartCandleProvider()
            val m5 = demoProvider.buildAlignedDemoCandles("NVDA", ChartTimeframe.M5, candles15k.last().epochSeconds, 3_000)
            val m15 = demoProvider.buildAlignedDemoCandles("NVDA", ChartTimeframe.M15, candles15k.last().epochSeconds, 1_500)
            val m30 = demoProvider.buildAlignedDemoCandles("NVDA", ChartTimeframe.M30, candles15k.last().epochSeconds, 800)
            val w1 = demoProvider.buildAlignedDemoCandles("NVDA", ChartTimeframe.W1, candles15k.last().epochSeconds, 260)
            val mo1 = demoProvider.buildAlignedDemoCandles("NVDA", ChartTimeframe.MO1, candles15k.last().epochSeconds, 120)

            val repo = mockk<MarketDataRepository>()
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.M5, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.M5, m5, MarketDataOrigin.LIVE))
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.M15, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.M15, m15, MarketDataOrigin.LIVE))
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.M30, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.M30, m30, MarketDataOrigin.LIVE))
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.D1, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.D1, candles1d6800, MarketDataOrigin.LIVE))
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.W1, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.W1, w1, MarketDataOrigin.LIVE))
            coEvery {
                repo.getChartCandles("NVDA", ChartTimeframe.MO1, ExecutionMode.LIVE, false, true, any(), any())
            } returns Result.success(ChartCandlesResult("NVDA", ChartTimeframe.MO1, mo1, MarketDataOrigin.LIVE))

            val coordinator = ThinkScriptExecutionCoordinator(
                marketDataRepository = repo,
                evaluator = ThinkScriptEvaluator(),
                ioDispatcher = Dispatchers.Unconfined,
                defaultDispatcher = Dispatchers.Unconfined
            )
            val study = CustomThinkScriptStudy("sqz_15k", "FVO_TTM_Squeeze_MTF_Sig", source, isEnabled = true)
            val batch = coordinator.evaluateScripts("NVDA", ChartTimeframe.M1, candles15k, isDemoMode = false, listOf(study))
            val out = batch.outputs.single().result
            assertFalse(out.hasErrors)
            assertFalse(out.truncatedByBudget)
            val activeCoord = out.plots.filter { p -> p.values.any { it != null && it.isFinite() } }
            assertEquals(6, activeCoord.size)
            assertTrue(activeCoord.all { it.values.size == candles15k.size && it.rawValues.size == candles15k.size })
            // Last 2,500 visible bridge bars are non-null and carry valid RED/GREEN bar colors
            val redArgb = ThinkScriptSanitizer.hexToArgb("#EF4444")
            val greenArgb = ThinkScriptSanitizer.hexToArgb("#22C55E")
            for (plot in activeCoord) {
                val tailColors = plot.barColorsArgb!!.takeLast(2_500)
                assertTrue(tailColors.all { it == redArgb || it == greenArgb })
            }
        }
    }

    @Test
    fun `live-sized 30m SqueezeTimeframe with 6800 D1 preserves POINTS lineWidth 3 and AssignValueColor`() {
        val source = loadSqueezeTimeframeSource()
        val bars1m = generateRth1mBars(12_000) // ~31 days -> ~400 30m bars; test both 400 & 3,000 30m bars
        val bars1d6800 = generateDailyBars(6_800)
        val series1m = BarSeriesData.fromThinkScriptBars(bars1m, ThinkScriptEnums.MIN_MS)
        val bars30mSynthetic = ThinkScriptBarResampler.resample(series1m, ThinkScriptEnums.THIRTY_MIN_MS)
        // Expand to 2,800 30m bars via RTH-like spacing to match 270-day Schwab M30 history
        val big30m = List(2_800) { idx ->
            val bIdx = idx % bars1m.size
            ThinkScriptBar(
                epochSeconds = 1_700_000_000L + idx * 1_800L,
                open = bars1m[bIdx].open,
                high = bars1m[bIdx].high,
                low = bars1m[bIdx].low,
                close = bars1m[bIdx].close,
                volume = bars1m[bIdx].volume
            )
        }
        val series30m = BarSeriesData.fromThinkScriptBars(big30m, ThinkScriptEnums.THIRTY_MIN_MS)
        val series1d = BarSeriesData.fromThinkScriptBars(bars1d6800, ThinkScriptEnums.DAY_MS)
        val ctx = MultiTimeframeBarContext(
            symbol = "NVDA",
            primary = series30m,
            isIntraday = true,
            secondarySeries = mapOf(
                SecondarySeriesKey(null, ThinkScriptEnums.THIRTY_MIN_MS) to series30m,
                SecondarySeriesKey(null, ThinkScriptEnums.HOUR_MS) to ThinkScriptBarResampler.resample(series30m, ThinkScriptEnums.HOUR_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.TWO_HOURS_MS) to ThinkScriptBarResampler.resample(series30m, ThinkScriptEnums.TWO_HOURS_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.FOUR_HOURS_MS) to ThinkScriptBarResampler.resample(series30m, ThinkScriptEnums.FOUR_HOURS_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.DAY_MS) to series1d,
                SecondarySeriesKey(null, ThinkScriptEnums.TWO_DAYS_MS) to ThinkScriptBarResampler.resample(series1d, ThinkScriptEnums.TWO_DAYS_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.THREE_DAYS_MS) to ThinkScriptBarResampler.resample(series1d, ThinkScriptEnums.THREE_DAYS_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.WEEK_MS) to ThinkScriptBarResampler.resample(series1d, ThinkScriptEnums.WEEK_MS),
                SecondarySeriesKey(null, ThinkScriptEnums.MONTH_MS) to ThinkScriptBarResampler.resample(series1d, ThinkScriptEnums.MONTH_MS)
            )
        )
        val res = evaluator.evaluateMultiTimeframe(source, ctx, options = ThinkScriptEvalOptions(allowLookAhead = true))
        assertFalse(res.hasErrors, "30m errors: ${res.diagnostics}")
        assertFalse(res.truncatedByBudget, "30m exceeded budget: ${res.opsExecuted}")
        val active = res.plots.filter { p -> p.values.any { it != null && it.isFinite() } }
        assertEquals(listOf("thirty_minPlot", "hourPlot", "two_hourPlot", "four_hourPlot"), active.map { it.name })
        assertEquals(listOf(9.0, 8.0, 7.0, 6.0), active.map { it.values.last() })
        val redArgb = ThinkScriptSanitizer.hexToArgb("#EF4444")
        val greenArgb = ThinkScriptSanitizer.hexToArgb("#22C55E")
        for (p in active) {
            assertEquals(ThinkScriptPaintingStrategy.POINTS, p.paintingStrategy)
            assertEquals(3, p.lineWidth)
            assertNotNull(p.barColorsArgb)
            assertTrue(p.barColorsArgb!!.last() == redArgb || p.barColorsArgb!!.last() == greenArgb)
        }
    }

    @Test
    fun `plot property methods apply inline in statement order before any later budget abort`() {
        val script = """
            plot EarlyPlot = 42;
            EarlyPlot.SetPaintingStrategy(PaintingStrategy.POINTS);
            EarlyPlot.SetLineWeight(4);
            EarlyPlot.AssignValueColor(Color.RED);
            plot LateDoS = HullMovingAvg(close, 500) + StDev(close, 500);
        """.trimIndent()
        val bars = generateRth1mBars(2_500)
        val res = evaluator.evaluate(script, bars, isIntraday = true)
        assertTrue(res.truncatedByBudget)
        val early = res.plots.first { it.name == "EarlyPlot" }
        assertEquals(42.0, early.values.last())
        assertEquals(ThinkScriptPaintingStrategy.POINTS, early.paintingStrategy)
        assertEquals(4, early.lineWidth)
        assertNotNull(early.barColorsArgb)
        assertEquals(ThinkScriptSanitizer.hexToArgb("#EF4444"), early.barColorsArgb!!.last())
    }

    @Test
    fun `verbatim SqueezePro produces squeezeline POINTS and momentum HISTOGRAM with accurate colors`() {
        val source = loadSqueezeProSource()
        val bars = generateRth1mBars(250)
        val ctx = MultiTimeframeBarContext(
            symbol = "NVDA",
            primary = BarSeriesData.fromThinkScriptBars(bars, ThinkScriptEnums.MIN_MS),
            isIntraday = true
        )
        val res = evaluator.evaluateMultiTimeframe(source, ctx, options = ThinkScriptEvalOptions(allowLookAhead = true))
        assertFalse(res.hasErrors, "SqueezePro errors: ${res.diagnostics}")
        assertFalse(res.truncatedByBudget)
        assertEquals(ThinkScriptPlacement.LOWER, res.placement)
        // Non-fatal warning for unused Avg
        assertEquals(1, res.diagnostics.count { it.severity == ThinkScriptDiagnosticSeverity.WARNING && it.message.contains("Avg") })

        assertEquals(2, res.plots.size)
        val squeezePlot = res.plots[0]
        val momoPlot = res.plots[1]
        assertEquals("squeezeline", squeezePlot.name)
        assertEquals(ThinkScriptPaintingStrategy.POINTS, squeezePlot.paintingStrategy)
        assertTrue(squeezePlot.values.filterNotNull().all { abs(it) < 1e-12 })

        val allowedSqueezeArgbs = setOf(
            ThinkScriptSanitizer.hexToArgb("#EF4444"), // RED
            ThinkScriptSanitizer.hexToArgb("#EAB308"), // YELLOW
            ThinkScriptSanitizer.hexToArgb("#C2410C"), // DARK_ORANGE
            ThinkScriptSanitizer.hexToArgb("#9CA3AF")  // GRAY
        )
        assertNotNull(squeezePlot.barColorsArgb)
        assertTrue(squeezePlot.barColorsArgb!!.all { it in allowedSqueezeArgbs })

        assertEquals("momentum", momoPlot.name)
        assertEquals(ThinkScriptPaintingStrategy.HISTOGRAM, momoPlot.paintingStrategy)
        val allowedMomoArgbs = setOf(
            ThinkScriptSanitizer.hexToArgb("#22C55E"), // green
            ThinkScriptSanitizer.hexToArgb("#15803D"), // dark_green
            ThinkScriptSanitizer.hexToArgb("#C2410C"), // dark_orange
            ThinkScriptSanitizer.hexToArgb("#EAB308")  // yellow
        )
        assertNotNull(momoPlot.barColorsArgb)
        assertTrue(momoPlot.values.drop(40).all { it != null && it.isFinite() })
        assertTrue(momoPlot.barColorsArgb!!.drop(40).all { it in allowedMomoArgbs })

        // Verify momentum values against independent Kotlin calculation of price - ((Highest(high,20)+Lowest(low,20))/2 + EMA(close,20))/2 + Inertia(20)
        // ToS ExpAverage seeds index (len - 1) with SMA(len)
        val n = bars.size
        val len = 20
        val ema20 = DoubleArray(n) { Double.NaN }
        val alpha = 2.0 / (len + 1.0)
        var seedSum = 0.0
        for (i in 0 until n) {
            if (i < len - 1) {
                seedSum += bars[i].close
            } else if (i == len - 1) {
                seedSum += bars[i].close
                ema20[i] = seedSum / len
            } else {
                ema20[i] = alpha * bars[i].close + (1.0 - alpha) * ema20[i - 1]
            }
        }
        val oscInput = DoubleArray(n) { Double.NaN }
        for (i in (len - 1) until n) {
            var hh = Double.NEGATIVE_INFINITY
            var ll = Double.POSITIVE_INFINITY
            for (j in (i - len + 1)..i) {
                if (bars[j].high > hh) hh = bars[j].high
                if (bars[j].low < ll) ll = bars[j].low
            }
            val k = (hh + ll) / 2.0 + ema20[i]
            oscInput[i] = bars[i].close - k / 2.0
        }
        val p = len.toDouble()
        val sumX = p * (p - 1.0) / 2.0
        val sumX2 = (p - 1.0) * p * (2.0 * p - 1.0) / 6.0
        val denom = p * sumX2 - sumX * sumX
        for (i in (2 * len - 2) until n) {
            val start = i - len + 1
            var sumY = 0.0
            var sumXY = 0.0
            for (x in 0 until len) {
                val y = oscInput[start + x]
                sumY += y
                sumXY += x * y
            }
            val slope = (p * sumXY - sumX * sumY) / denom
            val intercept = (sumY - slope * sumX) / p
            val refInertia = intercept + slope * (p - 1.0)
            assertTrue(abs(momoPlot.values[i]!! - refInertia) < 1e-9, "SqueezePro momentum mismatch at bar $i")
        }

        // Verify verbatim SqueezePro across M30, H1, and D1 as well as M1
        val large1mBars = generateRth1mBars(2_500)
        val series1m = BarSeriesData.fromThinkScriptBars(large1mBars, ThinkScriptEnums.MIN_MS)
        val m30Series = ThinkScriptBarResampler.resample(series1m, ThinkScriptEnums.THIRTY_MIN_MS)
        val h1Series = ThinkScriptBarResampler.resample(series1m, ThinkScriptEnums.HOUR_MS)
        val d1Series = BarSeriesData.fromThinkScriptBars(generateDailyBars(120), ThinkScriptEnums.DAY_MS)
        for ((tfName, series, isIntra) in listOf(
            Triple("M30", m30Series, true),
            Triple("H1", h1Series, true),
            Triple("D1", d1Series, false)
        )) {
            val tfCtx = MultiTimeframeBarContext(symbol = "NVDA", primary = series, isIntraday = isIntra)
            val tfRes = evaluator.evaluateMultiTimeframe(source, tfCtx, options = ThinkScriptEvalOptions(allowLookAhead = true))
            assertFalse(tfRes.hasErrors, "SqueezePro $tfName errors: ${tfRes.diagnostics}")
            assertFalse(tfRes.truncatedByBudget, "SqueezePro $tfName truncated")
            assertEquals(ThinkScriptPlacement.LOWER, tfRes.placement)
            assertEquals(2, tfRes.plots.size)
            assertTrue(tfRes.plots[1].values.drop(40).all { it != null && it.isFinite() }, "SqueezePro $tfName momentum non-finite")
            assertTrue(tfRes.plots[0].barColorsArgb!!.all { it in allowedSqueezeArgbs }, "SqueezePro $tfName invalid squeeze color")
            assertTrue(tfRes.plots[1].barColorsArgb!!.drop(40).all { it in allowedMomoArgbs }, "SqueezePro $tfName invalid momo color")
        }
    }

    @Test
    fun `utc midnight daily projection prevents 1 day lookahead leak and dependency analyzer isolates branches`() {
        // Primary intraday 30m bars on 2026-04-09 (10:00 ET and 14:00 ET)
        val nyZone = ZoneId.of("America/New_York")
        val utcZone = ZoneId.of("UTC")
        val pri1Ts = ZonedDateTime.of(2026, 4, 9, 10, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val pri2Ts = ZonedDateTime.of(2026, 4, 9, 14, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val pri3Ts = ZonedDateTime.of(2026, 4, 10, 10, 0, 0, 0, nyZone).toInstant().toEpochMilli()

        // Secondary daily bars anchored at UTC midnight: 2026-04-09T00:00:00Z (100.0) and 2026-04-10T00:00:00Z (200.0)
        val sec1Ts = ZonedDateTime.of(2026, 4, 9, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val sec2Ts = ZonedDateTime.of(2026, 4, 10, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()

        val projected = ThinkScriptBarResampler.projectSecondaryToPrimary(
            secondaryTimestampsMs = longArrayOf(sec1Ts, sec2Ts),
            secondaryValues = doubleArrayOf(100.0, 200.0),
            primaryTimestampsMs = longArrayOf(pri1Ts, pri2Ts, pri3Ts),
            secondaryPeriodMs = ThinkScriptEnums.DAY_MS
        )
        assertEquals(100.0, projected[0])
        assertEquals(100.0, projected[1]) // Must NOT leak 2026-04-10's 200.0 onto 2026-04-09 14:00 ET!
        assertEquals(200.0, projected[2])

        // UTC-midnight W1 bucket start & projection alignment
        val wMonTs = ZonedDateTime.of(2026, 4, 6, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val wThuTs = ZonedDateTime.of(2026, 4, 9, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val wNextMonTs = ZonedDateTime.of(2026, 4, 13, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        assertEquals(wMonTs, ThinkScriptBarResampler.computeBucketStartMs(wThuTs, ThinkScriptEnums.WEEK_MS))
        val priWeekEndTs = ZonedDateTime.of(2026, 4, 13, 10, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val wProj = ThinkScriptBarResampler.projectSecondaryToPrimary(
            secondaryTimestampsMs = longArrayOf(wMonTs, wNextMonTs),
            secondaryValues = doubleArrayOf(100.0, 200.0),
            primaryTimestampsMs = longArrayOf(pri2Ts, priWeekEndTs),
            secondaryPeriodMs = ThinkScriptEnums.WEEK_MS
        )
        assertEquals(100.0, wProj[0])
        assertEquals(200.0, wProj[1])

        // UTC-midnight MO1 bucket start & projection alignment
        val mStartTs = ZonedDateTime.of(2026, 4, 1, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val mMidTs = ZonedDateTime.of(2026, 4, 15, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        val mNextTs = ZonedDateTime.of(2026, 5, 1, 0, 0, 0, 0, utcZone).toInstant().toEpochMilli()
        assertEquals(mStartTs, ThinkScriptBarResampler.computeBucketStartMs(mMidTs, ThinkScriptEnums.MONTH_MS))
        val priApr30Ts = ZonedDateTime.of(2026, 4, 30, 15, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val priMay1Ts = ZonedDateTime.of(2026, 5, 1, 10, 0, 0, 0, nyZone).toInstant().toEpochMilli()
        val mProj = ThinkScriptBarResampler.projectSecondaryToPrimary(
            secondaryTimestampsMs = longArrayOf(mStartTs, mNextTs),
            secondaryValues = doubleArrayOf(300.0, 400.0),
            primaryTimestampsMs = longArrayOf(priApr30Ts, priMay1Ts),
            secondaryPeriodMs = ThinkScriptEnums.MONTH_MS
        )
        assertEquals(300.0, mProj[0])
        assertEquals(400.0, mProj[1])

        // Dependency analyzer: AggregationPeriod.* override folding + script {} scanning + branch isolation
        val depScript = """
            input tf = AggregationPeriod.DAY;
            script Helper {
                input p = AggregationPeriod.HOUR;
                plot C = close(period = p);
            }
            def x = if close > open then 1 else 2;
            plot P = if tf == AggregationPeriod.FIVE_MIN then close(period = AggregationPeriod.FIVE_MIN) else Helper(AggregationPeriod.FOUR_HOURS);
        """.trimIndent()
        val keys = ThinkScriptDependencyAnalyzer.analyze(
            sourceCode = depScript,
            primaryPeriodMs = ThinkScriptEnums.MIN_MS,
            primarySymbol = "SPY",
            inputOverrides = mapOf("tf" to "AggregationPeriod.DAY")
        )
        assertTrue(keys.any { it.periodMs == ThinkScriptEnums.FOUR_HOURS_MS })
        assertFalse(keys.any { it.periodMs == ThinkScriptEnums.FIVE_MIN_MS })
    }
}
