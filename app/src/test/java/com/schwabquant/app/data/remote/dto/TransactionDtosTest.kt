package com.schwabquant.app.data.remote.dto

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TransactionDtosTest {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        explicitNulls = false
    }

    @Test
    fun parseSchwabTradeAndReceiveDeliverJson() {
        val payload = """
            [
              {
                "activityId": 9001001,
                "time": "2026-01-15T14:32:10.123+0000",
                "type": "TRADE",
                "status": "VALID",
                "subAccount": "MARGIN",
                "orderId": 7001001,
                "netAmount": -4650.67,
                "positionId": 33001,
                "transferItems": [
                  {
                    "instrument": {
                      "assetType": "OPTION",
                      "symbol": "IWM   280121C00220000",
                      "underlyingSymbol": "IWM",
                      "description": "IWM JAN 21 2028 220.00 CALL",
                      "putCall": "CALL",
                      "strikePrice": 220.0,
                      "expirationDate": "2028-01-21T05:00:00+0000",
                      "optionMultiplier": 100.0
                    },
                    "amount": 1.0,
                    "cost": -4650.0,
                    "price": 46.50,
                    "positionEffect": "OPENING"
                  },
                  {
                    "instrument": {
                      "assetType": "CURRENCY",
                      "symbol": "CURRENCY_USD"
                    },
                    "amount": -0.67,
                    "cost": -0.67,
                    "feeType": "COMMISSION"
                  }
                ]
              },
              {
                "activityId": 9001002,
                "time": "2026-02-20T15:00:00-0500",
                "type": "TRADE",
                "status": "VALID",
                "orderId": 7001002,
                "netAmount": 135.0,
                "transferItems": [
                  {
                    "instrument": {
                      "assetType": "OPTION",
                      "symbol": "IWM   260220C00260000",
                      "underlyingSymbol": "IWM",
                      "putCall": "CALL",
                      "strikePrice": "NaN",
                      "expirationDate": "2026-02-20T05:00:00+0000",
                      "optionMultiplier": "INF"
                    },
                    "amount": 1.0,
                    "cost": -40.0,
                    "price": 0.40,
                    "positionEffect": "CLOSING"
                  },
                  {
                    "instrument": {
                      "assetType": "OPTION",
                      "symbol": "IWM   260320C00265000",
                      "underlyingSymbol": "IWM",
                      "putCall": "CALL",
                      "strikePrice": 265.0,
                      "expirationDate": "2026-03-20T04:00:00+0000",
                      "optionMultiplier": 100
                    },
                    "amount": -1.0,
                    "cost": 175.0,
                    "price": 1.75,
                    "positionEffect": "OPENING"
                  },
                  {
                    "instrument": {
                      "assetType": "CURRENCY",
                      "symbol": "CURRENCY_USD"
                    },
                    "amount": -1.34,
                    "cost": -1.34,
                    "feeType": "OPT_REG_FEE"
                  }
                ]
              },
              {
                "activityId": 9001003,
                "time": "2026-03-20T21:00:00Z",
                "type": "RECEIVE_AND_DELIVER",
                "status": "VALID",
                "netAmount": "-INF",
                "transferItems": [
                  {
                    "instrument": {
                      "assetType": "OPTION",
                      "symbol": "IWM   260320C00265000",
                      "underlyingSymbol": "IWM",
                      "putCall": "CALL",
                      "strikePrice": 265.0,
                      "expirationDate": "2026-03-20T04:00:00+0000"
                    },
                    "amount": 1.0,
                    "cost": "Infinity",
                    "price": "-Infinity",
                    "positionEffect": "CLOSING"
                  },
                  {
                    "instrument": {
                      "assetType": "EQUITY",
                      "symbol": "IWM",
                      "underlyingSymbol": "IWM"
                    },
                    "amount": -100.0,
                    "cost": 26500.0,
                    "price": 265.0,
                    "positionEffect": "CLOSING"
                  }
                ]
              }
            ]
        """.trimIndent()

        val decoded = json.decodeFromString<List<TransactionDto>>(payload)
        assertEquals(3, decoded.size)

        // Large negative LEAPS debit must NOT be dropped (SchwabSafeDoubleSerializer drops <= -998.5)
        val leapsTx = decoded[0]
        assertEquals(9001001L, leapsTx.activityId)
        assertEquals(7001001L, leapsTx.orderId)
        assertEquals(-4650.67, leapsTx.netAmount)
        assertEquals(2, leapsTx.transferItems.size)
        assertEquals(-4650.0, leapsTx.transferItems[0].cost)
        assertEquals(46.50, leapsTx.transferItems[0].price)
        assertEquals(-0.67, leapsTx.transferItems[1].cost)
        assertEquals("COMMISSION", leapsTx.transferItems[1].feeType)

        // Multi-leg roll with "NaN" and "INF" mapped cleanly to null
        val rollTx = decoded[1]
        assertEquals(3, rollTx.transferItems.size)
        assertNull(rollTx.transferItems[0].instrument?.strikePrice)
        assertNull(rollTx.transferItems[0].instrument?.optionMultiplier)
        assertEquals(100.0, rollTx.transferItems[1].instrument?.optionMultiplier)
        assertEquals(-1.0, rollTx.transferItems[1].amount)

        // RECEIVE_AND_DELIVER with "-INF", "Infinity", "-Infinity" mapped cleanly to null
        val rdTx = decoded[2]
        assertNull(rdTx.netAmount)
        assertNotNull(rdTx.transferItems[0].instrument)
        assertNull(rdTx.transferItems[0].cost)
        assertNull(rdTx.transferItems[0].price)
        assertEquals(-100.0, rdTx.transferItems[1].amount)
    }

    @Test
    fun `SchwabTransactionDoubleSerializer preserves negative values and nulls non-finite literals`() {
        val sampleJson = """
            {
              "activityId": 1,
              "time": "2026-01-01T00:00:00Z",
              "type": "TRADE",
              "netAmount": -12345.67,
              "transferItems": [
                {
                  "amount": "-999.0",
                  "cost": "+INF",
                  "price": "",
                  "instrument": {
                    "strikePrice": "null",
                    "optionMultiplier": null
                  }
                }
              ]
            }
        """.trimIndent()

        val dto = json.decodeFromString<TransactionDto>(sampleJson)
        assertEquals(-12345.67, dto.netAmount)
        assertEquals(-999.0, dto.transferItems[0].amount)
        assertNull(dto.transferItems[0].cost)
        assertNull(dto.transferItems[0].price)
        assertNull(dto.transferItems[0].instrument?.strikePrice)
        assertNull(dto.transferItems[0].instrument?.optionMultiplier)

        val encoded = json.encodeToString(TransactionDto.serializer(), dto)
        val roundTripped = json.decodeFromString<TransactionDto>(encoded)
        assertEquals(-12345.67, roundTripped.netAmount)
        assertEquals(-999.0, roundTripped.transferItems[0].amount)
        assertNull(roundTripped.transferItems[0].cost)
    }
}
