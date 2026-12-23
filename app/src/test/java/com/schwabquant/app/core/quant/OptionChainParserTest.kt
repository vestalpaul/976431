package com.schwabquant.app.core.quant

import com.schwabquant.app.data.remote.dto.OptionChainResponseDto
import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.LocalDate

class OptionChainParserTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val parser = OptionChainParser(BlackScholesEngine())

    @Test
    fun `decodes nested expDateMap, sanitizes NaN and -999 sentinels, and triggers BS fallback`() {
        val rawJson = """
            {
              "symbol": "IWM",
              "status": "SUCCESS",
              "underlyingPrice": 224.0,
              "volatility": 22.5,
              "interestRate": 4.5,
              "callExpDateMap": {
                "2028-01-21:429": {
                  "190.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "IWM   280121C00190000",
                      "bid": 47.80,
                      "ask": 48.60,
                      "mark": 48.20,
                      "openInterest": 4120.0,
                      "totalVolume": 150.0,
                      "volatility": 23.4,
                      "delta": 0.82,
                      "gamma": 0.005,
                      "theta": -0.024,
                      "vega": 0.88,
                      "strikePrice": 190.0,
                      "daysToExpiration": 429.0
                    }
                  ]
                },
                "2026-12-24:35": {
                  "235.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "IWM   261224C00235000",
                      "bid": 2.35,
                      "ask": 2.45,
                      "mark": 2.40,
                      "openInterest": 1850.0,
                      "totalVolume": 640.0,
                      "volatility": "NaN",
                      "delta": -999.0,
                      "gamma": -999.0,
                      "theta": -999.0,
                      "vega": "NaN",
                      "strikePrice": 235.0,
                      "daysToExpiration": 35.0
                    }
                  ],
                  "0.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "BAD_STRIKE",
                      "bid": 1.0,
                      "ask": 1.2,
                      "strikePrice": 0.0,
                      "daysToExpiration": 35.0
                    }
                  ]
                },
                "2026-11-19:0": {
                  "225.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "EXPIRED_TODAY",
                      "bid": 0.5,
                      "ask": 0.6,
                      "strikePrice": 225.0,
                      "daysToExpiration": 0.0
                    }
                  ]
                }
              },
              "putExpDateMap": {
                "2028-01-21:429": {
                  "260.0": [
                    {
                      "putCall": "PUT",
                      "symbol": "IWM   280121P00260000",
                      "bid": 34.0,
                      "ask": 34.8,
                      "mark": 34.4,
                      "openInterest": 920.0,
                      "totalVolume": 45.0,
                      "volatility": 0.0,
                      "delta": -0.79,
                      "gamma": 0.005,
                      "theta": -0.021,
                      "vega": 0.72,
                      "strikePrice": 260.0,
                      "daysToExpiration": 429.0
                    }
                  ]
                }
              }
            }
        """.trimIndent()

        val dto = json.decodeFromString<OptionChainResponseDto>(rawJson)
        val asOfNov20Ms = java.time.ZonedDateTime.of(
            2026, 11, 20, 10, 0, 0, 0,
            java.time.ZoneId.of("America/New_York")
        ).toInstant().toEpochMilli()
        val parsed = parser.parse(dto, divYield = 0.012, fetchedAtEpochMs = asOfNov20Ms)

        assertEquals("IWM", parsed.symbol)
        assertEquals(224.0, parsed.underlyingPrice, 1e-6)
        assertEquals(0.045, parsed.riskFreeRate, 1e-6)
        // Expired (0 DTE) and strike <= 0 contracts must be ignored; 3 valid contracts remain
        assertEquals(3, parsed.contracts.size)

        val liveLeaps = parsed.contracts.first { it.symbol == "IWM   280121C00190000" }
        assertFalse(liveLeaps.greeksFromBlackScholesFallback)
        assertEquals(0.82, liveLeaps.delta, 1e-6)
        assertEquals(0.234, liveLeaps.iv, 1e-6)
        assertEquals(4120, liveLeaps.openInterest)
        assertEquals(LocalDate.of(2028, 1, 21), liveLeaps.expirationDate)

        // NaN + -999.0 short call triggers full BS IV & Greek fallback
        val sanitizedShort = parsed.contracts.first { it.symbol == "IWM   261224C00235000" }
        assertTrue(sanitizedShort.greeksFromBlackScholesFallback)
        assertTrue(sanitizedShort.iv > 0.05 && sanitizedShort.iv < 1.0)
        assertTrue(sanitizedShort.delta in 0.10..0.50)
        assertTrue(sanitizedShort.thetaPerDay < 0.0)
        assertNotNull(parsed.atm30DayIv)

        // Valid negative put delta preserved, while volatility = 0.0 still triggers BS fallback
        val zeroVolPut = parsed.contracts.first { it.symbol == "IWM   280121P00260000" }
        assertEquals(-0.79, zeroVolPut.delta, 1e-6)
        assertTrue(zeroVolPut.greeksFromBlackScholesFallback)
        assertTrue(zeroVolPut.iv > 0.05)
    }

    @Test
    fun `symbol normalizer handles BRK dot B to slash and dynamic strike counts`() {
        assertEquals("BRK/B", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("BRK.B"))
        assertEquals("BRK.B", SchwabSymbolNormalizer.toDisplaySymbol("BRK/B"))
        assertEquals("\$VIX", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("\$VIX"))
        assertEquals("IWM   280121C00190000", SchwabSymbolNormalizer.toSchwabMarketDataSymbol("IWM   280121C00190000"))

        assertEquals(100, SchwabSymbolNormalizer.strikeCountForSymbol("SPY"))
        assertEquals(100, SchwabSymbolNormalizer.strikeCountForSymbol("QQQ"))
        assertEquals(100, SchwabSymbolNormalizer.strikeCountForSymbol("IWM"))
        assertEquals(60, SchwabSymbolNormalizer.strikeCountForSymbol("NVDA"))
    }

    @Test
    fun `retains 0DTE contracts with positive sub-day BS timeYears and rejects expired or negative DTE`() {
        val etZone = java.time.ZoneId.of("America/New_York")
        // 2026-06-10 10:00:00 ET -> exactly 6 hours (21,600s) until 16:00:00 ET
        val morningMs = java.time.ZonedDateTime.of(2026, 6, 10, 10, 0, 0, 0, etZone).toInstant().toEpochMilli()
        // 2026-06-10 16:30:00 ET -> after close, clamps cleanly to floor without NaN/Inf
        val afterCloseMs = java.time.ZonedDateTime.of(2026, 6, 10, 16, 30, 0, 0, etZone).toInstant().toEpochMilli()

        val raw0DteJson = """
            {
              "symbol": "SPY",
              "status": "SUCCESS",
              "underlyingPrice": 600.0,
              "volatility": 18.0,
              "interestRate": 4.5,
              "callExpDateMap": {
                "2026-06-10:0": {
                  "600.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "SPY   260610C00600000",
                      "bid": 1.15,
                      "ask": 1.19,
                      "mark": 1.17,
                      "openInterest": 4500.0,
                      "totalVolume": 1200.0,
                      "volatility": 0.0,
                      "delta": -999.0,
                      "gamma": -999.0,
                      "theta": -999.0,
                      "vega": -999.0,
                      "strikePrice": 600.0,
                      "daysToExpiration": 0.0
                    }
                  ]
                },
                "2026-06-09:0": {
                  "600.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "SPY   260609C00600000",
                      "bid": 0.50,
                      "ask": 0.55,
                      "strikePrice": 600.0,
                      "daysToExpiration": 0.0
                    }
                  ]
                },
                "2026-06-09:-1": {
                  "600.0": [
                    {
                      "putCall": "CALL",
                      "symbol": "NEG_DTE",
                      "bid": 0.50,
                      "ask": 0.55,
                      "strikePrice": 600.0,
                      "daysToExpiration": -1.0
                    }
                  ]
                }
              },
              "putExpDateMap": {}
            }
        """.trimIndent()

        val dto = json.decodeFromString<OptionChainResponseDto>(raw0DteJson)
        val parsedMorning = parser.parse(dto, fetchedAtEpochMs = morningMs)
        assertEquals(1, parsedMorning.contracts.size)
        val c0 = parsedMorning.contracts.single()
        assertEquals(0, c0.dte)
        assertEquals(LocalDate.of(2026, 6, 10), c0.expirationDate)
        assertTrue(c0.greeksFromBlackScholesFallback)
        assertTrue(c0.iv.isFinite() && c0.iv > 0.05 && c0.iv < 1.0)
        assertTrue(c0.gamma.isFinite() && c0.gamma > 0.0)
        assertTrue(c0.delta.isFinite() && c0.delta in 0.45..0.55)
        assertTrue(c0.thetaPerDay.isFinite() && c0.thetaPerDay < 0.0)

        // Independent check: after 16:00 ET, timeYears floor prevents division-by-zero / NaN / Infinity
        val parsedAfter = parser.parse(dto, fetchedAtEpochMs = afterCloseMs)
        assertEquals(1, parsedAfter.contracts.size)
        val cAfter = parsedAfter.contracts.single()
        assertTrue(cAfter.iv.isFinite() && cAfter.iv > 0.0)
        assertTrue(cAfter.gamma.isFinite() && cAfter.gamma >= 0.0)
        assertTrue(cAfter.delta.isFinite() && cAfter.delta in 0.0..1.0)
    }
}
