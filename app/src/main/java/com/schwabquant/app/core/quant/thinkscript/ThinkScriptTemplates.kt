package com.schwabquant.app.core.quant.thinkscript

data class ThinkScriptTemplate(
    val id: String,
    val name: String,
    val description: String,
    val sourceCode: String
)

object ThinkScriptTemplates {
    val ALL: List<ThinkScriptTemplate> = listOf(
        ThinkScriptTemplate(
            id = "ema_ribbon_cloud",
            name = "EMA Ribbon Cloud",
            description = "Fast/slow exponential moving average ribbon with bullish/bearish cloud and status label.",
            sourceCode = """
                declare upper;
                input fastLen = 9;
                input slowLen = 21;
                plot Fast = ExpAverage(close, fastLen);
                plot Slow = ExpAverage(close, slowLen);
                AddCloud(Fast, Slow, Color.GREEN, Color.RED);
                AddLabel(yes, "EMA " + fastLen + "/" + slowLen, if Fast >= Slow then Color.GREEN else Color.RED);
            """.trimIndent()
        ),
        ThinkScriptTemplate(
            id = "momentum_histogram",
            name = "Momentum Histogram",
            description = "MACD-style momentum histogram in lower pane with zero baseline.",
            sourceCode = """
                declare lower;
                input fastLen = 12;
                input slowLen = 26;
                input sigLen = 9;
                def macd = ExpAverage(close, fastLen) - ExpAverage(close, slowLen);
                def sig = ExpAverage(macd, sigLen);
                plot Hist = macd - sig;
                Hist.SetPaintingStrategy(PaintingStrategy.HISTOGRAM);
                plot Zero = 0;
            """.trimIndent()
        ),
        ThinkScriptTemplate(
            id = "dual_wilder_rma_trend",
            name = "Dual Wilder RMA Trend",
            description = "Recursive CompoundValue-seeded fast/slow Wilder RMAs with cyan/orange trend cloud.",
            sourceCode = """
                declare upper;
                input fastLen = 14;
                input slowLen = 50;
                rec rmaFast = CompoundValue(1, (rmaFast[1] * (fastLen - 1) + close) / fastLen, close);
                rec rmaSlow = CompoundValue(1, (rmaSlow[1] * (slowLen - 1) + close) / slowLen, close);
                plot FastRMA = rmaFast;
                plot SlowRMA = rmaSlow;
                AddCloud(FastRMA, SlowRMA, Color.CYAN, Color.ORANGE);
            """.trimIndent()
        )
    )
}
