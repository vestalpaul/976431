package com.schwabquant.app.core.quant.thinkscript

import com.schwabquant.app.core.quant.studies.StudyBarInput
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.TimeZone
import kotlin.math.abs

class ThinkScriptDesktopParityTest {

    private val evaluator = ThinkScriptEvaluator()
    private val nyZone = ZoneId.of("America/New_York")

    private fun bar(
        epochSeconds: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 1_000L
    ) = ThinkScriptBar(
        epochSeconds = epochSeconds,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = volume
    )

    private fun nyBars(count: Int, stepMinutes: Long = 1L): List<ThinkScriptBar> {
        val out = ArrayList<ThinkScriptBar>(count)
        var t = ZonedDateTime.of(2026, 2, 2, 9, 30, 0, 0, nyZone)
        var idx = 0
        while (out.size < count) {
            if (t.hour in 9..15 && !(t.hour == 9 && t.minute < 30)) {
                val base = 100.0 + (idx % 17) * 0.4 + kotlin.math.sin(idx * 0.35) * 1.8
                val o = base - 0.15
                val c = base + 0.25
                val h = maxOf(o, c) + 0.55 + (idx % 3) * 0.1
                val l = minOf(o, c) - 0.50 - (idx % 4) * 0.08
                out += bar(t.toEpochSecond(), o, h, l, c, 10_000L + (idx % 5) * 1_500L)
                idx++
            }
            t = t.plusMinutes(stepMinutes)
            if (t.hour >= 16) {
                t = t.plusDays(1).withHour(9).withMinute(30).withSecond(0)
                while (t.dayOfWeek.value >= 6) {
                    t = t.plusDays(1)
                }
            }
        }
        return out
    }

    @Test
    fun `global case insensitivity preserves original declaration names while matching identifiers and enums`() {
        val script = """
            declare LOWER;
            InPuT Length = 5;
            input nK = 1.5;
            DEF smoothed = SimpleMovingAvg(cLoSe, length);
            DEF dev = stdev(CLOSE, LENGTH);
            pLoT MyMixedPlot = smoothed + (NK * dev);
            MyMixedPlot.SetPaintingStrategy(paintingstrategy.points);
            MyMixedPlot.AssignValueColor(if AggregationPeriod.fifteen_min == AggregationPeriod.FIFTEEN_MIN then color.cyan else Color.RED);
        """.trimIndent()

        val bars = nyBars(30, stepMinutes = 15L)
        val res = evaluator.evaluate(script, bars, isIntraday = true)
        assertFalse(res.hasErrors, "Unexpected errors: ${res.diagnostics}")
        assertEquals(ThinkScriptPlacement.LOWER, res.placement)
        assertEquals("Length", res.inputs[0].name)
        assertEquals("nK", res.inputs[1].name)
        assertEquals(1, res.plots.size)
        assertEquals("MyMixedPlot", res.plots[0].name)
        assertEquals(ThinkScriptPaintingStrategy.POINTS, res.plots[0].paintingStrategy)

        val cyanArgb = ThinkScriptSanitizer.hexToArgb("#06B6D4")
        val barColors = res.plots[0].barColorsArgb
        assertNotNull(barColors)
        assertTrue(barColors!!.all { it == cyanArgb })
    }

    @Test
    fun `all three conditional forms and switch case with inline enum evaluate accurately`() {
        val script = """
            input mode = {default Fast, Slow};
            def blockOut;
            if close > open {
                blockOut = 10;
            } else if close == open {
                blockOut = 5;
            } else {
                blockOut = 1;
            }
            def inlineOut = if close > open then 10 else if close == open then 5 else 1;
            def funcOut = if(close > open, 10, if(close == open, 5, 1));
            def switchOut;
            switch (mode) {
                case Fast:
                    switchOut = 100;
                case Slow:
                    switchOut = 200;
                default:
                    switchOut = 0;
            }
            plot DiffBlockInline = blockOut - inlineOut;
            plot DiffFunc = inlineOut - funcOut;
            plot ModeVal = switchOut;
        """.trimIndent()

        val bars = listOf(
            bar(1_700_000_000L, 10.0, 12.0, 9.0, 11.0),
            bar(1_700_086_400L, 11.0, 12.0, 10.0, 11.0),
            bar(1_700_172_800L, 12.0, 12.5, 9.5, 10.0)
        )
        val fastRes = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(fastRes.hasErrors, "Unexpected errors: ${fastRes.diagnostics}")
        assertEquals(listOf(0.0, 0.0, 0.0), fastRes.plots[0].values)
        assertEquals(listOf(0.0, 0.0, 0.0), fastRes.plots[1].values)
        assertEquals(listOf(100.0, 100.0, 100.0), fastRes.plots[2].values)

        val slowRes = evaluator.evaluate(
            sourceCode = script,
            bars = bars,
            isIntraday = false,
            inputOverrides = mapOf("mode" to "Slow")
        )
        assertFalse(slowRes.hasErrors)
        assertEquals(listOf(200.0, 200.0, 200.0), slowRes.plots[2].values)
    }

    @Test
    fun `relational between crosses and within N bars operators match Desktop semantics`() {
        val script = """
            def fast = Average(close, 2);
            def slow = Average(close, 4);
            plot NeqFlag = if close <> open then 1 else 0;
            plot BetweenFlag = if close between 100 and 105 then 1 else 0;
            plot CrossAbove = if fast crosses above slow then 1 else 0;
            plot CrossBelow = if fast crosses below slow then 1 else 0;
            plot CrossAny = if fast crosses slow then 1 else 0;
            plot CrossWithin2 = if (fast crosses above slow) within 2 bars then 1 else 0;
        """.trimIndent()

        // Close crosses up then down across slow MA
        val closes = listOf(100.0, 99.0, 98.0, 99.0, 104.0, 108.0, 106.0, 97.0, 93.0)
        val bars = closes.mapIndexed { idx, c ->
            val o = if (idx == 1) c else c - 0.5
            bar(1_700_000_000L + idx * 86_400L, o, c + 1.0, c - 1.0, c)
        }
        val res = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(res.hasErrors, "Errors: ${res.diagnostics}")

        assertEquals(0.0, res.plots[0].values[1])
        assertEquals(1.0, res.plots[0].values[0])
        assertEquals(1.0, res.plots[1].values[4]) // 104 in [100, 105]
        assertEquals(0.0, res.plots[1].values[5]) // 108 outside [100, 105]

        val crossAboveBars = res.plots[2].values.map { it == 1.0 }
        val crossBelowBars = res.plots[3].values.map { it == 1.0 }
        val crossAnyBars = res.plots[4].values.map { it == 1.0 }
        val within2Bars = res.plots[5].values.map { it == 1.0 }

        assertTrue(crossAboveBars.any { it })
        assertTrue(crossBelowBars.any { it })
        for (i in bars.indices) {
            assertEquals(crossAboveBars[i] || crossBelowBars[i], crossAnyBars[i])
        }
        val firstCrossUpIdx = crossAboveBars.indexOfFirst { it }
        assertTrue(within2Bars[firstCrossUpIdx])
        assertTrue(within2Bars[firstCrossUpIdx + 1])
    }

    @Test
    fun `forward decls rec CompoundValue GetValue fold inline script named args and lookahead modes work`() {
        val script = """
            script DualRma {
                input price = close;
                input len = 3;
                def r = WildersAverage(price, len);
                plot Fast = r;
                plot Twice = r * 2;
            }
            def fwd;
            if close > open {
                fwd = close;
            } else {
                fwd = open;
            }
            rec acc = CompoundValue(1, acc[1] + 1, 1);
            def dynOff = 1;
            def viaGetVal = GetValue(close, dynOff);
            def foldSum = fold k = 1 to 5 with s = 0 while s < 7 do s + k;
            plot FwdPlot = fwd;
            plot AccPlot = acc;
            plot DynLag = viaGetVal;
            plot FoldPlot = foldSum;
            plot DefaultScript = DualRma(len = 4, price = high);
            plot SecondPlot = DualRma(price = close, len = 3).Twice;
            plot WhitespaceCall = high (period = AggregationPeriod.DAY);
            def unusedHelper = AverageType.SIMPLE;
        """.trimIndent()

        val bars = listOf(
            bar(1_700_000_000L, 10.0, 12.0, 9.0, 11.0),
            bar(1_700_086_400L, 12.0, 13.0, 10.0, 11.5),
            bar(1_700_172_800L, 11.0, 14.0, 10.5, 13.0),
            bar(1_700_259_200L, 13.0, 15.0, 12.0, 14.0),
            bar(1_700_345_600L, 14.0, 16.0, 13.0, 15.0)
        )
        val res = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(res.hasErrors, "Unexpected errors: ${res.diagnostics}")
        // Non-fatal warning for unused def, zero errors
        assertTrue(
            res.diagnostics.any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING &&
                    it.message.contains("unusedHelper", ignoreCase = true)
            }
        )
        assertEquals(listOf(11.0, 12.0, 13.0, 14.0, 15.0), res.plots[0].values)
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0, 5.0), res.plots[1].values)
        assertEquals(listOf(null, 11.0, 11.5, 13.0, 14.0), res.plots[2].values)
        // 0 + 1 + 2 + 3 = 6; at k=4, s=6 < 7 -> 6+4=10; at k=5 stops; or while stops before k=5 -> 10
        assertEquals(10.0, res.plots[3].values[0])
        assertTrue(res.plots[4].values.last()!!.isFinite())
        assertTrue(res.plots[5].values.last()!!.isFinite())
        assertEquals(16.0, res.plots[6].values.last())

        // Look-ahead default allowLookAhead = false rejects negative offset, while allowLookAhead = true permits with warning
        val displaceScript = "plot D = close[-1];"
        assertTrue(evaluator.evaluate(displaceScript, bars, isIntraday = false).hasErrors)

        val ctx = MultiTimeframeBarContext(
            symbol = "TEST",
            primary = BarSeriesData.fromThinkScriptBars(bars, ThinkScriptEnums.DAY_MS),
            isIntraday = false
        )
        val allowedRes = evaluator.evaluateMultiTimeframe(
            sourceCode = displaceScript,
            context = ctx,
            options = ThinkScriptEvalOptions(allowLookAhead = true)
        )
        assertFalse(allowedRes.hasErrors)
        assertEquals(listOf(11.5, 13.0, 14.0, 15.0, null), allowedRes.plots[0].values)
    }

    @Test
    fun `timezone isolation locks date session and RTH resampling to America New York`() {
        val bars = nyBars(480, stepMinutes = 1L) // 8 hours starting 09:30 NY
        val barSeries = BarSeriesData.fromThinkScriptBars(bars, ThinkScriptEnums.MIN_MS)
        val script = """
            plot Ymd = GetYYYYMMDD();
            plot SecFrom = SecondsFromTime(0930);
            plot Rth = IsRegularTradingHours();
            plot Vw = vwap;
        """.trimIndent()

        val origTz = TimeZone.getDefault()
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val utcEval = evaluator.evaluate(script, bars, isIntraday = true)
            val utc1h = ThinkScriptBarResampler.resample(barSeries, ThinkScriptEnums.HOUR_MS)
            val utc4h = ThinkScriptBarResampler.resample(barSeries, ThinkScriptEnums.FOUR_HOURS_MS)

            TimeZone.setDefault(TimeZone.getTimeZone("America/Chicago"))
            val chiEval = evaluator.evaluate(script, bars, isIntraday = true)
            val chi1h = ThinkScriptBarResampler.resample(barSeries, ThinkScriptEnums.HOUR_MS)
            val chi4h = ThinkScriptBarResampler.resample(barSeries, ThinkScriptEnums.FOUR_HOURS_MS)

            assertFalse(utcEval.hasErrors)
            assertFalse(chiEval.hasErrors)
            for (pIdx in utcEval.plots.indices) {
                assertEquals(utcEval.plots[pIdx].values, chiEval.plots[pIdx].values, "Plot $pIdx drifted across JVM TZ")
            }
            assertEquals(utc1h.timestampsMs.toList(), chi1h.timestampsMs.toList())
            assertEquals(utc4h.timestampsMs.toList(), chi4h.timestampsMs.toList())

            // Verify first 1h and 4h bucket anchor to 09:30 America/New_York
            val firstBucketNy = Instant.ofEpochMilli(utc1h.timestampsMs[0]).atZone(nyZone)
            assertEquals(9, firstBucketNy.hour)
            assertEquals(30, firstBucketNy.minute)
            val second1hNy = Instant.ofEpochMilli(utc1h.timestampsMs[1]).atZone(nyZone)
            assertEquals(10, second1hNy.hour)
            assertEquals(30, second1hNy.minute)
            val first4hNy = Instant.ofEpochMilli(utc4h.timestampsMs[0]).atZone(nyZone)
            assertEquals(9, first4hNy.hour)
            assertEquals(30, first4hNy.minute)
        } finally {
            TimeZone.setDefault(origTz)
        }
    }

    @Test
    fun `conformance suite runs all 10 representative Desktop ToS script patterns`() {
        val bars1m = nyBars(450, stepMinutes = 1L)
        val primary1m = BarSeriesData.fromThinkScriptBars(bars1m, ThinkScriptEnums.MIN_MS)
        val bars15m = ThinkScriptBarResampler.resample(primary1m, ThinkScriptEnums.FIFTEEN_MIN_MS)
        val qqqSeries = BarSeriesData(
            timestampsMs = primary1m.timestampsMs.copyOf(),
            opens = DoubleArray(primary1m.size) { primary1m.opens[it] * 0.8 },
            highs = DoubleArray(primary1m.size) { primary1m.highs[it] * 0.8 },
            lows = DoubleArray(primary1m.size) { primary1m.lows[it] * 0.8 },
            closes = DoubleArray(primary1m.size) { primary1m.closes[it] * 0.8 },
            volumes = primary1m.volumes.copyOf(),
            aggregationPeriodMs = ThinkScriptEnums.MIN_MS
        )
        val mtfCtx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = primary1m,
            isIntraday = true,
            secondarySeries = mapOf(
                SecondarySeriesKey(symbol = null, periodMs = ThinkScriptEnums.FIFTEEN_MIN_MS) to bars15m,
                SecondarySeriesKey(symbol = "SPY", periodMs = ThinkScriptEnums.MIN_MS) to primary1m,
                SecondarySeriesKey(symbol = "QQQ", periodMs = ThinkScriptEnums.MIN_MS) to qqqSeries
            )
        )
        val opts = ThinkScriptEvalOptions(allowLookAhead = true)

        // 1. MTF RSI / MACD
        val s1 = """
            declare lower;
            def c15 = close(period = AggregationPeriod.FIFTEEN_MIN);
            plot Rsi15 = RSI(price = c15, length = 14);
            plot MacdHist = MACD(fastLength = 12, slowLength = 26, MACDLength = 9).Diff;
        """.trimIndent()
        val r1 = evaluator.evaluateMultiTimeframe(s1, mtfCtx, options = opts)
        assertFalse(r1.hasErrors, "S1 errors: ${r1.diagnostics}")
        assertEquals(2, r1.plots.size)

        // 2. Daily-resetting CompoundValue VWAP
        val s2 = """
            def isNewDay = GetYYYYMMDD() <> GetYYYYMMDD()[1];
            rec cumPv = if isNewDay then hlc3 * volume else CompoundValue(1, cumPv[1] + hlc3 * volume, hlc3 * volume);
            rec cumVol = if isNewDay then volume else CompoundValue(1, cumVol[1] + volume, volume);
            plot MyVwap = if cumVol <> 0 then cumPv / cumVol else Double.NaN;
        """.trimIndent()
        val r2 = evaluator.evaluateMultiTimeframe(s2, mtfCtx, options = opts)
        assertFalse(r2.hasErrors, "S2 errors: ${r2.diagnostics}")
        assertTrue(r2.plots[0].values.last()!!.isFinite())

        // 3. fold lookback swing detector
        val s3 = """
            def swingHighCount = fold i = 1 to 6 with cnt = 0 do cnt + if high > high[i] then 1 else 0;
            plot SwingScore = swingHighCount;
        """.trimIndent()
        val r3 = evaluator.evaluateMultiTimeframe(s3, mtfCtx, options = opts)
        assertFalse(r3.hasErrors, "S3 errors: ${r3.diagnostics}")
        assertTrue(r3.plots[0].values.drop(6).all { it != null && it in 0.0..5.0 })

        // 4. Inline script Dual RMA
        val s4 = """
            script DualRma {
                input lenFast = 5;
                input lenSlow = 13;
                plot Fast = WildersAverage(close, lenFast);
                plot Slow = WildersAverage(close, lenSlow);
            }
            plot FastRma = DualRma(5, 13).Fast;
            plot SlowRma = DualRma(5, 13).Slow;
        """.trimIndent()
        val r4 = evaluator.evaluateMultiTimeframe(s4, mtfCtx, options = opts)
        assertFalse(r4.hasErrors, "S4 errors: ${r4.diagnostics}")
        assertEquals(2, r4.plots.size)

        // 5. AddCloud + AddLabel + AddChartBubble + AddVerticalLine
        val s5 = """
            plot Fast = Average(close, 5);
            plot Slow = Average(close, 15);
            AddCloud(Fast, Slow, Color.GREEN, Color.RED);
            AddLabel(yes, "Spread: " + AsText(Fast - Slow), if Fast > Slow then Color.GREEN else Color.RED);
            AddChartBubble(Fast crosses above Slow, high, "CrossUp", Color.CYAN, yes);
            AddVerticalLine(barNumber() == 50, "Marker", Color.YELLOW, Curve.SHORT_DASH);
        """.trimIndent()
        val r5 = evaluator.evaluateMultiTimeframe(s5, mtfCtx, options = opts)
        assertFalse(r5.hasErrors, "S5 errors: ${r5.diagnostics}")
        assertEquals(1, r5.clouds.size)
        assertEquals(1, r5.labels.size)
        assertTrue(r5.verticalLines.any { it.barIndex == 49 })

        // 6. reference TTM_Squeeze() cross-check against ToSStudyEngine
        val s6 = """
            declare lower;
            plot Hist = reference TTM_Squeeze(length = 20, nk = 1.5, nbb = 2.0).Histogram;
            plot Zero = reference TTM_Squeeze().ZeroLine;
        """.trimIndent()
        val r6 = evaluator.evaluateMultiTimeframe(s6, mtfCtx, options = opts)
        assertFalse(r6.hasErrors, "S6 errors: ${r6.diagnostics}")
        val tosEngine = ToSStudyEngine()
        val studyInput = bars1m.map {
            StudyBarInput(
                epochSeconds = it.epochSeconds,
                isoDate = "",
                open = it.open,
                high = it.high,
                low = it.low,
                close = it.close,
                volume = it.volume
            )
        }
        val tosRes = tosEngine.computeStudy(
            bars = studyInput,
            instance = StudyInstance(instanceId = "ttm_1", type = StudyType.TTM_SQUEEZE, pane = StudyPane.LOWER),
            isIntradayTimeframe = true
        )
        val engineMom = tosRes.series.first { it.plotKey == "momentum" }.points
        val refHist = r6.plots[0].values
        for (pt in engineMom) {
            val matchIdx = bars1m.indexOfFirst { it.epochSeconds == pt.time }
            assertTrue(abs(refHist[matchIdx]!! - pt.value) < 1e-6, "TTM mismatch at $matchIdx")
        }

        // 7. Multi-symbol ratio
        val s7 = """
            declare lower;
            plot Ratio = close("SPY") / close("QQQ");
        """.trimIndent()
        val r7 = evaluator.evaluateMultiTimeframe(s7, mtfCtx, options = opts)
        assertFalse(r7.hasErrors, "S7 errors: ${r7.diagnostics}")
        assertEquals(1.25, r7.plots[0].values.last()!!, 1e-9)

        // 8. switch / case with inline enum
        val s8 = """
            input avgMode = {default Fast, Medium, Slow};
            def periodLen;
            switch (avgMode) {
                case Fast:
                    periodLen = 5;
                case Medium:
                    periodLen = 10;
                default:
                    periodLen = 20;
            }
            plot Ma = Average(close, periodLen);
        """.trimIndent()
        val r8 = evaluator.evaluateMultiTimeframe(s8, mtfCtx, inputOverrides = mapOf("avgMode" to "Medium"), options = opts)
        assertFalse(r8.hasErrors, "S8 errors: ${r8.diagnostics}")
        assertTrue(r8.plots[0].values[9]!!.isFinite())

        // 9. crosses above ... within N bars
        val s9 = """
            def f = Average(close, 3);
            def s = Average(close, 8);
            plot Sig = if (f crosses above s) within 5 bars then 1 else 0;
        """.trimIndent()
        val r9 = evaluator.evaluateMultiTimeframe(s9, mtfCtx, options = opts)
        assertFalse(r9.hasErrors, "S9 errors: ${r9.diagnostics}")
        assertTrue(r9.plots[0].values.any { it == 1.0 })

        // 10. Read-only AddOrder analytical markers
        val s10 = """
            def cond = Average(close, 3) crosses above Average(close, 8);
            AddOrder(OrderType.BUY_TO_OPEN, cond, open[-1], 10, Color.GREEN, Color.GREEN, "Entry");
        """.trimIndent()
        val r10 = evaluator.evaluateMultiTimeframe(s10, mtfCtx, options = opts)
        assertFalse(r10.hasErrors, "S10 errors: ${r10.diagnostics}")
        assertTrue(r10.orderMarkers.isNotEmpty())
        assertTrue(r10.orderMarkers.all { it.side == ThinkScriptOrderSide.BUY_TO_OPEN && it.label == "Entry" })
    }

    @Test
    fun `InertiaAll evaluates cleanly on 1500 linear bars without 32-bit Int overflow`() {
        val bars = List(1_500) { i ->
            val y = 2.0 * i + 10.0
            bar(1_700_000_000L + i * 86_400L, y, y + 1.0, y - 1.0, y)
        }
        val script = "plot L = InertiaAll(close);"
        val res = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(res.hasErrors, "Errors: ${res.diagnostics}")
        assertFalse(res.truncatedByBudget)
        val out = res.plots[0].values
        assertEquals(1_500, out.size)
        for (i in out.indices) {
            val v = out[i]
            assertNotNull(v, "Expected finite value at bar $i")
            assertTrue(v!!.isFinite(), "Non-finite value at bar $i: $v")
            assertTrue(abs(v - (2.0 * i + 10.0)) < 1e-6, "Mismatch at bar $i: $v vs ${2.0 * i + 10.0}")
        }
    }

    @Test
    fun `rec with IsNaN O1 builtin runs in budget on 3000 bars and heavy fold GetYYYYMMDD charges ops accurately`() {
        val bars3000 = nyBars(3_000, stepMinutes = 1L)
        val recScript = """
            rec x = if IsNaN(x[1]) then close else x[1] + 1;
            plot P = x;
        """.trimIndent()
        val recRes = evaluator.evaluate(recScript, bars3000, isIntraday = true)
        assertFalse(recRes.hasErrors, "rec errors: ${recRes.diagnostics}")
        assertFalse(recRes.truncatedByBudget, "Unexpected budget truncation: ${recRes.opsExecuted}")
        assertEquals(bars3000[0].close + 2_999.0, recRes.plots[0].values[2_999]!!, 1e-6)

        // Heavy fold calling bar-local GetYYYYMMDD():
        // 50 iterations across 3,500 bars charges > 1M ops in-budget and finishes cleanly;
        // 100 iterations across 3,500 bars properly exceeds MAX_EVAL_OPS without hanging.
        val bars3500 = nyBars(3_500, stepMinutes = 1L)
        val moderateFoldScript = """
            plot P = fold i = 0 to 50 with a = 0 do a + (if GetYYYYMMDD() > 0 then 1 else 0);
        """.trimIndent()
        val moderateRes = evaluator.evaluate(moderateFoldScript, bars3500, isIntraday = true)
        assertFalse(moderateRes.hasErrors, "Moderate fold errors: ${moderateRes.diagnostics}")
        assertFalse(moderateRes.truncatedByBudget)
        assertTrue(moderateRes.opsExecuted > 1_000_000, "Expected > 1M ops for 50-iter fold over 3,500 bars, got ${moderateRes.opsExecuted}")
        assertEquals(50.0, moderateRes.plots[0].values.last()!!, 1e-6)

        val heavyFoldScript = """
            plot P = fold i = 0 to 100 with a = 0 do a + (if GetYYYYMMDD() > 0 then 1 else 0);
        """.trimIndent()
        val heavyRes = evaluator.evaluate(heavyFoldScript, bars3500, isIntraday = true)
        assertTrue(heavyRes.truncatedByBudget, "Expected op budget enforcement on 100-iter fold over 3,500 bars, ops=${heavyRes.opsExecuted}")
        assertTrue(heavyRes.opsExecuted >= ThinkScriptLimits.MAX_EVAL_OPS)
    }

    @Test
    fun `phase 2a desktop parity for dates crosses switch string series inertiaall script isolation and study args`() {
        val bars = nyBars(40, stepMinutes = 1L)

        // 1. GetDay() / GetLastDay() = dayOfYear, GetWeek() = ISO week, SecondsFromTime(NaN) = NaN, CountTradingDays O(1)
        val dateScript = """
            plot D = GetDay();
            plot LD = GetLastDay();
            plot W = GetWeek();
            plot NanSec = SecondsFromTime(Double.NaN);
            plot Trading = CountTradingDays(20260406, 20260410);
        """.trimIndent()
        val dateRes = evaluator.evaluate(dateScript, bars, isIntraday = true)
        assertFalse(dateRes.hasErrors, "Date errors: ${dateRes.diagnostics}")
        // First bar is 2026-02-02 09:30 ET -> independent calendar ground truth: Jan (31) + 2 = 33, ISO week 6
        assertEquals(33.0, dateRes.plots[0].values[0])
        assertEquals(33.0, dateRes.plots[1].values[0])
        assertEquals(6.0, dateRes.plots[2].values[0])
        assertNull(dateRes.plots[3].values[0])
        assertEquals(5.0, dateRes.plots[4].values[0])

        // 2. Functional Crosses (ABOVE/BELOW), stateful switch stacked case fallthrough & untouched vars, stateful if, string series IfExpr
        val crossBars = listOf(
            bar(bars[0].epochSeconds, open = 10.0, high = 10.5, low = 9.0, close = 9.5),   // close <= open
            bar(bars[1].epochSeconds, open = 10.0, high = 11.5, low = 9.5, close = 11.0),  // crosses ABOVE open
            bar(bars[2].epochSeconds, open = 10.0, high = 12.0, low = 9.8, close = 11.5),  // stays above
            bar(bars[3].epochSeconds, open = 10.0, high = 10.5, low = 8.5, close = 9.0)    // crosses BELOW open
        )
        val flowScript = """
            def untouched = 77;
            def out;
            def swAcc;
            switch (barNumber()) {
            case 1:
            case 2:
                out = 10;
                swAcc = (if IsNaN(swAcc[1]) then 0 else swAcc[1]) + 10;
            default:
                out = 20;
                swAcc = (if IsNaN(swAcc[1]) then 0 else swAcc[1]) + 1;
            }
            def cnt;
            if barNumber() == 1 {
                cnt = 1;
            } else {
                cnt = cnt[1] + 1;
            }
            plot Sw = out;
            plot Unt = untouched;
            plot CntOut = cnt;
            plot CrAbove = Crosses(close, open, CrossingDirection.ABOVE);
            plot CrBelow = Crosses(close, open, CrossingDirection.BELOW);
            plot SwAccOut = swAcc;
            AddLabel(yes, if close > open then "BULL" else "BEAR");
        """.trimIndent()
        val flowRes = evaluator.evaluate(flowScript, crossBars, isIntraday = true)
        assertFalse(flowRes.hasErrors, "Flow errors: ${flowRes.diagnostics}")
        assertEquals(listOf(10.0, 10.0, 20.0, 20.0), flowRes.plots[0].values)
        assertEquals(77.0, flowRes.plots[1].values[0])
        assertEquals(listOf(1.0, 2.0, 3.0, 4.0), flowRes.plots[2].values)
        assertEquals(listOf(0.0, 1.0, 0.0, 0.0), flowRes.plots[3].values)
        assertEquals(listOf(0.0, 0.0, 0.0, 1.0), flowRes.plots[4].values)
        assertEquals(listOf(10.0, 20.0, 21.0, 22.0), flowRes.plots[5].values)
        assertEquals(1, flowRes.labels.size)
        assertEquals("BEAR", flowRes.labels[0].text)

        val bullEndBars = crossBars.dropLast(1) // ends on bar 2 where close (11.5) > open (10.0)
        val bullRes = evaluator.evaluate(flowScript, bullEndBars, isIntraday = true)
        assertFalse(bullRes.hasErrors, "Bull flow errors: ${bullRes.diagnostics}")
        assertEquals("BULL", bullRes.labels[0].text)

        // 3. inputSeriesAlias scoped to root env (does not shadow script {} local price), InertiaAll with NaN, RSI & StochasticFull numerical parity, TTM_Squeeze.VolComp
        val studyScript = """
            input price = close;
            script MyDouble {
                input price = 5;
                plot V = price * 2;
            }
            def withNan = if barNumber() == 1 then Double.NaN else close;
            plot ScriptOut = MyDouble(7);
            plot InAll = InertiaAll(withNan);
            plot RsiOb = RSI(14, 75, 25, close, AverageType.SIMPLE).OverBought;
            plot SqzComp = TTM_Squeeze().VolComp;
            plot StochK = StochasticFull(80, 20, 10, 10, high, low, close, 3, AverageType.SIMPLE).FullK;
        """.trimIndent()
        val studyRes = evaluator.evaluate(studyScript, bars, isIntraday = true)
        assertFalse(studyRes.hasErrors, "Study errors: ${studyRes.diagnostics}")
        assertEquals(14.0, studyRes.plots[0].values.last())
        assertTrue(studyRes.plots[1].values.last()!!.isFinite())
        assertEquals(75.0, studyRes.plots[2].values.last())
        assertTrue(studyRes.plots[3].values.last()!!.isFinite())
        assertTrue(studyRes.plots[4].values.last()!!.isFinite())

        // Independent numerical parity for StochasticFull(KPeriod=3, slowing=1) and RSI(length=2, SIMPLE)
        val parityBars = listOf(
            bar(bars[0].epochSeconds, 10.0, 12.0, 9.0, 10.0),
            bar(bars[1].epochSeconds, 10.0, 13.0, 10.0, 12.0), // gain +2, loss 0
            bar(bars[2].epochSeconds, 12.0, 14.0, 11.0, 11.0), // gain 0, loss 1 -> H3=14, L3=9, C=11 => FullK = 100*(11-9)/(14-9)=40.0; RSI(2,SIMPLE) avgG=1, avgL=0.5 => RS=2 => 66.666666...
            bar(bars[3].epochSeconds, 11.0, 15.0, 10.0, 14.0)  // gain +3, loss 0 -> H3=15, L3=10, C=14 => FullK = 100*(14-10)/(15-10)=80.0; RSI(2,SIMPLE) avgG=1.5, avgL=0.5 => RS=3 => 75.0
        )
        val parityRes = evaluator.evaluate(
            """
            plot StochK = StochasticFull(80, 20, 3, 1, high, low, close, 1, AverageType.SIMPLE).FullK;
            plot RsiVal = RSI(2, 75, 25, close, AverageType.SIMPLE);
            plot RsiOb = RSI(2, 75, 25, close, AverageType.SIMPLE).OverBought;
            """.trimIndent(),
            parityBars,
            isIntraday = true
        )
        assertFalse(parityRes.hasErrors, "Parity errors: ${parityRes.diagnostics}")
        assertEquals(40.0, parityRes.plots[0].values[2]!!, 1e-9)
        assertEquals(80.0, parityRes.plots[0].values[3]!!, 1e-9)
        assertEquals(100.0 - 100.0 / (1.0 + 1.0 / 0.5), parityRes.plots[1].values[2]!!, 1e-9)
        assertEquals(75.0, parityRes.plots[1].values[3]!!, 1e-9)
        assertEquals(75.0, parityRes.plots[2].values[3]!!, 1e-9)

        // 4. Lookahead guard on LinearRegValue(..., -1) and Ichimoku.Chikou
        val lrvNeg = evaluator.evaluate("plot P = LinearRegValue(close, 5, -1);", bars, isIntraday = true)
        assertTrue(lrvNeg.hasErrors)

        val ichiBlocked = evaluator.evaluate("plot Ch = Ichimoku().Chikou;", bars, isIntraday = true)
        assertFalse(ichiBlocked.hasErrors)
        assertTrue(ichiBlocked.plots[0].values.all { it == null })
    }
}
