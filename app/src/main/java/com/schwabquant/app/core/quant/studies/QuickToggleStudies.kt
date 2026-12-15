package com.schwabquant.app.core.quant.studies

enum class QuickToggleRsiMode(
    val label: String,
    val period: Int,
    val overbought: Int,
    val oversold: Int
) {
    OFF("RSI Off", 0, 70, 30),
    RSI_14("RSI(14)", 14, 70, 30),
    RSI_2("RSI(2)", 2, 90, 10)
}

data class QuickToggleStudiesConfig(
    val ema9: Boolean = true,
    val ema21: Boolean = true,
    val sma50: Boolean = false,
    val sma200: Boolean = false,
    val rma: Boolean = false,
    val vwap: Boolean = true,
    val rsiMode: QuickToggleRsiMode = QuickToggleRsiMode.RSI_14,
    val rsiAccentColorHex: String = "#58A6FF"
)
