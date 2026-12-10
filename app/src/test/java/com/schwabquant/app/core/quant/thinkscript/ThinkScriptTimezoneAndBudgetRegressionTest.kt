package com.schwabquant.app.core.quant.thinkscript

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

class ThinkScriptTimezoneAndBudgetRegressionTest {

    private val evaluator = ThinkScriptEvaluator()
    private val nyZone = ThinkScriptBarResampler.NY_ZONE

    private fun nyEpochMs(year: Int, month: Int, day: Int, hour: Int, minute: Int): Long =
        ZonedDateTime.of(year, month, day, hour, minute, 0, 0, nyZone)
            .toInstant()
            .toEpochMilli()

    private fun utcMidnightMs(year: Int, month: Int, day: Int): Long =
        ZonedDateTime.of(year, month, day, 0, 0, 0, 0, ZoneOffset.UTC)
            .toInstant()
            .toEpochMilli()

    private fun seriesFromTimestamps(
        timestampsMs: LongArray,
        closes: DoubleArray,
        aggregationPeriodMs: Long
    ): BarSeriesData = BarSeriesData(
        timestampsMs = timestampsMs,
        opens = closes.copyOf(),
        highs = DoubleArray(closes.size) { closes[it] + 1.0 },
        lows = DoubleArray(closes.size) { closes[it] - 1.0 },
        closes = closes.copyOf(),
        volumes = DoubleArray(closes.size) { 1_000.0 },
        aggregationPeriodMs = aggregationPeriodMs
    )

    private fun syntheticSeries(count: Int, periodMs: Long = ThinkScriptEnums.DAY_MS): BarSeriesData {
        val baseMs = utcMidnightMs(2024, 1, 1)
        val ts = LongArray(count) { i -> baseMs + i * periodMs }
        val closes = DoubleArray(count) { i -> 100.0 + (i % 50) * 0.5 }
        return seriesFromTimestamps(ts, closes, periodMs)
    }

    @Test
    fun `EST 19_00 and EDT 20_00 MTF daily projection prevents 1-day lookahead`() {
        val estPrimaryTs = longArrayOf(
            nyEpochMs(2026, 11, 18, 18, 55),
            nyEpochMs(2026, 11, 18, 19, 0),  // 2026-11-19T00:00:00Z
            nyEpochMs(2026, 11, 18, 19, 5),
            nyEpochMs(2026, 11, 18, 19, 55),
            nyEpochMs(2026, 11, 19, 9, 30)
        )
        assertEquals(utcMidnightMs(2026, 11, 19), estPrimaryTs[1])

        val estDailyTs = longArrayOf(
            utcMidnightMs(2026, 11, 18),
            utcMidnightMs(2026, 11, 19)
        )
        val estDailyCloses = doubleArrayOf(100.0, 200.0)

        val directEst = ThinkScriptBarResampler.projectSecondaryToPrimary(
            secondaryTimestampsMs = estDailyTs,
            secondaryValues = estDailyCloses,
            primaryTimestampsMs = estPrimaryTs,
            secondaryPeriodMs = ThinkScriptEnums.DAY_MS,
            primaryPeriodMs = ThinkScriptEnums.FIVE_MIN_MS
        )
        assertEquals(listOf(100.0, 100.0, 100.0, 100.0, 200.0), directEst.toList())

        val estPrimary = seriesFromTimestamps(
            timestampsMs = estPrimaryTs,
            closes = doubleArrayOf(99.0, 101.0, 102.0, 103.0, 201.0),
            aggregationPeriodMs = ThinkScriptEnums.FIVE_MIN_MS
        )
        val estDaily = seriesFromTimestamps(estDailyTs, estDailyCloses, ThinkScriptEnums.DAY_MS)
        val estContext = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = estPrimary,
            isIntraday = true,
            secondarySeries = mapOf(SecondarySeriesKey.normalize(null, ThinkScriptEnums.DAY_MS) to estDaily)
        )
        val estResult = evaluator.evaluateMultiTimeframe(
            "plot D = close(period = AggregationPeriod.DAY);",
            estContext
        )
        assertFalse(estResult.hasErrors)
        assertEquals(listOf(100.0, 100.0, 100.0, 100.0, 200.0), estResult.plots.single().values)

        val edtPrimaryTs = longArrayOf(
            nyEpochMs(2026, 7, 15, 19, 55),
            nyEpochMs(2026, 7, 15, 20, 0),  // 2026-07-16T00:00:00Z
            nyEpochMs(2026, 7, 15, 20, 5),
            nyEpochMs(2026, 7, 16, 9, 30)
        )
        assertEquals(utcMidnightMs(2026, 7, 16), edtPrimaryTs[1])

        val edtDailyTs = longArrayOf(
            utcMidnightMs(2026, 7, 15),
            utcMidnightMs(2026, 7, 16)
        )
        val edtDailyCloses = doubleArrayOf(300.0, 400.0)
        val directEdt = ThinkScriptBarResampler.projectSecondaryToPrimary(
            secondaryTimestampsMs = edtDailyTs,
            secondaryValues = edtDailyCloses,
            primaryTimestampsMs = edtPrimaryTs,
            secondaryPeriodMs = ThinkScriptEnums.DAY_MS,
            primaryPeriodMs = ThinkScriptEnums.FIVE_MIN_MS
        )
        assertEquals(listOf(300.0, 300.0, 300.0, 400.0), directEdt.toList())
    }

    @Test
    fun `intraday EST 19_00 and year-boundary date builtins never jump a day in vectorized or rec paths`() {
        val ts = longArrayOf(
            nyEpochMs(2025, 12, 31, 18, 55),
            nyEpochMs(2025, 12, 31, 19, 0),  // 2026-01-01T00:00:00Z
            nyEpochMs(2025, 12, 31, 19, 55),
            nyEpochMs(2026, 11, 18, 18, 55),
            nyEpochMs(2026, 11, 18, 19, 0),  // 2026-11-19T00:00:00Z
            nyEpochMs(2026, 11, 18, 19, 55)
        )
        assertEquals(utcMidnightMs(2026, 1, 1), ts[1])
        assertEquals(utcMidnightMs(2026, 11, 19), ts[4])

        val primary = seriesFromTimestamps(
            timestampsMs = ts,
            closes = DoubleArray(ts.size) { 100.0 + it },
            aggregationPeriodMs = ThinkScriptEnums.FIVE_MIN_MS
        )
        val ctx = MultiTimeframeBarContext(symbol = "SPY", primary = primary, isIntraday = true)
        val script = """
            plot YmdVec = GetYYYYMMDD();
            plot YrVec = GetYear();
            plot MoVec = GetMonth();
            plot DomVec = GetDayOfMonth();
            plot DoyVec = GetDay();
            plot DowVec = GetDayOfWeek();
            plot LastDayVec = GetLastDay();
            plot LastYrVec = GetLastYear();
            rec rYmd = GetYYYYMMDD();
            rec rYr = GetYear();
            rec rMo = GetMonth();
            rec rDom = GetDayOfMonth();
            rec rDoy = GetDay();
            rec rDow = GetDayOfWeek();
            rec rLastDay = GetLastDay();
            rec rLastYr = GetLastYear();
            plot YmdRec = rYmd;
            plot YrRec = rYr;
            plot MoRec = rMo;
            plot DomRec = rDom;
            plot DoyRec = rDoy;
            plot DowRec = rDow;
            plot LastDayRec = rLastDay;
            plot LastYrRec = rLastYr;
        """.trimIndent()

        val result = evaluator.evaluateMultiTimeframe(script, ctx)
        assertFalse(result.hasErrors)
        val plots = result.plots.associateBy { it.name }

        val expectedYmd = listOf(20251231.0, 20251231.0, 20251231.0, 20261118.0, 20261118.0, 20261118.0)
        val expectedYr = listOf(2025.0, 2025.0, 2025.0, 2026.0, 2026.0, 2026.0)
        val expectedMo = listOf(12.0, 12.0, 12.0, 11.0, 11.0, 11.0)
        val expectedDom = listOf(31.0, 31.0, 31.0, 18.0, 18.0, 18.0)
        val expectedDoy = listOf(365.0, 365.0, 365.0, 322.0, 322.0, 322.0)
        val expectedDow = listOf(3.0, 3.0, 3.0, 3.0, 3.0, 3.0) // Both 2025-12-31 and 2026-11-18 are Wednesdays
        val expectedLastDay = List(6) { 322.0 }
        val expectedLastYr = List(6) { 2026.0 }

        assertEquals(expectedYmd, plots["YmdVec"]!!.values)
        assertEquals(expectedYmd, plots["YmdRec"]!!.values)
        assertEquals(expectedYr, plots["YrVec"]!!.values)
        assertEquals(expectedYr, plots["YrRec"]!!.values)
        assertEquals(expectedMo, plots["MoVec"]!!.values)
        assertEquals(expectedMo, plots["MoRec"]!!.values)
        assertEquals(expectedDom, plots["DomVec"]!!.values)
        assertEquals(expectedDom, plots["DomRec"]!!.values)
        assertEquals(expectedDoy, plots["DoyVec"]!!.values)
        assertEquals(expectedDoy, plots["DoyRec"]!!.values)
        assertEquals(expectedDow, plots["DowVec"]!!.values)
        assertEquals(expectedDow, plots["DowRec"]!!.values)
        assertEquals(expectedLastDay, plots["LastDayVec"]!!.values)
        assertEquals(expectedLastDay, plots["LastDayRec"]!!.values)
        assertEquals(expectedLastYr, plots["LastYrVec"]!!.values)
        assertEquals(expectedLastYr, plots["LastYrRec"]!!.values)

        // UTC-midnight D1/W1/MO1 bars stay aligned without backward day shift
        val dailyTs = longArrayOf(
            utcMidnightMs(2026, 1, 1),
            utcMidnightMs(2026, 11, 1),
            utcMidnightMs(2026, 11, 18)
        )
        for (periodMs in listOf(ThinkScriptEnums.DAY_MS, ThinkScriptEnums.WEEK_MS, ThinkScriptEnums.MONTH_MS)) {
            val dailySeries = seriesFromTimestamps(dailyTs, doubleArrayOf(10.0, 20.0, 30.0), periodMs)
            val dailyCtx = MultiTimeframeBarContext(symbol = "SPY", primary = dailySeries, isIntraday = false)
            val dailyRes = evaluator.evaluateMultiTimeframe(
                "plot Ymd = GetYYYYMMDD(); plot LastYr = GetLastYear();",
                dailyCtx
            )
            assertEquals(listOf(20260101.0, 20261101.0, 20261118.0), dailyRes.plots[0].values)
            assertEquals(listOf(2026.0, 2026.0, 2026.0), dailyRes.plots[1].values)
        }
    }

    @Test
    fun `intraday-to-daily and 2D resampling keep 19_00 EST unified while D1-to-W1 and D1-to-MO1 preserve UTC alignment`() {
        val intraday5m = seriesFromTimestamps(
            timestampsMs = longArrayOf(
                nyEpochMs(2026, 11, 18, 9, 30),
                nyEpochMs(2026, 11, 18, 18, 55),
                nyEpochMs(2026, 11, 18, 19, 0),
                nyEpochMs(2026, 11, 18, 19, 55)
            ),
            closes = doubleArrayOf(100.0, 101.0, 102.0, 103.0),
            aggregationPeriodMs = ThinkScriptEnums.FIVE_MIN_MS
        )

        val d1 = ThinkScriptBarResampler.resample(intraday5m, ThinkScriptEnums.DAY_MS)
        assertEquals(1, d1.size)
        assertEquals(nyEpochMs(2026, 11, 18, 0, 0), d1.timestampsMs[0])
        assertEquals(100.0, d1.opens[0])
        assertEquals(103.0, d1.closes[0])

        val d2 = ThinkScriptBarResampler.resample(intraday5m, ThinkScriptEnums.TWO_DAYS_MS)
        assertEquals(1, d2.size)
        assertEquals(nyEpochMs(2026, 11, 18, 0, 0), d2.timestampsMs[0])

        // D1 -> W1 and D1 -> MO1 on UTC-midnight bars preserve Monday/month-start alignment
        val dailyUtcBars = seriesFromTimestamps(
            timestampsMs = longArrayOf(
                utcMidnightMs(2026, 11, 1), // Sunday
                utcMidnightMs(2026, 11, 2), // Monday
                utcMidnightMs(2026, 11, 4), // Wednesday
                utcMidnightMs(2026, 11, 9)  // Next Monday
            ),
            closes = doubleArrayOf(50.0, 51.0, 52.0, 53.0),
            aggregationPeriodMs = ThinkScriptEnums.DAY_MS
        )

        val weekly = ThinkScriptBarResampler.resample(dailyUtcBars, ThinkScriptEnums.WEEK_MS)
        assertEquals(3, weekly.size)
        assertEquals(utcMidnightMs(2026, 10, 26), weekly.timestampsMs[0])
        assertEquals(utcMidnightMs(2026, 11, 2), weekly.timestampsMs[1])
        assertEquals(utcMidnightMs(2026, 11, 9), weekly.timestampsMs[2])

        val monthly = ThinkScriptBarResampler.resample(dailyUtcBars, ThinkScriptEnums.MONTH_MS)
        assertEquals(1, monthly.size)
        assertEquals(utcMidnightMs(2026, 11, 1), monthly.timestampsMs[0])
        assertEquals(Instant.ofEpochMilli(monthly.timestampsMs[0]).atZone(ZoneOffset.UTC).dayOfMonth, 1)
    }

    @Test
    fun `expensive reference studies halt on op budget while normal TTM_Squeeze completes`() {
        val cases = listOf(
            "plot x = reference TTM_Squeeze(close, 1000);" to 1_000,
            "plot x = reference Ichimoku(9, 1000);" to 500,
            "plot x = reference MACD(1000, 1000, 1000, AverageType.HULL);" to 500,
            "plot x = reference BollingerBands(close, 0, 1000, -2, 2, AverageType.HULL);" to 1_000,
            "plot x = reference WilliamsPercentR(1000);" to 1_200
        )

        for ((script, barCount) in cases) {
            val ctx = MultiTimeframeBarContext(
                symbol = "SPY",
                primary = syntheticSeries(barCount),
                isIntraday = false
            )
            val res = evaluator.evaluateMultiTimeframe(script, ctx)
            assertTrue(res.truncatedByBudget, "Expected budget truncation for: $script")
            assertTrue(res.opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS, "Expected opsExecuted > MAX_EVAL_OPS for: $script")
        }

        val normalCtx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = syntheticSeries(1_000),
            isIntraday = false
        )
        val normalRes = evaluator.evaluateMultiTimeframe(
            "plot x = reference TTM_Squeeze(close, 20);",
            normalCtx
        )
        assertFalse(normalRes.hasErrors)
        assertFalse(normalRes.truncatedByBudget)
    }

    @Test
    fun `GetMaxValueOffset on 50_000 bars halts immediately without Int overflow`() {
        val ctx = MultiTimeframeBarContext(
            symbol = "SPY",
            primary = syntheticSeries(50_000),
            isIntraday = false
        )
        val res = evaluator.evaluateMultiTimeframe("plot x = GetMaxValueOffset(close);", ctx)
        assertTrue(res.truncatedByBudget)
        assertTrue(res.opsExecuted > ThinkScriptLimits.MAX_EVAL_OPS)
    }
}
