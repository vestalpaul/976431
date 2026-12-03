package com.schwabquant.app.domain.model

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.analyzer.LadderAnalysisOutput
import com.schwabquant.app.core.quant.analyzer.LadderOddsTable
import com.schwabquant.app.core.quant.analyzer.PositionInvalidationMetrics
import com.schwabquant.app.core.quant.analyzer.ZoneDetectionResult

enum class MarketDataOrigin {
    NONE,
    LIVE,
    DEMO
}

data class TwoYearBarsResult(
    val symbol: String,
    val bars: List<ChartCandle>,
    val origin: MarketDataOrigin,
    val tradingDateIso: String
)

data class FundamentalSummary(
    val marketCap: Double?,
    val peRatio: Double?,
    val divYieldPct: Double?,
    val week52High: Double?,
    val week52Low: Double?,
    val sector: String?
)

data class StockAnalyzerReport(
    val symbol: String,
    val origin: MarketDataOrigin,
    val currentClose: Double,
    val isProvisionalIntraday: Boolean,
    val asOfDate: String,
    val computedAtEpochMs: Long,
    val zones: ZoneDetectionResult,
    val ladder: LadderAnalysisOutput,
    val fundamentals: FundamentalSummary?,
    val positionInvalidation: PositionInvalidationMetrics?,
    val ladderOdds: LadderOddsTable
)
