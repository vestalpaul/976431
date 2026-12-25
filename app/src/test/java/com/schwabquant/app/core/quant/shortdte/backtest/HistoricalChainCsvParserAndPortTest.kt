package com.schwabquant.app.core.quant.shortdte.backtest

import com.schwabquant.app.core.quant.shortdte.ShortDteTradingCalendar
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalTime

class HistoricalChainCsvParserAndPortTest {

    private val parser = HistoricalChainCsvParser()

    @Test
    fun `streams rth_open_backtest CSV, filters DTE gt 14, solves missing Greeks, skips low-quality snapshots`() {
        val csv = buildString {
            appendLine("as_of_et,underlying,spot_price,option_symbol,expiration,right,strike,bid,ask,mid,iv,delta,gamma,theta,vega,open_interest,volume")
            // Valid snapshot at 09:40 ET: 2 valid quotes (0DTE & 2DTE) + 1 filtered >14 DTE
            appendLine("2026-06-10 09:40:00,SPY,580.0,,2026-06-10,P,580.0,1.20,1.24,1.22,,,,,2400,500")
            appendLine("2026-06-10 09:40:00,SPY,580.0,,2026-06-12,C,580.0,2.50,2.54,2.52,0.21,0.52,0.04,-0.15,0.20,3100,800")
            appendLine("2026-06-10 09:40:00,SPY,580.0,,2026-07-15,C,580.0,8.00,8.20,8.10,0.22,0.55,0.02,-0.08,0.40,1200,100")
            // Low-quality snapshot at 09:45 ET: 1 valid + 3 invalid quotes (25% < 50%)
            appendLine("2026-06-10 09:45:00,SPY,580.5,,2026-06-10,P,580.0,1.10,1.14,1.12,0.20,-0.45,0.05,-0.20,0.10,1000,100")
            appendLine("2026-06-10 09:45:00,SPY,580.5,,2026-06-10,P,579.0,0.0,0.0,0.0,,,,,0,0")
            appendLine("2026-06-10 09:45:00,SPY,580.5,,2026-06-10,P,578.0,0.0,0.0,0.0,,,,,0,0")
            appendLine("2026-06-10 09:45:00,SPY,580.5,,2026-06-10,P,577.0,0.0,0.0,0.0,,,,,0,0")
            // Next session rolls shard forward cleanly
            appendLine("2026-06-11 09:40:00,SPY,582.0,,2026-06-12,P,582.0,1.80,1.84,1.82,0.19,-0.48,0.05,-0.18,0.15,2000,300")
        }

        val shards = mutableListOf<PersistedHistoricalChainSessionShard>()
        val report = parser.parseStream(
            inputStream = ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)),
            sourceName = "SPY_chains.csv",
            onSessionShard = { shards.add(it) }
        )

        assertEquals(listOf("SPY"), report.symbolsImported)
        assertEquals(2, report.sessionsWritten)
        assertEquals(2, report.snapshotsWritten)
        assertEquals(1, report.snapshotsSkippedLowQuality)

        val day1 = shards.first { it.sessionDateIso == "2026-06-10" }
        assertEquals(1, day1.snapshots.size)
        val snap = day1.snapshots.first()
        assertEquals(2, snap.contracts.size, ">14 DTE contract must be filtered out")
        val solvedPut = snap.contracts.first { !it.isCall }
        assertEquals(21, solvedPut.symbol.length)
        assertTrue(solvedPut.iv > 0.05 && solvedPut.iv < 3.0)
        assertTrue(solvedPut.delta < 0.0 && solvedPut.gamma > 0.0)
    }

    @Test
    fun `rejects stream exceeding 150 MB cap without buffering payload in memory`() {
        val header = "as_of_et,underlying,spot_price,option_symbol,expiration,right,strike,bid,ask,mid,iv,delta,gamma,theta,vega,open_interest,volume\n"
            .toByteArray(StandardCharsets.UTF_8)
        val row = "2026-06-10 09:40:00,SPY,580.0,,2026-06-10,P,580.0,1.20,1.24,1.22,0.20,-0.5,0.05,-0.2,0.1,1000,100\n"
            .toByteArray(StandardCharsets.UTF_8)

        val giantStream = object : InputStream() {
            private var pos = 0L
            private val targetBytes = HistoricalChainCsvParser.MAX_IMPORT_STREAM_BYTES + 1024L * 1024L
            override fun read(): Int {
                if (pos >= targetBytes) return -1
                val b = if (pos < header.size) header[pos.toInt()] else row[((pos - header.size) % row.size).toInt()]
                pos++
                return b.toInt() and 0xFF
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= targetBytes) return -1
                val remaining = (targetBytes - pos).coerceAtMost(len.toLong()).toInt()
                for (i in 0 until remaining) {
                    val idx = pos + i
                    b[off + i] = if (idx < header.size) {
                        header[idx.toInt()]
                    } else {
                        row[((idx - header.size) % row.size).toInt()]
                    }
                }
                pos += remaining
                return remaining
            }
        }

        assertThrows(IllegalArgumentException::class.java) {
            parser.parseStream(giantStream, "giant_SPY_chains.csv") {}
        }
    }

    @Test
    fun `chain port strictly forbids future same-day snapshots and falls back cleanly on unimported dates`() {
        val date = LocalDate.of(2026, 6, 10)
        val tsFuture = ShortDteTradingCalendar.toEpochSeconds(date, LocalTime.of(10, 0))
        val tsEarly = ShortDteTradingCalendar.toEpochSeconds(date, LocalTime.of(9, 40))

        val shard = PersistedHistoricalChainSessionShard(
            symbol = "SPY",
            sessionDateIso = date.toString(),
            snapshots = listOf(
                PersistedHistoricalChainSnapshot(
                    asOfEpochSeconds = tsFuture,
                    spotPrice = 590.0,
                    contracts = listOf(
                        PersistedHistoricalChainContract(
                            symbol = "SPY   260611P00590000",
                            expirationIso = "2026-06-11",
                            isCall = false,
                            strike = 590.0,
                            bid = 1.50,
                            ask = 1.54,
                            mid = 1.52,
                            iv = 0.21,
                            delta = -0.49,
                            gamma = 0.05,
                            thetaPerDay = -0.20,
                            vegaPer1Pct = 0.15,
                            openInterest = 4000,
                            volume = 500
                        )
                    )
                )
            )
        )

        var loadCount = 0
        val port = ShortDteBacktestChainPort(
            chainMode = ShortDteBacktestChainMode.IMPORTED_WITH_SYNTHETIC_FALLBACK,
            shardLoader = { sym, d ->
                loadCount++
                if (sym == "SPY" && d == date.toString()) shard else null
            }
        )

        // Query BEFORE snapshot timestamp -> must NOT leak future snapshot!
        val earlyResolved = port.resolveChain(
            symbol = "SPY",
            executionSymbol = "SPY",
            asOfEpochSeconds = tsEarly,
            spot = 580.0,
            vixClose = 19.0
        )
        assertEquals(ShortDteChainSnapshotOrigin.CAUSAL_SYNTHETIC, earlyResolved.origin)

        // Query AT snapshot timestamp -> uses HISTORICAL_IMPORT from LRU cache (loadCount stays 1)
        val exactResolved = port.resolveChain(
            symbol = "SPY",
            executionSymbol = "SPY",
            asOfEpochSeconds = tsFuture,
            spot = 590.0,
            vixClose = 19.0
        )
        assertEquals(ShortDteChainSnapshotOrigin.HISTORICAL_IMPORT, exactResolved.origin)
        assertEquals(tsFuture, exactResolved.snapshotEpochSeconds)
        assertEquals(1, loadCount)

        // Query unimported date -> falls back cleanly to CAUSAL_SYNTHETIC
        val missingResolved = port.resolveChain(
            symbol = "SPY",
            executionSymbol = "SPY",
            asOfEpochSeconds = ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 12), LocalTime.of(10, 0)),
            spot = 582.0,
            vixClose = 19.0
        )
        assertEquals(ShortDteChainSnapshotOrigin.CAUSAL_SYNTHETIC, missingResolved.origin)
    }

    @Test
    fun `rejects single-object JSON shard with path traversal sessionDateIso and emits zero shards`() {
        val maliciousJson = """{"schemaVersion":1,"symbol":"SPY","sessionDateIso":"../../short_dte_runtime","sourceFileName":"evil.json","snapshots":[{"asOfEpochSeconds":${ShortDteTradingCalendar.toEpochSeconds(LocalDate.of(2026, 6, 10), LocalTime.of(10, 0))},"spotPrice":580.0,"contracts":[{"symbol":"SPY   260611P00580000","expirationIso":"2026-06-11","isCall":false,"strike":580.0,"bid":1.50,"ask":1.54,"mid":1.52,"iv":0.21,"delta":-0.49,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":4000,"volume":500}]}]}"""

        val shards = mutableListOf<PersistedHistoricalChainSessionShard>()
        assertThrows(IllegalArgumentException::class.java) {
            parser.parseStream(
                inputStream = ByteArrayInputStream(maliciousJson.toByteArray(StandardCharsets.UTF_8)),
                sourceName = "evil.json",
                onSessionShard = { shards.add(it) }
            )
        }
        assertTrue(shards.isEmpty())
    }

    @Test
    fun `rejects single-line no-newline JSON stream exceeding MAX_SINGLE_JSON_SHARD_CHARS`() {
        val prefix = "{\"snapshots\":[".toByteArray(StandardCharsets.UTF_8)
        val targetChars = HistoricalChainCsvParser.MAX_SINGLE_JSON_SHARD_CHARS + 16
        val bombStream = object : InputStream() {
            private var pos = 0
            override fun read(): Int {
                if (pos >= targetChars) return -1
                val b = if (pos < prefix.size) prefix[pos].toInt() and 0xFF else ' '.code
                pos++
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (pos >= targetChars) return -1
                val count = (targetChars - pos).coerceAtMost(len)
                for (i in 0 until count) {
                    val idx = pos + i
                    b[off + i] = if (idx < prefix.size) prefix[idx] else ' '.code.toByte()
                }
                pos += count
                return count
            }
        }

        assertThrows(IllegalArgumentException::class.java) {
            parser.parseStream(bombStream, "bomb.json") {}
        }
    }

    @Test
    fun `enforces ET session date match and MIN_VALID_QUOTE_RATIO on single-object JSON shards`() {
        val sessionDate = LocalDate.of(2026, 6, 10)
        val tsValid = ShortDteTradingCalendar.toEpochSeconds(sessionDate, LocalTime.of(10, 0))
        val tsWrongDate = ShortDteTradingCalendar.toEpochSeconds(sessionDate.plusDays(1), LocalTime.of(10, 0))
        val tsLowQuality = ShortDteTradingCalendar.toEpochSeconds(sessionDate, LocalTime.of(10, 5))

        val shardJson = """{"schemaVersion":1,"symbol":"SPY","sessionDateIso":"2026-06-10","sourceFileName":"spy_shard.json","snapshots":[{"asOfEpochSeconds":$tsValid,"spotPrice":580.0,"contracts":[{"symbol":"SPY   260611P00580000","expirationIso":"2026-06-11","isCall":false,"strike":580.0,"bid":1.50,"ask":1.54,"mid":1.52,"iv":0.21,"delta":-0.49,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":4000,"volume":500}]},{"asOfEpochSeconds":$tsWrongDate,"spotPrice":581.0,"contracts":[{"symbol":"SPY   260611P00580000","expirationIso":"2026-06-11","isCall":false,"strike":580.0,"bid":1.40,"ask":1.44,"mid":1.42,"iv":0.21,"delta":-0.48,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":4000,"volume":500}]},{"asOfEpochSeconds":$tsLowQuality,"spotPrice":580.2,"contracts":[{"symbol":"SPY   260611P00580000","expirationIso":"2026-06-11","isCall":false,"strike":580.0,"bid":1.50,"ask":1.54,"mid":1.52,"iv":0.21,"delta":-0.49,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":4000,"volume":500},{"symbol":"SPY   260611P00579000","expirationIso":"2026-06-11","isCall":false,"strike":579.0,"bid":0.0,"ask":0.0,"mid":0.0,"iv":0.21,"delta":-0.40,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":1000,"volume":0},{"symbol":"SPY   260611P00578000","expirationIso":"2026-06-11","isCall":false,"strike":578.0,"bid":1.00,"ask":1.10,"mid":1.50,"iv":0.21,"delta":-0.35,"gamma":0.05,"thetaPerDay":-0.20,"vegaPer1Pct":0.15,"openInterest":1000,"volume":10}]}]}"""

        val shards = mutableListOf<PersistedHistoricalChainSessionShard>()
        val report = parser.parseStream(
            inputStream = ByteArrayInputStream(shardJson.toByteArray(StandardCharsets.UTF_8)),
            sourceName = "spy_shard.json",
            onSessionShard = { shards.add(it) }
        )

        assertEquals(1, report.sessionsWritten)
        assertEquals(1, report.snapshotsWritten)
        assertEquals(2, report.snapshotsSkippedLowQuality)
        assertEquals(1, shards.size)
        assertEquals(1, shards.single().snapshots.size)
        assertEquals(tsValid, shards.single().snapshots.single().asOfEpochSeconds)
    }

    @Test
    fun `formats punctuated CSV underlying BRK_B without option_symbol into 21-char OCC symbol`() {
        val csv = buildString {
            appendLine("as_of_et,underlying,spot_price,option_symbol,expiration,right,strike,bid,ask,mid,iv,delta,gamma,theta,vega,open_interest,volume")
            appendLine("2026-06-10 09:45:00,BRK.B,450.0,,2026-06-12,C,450.0,3.10,3.20,3.15,0.22,0.51,0.03,-0.14,0.25,1500,300")
        }

        val shards = mutableListOf<PersistedHistoricalChainSessionShard>()
        val report = parser.parseStream(
            inputStream = ByteArrayInputStream(csv.toByteArray(StandardCharsets.UTF_8)),
            sourceName = "BRKB_chains.csv",
            onSessionShard = { shards.add(it) }
        )

        assertEquals(1, report.sessionsWritten)
        val occ = shards.single().snapshots.single().contracts.single().symbol
        assertEquals(21, occ.length)
        assertEquals("BRKB  260612C00450000", occ)
    }
}
