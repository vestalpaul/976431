package com.schwabquant.app.core.quant.thinkscript

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime
import java.time.ZoneId

class ThinkScriptEngineTest {

    private val evaluator = ThinkScriptEvaluator()

    private fun bar(
        epochSeconds: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        volume: Long = 1000L
    ) = ThinkScriptBar(epochSeconds, open, high, low, close, volume)

    private fun dailyCloseBars(closes: List<Double>): List<ThinkScriptBar> =
        closes.mapIndexed { idx, c ->
            bar(
                epochSeconds = 1_700_000_000L + idx * 86_400L,
                open = c,
                high = c + 1.0,
                low = c - 1.0,
                close = c,
                volume = 10_000L
            )
        }

    @Test
    fun `all built-in templates validate with zero diagnostics`() {
        assertEquals(3, ThinkScriptTemplates.ALL.size)
        for (template in ThinkScriptTemplates.ALL) {
            val validation = evaluator.validate(template.sourceCode)
            assertTrue(
                validation.diagnostics.isEmpty(),
                "Template '${template.id}' produced diagnostics: ${validation.diagnostics}"
            )
            assertFalse(validation.hasErrors)
        }
    }

    @Test
    fun `template 1 EMA Ribbon Cloud computes exact SMA-seeded ExpAverage, cloud, and label`() {
        val template = ThinkScriptTemplates.ALL.first { it.id == "ema_ribbon_cloud" }
        // Closes = 1..25 strictly increasing so Fast >= Slow at the end
        val closes = (1..25).map { it.toDouble() }
        val bars = dailyCloseBars(closes)

        val result = evaluator.evaluate(template.sourceCode, bars, isIntraday = false)

        assertFalse(result.hasErrors)
        assertTrue(result.diagnostics.isEmpty())
        assertEquals(ThinkScriptPlacement.UPPER, result.placement)
        assertEquals(2, result.plots.size)
        assertEquals(1, result.clouds.size)
        assertEquals(1, result.labels.size)

        val fast = result.plots[0]
        val slow = result.plots[1]
        assertEquals("Fast", fast.name)
        assertEquals("Slow", slow.name)

        // FastLen = 9: bars 0..7 null, bar 8 = SMA(1..9) = 5.0, bar 9 = 10 * 0.2 + 5.0 * 0.8 = 6.0
        for (i in 0..7) assertNull(fast.values[i], "Fast[$i] should be null during warmup")
        assertEquals(5.0, fast.values[8]!!, 1e-9)
        assertEquals(6.0, fast.values[9]!!, 1e-9)
        assertEquals(7.0, fast.values[10]!!, 1e-9)

        // SlowLen = 21: bars 0..19 null, bar 20 = SMA(1..21) = 11.0, bar 21 = 22*(2/22) + 11*(20/22) = 12.0
        for (i in 0..19) assertNull(slow.values[i], "Slow[$i] should be null during warmup")
        assertEquals(11.0, slow.values[20]!!, 1e-9)
        assertEquals(12.0, slow.values[21]!!, 1e-9)

        val cloud = result.clouds[0]
        assertEquals("#22C55E", cloud.positiveColorHex)
        assertEquals("#EF4444", cloud.negativeColorHex)
        assertNull(cloud.series1[7])
        assertEquals(5.0, cloud.series1[8]!!, 1e-9)

        val label = result.labels[0]
        assertEquals("EMA 9/21", label.text)
        assertEquals("#22C55E", label.colorHex)
    }

    @Test
    fun `template 2 Momentum Histogram warms up nested ExpAverage after macd becomes finite`() {
        val template = ThinkScriptTemplates.ALL.first { it.id == "momentum_histogram" }
        val closes = (1..40).map { it * 2.0 }
        val bars = dailyCloseBars(closes)

        val result = evaluator.evaluate(template.sourceCode, bars, isIntraday = false)

        assertFalse(result.hasErrors)
        assertTrue(result.diagnostics.isEmpty())
        assertEquals(ThinkScriptPlacement.LOWER, result.placement)
        assertEquals(2, result.plots.size)

        val hist = result.plots[0]
        val zero = result.plots[1]
        assertEquals("Hist", hist.name)
        assertEquals(ThinkScriptPlotStyle.HISTOGRAM, hist.style)
        assertEquals("Zero", zero.name)
        assertTrue(zero.values.all { it == 0.0 })

        // macd ready at index 25 (slowLen=26); sigLen=9 needs indices 25..33 -> ready at index 33
        for (i in 0..32) {
            assertNull(hist.values[i], "Hist[$i] should be null while signal EMA warms up")
        }
        for (i in 33..39) {
            assertNotNull(hist.values[i], "Hist[$i] should be finite after warmup")
        }

        // For linearly increasing closes by +2.0/bar:
        // EMA12 steady-state lag = (12-1)/2 = 5.5 bars => close - 11.0; EMA26 lag = 12.5 bars => close - 25.0
        // So macd converges to 14.0 on every bar once both EMAs are in steady state (here exactly 14.0!)
        // When macd is constant 14.0 from bar 25..33, sig = 14.0 and hist = 0.0!
        assertEquals(0.0, hist.values[33]!!, 1e-9)
        assertEquals(0.0, hist.values[39]!!, 1e-9)
    }

    @Test
    fun `template 3 Dual Wilder RMA Trend seeds via lazy CompoundValue and matches hand calculation`() {
        val template = ThinkScriptTemplates.ALL.first { it.id == "dual_wilder_rma_trend" }
        val closes = listOf(100.0, 114.0, 107.0, 121.0, 135.0)
        val bars = dailyCloseBars(closes)

        val result = evaluator.evaluate(template.sourceCode, bars, isIntraday = false)

        assertFalse(result.hasErrors)
        assertTrue(result.diagnostics.isEmpty())
        assertEquals(2, result.plots.size)
        assertEquals(1, result.clouds.size)

        val fast = result.plots[0]
        val slow = result.plots[1]

        // fastLen = 14: rma0 = 100.0; rma1 = (100*13 + 114)/14 = 101.0; rma2 = (101*13 + 107)/14 = 1420/14
        assertEquals(100.0, fast.values[0]!!, 1e-9)
        assertEquals(101.0, fast.values[1]!!, 1e-9)
        assertEquals(1420.0 / 14.0, fast.values[2]!!, 1e-9)

        // slowLen = 50: rma0 = 100.0; rma1 = (100*49 + 114)/50 = 5014/50 = 100.28
        assertEquals(100.0, slow.values[0]!!, 1e-9)
        assertEquals(100.28, slow.values[1]!!, 1e-9)

        assertEquals("#06B6D4", result.clouds[0].positiveColorHex)
        assertEquals("#F97316", result.clouds[0].negativeColorHex)
    }

    @Test
    fun `crosses above, crosses below, if-then-else, and inputOverrides work accurately`() {
        val script = """
            declare lower;
            input thresh = 50;
            input mult = 1.5;
            input flag = yes;
            def sig = if flag then close * mult else close;
            plot CrossUp = sig crosses above thresh;
            plot CrossDown = sig crosses below thresh;
            plot Regime = if sig > thresh then 2 else if sig == thresh then 1 else 0;
        """.trimIndent()

        // Override mult to 1.0 and thresh to 100
        val bars = dailyCloseBars(listOf(95.0, 100.0, 105.0, 100.0, 95.0))
        val result = evaluator.evaluate(
            sourceCode = script,
            bars = bars,
            isIntraday = true,
            inputOverrides = mapOf("THRESH" to "100", "mult" to "1.0")
        )

        assertFalse(result.hasErrors)
        val crossUp = result.plots[0].values
        val crossDown = result.plots[1].values
        val regime = result.plots[2].values

        // bar 0: 95 (no prior) -> up=0, down=0, regime=0
        // bar 1: 100 (prev 95 <= 100, curr 100 > 100 false) -> up=0, down=0, regime=1
        // bar 2: 105 (prev 100 <= 100, curr 105 > 100 true!) -> up=1, down=0, regime=2
        // bar 3: 100 (prev 105 >= 100, curr 100 < 100 false) -> up=0, down=0, regime=1
        // bar 4: 95  (prev 100 >= 100, curr 95 < 100 true!) -> up=0, down=1, regime=0
        assertEquals(listOf(0.0, 0.0, 1.0, 0.0, 0.0), crossUp)
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 1.0), crossDown)
        assertEquals(listOf(0.0, 1.0, 2.0, 1.0, 0.0), regime)
    }

    @Test
    fun `rolling stats and moving averages match independent hand calculations`() {
        val script = """
            declare upper;
            plot Avg = Average(close, 3);
            plot Hi = Highest(close, 3);
            plot Lo = Lowest(close, 3);
            plot Sd = StDev(close, 4);
            plot W = WMA(close, 3);
            plot Hma = HullMovingAvg(close, 4);
        """.trimIndent()

        // 6 bars: 10, 20, 30, 40, 50, 60
        val bars = dailyCloseBars(listOf(10.0, 20.0, 30.0, 40.0, 50.0, 60.0))
        val result = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(result.hasErrors)

        val avg = result.plots[0].values
        val hi = result.plots[1].values
        val lo = result.plots[2].values
        val sd = result.plots[3].values
        val wma = result.plots[4].values
        val hma = result.plots[5].values

        assertNull(avg[0]); assertNull(avg[1])
        assertEquals(20.0, avg[2]!!, 1e-9)
        assertEquals(50.0, avg[5]!!, 1e-9)

        assertEquals(30.0, hi[2]!!, 1e-9)
        assertEquals(10.0, lo[2]!!, 1e-9)

        // StDev([10, 20, 30, 40]): mean=25, diffs=[-15,-5,5,15], sq=225+25+25+225=500, /4=125, sqrt(125)
        assertNull(sd[2])
        assertEquals(kotlin.math.sqrt(125.0), sd[3]!!, 1e-9)

        // WMA([10, 20, 30], 3) = (1*10 + 2*20 + 3*30)/6 = 140/6
        assertNull(wma[1])
        assertEquals(140.0 / 6.0, wma[2]!!, 1e-9)

        // Linearly rising series has zero lag under HMA(4): idx 0..3 null, idx 4 = 50.0, idx 5 = 60.0
        assertNull(hma[3])
        assertEquals(50.0, hma[4]!!, 1e-9)
        assertEquals(60.0, hma[5]!!, 1e-9)
    }

    @Test
    fun `ATR and RSI match exact Wilder calculations and named arguments`() {
        val script = """
            declare lower;
            plot Tr = TrueRange(high, close, low);
            plot Atr3 = ATR(length = 3);
            plot Rsi3 = RSI(price = close, length = 3);
        """.trimIndent()

        val bars = listOf(
            bar(1000L, 44.0, 44.5, 43.5, 44.00),     // TR0 = 1.0
            bar(2000L, 44.0, 44.6, 43.9, 44.34),     // TR1 = max(44.6,44.0)-min(43.9,44.0) = 0.7
            bar(3000L, 44.3, 44.4, 43.8, 44.09),     // TR2 = max(44.4,44.34)-min(43.8,44.34) = 0.6
            bar(4000L, 44.0, 44.2, 43.4, 43.61),     // TR3 = max(44.2,44.09)-min(43.4,44.09) = 0.8
            bar(5000L, 43.7, 44.5, 43.6, 44.33)      // TR4 = max(44.5,43.61)-min(43.6,43.61) = 0.9
        )

        val result = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(result.hasErrors)

        val tr = result.plots[0].values
        val atr = result.plots[1].values
        val rsi = result.plots[2].values

        assertEquals(1.0, tr[0]!!, 1e-9)
        assertEquals(0.7, tr[1]!!, 1e-9)
        assertEquals(0.6, tr[2]!!, 1e-9)

        assertNull(atr[0]); assertNull(atr[1])
        val expectedAtr2 = (1.0 + 0.7 + 0.6) / 3.0
        val expectedAtr3 = (expectedAtr2 * 2.0 + 0.8) / 3.0
        assertEquals(expectedAtr2, atr[2]!!, 1e-9)
        assertEquals(expectedAtr3, atr[3]!!, 1e-9)

        assertNull(rsi[0]); assertNull(rsi[1]); assertNull(rsi[2])
        assertEquals(100.0 * (0.34 / 1.07), rsi[3]!!, 1e-9)
        assertEquals(100.0 * (2.84 / 4.30), rsi[4]!!, 1e-9)
    }

    @Test
    fun `VWAP resets on NY-session date boundary and returns null on daily bars`() {
        val script = """
            declare upper;
            plot V1 = vwap;
            plot V2 = vwap();
        """.trimIndent()

        val ny = ZoneId.of("America/New_York")
        val day1Bar1 = ZonedDateTime.of(2026, 1, 15, 9, 30, 0, 0, ny).toEpochSecond()
        val day1Bar2 = ZonedDateTime.of(2026, 1, 15, 15, 55, 0, 0, ny).toEpochSecond()
        val day2Bar1 = ZonedDateTime.of(2026, 1, 16, 9, 30, 0, 0, ny).toEpochSecond()

        // Day 1: tp1 = (12+9+9)/3 = 10.0, vol=100; tp2 = (22+19+19)/3 = 20.0, vol=300 => cum=(1000+6000)/400 = 17.5
        // Day 2: resets! tp3 = (32+29+29)/3 = 30.0, vol=50 => 30.0
        val bars = listOf(
            bar(day1Bar1, 10.0, 12.0, 9.0, 9.0, 100L),
            bar(day1Bar2, 20.0, 22.0, 19.0, 19.0, 300L),
            bar(day2Bar1, 30.0, 32.0, 29.0, 29.0, 50L)
        )

        val intradayResult = evaluator.evaluate(script, bars, isIntraday = true)
        assertFalse(intradayResult.hasErrors)
        assertEquals(listOf(10.0, 17.5, 30.0), intradayResult.plots[0].values)
        assertEquals(listOf(10.0, 17.5, 30.0), intradayResult.plots[1].values)

        val dailyResult = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(dailyResult.hasErrors)
        assertEquals(listOf(null, null, null), dailyResult.plots[0].values)
    }

    @Test
    fun `negative look-ahead bar offsets are rejected at both parse and eval time`() {
        val parseDirect = evaluator.validate("plot P = close[-1];")
        assertTrue(parseDirect.hasErrors)

        val parseFolded = evaluator.validate("plot P = close[0 - 1];")
        assertTrue(parseFolded.hasErrors)

        val runtimeDynamic = """
            def off = 0 - 1;
            plot P = close[off];
        """.trimIndent()
        val evalRes = evaluator.evaluate(runtimeDynamic, dailyCloseBars(listOf(10.0, 11.0)), isIntraday = false)
        assertTrue(evalRes.hasErrors)
        assertTrue(evalRes.plots.isEmpty())
    }

    @Test
    fun `sandbox enforces AST depth, source length, op budget, and cancellation`() {
        val deepSource = "plot P = " + "(".repeat(70) + "close" + ")".repeat(70) + ";"
        val depthRes = evaluator.validate(deepSource)
        assertTrue(depthRes.hasErrors)

        val oversizedSource = "plot P = close;\n" + "#".repeat(ThinkScriptLimits.MAX_SOURCE_CHARS + 1)
        val sizeRes = evaluator.validate(oversizedSource)
        assertTrue(sizeRes.hasErrors)

        // Op budget: 250_000 bars * ~10 ops/bar > 2_000_000 MAX_EVAL_OPS
        val heavyScript = "plot P = ((close + open) * (high - low)) + ((hl2 + hlc3) * 2);"
        val manyBars = List(250_000) { i -> bar(1_700_000_000L + i * 60L, 10.0, 11.0, 9.0, 10.5) }
        val budgetRes = evaluator.evaluate(heavyScript, manyBars, isIntraday = true)
        assertTrue(budgetRes.truncatedByBudget)
        assertTrue(budgetRes.opsExecuted >= ThinkScriptLimits.MAX_EVAL_OPS)

        var checks = 0
        val cancelRes = evaluator.evaluate(
            sourceCode = "plot P = close;",
            bars = dailyCloseBars(listOf(1.0, 2.0, 3.0)),
            isIntraday = false,
            isCancelled = {
                checks++
                checks >= 2
            }
        )
        assertTrue(cancelRes.abortedByCancellation)
    }

    @Test
    fun `non-finite values, div-by-zero, hide_on_daily, diagnostics line-col, and sanitizer work safely`() {
        val mathScript = """
            declare hide_on_daily;
            plot DivZero = close / 0;
            plot NegSqrt = Sqrt(-4);
            plot ZeroLog = Log(0);
            plot BadColor = close;
            BadColor.SetDefaultColor(CreateColor(Double.NaN, 300, -10));
        """.trimIndent()

        val bars = dailyCloseBars(listOf(10.0, 20.0))
        val dailyHidden = evaluator.evaluate(mathScript, bars, isIntraday = false)
        assertFalse(dailyHidden.hasErrors)
        assertTrue(dailyHidden.plots.isEmpty())

        val intradayEval = evaluator.evaluate(mathScript, bars, isIntraday = true)
        assertFalse(intradayEval.hasErrors)
        assertEquals(listOf(null, null), intradayEval.plots[0].values)
        assertEquals(listOf(null, null), intradayEval.plots[1].values)
        assertEquals(listOf(null, null), intradayEval.plots[2].values)
        assertEquals("#38BDF8", intradayEval.plots[3].colorHex)

        // Exact 1-based line:col syntax error check
        val badScript = "declare upper;\ninput len = 10;\nplot X = unknownSym;"
        val badRes = evaluator.validate(badScript)
        assertTrue(badRes.hasErrors)
        val err = badRes.diagnostics.first { it.severity == ThinkScriptDiagnosticSeverity.ERROR }
        assertEquals(3, err.line)
        assertEquals(10, err.column)

        // Sanitizer hardening
        assertEquals("#38BDF8", ThinkScriptSanitizer.sanitizeHexColor("#123456;alert(1)"))
        assertEquals("#AABBCC", ThinkScriptSanitizer.sanitizeHexColor("#aabbcc"))
        assertEquals("Hello World", ThinkScriptSanitizer.sanitizeLabelText("  Hello\u0000   World\u001B  "))
        assertEquals("etc_passwd", ThinkScriptSanitizer.sanitizeFileName("../../etc/passwd"))
        assertEquals("custom_study", ThinkScriptSanitizer.sanitizeFileName("..."))

        // Kotlinx serialization round-trip with ignoreUnknownKeys & isLenient
        val json = Json { ignoreUnknownKeys = true; isLenient = true }
        val payload = CustomThinkScriptStorePayload(
            studies = listOf(
                CustomThinkScriptStudy(
                    id = "s1",
                    name = "Test",
                    sourceCode = "plot P = close;",
                    inputOverrides = mapOf("len" to "14"),
                    updatedAtEpochMillis = 123456L
                )
            )
        )
        val decoded = json.decodeFromString<CustomThinkScriptStorePayload>(
            json.encodeToString(CustomThinkScriptStorePayload.serializer(), payload)
        )
        assertEquals(payload, decoded)
    }

    @Test
    fun `HIGH-1 rolling window O(L) op budget halts large-window and oscillating-length DoS scripts`() {
        val heavyRollingScript = """
            declare upper;
            plot S = StDev(close, 500);
            plot W = WMA(close, 500);
            plot H = HullMovingAvg(close, 500);
        """.trimIndent()
        val bars2500 = dailyCloseBars(List(2_500) { i -> 100.0 + (i % 50) * 0.25 })
        val res = evaluator.evaluate(heavyRollingScript, bars2500, isIntraday = false)

        assertTrue(res.truncatedByBudget)
        assertFalse(res.abortedByCancellation)
        assertTrue(res.opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS)
        assertTrue(
            res.diagnostics.any {
                it.severity == ThinkScriptDiagnosticSeverity.WARNING &&
                    it.message.contains(ThinkScriptLimits.MAX_EVAL_OPS.toString())
            }
        )

        // Oscillating period forces HullState reallocation + 3-WMA scan cost on every bar
        val oscillatingHullScript = """
            declare upper;
            plot H = HullMovingAvg(close, if (barNumber() % 2 == 0) then 500 else 499);
        """.trimIndent()
        val bars1500 = dailyCloseBars(List(1_500) { i -> 50.0 + i * 0.1 })
        val oscRes = evaluator.evaluate(oscillatingHullScript, bars1500, isIntraday = false)

        assertTrue(oscRes.truncatedByBudget)
        assertTrue(oscRes.opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS)
    }

    @Test
    fun `HIGH-1 MAX_WINDOW_LENGTH rejects oversized periods with one-time warning and allows 1000`() {
        val oversizedScript = """
            declare upper;
            plot S = StDev(close, 5000);
            plot A = Average(close, 1001);
        """.trimIndent()
        val bars1500 = dailyCloseBars(List(1_500) { i -> 10.0 + i })
        val res = evaluator.evaluate(oversizedScript, bars1500, isIntraday = false)

        assertFalse(res.hasErrors)
        assertFalse(res.truncatedByBudget)
        assertTrue(res.plots[0].values.all { it == null })
        assertTrue(res.plots[1].values.all { it == null })

        val warnings = res.diagnostics.filter { it.severity == ThinkScriptDiagnosticSeverity.WARNING }
        assertEquals(2, warnings.size)
        assertTrue(warnings.all { it.message.contains(ThinkScriptLimits.MAX_WINDOW_LENGTH.toString()) })

        // Boundary check: length == 1000 succeeds with exact hand-calculated SMA
        val boundaryScript = """
            declare upper;
            plot Ok = Average(close, 1000);
        """.trimIndent()
        val bars1005 = dailyCloseBars((1..1_005).map { it.toDouble() })
        val okRes = evaluator.evaluate(boundaryScript, bars1005, isIntraday = false)

        assertFalse(okRes.hasErrors)
        assertTrue(okRes.diagnostics.isEmpty())
        val okValues = okRes.plots[0].values
        for (i in 0..998) {
            assertNull(okValues[i], "Ok[$i] should be null during 1000-bar warmup")
        }
        // Sum(1..1000) / 1000 = 500.5; Sum(2..1001) / 1000 = 501.5
        assertEquals(500.5, okValues[999]!!, 1e-9)
        assertEquals(501.5, okValues[1000]!!, 1e-9)
    }

    @Test
    fun `HIGH-1 monotonic cancellation triggers mid-bar during large rolling op charges`() {
        val script = """
            declare upper;
            plot S1 = StDev(close, 500);
            plot S2 = StDev(close, 500);
            plot S3 = StDev(close, 500);
        """.trimIndent()
        val bars500 = dailyCloseBars(List(500) { i -> 100.0 + i })

        var cancelChecks = 0
        val res = evaluator.evaluate(
            sourceCode = script,
            bars = bars500,
            isIntraday = false,
            isCancelled = {
                cancelChecks++
                cancelChecks >= 3
            }
        )

        assertTrue(res.abortedByCancellation)
        assertFalse(res.truncatedByBudget)
        assertEquals(3, cancelChecks)
        assertTrue(res.opsExecuted < 2_500, "Expected mid-bar abort before bar 1, got ${res.opsExecuted}")
    }

    @Test
    fun `MEDIUM-1 series-backed and dynamic inputs resolve historical lags without look-ahead`() {
        val bars = listOf(
            bar(1_000L, open = 10.0, high = 11.0, low = 9.0, close = 10.0),
            bar(2_000L, open = 20.0, high = 21.0, low = 19.0, close = 20.0),
            bar(3_000L, open = 30.0, high = 31.0, low = 29.0, close = 30.0),
            bar(4_000L, open = 40.0, high = 41.0, low = 39.0, close = 40.0)
        )

        val aliasScript = """
            declare upper;
            input price = close;
            input alias = price;
            plot PrevPrice = price[1];
            plot PrevAlias = alias[2];
        """.trimIndent()

        val defaultAliasRes = evaluator.evaluate(aliasScript, bars, isIntraday = false)
        assertFalse(defaultAliasRes.hasErrors)
        assertEquals(listOf(null, 10.0, 20.0, 30.0), defaultAliasRes.plots[0].values)
        assertEquals(listOf(null, null, 10.0, 20.0), defaultAliasRes.plots[1].values)

        val overriddenAliasRes = evaluator.evaluate(
            sourceCode = aliasScript,
            bars = bars,
            isIntraday = false,
            inputOverrides = mapOf("price" to "high")
        )
        assertFalse(overriddenAliasRes.hasErrors)
        assertEquals(listOf(null, 11.0, 21.0, 31.0), overriddenAliasRes.plots[0].values)
        assertEquals(listOf(null, null, 11.0, 21.0), overriddenAliasRes.plots[1].values)

        val dynamicExprScript = """
            declare upper;
            input mid = (high + low) / 2;
            input k = 42;
            plot Curr = mid;
            plot Prev = mid[1];
            plot Prev2 = mid[2];
            plot LagK = k[1];
        """.trimIndent()
        val dynRes = evaluator.evaluate(dynamicExprScript, bars, isIntraday = false)
        assertFalse(dynRes.hasErrors)
        assertEquals(listOf(10.0, 20.0, 30.0, 40.0), dynRes.plots[0].values)
        assertEquals(listOf(null, 10.0, 20.0, 30.0), dynRes.plots[1].values)
        assertEquals(listOf(null, null, 10.0, 20.0), dynRes.plots[2].values)
        assertEquals(listOf(null, 42.0, 42.0, 42.0), dynRes.plots[3].values)

        // Look-ahead rejection preserved on series-backed and dynamic inputs
        val parseNeg = evaluator.validate("input price = close;\nplot P = price[-1];")
        assertTrue(parseNeg.hasErrors)

        val runtimeNeg = """
            input mid = (high + low) / 2;
            def off = 0 - 1;
            plot P = mid[off];
        """.trimIndent()
        val runtimeNegRes = evaluator.evaluate(runtimeNeg, bars, isIntraday = false)
        assertTrue(runtimeNegRes.hasErrors)
        assertTrue(runtimeNegRes.plots.isEmpty())
    }

    @Test
    fun `phase 2a lexer parser enums colors and safety guards`() {
        val bars = dailyCloseBars(listOf(10.0, 11.0, 12.0, 11.5, 13.0))

        // BOM + NBSP whitespace, def reference, unassigned forward plot, DefineGlobalColor/GlobalColor, Color.LIGHT_ORANGE, Color.CURRENT, EnableApproximation
        val script = "\uFEFF" + """
            declare lower;
            DefineGlobalColor("Bull", Color.LIGHT_ORANGE);
            def reference = close;
            plot P;
            if reference > reference[1] {
                P = reference;
            } else {
                P = reference[1];
            }
            P.SetDefaultColor(GlobalColor("Bull"));
            P.AssignValueColor(if close > open then Color.GREEN else Color.CURRENT);
            P.SetPaintingStrategy(PaintingStrategy.BOOLEAN_WEDGE_UP);
            P.EnableApproximation();
            AssignPriceColor(if close > open then Color.CYAN else Color.CURRENT);
            AddLabel(yes, AsDollars(close) + ":" + AsText(P, NumberFormat.TWO_DECIMAL_PLACES), Color.WHITE, Location.TOP_LEFT);
            AddLabel(yes, AsDollars(-13.0), Color.RED);
            AddCloud(P, close, Color.GREEN, Color.RED, yes);
            AddVerticalLine(barNumber() == 2, "V", Color.GRAY);
            Alert(close > 0, "Hit", "alert type" = Alert.BAR);
            AddOrder(OrderType.BUY_AUTO, barNumber() == 3, close, "trade size" = 100);
        """.trimIndent().replace(' ', '\u00A0')

        val res = evaluator.evaluate(script, bars, isIntraday = false)
        assertFalse(res.hasErrors, "Unexpected errors: ${res.diagnostics}")
        assertEquals(1, res.plots.size)
        assertEquals(listOf(null, 11.0, 12.0, 12.0, 13.0), res.plots[0].values)
        assertEquals("#FDBA74", res.plots[0].colorHex)
        assertEquals(ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP, res.plots[0].paintingStrategy)
        assertEquals(ThinkScriptPlotStyle.POINTS, res.plots[0].style)
        assertNotNull(res.barPriceColorsArgb)
        assertEquals(0, res.barPriceColorsArgb!![0]) // Color.CURRENT -> 0 in AssignPriceColor
        assertEquals(2, res.labels.size)
        assertEquals("$13.00:13.00", res.labels[0].text)
        assertEquals("-$13.00", res.labels[1].text)
        assertEquals(1, res.clouds.size)
        assertEquals(1, res.verticalLines.size)
        assertEquals(1, res.alerts.size)
        assertEquals(1, res.orderMarkers.size)
        assertEquals(100.0, res.orderMarkers[0].tradeSize)

        // Direct and mutual script recursion rejected at compile time
        val selfRec = evaluator.validate("script f { input x = 1; plot y = f(x); }\nplot p = f(1);")
        assertTrue(selfRec.hasErrors)
        val mutualRec = evaluator.validate(
            """
            script a { input x = 1; plot y = b(x); }
            script b { input x = 1; plot y = a(x); }
            plot p = a(1);
            """.trimIndent()
        )
        assertTrue(mutualRec.hasErrors)

        // IsInfinite & Infinity comparisons & SetHiding non-mutation
        val infScript = """
            def inf = Double.POSITIVE_INFINITY;
            plot IsInf = IsInfinite(inf);
            plot InfGt = inf > 100;
            plot Base = close;
            plot Hidden = Base;
            Hidden.SetHiding(barNumber() == 2);
            plot Downstream = Hidden + 1;
        """.trimIndent()
        val infRes = evaluator.evaluate(infScript, bars, isIntraday = false)
        assertFalse(infRes.hasErrors, "Inf errors: ${infRes.diagnostics}")
        assertEquals(1.0, infRes.plots[0].values.last())
        assertEquals(1.0, infRes.plots[1].values.last())
        assertNull(infRes.plots[3].values[1]) // Hidden at bar 2 (index 1)
        assertEquals(12.0, infRes.plots[4].values[1]) // Downstream still sees 11.0 + 1
    }
}
