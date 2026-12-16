package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.ChartTimeframe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class ThinkScriptEngineFacadeTest {

    private val nyZone: ZoneId = ZoneId.of("America/New_York")

    private fun nyEpochSec(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, nyZone).toEpochSecond()

    private fun utcMidnightSec(year: Int, month: Int, day: Int): Long =
        ZonedDateTime.of(year, month, day, 0, 0, 0, 0, ZoneOffset.UTC).toEpochSecond()

    private fun bar(
        epochSeconds: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 10_000L
    ) = ThinkScriptBar(epochSeconds, open, high, low, close, volume)

    @Test
    fun `evaluateBatch and compile-analyze-evaluate parse each enabled script exactly once`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val parseCount = AtomicInteger(0)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator()) { src, opts ->
            parseCount.incrementAndGet()
            ThinkScriptParser.parse(src, opts)
        }

        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 6).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailySpy = listOf(
            bar(utcMidnightSec(2026, 11, 17), 90.0, 92.0, 89.0, 91.25),
            bar(utcMidnightSec(2026, 11, 18), 100.0, 104.0, 99.0, 103.5)
        )
        val dailyQqq = listOf(
            bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75)
        )
        val source = SecondaryBarSource { sym, tf, _ ->
            if (tf != ChartTimeframe.D1) return@SecondaryBarSource emptyList()
            when (sym) {
                "SPY" -> dailySpy
                "QQQ" -> dailyQqq
                else -> emptyList()
            }
        }

        val scripts = listOf(
            CustomThinkScriptStudy(
                id = "s1",
                name = "Spy Daily",
                sourceCode = "declare lower;\nplot d = close(period = AggregationPeriod.DAY);",
                isEnabled = true
            ),
            CustomThinkScriptStudy(
                id = "s2",
                name = "Qqq Daily",
                sourceCode = "declare lower;\nplot q = close(\"QQQ\", period = AggregationPeriod.DAY);",
                isEnabled = true
            ),
            CustomThinkScriptStudy(
                id = "s3_disabled",
                name = "Disabled",
                sourceCode = "plot x = close(period = AggregationPeriod.WEEK);",
                isEnabled = false
            )
        )

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = scripts,
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        assertEquals(2, parseCount.get(), "Expected exact single parse per enabled script")
        assertEquals(2, batch.outputs.size)
        assertEquals(103.5, batch.outputs[0].result.plots.single().values.last())
        assertEquals(402.75, batch.outputs[1].result.plots.single().values.last())

        val beforeCompile = parseCount.get()
        val compiled = engine.compile("plot d = close(period = AggregationPeriod.DAY);")
        val analysis = ThinkScriptDependencyAnalyzer.analyzeCompiled(
            compiled = compiled,
            primaryPeriodMs = ThinkScriptEnums.FIVE_MIN_MS,
            primarySymbol = "SPY"
        )
        val evalCtx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = BarSeriesData.fromThinkScriptBars(primary5m, ThinkScriptEnums.FIVE_MIN_MS),
            isIntraday = true,
            secondarySeries = mapOf(
                SecondarySeriesKey.normalize(null, ThinkScriptEnums.DAY_MS) to
                    BarSeriesData.fromThinkScriptBars(dailySpy, ThinkScriptEnums.DAY_MS)
            )
        )
        val evalRes = engine.evaluateCompiled(compiled, evalCtx)

        assertEquals(beforeCompile + 1, parseCount.get())
        assertEquals(listOf(SecondarySeriesKey.normalize(null, ThinkScriptEnums.DAY_MS)), analysis.keys)
        assertEquals(103.5, evalRes.plots.single().values.last())
    }

    @Test
    fun `shared constant folder prunes dead boolean, enum switch, and dot-symbol branches`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine()
        val fetchCalls = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()

        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.25 + idx)
        }
        val dailySpy = listOf(bar(utcMidnightSec(2026, 11, 18), 99.0, 106.0, 98.0, 105.0))
        val source = SecondaryBarSource { sym, tf, _ ->
            fetchCalls += sym to tf
            if (sym == "SPY" && tf == ChartTimeframe.D1) dailySpy else emptyList()
        }

        val scriptSource = """
            input useDaily = yes;
            input avgMode = AverageType.EXPONENTIAL;
            input sym = "BRK.B";
            def primaryOrDaily = if useDaily then close(period = AggregationPeriod.DAY) else close;
            def switched;
            switch (avgMode) {
                case EXPONENTIAL:
                    switched = primaryOrDaily;
                default:
                    switched = close(period = AggregationPeriod.WEEK);
            }
            plot out = if sym == "B" then close(period = AggregationPeriod.MONTH) else switched;
        """.trimIndent()

        val falseBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "const_false",
                    name = "Const False",
                    sourceCode = scriptSource,
                    inputOverrides = mapOf("useDaily" to "false")
                )
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertTrue(fetchCalls.isEmpty(), "Dead branches should trigger 0 fetches, got $fetchCalls")
        assertEquals(primary5m.map { it.close }, falseBatch.outputs.single().result.plots.single().values)

        val trueBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "const_true",
                    name = "Const True",
                    sourceCode = scriptSource,
                    inputOverrides = mapOf("useDaily" to "true")
                )
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("SPY" to ChartTimeframe.D1), fetchCalls.toList())
        assertEquals(List(4) { 105.0 }, trueBatch.outputs.single().result.plots.single().values)
    }

    @Test
    fun `trimForWarmup aligns all 6 arrays and intraday evaluateBatch handles oversized history`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val n = 50
        val raw = BarSeriesData(
            timestampsMs = LongArray(n) { it * 1_000L },
            opens = DoubleArray(n) { 100.0 + it },
            highs = DoubleArray(n) { 200.0 + it },
            lows = DoubleArray(n) { 50.0 + it },
            closes = DoubleArray(n) { 150.0 + it },
            volumes = DoubleArray(n) { 1_000.0 + it },
            aggregationPeriodMs = ThinkScriptEnums.DAY_MS
        )

        val trimmed = raw.trimForWarmup(evalStartMs = 30_000L, maxWarmupBarsBeforeStart = 10)
        assertEquals(30, trimmed.size)
        assertEquals(20_000L, trimmed.timestampsMs.first())
        assertEquals(120.0, trimmed.opens.first())
        assertEquals(220.0, trimmed.highs.first())
        assertEquals(70.0, trimmed.lows.first())
        assertEquals(170.0, trimmed.closes.first())
        assertEquals(1_020.0, trimmed.volumes.first())
        assertEquals(49_000L, trimmed.timestampsMs.last())
        assertEquals(ThinkScriptEnums.DAY_MS, trimmed.aggregationPeriodMs)

        assertTrue(raw.trimForWarmup(evalStartMs = 30_000L, maxWarmupBarsBeforeStart = 100) === raw)
        assertTrue(raw.trimForWarmup(evalStartMs = Long.MIN_VALUE, maxWarmupBarsBeforeStart = 10) === raw)

        val engine = ThinkScriptEngine()
        val evalDay = ZonedDateTime.of(2026, 11, 18, 9, 30, 0, 0, nyZone)
        val primary5m = (0 until 6).map { idx ->
            bar(evalDay.toEpochSecond() + idx * 300L, 500.0, 502.0, 499.0, 501.0 + idx)
        }
        val baseDay = ZonedDateTime.of(2026, 11, 18, 0, 0, 0, 0, ZoneOffset.UTC)
        val manyDaily = (1_999 downTo 0).map { daysAgo ->
            val ts = baseDay.minusDays(daysAgo.toLong()).toEpochSecond()
            val c = 300.0 + (1_999 - daysAgo) * 0.1
            bar(ts, c, c + 1.0, c - 1.0, c)
        }
        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "warmup",
                    name = "Warmup MTF",
                    sourceCode = "plot d = close(period = AggregationPeriod.DAY);"
                )
            ),
            secondaryBarSource = SecondaryBarSource { _, _, _ -> manyDaily },
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertFalse(batch.outputs.single().result.hasErrors)
        assertEquals(manyDaily.last().close, batch.outputs.single().result.plots.single().values.last()!!, 1e-9)
    }

    @Test
    fun `evaluateBatch enforces 8 per-script and 12 total secondary fetch caps`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine()
        val fetchedSymbols = CopyOnWriteArrayList<String>()
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = listOf(bar(dayOpen, 100.0, 101.0, 99.0, 100.5))
        val source = SecondaryBarSource { sym, _, _ ->
            fetchedSymbols += sym
            listOf(bar(utcMidnightSec(2026, 11, 18), 50.0, 51.0, 49.0, 50.0))
        }

        val tenSymCode = (0 until 10).joinToString("\n") { i ->
            "plot p$i = close(\"SYM$i\", period = AggregationPeriod.DAY);"
        }
        val singleRes = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(CustomThinkScriptStudy("cap8", "Cap8", tenSymCode)),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(8, fetchedSymbols.size)
        val singleWarnings = singleRes.diagnosticsById["cap8"].orEmpty()
        assertEquals(1, singleWarnings.count { it.message.contains("Secondary fetch cap (8 per script)") })

        fetchedSymbols.clear()
        val sevenA = (0 until 7).joinToString("\n") { i ->
            "plot a$i = close(\"AAA$i\", period = AggregationPeriod.DAY);"
        }
        val sevenB = (0 until 7).joinToString("\n") { i ->
            "plot b$i = close(\"BBB$i\", period = AggregationPeriod.DAY);"
        }
        val batchRes = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("sA", "SA", sevenA),
                CustomThinkScriptStudy("sB", "SB", sevenB)
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(12, fetchedSymbols.size)
        assertTrue(batchRes.diagnosticsById["sA"].orEmpty().none { it.message.contains("cap") })
        assertEquals(
            1,
            batchRes.diagnosticsById["sB"].orEmpty().count { it.message.contains("Batch secondary fetch cap (12 total)") }
        )
    }

    @Test
    fun `H1 reuses primary for 2H and 4H, QUARTER and YEAR deduplicate to MO1, and frequency never requests H1`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine()
        val fetchCalls = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()

        // Verify Schwab frequency != 60 routing
        assertEquals(ChartTimeframe.M30, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.HOUR_MS))
        assertEquals(ChartTimeframe.M30, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.TWO_HOURS_MS))
        assertEquals(ChartTimeframe.M30, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.FOUR_HOURS_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.MONTH_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.OPT_EXP_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.QUARTER_MS))
        assertEquals(ChartTimeframe.MO1, ThinkScriptEngine.baseTimeframeForPeriod(ThinkScriptEnums.YEAR_MS))

        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        // 6 H1 bars in a single RTH session: [09:30..14:30] -> 2H buckets: [09:30, 11:30, 13:30]; 4H buckets: [09:30, 13:30]
        val h1Bars = (0 until 6).map { idx ->
            bar(dayOpen + idx * 3_600L, 100.0 + idx, 102.0 + idx, 99.0 + idx, 101.0 + idx)
        }
        val source = SecondaryBarSource { sym, tf, _ ->
            fetchCalls += sym to tf
            emptyList()
        }

        val h1Result = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.H1,
            primaryBars = h1Bars,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "h1_reuse",
                    name = "H1 Reuse",
                    sourceCode = """
                        plot c2h = close(period = AggregationPeriod.TWO_HOURS);
                        plot c4h = close(period = AggregationPeriod.FOUR_HOURS);
                    """.trimIndent()
                )
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertTrue(fetchCalls.isEmpty(), "Expected 0 fetches for 2H/4H on H1 primary, got $fetchCalls")
        val h1Plots = h1Result.outputs.single().result.plots.associateBy { it.name }
        assertEquals(listOf(102.0, 102.0, 104.0, 104.0, 106.0, 106.0), h1Plots.getValue("c2h").values)
        assertEquals(listOf(104.0, 104.0, 104.0, 104.0, 106.0, 106.0), h1Plots.getValue("c4h").values)

        val d1Bars = listOf(
            bar(utcMidnightSec(2026, 1, 15), 100.0, 105.0, 99.0, 104.0),
            bar(utcMidnightSec(2026, 4, 15), 110.0, 115.0, 109.0, 114.0)
        )
        val mo1Bars = listOf(
            bar(utcMidnightSec(2026, 1, 1), 100.0, 106.0, 98.0, 105.0),
            bar(utcMidnightSec(2026, 2, 1), 105.0, 108.0, 101.0, 107.0),
            bar(utcMidnightSec(2026, 4, 1), 110.0, 116.0, 108.0, 115.0)
        )
        val moSource = SecondaryBarSource { sym, tf, _ ->
            fetchCalls += sym to tf
            if (tf == ChartTimeframe.MO1) mo1Bars else emptyList()
        }
        val qyResult = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.D1,
            primaryBars = d1Bars,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "qy",
                    name = "Quarter Year",
                    sourceCode = """
                        plot q = close(period = AggregationPeriod.QUARTER);
                        plot y = close(period = AggregationPeriod.YEAR);
                    """.trimIndent()
                )
            ),
            secondaryBarSource = moSource,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("SPY" to ChartTimeframe.MO1), fetchCalls.toList())
        val qyPlots = qyResult.outputs.single().result.plots.associateBy { it.name }
        assertEquals(listOf(107.0, 115.0), qyPlots.getValue("q").values)
        assertEquals(listOf(115.0, 115.0), qyPlots.getValue("y").values)
    }

    @Test
    fun `padForOffset and 4050-bar M5 evaluateBatch align plots, clouds, bubbles, lines, orders, alerts, and bar colors`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine()

        // Direct unit check on padForOffset
        val rawResult = ThinkScriptEvalResult(
            placement = ThinkScriptPlacement.UPPER,
            hideOnDaily = false,
            inputs = emptyList(),
            plots = listOf(
                ThinkScriptPlotOutput(
                    name = "P",
                    values = listOf(10.0, 20.0),
                    colorHex = "#38BDF8",
                    lineWidth = 2,
                    style = ThinkScriptPlotStyle.LINE,
                    rawValues = doubleArrayOf(10.0, 20.0),
                    barColorsArgb = intArrayOf(1, 2)
                )
            ),
            clouds = listOf(
                ThinkScriptCloudOutput("C", listOf(10.0, 20.0), listOf(5.0, 15.0), "#22C55E", "#EF4444")
            ),
            labels = emptyList(),
            diagnostics = emptyList(),
            opsExecuted = 10,
            truncatedByBudget = false,
            bubbles = listOf(ThinkScriptBubbleOutput(0, 10.0, "B", "#06B6D4", true)),
            verticalLines = listOf(ThinkScriptVerticalLineOutput(1, "V", "#9CA3AF", ThinkScriptCurveStyle.FIRM)),
            orderMarkers = listOf(
                ThinkScriptOrderMarkerOutput(1, ThinkScriptOrderSide.BUY_AUTO, 20.0, 1.0, "BUY", "#22C55E")
            ),
            barPriceColorsArgb = intArrayOf(3, 4),
            alerts = listOf(ThinkScriptAlertOutput(1, "A", "BAR"))
        )
        val padded = rawResult.padForOffset(offset = 3, targetSize = 5)
        assertEquals(listOf(null, null, null, 10.0, 20.0), padded.plots.single().values)
        assertTrue(padded.plots.single().rawValues.slice(0..2).all { it.isNaN() })
        assertEquals(listOf(10.0, 20.0), padded.plots.single().rawValues.slice(3..4))
        assertEquals(listOf(0, 0, 0, 1, 2), padded.plots.single().barColorsArgb!!.toList())
        assertEquals(listOf(null, null, null, 10.0, 20.0), padded.clouds.single().series1)
        assertEquals(listOf(null, null, null, 5.0, 15.0), padded.clouds.single().series2)
        assertEquals(listOf(0, 0, 0, 3, 4), padded.barPriceColorsArgb!!.toList())
        assertEquals(3, padded.bubbles.single().barIndex)
        assertEquals(4, padded.verticalLines.single().barIndex)
        assertEquals(4, padded.orderMarkers.single().barIndex)
        assertEquals(4, padded.alerts.single().barIndex)

        // End-to-end 4_050-bar M5 test (maxEvalBarsFor(M5) == 4_000 -> evalOffset == 50)
        val startSec = nyEpochSec(2026, 1, 2, 9, 30)
        val bars = (0 until 4_050).map { i ->
            val o = 100.0 + i * 0.01
            bar(startSec + i * 300L, o, o + 1.0, o - 1.0, o + 0.5)
        }
        val script = """
            plot P = close;
            P.AssignValueColor(if close > open then Color.GREEN else Color.RED);
            AssignPriceColor(if close > open then Color.CYAN else Color.MAGENTA);
            AddCloud(P, open, Color.GREEN, Color.RED, yes);
            AddChartBubble(BarNumber() == 1 || BarNumber() == 4000, high, "B", Color.CYAN, yes);
            AddVerticalLine(BarNumber() == 10, "V", Color.GRAY);
            AddOrder(OrderType.BUY_AUTO, BarNumber() == 20, close, "trade size" = 100);
            Alert(close > 0, "Hit", "alert type" = Alert.BAR);
        """.trimIndent()

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = bars,
            scripts = listOf(CustomThinkScriptStudy("pad_e2e", "Pad E2E", script)),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        val res = batch.outputs.single().result
        assertFalse(res.hasErrors, "Unexpected errors: ${res.diagnostics}")
        val plot = res.plots.single()
        assertEquals(4_050, plot.values.size)
        assertEquals(4_050, plot.rawValues.size)
        assertEquals(4_050, plot.barColorsArgb!!.size)
        for (i in 0 until 50) {
            assertNull(plot.values[i], "plot.values[$i] should be null")
            assertTrue(plot.rawValues[i].isNaN(), "plot.rawValues[$i] should be NaN")
            assertEquals(0, plot.barColorsArgb!![i], "plot.barColorsArgb[$i] should be 0")
            assertNull(res.clouds.single().series1[i], "cloud.series1[$i] should be null")
            assertNull(res.clouds.single().series2[i], "cloud.series2[$i] should be null")
            assertEquals(0, res.barPriceColorsArgb!![i], "barPriceColorsArgb[$i] should be 0")
        }
        assertEquals(bars[50].close, plot.values[50]!!, 1e-9)
        assertEquals(bars[4_049].close, plot.values[4_049]!!, 1e-9)
        assertNotEquals(0, plot.barColorsArgb!![50])
        assertEquals(4_050, res.clouds.single().series1.size)
        assertEquals(4_050, res.clouds.single().series2.size)
        assertEquals(4_050, res.barPriceColorsArgb!!.size)
        assertNotEquals(0, res.barPriceColorsArgb!![50])
        assertEquals(listOf(50, 4_049), res.bubbles.map { it.barIndex })
        assertEquals(59, res.verticalLines.single().barIndex)
        assertEquals(69, res.orderMarkers.single().barIndex)
        assertEquals(4_049, res.alerts.single().barIndex)
    }

    @Test
    fun `evaluateBatch enforces fail-closed lookahead, cooperative cancellation, and SecondaryBarSource error isolation`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val parseCount = AtomicInteger(0)
        val fetchCount = AtomicInteger(0)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator()) { src, opts ->
            parseCount.incrementAndGet()
            ThinkScriptParser.parse(src, opts)
        }

        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val bars = (0 until 5).map { i -> bar(dayOpen + i * 300L, 100.0, 101.0, 99.0, 100.0 + i) }

        // 1. Fail-closed lookahead default
        val lookAheadRes = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = bars,
            scripts = listOf(CustomThinkScriptStudy("la", "LookAhead", "plot x = close[-1];")),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertTrue(lookAheadRes.outputs.single().result.hasErrors)

        // 2. Cooperative pre-cancellation: 0 parses, 0 fetches
        parseCount.set(0)
        val parentJob = Job()
        parentJob.cancel()
        val cancelledDeferred = async(parentJob) {
            engine.evaluateBatch(
                symbol = "SPY",
                timeframe = ChartTimeframe.M5,
                primaryBars = bars,
                scripts = listOf(
                    CustomThinkScriptStudy("c", "Cancel", "plot d = close(period = AggregationPeriod.DAY);")
                ),
                secondaryBarSource = SecondaryBarSource { _, _, _ ->
                    fetchCount.incrementAndGet()
                    emptyList()
                },
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
        }
        assertThrows<CancellationException> {
            cancelledDeferred.await()
        }
        assertEquals(0, parseCount.get())
        assertEquals(0, fetchCount.get())

        // 3. SecondaryBarSource non-cancellation exception degrades gracefully
        val throwingSource = SecondaryBarSource { sym, _, _ ->
            if (sym == "QQQ") error("boom") else emptyList()
        }
        val errIsolated = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = bars,
            scripts = listOf(
                CustomThinkScriptStudy("iso", "Error Isolation", "plot q = close(\"QQQ\", period = AggregationPeriod.DAY);")
            ),
            secondaryBarSource = throwingSource,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(1, errIsolated.outputs.size)
        assertNotNull(errIsolated.outputs.single().result)
        assertFalse(errIsolated.outputs.single().result.hasErrors)
    }

    @Test
    fun `PaintingStrategy enum equality and negation both evaluate finite without pruning`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailyQqq = listOf(bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75))
        val fetched = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()
        val source = SecondaryBarSource { sym, tf, _ ->
            fetched += sym to tf
            if (sym == "QQQ" && tf == ChartTimeframe.D1) dailyQqq else emptyList()
        }

        val eqScript = """
            input style = PaintingStrategy.HISTOGRAM;
            plot p = if style == PaintingStrategy.HISTOGRAM then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()
        val neqScript = """
            input style = PaintingStrategy.HISTOGRAM;
            plot p = if style != PaintingStrategy.HISTOGRAM then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("ps_eq", "PS Eq", eqScript),
                CustomThinkScriptStudy("ps_neq", "PS Neq", neqScript)
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        val eqValues = batch.outputs[0].result.plots.single().values
        val neqValues = batch.outputs[1].result.plots.single().values
        assertTrue(eqValues.all { it != null && it.isFinite() })
        assertTrue(neqValues.all { it != null && it.isFinite() })
        assertEquals(primary5m.last().close, eqValues.last()!!, 1e-9)
        assertEquals(402.75, neqValues.last()!!, 1e-9)
        assertTrue(fetched.contains("QQQ" to ChartTimeframe.D1))
    }

    @Test
    fun `CrossingDirection and NumberFormat dead branches are pruned while live branches fetch and evaluate`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailySpy = listOf(bar(utcMidnightSec(2026, 11, 18), 100.0, 104.0, 99.0, 103.5))
        val dailyQqq = listOf(bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75))
        val fetched = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()
        val source = SecondaryBarSource { sym, tf, _ ->
            fetched += sym to tf
            if (tf != ChartTimeframe.D1) return@SecondaryBarSource emptyList()
            when (sym) {
                "SPY" -> dailySpy
                "QQQ" -> dailyQqq
                else -> emptyList()
            }
        }

        val crossingScript = """
            input dir = CrossingDirection.ABOVE;
            plot p = if dir == CrossingDirection.BELOW then close("QQQ", period = AggregationPeriod.DAY) else close;
        """.trimIndent()
        val formatScript = """
            input fmt = NumberFormat.DOLLAR;
            def out;
            switch (fmt) {
                case NumberFormat.PERCENT:
                    out = close("QQQ", period = AggregationPeriod.DAY);
                default:
                    out = close("SPY", period = AggregationPeriod.DAY);
            }
            plot p = out;
        """.trimIndent()

        val crossingBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(CustomThinkScriptStudy("cd", "Crossing", crossingScript)),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(0, fetched.size)
        assertEquals(primary5m.last().close, crossingBatch.outputs.single().result.plots.single().values.last()!!, 1e-9)

        val formatBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(CustomThinkScriptStudy("nf", "Format", formatScript)),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("SPY" to ChartTimeframe.D1), fetched.toList())
        assertEquals(103.5, formatBatch.outputs.single().result.plots.single().values.last()!!, 1e-9)
    }

    @Test
    fun `string input override in switch preserves string type for dependency analysis and evaluation`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailyQqq = listOf(bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75))
        val fetched = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()
        val source = SecondaryBarSource { sym, tf, _ ->
            fetched += sym to tf
            if (sym == "QQQ" && tf == ChartTimeframe.D1) dailyQqq else emptyList()
        }

        val script = """
            input tier = "0";
            def out;
            switch (tier) {
                case "1":
                    out = close("QQQ", period = AggregationPeriod.DAY);
                default:
                    out = close;
            }
            plot p = out;
        """.trimIndent()

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy(
                    id = "str_switch",
                    name = "String Switch",
                    sourceCode = script,
                    inputOverrides = mapOf("tier" to "1")
                )
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        assertEquals(listOf("QQQ" to ChartTimeframe.D1), fetched.toList())
        val values = batch.outputs.single().result.plots.single().values
        assertTrue(values.all { it != null && it.isFinite() })
        assertEquals(402.75, values.last()!!, 1e-9)
    }

    @Test
    fun `invalid boolean and non-finite numeric overrides never prune live branches and Infinity equality is false`() = runTest {
        assertFalse(
            ThinkScriptConstantFolder.constValuesEqual(
                Double.POSITIVE_INFINITY,
                Double.POSITIVE_INFINITY
            )
        )

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailyQqq = listOf(bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75))
        val fetched = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()
        val source = SecondaryBarSource { sym, tf, _ ->
            fetched += sym to tf
            if (sym == "QQQ" && tf == ChartTimeframe.D1) dailyQqq else emptyList()
        }

        val boolScript = """
            input useDaily = no;
            plot p = if useDaily then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()
        val doubleScript = """
            input thresh = 1.0;
            plot p = if thresh > 0 then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()
        val intScript = """
            input count = 1;
            plot p = if count > 0 then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("bad_bool", "Bad Bool", boolScript, inputOverrides = mapOf("useDaily" to "2")),
                CustomThinkScriptStudy("bad_dbl", "Bad Double", doubleScript, inputOverrides = mapOf("thresh" to "Infinity")),
                CustomThinkScriptStudy("bad_int", "Bad Int", intScript, inputOverrides = mapOf("count" to "NaN"))
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        assertTrue(fetched.contains("QQQ" to ChartTimeframe.D1))
        batch.outputs.forEach { out ->
            val values = out.result.plots.single().values
            assertTrue(values.all { it != null && it.isFinite() })
            assertEquals(402.75, values.last()!!, 1e-9)
        }
    }

    @Test
    fun `aggregation period input overrides stay in parity across constant folding, if, and switch`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }
        val dailyQqq = listOf(bar(utcMidnightSec(2026, 11, 18), 400.0, 405.0, 398.0, 402.75))
        val fetched = CopyOnWriteArrayList<Pair<String, ChartTimeframe>>()
        val source = SecondaryBarSource { sym, tf, _ ->
            fetched += sym to tf
            if (sym == "QQQ" && tf == ChartTimeframe.D1) dailyQqq else emptyList()
        }

        val ifScript = """
            input agg = AggregationPeriod.FIVE_MIN;
            plot p = if agg == AggregationPeriod.DAY then close else close("QQQ", period = AggregationPeriod.DAY);
        """.trimIndent()
        val switchScript = """
            input agg = AggregationPeriod.FIVE_MIN;
            def out;
            switch (agg) {
                case AggregationPeriod.DAY:
                    out = close;
                default:
                    out = close("QQQ", period = AggregationPeriod.DAY);
            }
            plot p = out;
        """.trimIndent()

        for (overrideVal in listOf("AggregationPeriod.DAY", "DAY")) {
            fetched.clear()
            val ifDayBatch = engine.evaluateBatch(
                symbol = "SPY",
                timeframe = ChartTimeframe.M5,
                primaryBars = primary5m,
                scripts = listOf(
                    CustomThinkScriptStudy("agg_if_day", "Agg If Day", ifScript, inputOverrides = mapOf("agg" to overrideVal))
                ),
                secondaryBarSource = source,
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
            assertTrue(fetched.isEmpty(), "Expected 0 fetches for if override '$overrideVal', got $fetched")
            val ifValues = ifDayBatch.outputs.single().result.plots.single().values
            assertTrue(ifValues.all { it != null && it.isFinite() }, "Expected zero NaN for if override '$overrideVal'")
            assertEquals(primary5m.map { it.close }, ifValues)

            fetched.clear()
            val switchDayBatch = engine.evaluateBatch(
                symbol = "SPY",
                timeframe = ChartTimeframe.M5,
                primaryBars = primary5m,
                scripts = listOf(
                    CustomThinkScriptStudy("agg_sw_day", "Agg Sw Day", switchScript, inputOverrides = mapOf("agg" to overrideVal))
                ),
                secondaryBarSource = source,
                ioDispatcher = dispatcher,
                defaultDispatcher = dispatcher
            )
            assertTrue(fetched.isEmpty(), "Expected 0 fetches for switch override '$overrideVal', got $fetched")
            val swValues = switchDayBatch.outputs.single().result.plots.single().values
            assertTrue(swValues.all { it != null && it.isFinite() }, "Expected zero NaN for switch override '$overrideVal'")
            assertEquals(primary5m.map { it.close }, swValues)
        }

        fetched.clear()
        val ifHourBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("agg_if_hr", "Agg If Hour", ifScript, inputOverrides = mapOf("agg" to "AggregationPeriod.HOUR"))
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("QQQ" to ChartTimeframe.D1), fetched.toList())
        val ifHourValues = ifHourBatch.outputs.single().result.plots.single().values
        assertTrue(ifHourValues.all { it != null && it.isFinite() })
        assertEquals(List(primary5m.size) { 402.75 }, ifHourValues)

        fetched.clear()
        val switchHourBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("agg_sw_hr", "Agg Sw Hour", switchScript, inputOverrides = mapOf("agg" to "AggregationPeriod.HOUR"))
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("QQQ" to ChartTimeframe.D1), fetched.toList())
        val swHourValues = switchHourBatch.outputs.single().result.plots.single().values
        assertTrue(swHourValues.all { it != null && it.isFinite() })
        assertEquals(List(primary5m.size) { 402.75 }, swHourValues)

        fetched.clear()
        val invalidAggBatch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(
                CustomThinkScriptStudy("agg_bad", "Agg Bad", ifScript, inputOverrides = mapOf("agg" to "NOT_A_PERIOD"))
            ),
            secondaryBarSource = source,
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )
        assertEquals(listOf("QQQ" to ChartTimeframe.D1), fetched.toList())
        val invalidResult = invalidAggBatch.outputs.single().result
        assertTrue(
            invalidResult.diagnostics.any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING &&
                    it.message == "Invalid aggregation period override 'NOT_A_PERIOD' for input 'agg'; using default"
            },
            "Expected invalid aggregation period warning diagnostic, got ${invalidResult.diagnostics}"
        )
        assertEquals(List(primary5m.size) { 402.75 }, invalidResult.plots.single().values)
    }

    @Test
    fun `evalExprAtBar compares PaintingStrategy, Color, and Curve scalars without NaN collapse in rec and fold`() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val engine = ThinkScriptEngine(ThinkScriptEvaluator())
        val dayOpen = nyEpochSec(2026, 11, 18, 9, 30)
        val primary5m = (0 until 4).map { idx ->
            bar(dayOpen + idx * 300L, 100.0 + idx, 101.0 + idx, 99.0 + idx, 100.5 + idx)
        }

        val script = """
            input style = PaintingStrategy.HISTOGRAM;
            input col = Color.GREEN;
            input crv = Curve.FIRM;
            rec styleEq = if style == PaintingStrategy.HISTOGRAM then (if BarNumber() == 1 then 1 else styleEq[1] + 1) else 0;
            rec styleNeqSame = if style != PaintingStrategy.HISTOGRAM then (if BarNumber() == 1 then 1 else styleNeqSame[1] + 1) else 0;
            rec styleNeqDiff = if style != PaintingStrategy.LINE then (if BarNumber() == 1 then 1 else styleNeqDiff[1] + 1) else 0;
            rec colorEq = if col == Color.GREEN then (if BarNumber() == 1 then 1 else colorEq[1] + 1) else 0;
            rec colorNeqSame = if col != Color.GREEN then (if BarNumber() == 1 then 1 else colorNeqSame[1] + 1) else 0;
            rec curveEq = if crv == Curve.FIRM then (if BarNumber() == 1 then 1 else curveEq[1] + 1) else 0;
            plot pStyleEq = styleEq;
            plot pStyleNeqSame = styleNeqSame;
            plot pStyleNeqDiff = styleNeqDiff;
            plot pColorEq = colorEq;
            plot pColorNeqSame = colorNeqSame;
            plot pCurveEq = curveEq;
            plot pFoldColorEq = fold i = 0 to 3 with acc = 0 do acc + (if col == Color.GREEN then 1 else 0);
            plot pFoldColorNeq = fold j = 0 to 3 with acc2 = 0 do acc2 + (if col != Color.GREEN then 1 else 0);
        """.trimIndent()

        val batch = engine.evaluateBatch(
            symbol = "SPY",
            timeframe = ChartTimeframe.M5,
            primaryBars = primary5m,
            scripts = listOf(CustomThinkScriptStudy("atbar_scalar_eq", "AtBar Scalar Eq", script)),
            ioDispatcher = dispatcher,
            defaultDispatcher = dispatcher
        )

        val result = batch.outputs.single().result
        assertFalse(result.hasErrors, "Unexpected errors: ${result.diagnostics}")
        val plots = result.plots.associateBy { it.name }
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), plots.getValue("pStyleEq").values)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), plots.getValue("pStyleNeqSame").values)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), plots.getValue("pStyleNeqDiff").values)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), plots.getValue("pColorEq").values)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), plots.getValue("pColorNeqSame").values)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), plots.getValue("pCurveEq").values)
        assertEquals(listOf(3.0, 3.0, 3.0, 3.0), plots.getValue("pFoldColorEq").values)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0), plots.getValue("pFoldColorNeq").values)
    }
}
