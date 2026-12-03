package com.schwabquant.app.core.quant.analyzer

import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.FundamentalSummary
import com.schwabquant.app.domain.model.MarketDataOrigin
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.domain.model.StockAnalyzerReport
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Pure-JVM orchestrator combining 2-year support/resistance + squeeze detection,
 * deterministic Bottom/Top ladder state machine, and mode-isolated position invalidation.
 */
@Singleton
class StockAnalyzerEngine @Inject constructor(
    private val zoneDetector: SupportResistanceZoneDetector,
    private val ladderStateMachine: LadderStateMachine
) {

    fun analyze(
        symbol: String,
        origin: MarketDataOrigin,
        bars: List<LadderBarInput>,
        fundamentals: FundamentalSummary?,
        positions: List<Position>,
        executionMode: ExecutionMode,
        ladderOdds: LadderOddsTable,
        computedAtEpochMs: Long
    ): StockAnalyzerReport {
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val sortedBars = bars.sortedBy { it.isoDate }
        val lastBar = sortedBars.lastOrNull()
        val currentClose = lastBar?.close?.takeIf { it.isFinite() && it > 0.0 } ?: 0.0
        val asOfDate = lastBar?.isoDate.orEmpty()
        val isProvisional = lastBar?.isProvisionalIntraday == true

        val settledBars = sortedBars.filter { !it.isProvisionalIntraday }
        val zoneBars = settledBars.map { bar ->
            ZoneBarInput(
                isoDate = bar.isoDate,
                open = bar.open,
                high = bar.high,
                low = bar.low,
                close = bar.close,
                volume = bar.volume
            )
        }
        val zones = zoneDetector.detect(
            bars = zoneBars,
            liveSpotPrice = currentClose.takeIf { it > 0.0 }
        )
        val ladder = ladderStateMachine.analyze(sortedBars)

        val positionInvalidation = computePositionInvalidationForReport(
            symbol = displaySym,
            currentClose = currentClose,
            bottomLadder = ladder.bottomLadder,
            positions = positions,
            executionMode = executionMode
        )

        return StockAnalyzerReport(
            symbol = displaySym,
            origin = origin,
            currentClose = currentClose,
            isProvisionalIntraday = isProvisional,
            asOfDate = asOfDate,
            computedAtEpochMs = computedAtEpochMs,
            zones = zones,
            ladder = ladder,
            fundamentals = fundamentals,
            positionInvalidation = positionInvalidation,
            ladderOdds = ladderOdds
        )
    }

    fun recomputePositionInvalidation(
        report: StockAnalyzerReport,
        positions: List<Position>,
        executionMode: ExecutionMode
    ): PositionInvalidationMetrics? = computePositionInvalidationForReport(
        symbol = report.symbol,
        currentClose = report.currentClose,
        bottomLadder = report.ladder.bottomLadder,
        positions = positions,
        executionMode = executionMode
    )

    private fun computePositionInvalidationForReport(
        symbol: String,
        currentClose: Double,
        bottomLadder: BottomLadderState?,
        positions: List<Position>,
        executionMode: ExecutionMode
    ): PositionInvalidationMetrics? {
        if (bottomLadder == null || !bottomLadder.isActive) return null
        val displaySym = SchwabSymbolNormalizer.toDisplaySymbol(symbol)
        val equityPos = positions.firstOrNull { pos ->
            SchwabSymbolNormalizer.toDisplaySymbol(pos.underlyingSymbol).equals(displaySym, ignoreCase = true) &&
                pos.category == AssetCategory.EQUITY &&
                (executionMode == ExecutionMode.SHADOW || !pos.isShadowPosition)
        } ?: return null

        val shares = equityPos.quantity.toDouble()
        val avgCost = equityPos.averageCost.toDouble()
        if (!shares.isFinite() || !avgCost.isFinite() || abs(shares) <= 0.0 || shares <= 0.0) {
            return null
        }

        return ladderStateMachine.computePositionInvalidation(
            shares = shares,
            avgCost = avgCost,
            currentPrice = currentClose,
            pullbackLow = bottomLadder.pullbackLow
        )
    }
}
