package com.schwabquant.app.presentation.market.signals

import com.schwabquant.app.core.quant.analyzer.DailyRawIndicatorRow
import java.util.Locale

/**
 * Pure-JVM CSV serializer for 2-year daily OHLCV + indicator raw data export.
 * Guards numeric outputs with `.isFinite()` and sanitizes text cells against spreadsheet formula injection.
 */
object RawDataCsvFormatter {

    const val CSV_HEADER =
        "Date,Open,High,Low,Close,Volume,EMA8,SMA10,SMA20,SMA50,SMA200,RSI14,MACD,MACD_Signal,MACD_Hist,Vol_SMA20"

    fun format(rows: List<DailyRawIndicatorRow>): String {
        val sb = StringBuilder(rows.size * 110 + CSV_HEADER.length + 2)
        sb.append(CSV_HEADER).append('\n')
        for (row in rows) {
            sb.append(sanitizeTextCell(row.isoDate)).append(',')
            sb.append(formatNum(row.open, decimals = 4)).append(',')
            sb.append(formatNum(row.high, decimals = 4)).append(',')
            sb.append(formatNum(row.low, decimals = 4)).append(',')
            sb.append(formatNum(row.close, decimals = 4)).append(',')
            sb.append(row.volume.coerceAtLeast(0L)).append(',')
            sb.append(formatNum(row.ema8, decimals = 4)).append(',')
            sb.append(formatNum(row.sma10, decimals = 4)).append(',')
            sb.append(formatNum(row.sma20, decimals = 4)).append(',')
            sb.append(formatNum(row.sma50, decimals = 4)).append(',')
            sb.append(formatNum(row.sma200, decimals = 4)).append(',')
            sb.append(formatNum(row.rsi14, decimals = 2)).append(',')
            sb.append(formatNum(row.macdLine, decimals = 4)).append(',')
            sb.append(formatNum(row.macdSignal, decimals = 4)).append(',')
            sb.append(formatNum(row.macdHistogram, decimals = 4)).append(',')
            sb.append(formatNum(row.volSma20, decimals = 0)).append('\n')
        }
        return sb.toString()
    }

    fun suggestedFileName(symbol: String, asOfDate: String?): String {
        val cleanSym = symbol.trim().uppercase(Locale.US)
            .replace(Regex("[^A-Z0-9._-]"), "_")
            .ifEmpty { "TICKER" }
        val cleanDate = asOfDate?.trim().orEmpty()
            .replace(Regex("[^0-9-]"), "")
            .ifEmpty { "2y" }
        return "${cleanSym}_signals_${cleanDate}.csv"
    }

    private fun formatNum(value: Double?, decimals: Int): String {
        if (value == null || !value.isFinite()) return ""
        return String.format(Locale.US, "%.${decimals}f", value)
    }

    private fun sanitizeTextCell(raw: String): String {
        val trimmed = raw.trim()
        val formulaSafe = if (trimmed.isNotEmpty() && trimmed[0] in FORMULA_TRIGGER_CHARS) {
            "'$trimmed"
        } else {
            trimmed
        }
        val needsQuoting = formulaSafe.any { it == ',' || it == '"' || it == '\n' || it == '\r' }
        return if (needsQuoting) {
            "\"${formulaSafe.replace("\"", "\"\"")}\""
        } else {
            formulaSafe
        }
    }

    private val FORMULA_TRIGGER_CHARS = charArrayOf('=', '+', '-', '@', '\t', '\r')
}
