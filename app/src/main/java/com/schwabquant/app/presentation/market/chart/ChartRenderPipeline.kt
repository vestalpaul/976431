package com.schwabquant.app.presentation.market.chart

import com.schwabquant.app.core.quant.ChartCandle
import com.schwabquant.app.core.quant.ChartTimeframe
import com.schwabquant.app.core.quant.ChartTimeframeMapper
import com.schwabquant.app.core.quant.ChartTimezoneCatalog
import com.schwabquant.app.core.quant.ChartTimezoneOption
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlayBuilder
import com.schwabquant.app.core.quant.analyzer.AnalyzerChartOverlaysPayload
import com.schwabquant.app.core.quant.chandelier.ChandelierAnchorMode
import com.schwabquant.app.core.quant.chandelier.ChandelierBar
import com.schwabquant.app.core.quant.chandelier.ChandelierConfig
import com.schwabquant.app.core.quant.chandelier.ChandelierEvent
import com.schwabquant.app.core.quant.chandelier.ChandelierExitEngine
import com.schwabquant.app.core.quant.chandelier.ChandelierPhase
import com.schwabquant.app.core.quant.chandelier.ChandelierTickRounder
import com.schwabquant.app.core.quant.chandelier.PositionSide
import com.schwabquant.app.core.quant.studies.ComputedStudyOutput
import com.schwabquant.app.core.quant.studies.StudyBarInput
import com.schwabquant.app.core.quant.studies.StudyInstance
import com.schwabquant.app.core.quant.studies.StudyLineStyle
import com.schwabquant.app.core.quant.studies.StudyPane
import com.schwabquant.app.core.quant.studies.StudyPoint
import com.schwabquant.app.core.quant.studies.StudySeriesOutput
import com.schwabquant.app.core.quant.studies.StudyType
import com.schwabquant.app.core.quant.studies.ToSStudyCatalog
import com.schwabquant.app.core.quant.studies.ToSStudyEngine
import com.schwabquant.app.core.quant.thinkscript.ComputedCustomThinkScriptOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCloudOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptCurveStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptEvalResult
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptLimits
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptOrderSide
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPaintingStrategy
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlacement
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotOutput
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptPlotStyle
import com.schwabquant.app.core.quant.thinkscript.ThinkScriptSanitizer
import com.schwabquant.app.domain.model.AssetCategory
import com.schwabquant.app.domain.model.ChartStrategyOverlayLine
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.model.Position
import com.schwabquant.app.presentation.theme.AppThemeType
import kotlinx.serialization.builtins.ListSerializer
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

data class ChartRenderRequest(
    val candles: List<ChartCandle>,
    val timeframe: ChartTimeframe,
    val themeType: AppThemeType,
    val chartTimezone: ChartTimezoneOption,
    val overlayToggles: ChartOverlayToggles,
    val activeStudies: List<StudyInstance>,
    val customStudies: List<ComputedCustomThinkScriptOutput> = emptyList(),
    val analyzerOverlays: AnalyzerChartOverlaysPayload? = null,
    val baseOverlayPriceLines: List<JsPriceLine> = emptyList(),
    val previewStrategyLines: List<ChartStrategyOverlayLine> = emptyList(),
    val executionMode: ExecutionMode = ExecutionMode.SHADOW,
    val accountHash: String? = null,
    val positions: List<Position> = emptyList(),
    val chandelierAnchorMode: ChandelierAnchorMode = ChandelierAnchorMode.HIGHEST_CLOSE,
    val crosshair: CrosshairTelemetry = CrosshairTelemetry(),
    val fitContent: Boolean = true,
    val latestLiveBar: ChartCandle? = null,
    val rebuildChartData: Boolean = true,
    val existingMinEpochSeconds: Long? = null,
    val precomputedChandelier: ChandelierTelemetryUiModel? = null,
    val computeChandelier: Boolean = true
)

data class ChartRenderSnapshot(
    val themePayload: ChartThemePayload,
    val chartDataJson: String?,
    val studiesPayloadJson: String?,
    val analyzerOverlaysJson: String?,
    val minEpochSeconds: Long?,
    val computedStudies: List<ComputedStudyOutput>,
    val skippedLowerCustomStudyNames: List<String>,
    val chandelierTelemetry: ChandelierTelemetryUiModel?,
    val combinedPriceLines: List<JsPriceLine>,
    val chartLegend: ChartLegendSnapshot,
    val liveBarUpdate: JsLiveBarUpdate?
)

data class CrosshairLegendRequest(
    val candles: List<ChartCandle>,
    val timeframe: ChartTimeframe,
    val chartTimezone: ChartTimezoneOption,
    val overlayToggles: ChartOverlayToggles,
    val computedStudies: List<ComputedStudyOutput>,
    val computedCustomStudies: List<ComputedCustomThinkScriptOutput> = emptyList(),
    val analyzerOverlays: AnalyzerChartOverlaysPayload? = null,
    val baseOverlayPriceLines: List<JsPriceLine> = emptyList(),
    val crosshair: CrosshairTelemetry
)

@Singleton
class ChartRenderPipeline @Inject constructor(
    private val toSStudyEngine: ToSStudyEngine
) {
    constructor() : this(ToSStudyEngine())

    fun render(request: ChartRenderRequest): ChartRenderSnapshot {
        val themePayload = themePayloadFor(request.themeType)
        val analyzerOverlaysJson = serializeAnalyzerOverlays(request.analyzerOverlays)
        val liveBarUpdate = request.latestLiveBar?.let { buildLiveBarUpdate(it, themePayload) }

        if (request.candles.isEmpty()) {
            val emptyLegend = renderLegendForCrosshair(
                CrosshairLegendRequest(
                    candles = emptyList(),
                    timeframe = request.timeframe,
                    chartTimezone = request.chartTimezone,
                    overlayToggles = request.overlayToggles,
                    computedStudies = emptyList(),
                    computedCustomStudies = emptyList(),
                    analyzerOverlays = request.analyzerOverlays,
                    baseOverlayPriceLines = request.baseOverlayPriceLines,
                    crosshair = request.crosshair
                )
            )
            val chandelier = if (request.computeChandelier) null else request.precomputedChandelier
            val combinedPriceLines = buildCombinedPriceLines(
                baseLines = request.baseOverlayPriceLines,
                analyzerOverlays = request.analyzerOverlays,
                previewStrategyLines = request.previewStrategyLines,
                chandelierTelemetry = chandelier,
                showChandelierStop = request.overlayToggles.showChandelierStop
            )
            return ChartRenderSnapshot(
                themePayload = themePayload,
                chartDataJson = null,
                studiesPayloadJson = null,
                analyzerOverlaysJson = analyzerOverlaysJson,
                minEpochSeconds = null,
                computedStudies = emptyList(),
                skippedLowerCustomStudyNames = emptyList(),
                chandelierTelemetry = chandelier,
                combinedPriceLines = combinedPriceLines,
                chartLegend = emptyLegend,
                liveBarUpdate = liveBarUpdate
            )
        }

        val barTimestamps = request.candles.map { it.epochSeconds }
        val customLowerPaneCount = countRenderableCustomLowerPanes(
            customStudies = request.customStudies,
            barTimestamps = barTimestamps
        )
        val mergedStudies = ToSStudyCatalog.mergeWithQuickToggles(
            activeStudies = request.activeStudies,
            quickToggles = request.overlayToggles.toQuickToggleConfig(themePayload.accentColor),
            maxLowerPanes = MAX_LOWER_PANES,
            customLowerPaneCount = customLowerPaneCount
        )
        val studyBars = toStudyBarInputs(
            candles = request.candles,
            isIntraday = request.timeframe.isIntraday,
            zoneId = ChartTimeframeMapper.NEW_YORK_ZONE
        )
        val computedStudies = toSStudyEngine.computeAll(
            bars = studyBars,
            studies = mergedStudies,
            isIntradayTimeframe = request.timeframe.isIntraday,
            zoneId = ChartTimeframeMapper.NEW_YORK_ZONE
        )

        val (chartDataJson, initialMinEpoch) = if (request.rebuildChartData) {
            val serializedChart = buildSerializedChartData(
                candles = request.candles,
                timeframe = request.timeframe,
                theme = themePayload,
                fitContent = request.fitContent,
                initialVisibleBars = ChartTimeframeMapper.initialVisibleBars(request.timeframe)
            )
            serializedChart.json to serializedChart.minEpochSeconds
        } else {
            null to request.existingMinEpochSeconds
        }

        val studiesResult = buildSerializedStudiesWithMeta(
            computedStudies = computedStudies,
            customStudies = request.customStudies,
            barTimestamps = barTimestamps,
            minEpochSeconds = initialMinEpoch
        )
        val finalMinEpoch = if (studiesResult.trimmed) {
            val payloadMin = studiesResult.earliestRemainingEpoch
            when {
                initialMinEpoch != null && payloadMin != null -> maxOf(initialMinEpoch, payloadMin)
                payloadMin != null -> payloadMin
                else -> initialMinEpoch
            }
        } else {
            initialMinEpoch
        }

        val chandelierTelemetry = if (request.computeChandelier) {
            computeChandelierTelemetry(
                candles = request.candles,
                timeframe = request.timeframe,
                executionMode = request.executionMode,
                accountHash = request.accountHash,
                positions = request.positions,
                anchorMode = request.chandelierAnchorMode
            )
        } else {
            request.precomputedChandelier
        }

        val combinedPriceLines = buildCombinedPriceLines(
            baseLines = request.baseOverlayPriceLines,
            analyzerOverlays = request.analyzerOverlays,
            previewStrategyLines = request.previewStrategyLines,
            chandelierTelemetry = chandelierTelemetry,
            showChandelierStop = request.overlayToggles.showChandelierStop
        )

        val chartLegend = renderLegendForCrosshair(
            CrosshairLegendRequest(
                candles = request.candles,
                timeframe = request.timeframe,
                chartTimezone = request.chartTimezone,
                overlayToggles = request.overlayToggles,
                computedStudies = computedStudies,
                computedCustomStudies = request.customStudies,
                analyzerOverlays = request.analyzerOverlays,
                baseOverlayPriceLines = request.baseOverlayPriceLines,
                crosshair = request.crosshair
            )
        )

        return ChartRenderSnapshot(
            themePayload = themePayload,
            chartDataJson = chartDataJson,
            studiesPayloadJson = studiesResult.json,
            analyzerOverlaysJson = analyzerOverlaysJson,
            minEpochSeconds = finalMinEpoch,
            computedStudies = computedStudies,
            skippedLowerCustomStudyNames = studiesResult.skippedLowerCustomStudyNames,
            chandelierTelemetry = chandelierTelemetry,
            combinedPriceLines = combinedPriceLines,
            chartLegend = chartLegend,
            liveBarUpdate = liveBarUpdate
        )
    }

    fun renderLegendForCrosshair(request: CrosshairLegendRequest): ChartLegendSnapshot {
        val toggles = request.overlayToggles
        val isIntraday = request.timeframe.isIntraday
        val hovering = request.crosshair.active && request.crosshair.epochSeconds != null
        val hoveredEpoch = if (hovering) request.crosshair.epochSeconds else null
        val hoveredCandle = hoveredEpoch?.let { findCandleByEpoch(request.candles, it) }
        val activeBar = hoveredCandle ?: request.candles.lastOrNull()
        val displayEpoch = hoveredEpoch ?: activeBar?.epochSeconds

        val open = (if (hovering) request.crosshair.open ?: hoveredCandle?.open else activeBar?.open)
            ?.takeIf { it.isFinite() }
        val high = (if (hovering) request.crosshair.high ?: hoveredCandle?.high else activeBar?.high)
            ?.takeIf { it.isFinite() }
        val low = (if (hovering) request.crosshair.low ?: hoveredCandle?.low else activeBar?.low)
            ?.takeIf { it.isFinite() }
        val close = (if (hovering) request.crosshair.close ?: hoveredCandle?.close else activeBar?.close)
            ?.takeIf { it.isFinite() }
        val volume = if (hovering) request.crosshair.volume ?: hoveredCandle?.volume else activeBar?.volume
        val timestampLabel = displayEpoch?.let {
            formatLegendTimestamp(
                epochSeconds = it,
                isIntraday = isIntraday,
                zoneId = ChartTimezoneCatalog.resolveZoneId(request.chartTimezone.ianaId)
            )
        }

        val items = mutableListOf<ChartLegendItem>()
        val studyById = request.computedStudies.associateBy { it.instanceId }

        // 1. Canonical Quick-Toggle Upper Studies (preserving exact legacy legend order/keys/colors)
        addQuickPriceLegendItem(items, toggles.ema9, studyById[QUICK_EMA9_ID], "line", "ema9", "EMA9", "#38BDF8", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.ema21, studyById[QUICK_EMA21_ID], "line", "ema21", "EMA21", "#F59E0B", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.sma50, studyById[QUICK_SMA50_ID], "line", "sma50", "SMA50", "#A78BFA", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.sma200, studyById[QUICK_SMA200_ID], "line", "sma200", "SMA200", "#EC4899", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.rma, studyById[QUICK_RMA9_ID], "line", "rma9", "RMA9", "#2DD4BF", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.rma, studyById[QUICK_RMA21_ID], "line", "rma21", "RMA21", "#FB7185", hovering, hoveredEpoch)
        addQuickPriceLegendItem(items, toggles.vwap && isIntraday, studyById[QUICK_VWAP_ID], "vwap", "vwap", "VWAP", "#FBBF24", hovering, hoveredEpoch)

        // 2. Canonical Quick-Toggle RSI
        if (toggles.rsiMode != RsiPaneMode.OFF) {
            val rsiStudy = studyById["$QUICK_RSI_PREFIX${toggles.rsiMode.name}"]
            if (rsiStudy != null && !rsiStudy.intradayOnlySkipped) {
                val rsiSeries = rsiStudy.series.firstOrNull { it.plotKey == "rsi" }
                    ?: rsiStudy.series.firstOrNull()
                val pt = rsiSeries?.let { s ->
                    if (hovering && hoveredEpoch != null) findStudyPointAt(s.points, hoveredEpoch) else s.points.lastOrNull()
                }
                val rsiVal = pt?.value
                if (rsiVal != null && rsiVal.isFinite() && rsiVal in 0.0..100.0) {
                    items += ChartLegendItem(
                        key = "rsi",
                        label = toggles.rsiMode.label.ifBlank { "RSI(14)" },
                        formattedValue = String.format(Locale.US, "%.1f", rsiVal),
                        colorHex = rsiSeries.colorHex.ifBlank { "#58A6FF" }
                    )
                }
            }
        }

        // 3. Analyzer AVWAP
        if (toggles.showAnalyzerAvwap) {
            val avwapLevels = resolveAvwapLevelsForLegend(
                analyzerOverlays = request.analyzerOverlays,
                isIntraday = isIntraday,
                hovering = hovering,
                hoveredEpoch = hoveredEpoch
            )
            avwapLevels.forEachIndexed { idx, (rawKey, value) ->
                if (value.isFinite() && value > 0.0) {
                    items += ChartLegendItem(
                        key = "avwap_$idx",
                        label = normalizeAvwapLabel(rawKey),
                        formattedValue = formatPrice(value),
                        colorHex = AVWAP_PALETTE[idx % AVWAP_PALETTE.size]
                    )
                }
            }
        }

        // 4. Analyzer Invalidation & Position Avg Cost Levels
        if (toggles.showAnalyzerLevels) {
            val keyLevels = request.analyzerOverlays?.keyLevels.orEmpty()
            val wrongIfLine = keyLevels.firstOrNull { it.style == AnalyzerChartOverlayBuilder.STYLE_WRONG_IF }
            val structuralLowLine = keyLevels.firstOrNull { it.style == AnalyzerChartOverlayBuilder.STYLE_STRUCTURAL_LOW }
            val wrongIfPrice = wrongIfLine?.price ?: structuralLowLine?.price
            val wrongIfLabel = when {
                wrongIfLine != null -> "Wrong If"
                structuralLowLine != null -> "Swing Low"
                else -> "Wrong If"
            }
            val wrongIfColor = if (wrongIfLabel.equals("Swing Low", ignoreCase = true)) {
                "#F59E0B"
            } else {
                "#FF5252"
            }
            addPriceLegendItem(items, true, "wrong_if", wrongIfLabel, wrongIfPrice, wrongIfColor)

            val positionAvgCost = keyLevels.firstOrNull {
                it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST
            }?.price ?: request.baseOverlayPriceLines.firstOrNull { it.title == "AVG" }?.price
            addPriceLegendItem(items, true, "avg_cost", "Avg Cost", positionAvgCost, "#58A6FF")
        }

        // 5. Non-Quick ToS Studies & Custom ThinkScript Studies (key-deduplicated)
        val seenKeys = items.mapTo(HashSet(items.size + 16)) { it.key }
        val nonQuickStudies = request.computedStudies.filter { !it.instanceId.startsWith(QUICK_STUDY_PREFIX) }
        val extraStudyItems = buildNonQuickStudyLegendItems(
            computedStudies = nonQuickStudies,
            computedCustomStudies = request.computedCustomStudies,
            candles = request.candles,
            hovering = hovering,
            hoveredEpoch = hoveredEpoch
        )
        for (studyItem in extraStudyItems) {
            if (studyItem.label.isNotBlank() &&
                studyItem.formattedValue.isNotBlank() &&
                seenKeys.add(studyItem.key)
            ) {
                items += studyItem
            }
        }

        return ChartLegendSnapshot(
            timestampLabel = timestampLabel,
            isHovering = hovering,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = volume,
            items = items
        )
    }

    internal fun buildStudiesBridge(
        computedStudies: List<ComputedStudyOutput>,
        customStudies: List<ComputedCustomThinkScriptOutput> = emptyList(),
        barTimestamps: List<Long> = emptyList(),
        minEpochSeconds: Long? = null
    ): StudiesBridgeBuildResult {
        val upperSeries = mutableListOf<JsStudySeries>()
        val upperClouds = mutableListOf<JsStudyCloud>()
        val upperPriceLines = mutableListOf<JsPriceLine>()
        var volumeProfile: JsVolumeProfile? = null
        val lowerPanes = mutableListOf<LowerSubgraphPanePayload>()
        val customLabels = mutableListOf<JsCustomLabel>()
        val upperMarkers = mutableListOf<JsChartMarker>()
        val upperVerticalLines = mutableListOf<JsVerticalLine>()
        val barColorOverrides = mutableListOf<JsBarColorOverride>()
        var customBgColor: String? = null
        val skippedLowerNames = mutableListOf<String>()

        // Strict lower-pane priority order:
        // 1. Non-quick ToS lower studies (+ all upper ToS studies)
        // 2. Custom thinkScript lower studies (+ custom upper/labels/bar-colors)
        // 3. Quick-toggle RSI lower study
        val nonQuickRsiStudies = computedStudies.filter { !it.instanceId.startsWith(QUICK_RSI_PREFIX) }
        val quickRsiStudies = computedStudies.filter { it.instanceId.startsWith(QUICK_RSI_PREFIX) }

        for (study in nonQuickRsiStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.pane == StudyPane.UPPER) {
                volumeProfile = appendUpperToSStudy(
                    study = study,
                    minEpochSeconds = minEpochSeconds,
                    upperSeries = upperSeries,
                    upperClouds = upperClouds,
                    upperPriceLines = upperPriceLines,
                    existingVolumeProfile = volumeProfile
                )
            } else if (lowerPanes.size < MAX_LOWER_PANES) {
                buildToSLowerPane(study, minEpochSeconds)?.let { lowerPanes += it }
            }
        }

        for (custom in customStudies) {
            val eval = custom.result
            if (eval.hasErrors || eval.abortedByCancellation) continue
            if (shouldSkipHiddenEmptyCustom(eval, barTimestamps)) continue

            if (customLabels.size < MAX_TOTAL_CUSTOM_LABELS) {
                for (lbl in eval.labels) {
                    if (customLabels.size >= MAX_TOTAL_CUSTOM_LABELS) break
                    val cleanText = ThinkScriptSanitizer.sanitizeLabelText(lbl.text)
                    if (cleanText.isNotEmpty()) {
                        customLabels += JsCustomLabel(
                            text = cleanText,
                            color = ThinkScriptSanitizer.sanitizeHexColor(lbl.colorHex)
                        )
                    }
                }
            }

            if (barTimestamps.isEmpty()) continue

            if (customBgColor == null && eval.backgroundColorHex != null) {
                customBgColor = ThinkScriptSanitizer.sanitizeHexColor(eval.backgroundColorHex)
            }
            eval.barPriceColorsArgb?.let { argbs ->
                val count = minOf(barTimestamps.size, argbs.size)
                for (i in 0 until count) {
                    val t = barTimestamps[i]
                    if (minEpochSeconds != null && t < minEpochSeconds) continue
                    val argb = argbs[i]
                    if (argb != 0) {
                        barColorOverrides += JsBarColorOverride(time = t, color = ThinkScriptSanitizer.argbToHex(argb))
                    }
                }
            }

            val customClouds = mapCustomClouds(custom.studyId, eval.clouds, barTimestamps, minEpochSeconds)
            val customMarkers = mapCustomOverlaysToMarkers(eval, barTimestamps, minEpochSeconds)
            val customVerticals = mapCustomVerticalLines(eval, barTimestamps, minEpochSeconds)

            if (eval.placement == ThinkScriptPlacement.UPPER) {
                eval.plots.forEachIndexed { plotIdx, plot ->
                    if (plot.isHidden) return@forEachIndexed
                    if (isArrowMarkerStrategy(plot.paintingStrategy)) {
                        upperMarkers += booleanPlotToMarkers(plot, plotIdx, barTimestamps, minEpochSeconds)
                    } else {
                        val js = customPlotToJsSeries(
                            studyId = custom.studyId,
                            plotIndex = plotIdx,
                            plot = plot,
                            barTimestamps = barTimestamps,
                            minEpochSeconds = minEpochSeconds
                        )
                        if (js.points.isNotEmpty()) {
                            upperSeries += js
                        }
                    }
                }
                upperClouds += customClouds
                upperMarkers += customMarkers
                upperVerticalLines += customVerticals
            } else {
                val paneMarkers = mutableListOf<JsChartMarker>()
                val paneSeries = eval.plots.mapIndexedNotNull { plotIdx, plot ->
                    if (plot.isHidden) return@mapIndexedNotNull null
                    if (isArrowMarkerStrategy(plot.paintingStrategy)) {
                        paneMarkers += booleanPlotToMarkers(plot, plotIdx, barTimestamps, minEpochSeconds)
                        null
                    } else {
                        customPlotToJsSeries(
                            studyId = custom.studyId,
                            plotIndex = plotIdx,
                            plot = plot,
                            barTimestamps = barTimestamps,
                            minEpochSeconds = minEpochSeconds
                        ).takeIf { it.points.isNotEmpty() }
                    }
                }
                paneMarkers += customMarkers
                if (paneSeries.isNotEmpty() || paneMarkers.isNotEmpty() || customClouds.isNotEmpty() || customVerticals.isNotEmpty()) {
                    if (lowerPanes.size < MAX_LOWER_PANES) {
                        val safeTitle = ThinkScriptSanitizer.sanitizeDisplayText(
                            custom.studyName,
                            ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                        ).ifBlank { "Custom Script" }
                        val yFmt = if (isDiscreteIntegerSeries(paneSeries)) "integer" else "price"
                        lowerPanes += LowerSubgraphPanePayload(
                            paneId = "custom_${custom.studyId}",
                            title = safeTitle,
                            yAxisFormat = yFmt,
                            series = paneSeries,
                            guideLines = emptyList(),
                            clouds = customClouds,
                            markers = paneMarkers.sortedBy { it.time },
                            verticalLines = customVerticals
                        )
                    } else {
                        skippedLowerNames += ThinkScriptSanitizer.sanitizeDisplayText(
                            custom.studyName,
                            ThinkScriptLimits.MAX_SCRIPT_NAME_CHARS
                        ).ifBlank { custom.studyId }
                    }
                }
            }
        }

        for (study in quickRsiStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.pane == StudyPane.LOWER && lowerPanes.size < MAX_LOWER_PANES) {
                buildToSLowerPane(study, minEpochSeconds)?.let { lowerPanes += it }
            }
        }

        return StudiesBridgeBuildResult(
            payload = ChartStudiesBridgePayload(
                upperSeries = upperSeries,
                upperClouds = upperClouds,
                upperPriceLines = upperPriceLines,
                volumeProfile = volumeProfile,
                lowerPanes = lowerPanes.take(MAX_LOWER_PANES),
                customLabels = customLabels,
                upperMarkers = upperMarkers.sortedBy { it.time },
                upperVerticalLines = upperVerticalLines.sortedBy { it.time },
                barColorOverrides = barColorOverrides,
                backgroundColor = customBgColor
            ),
            skippedLowerCustomStudyNames = skippedLowerNames
        )
    }

    internal data class SerializedChartDataResult(
        val json: String,
        val minEpochSeconds: Long?
    )

    internal data class SerializedStudiesResult(
        val json: String,
        val skippedLowerCustomStudyNames: List<String> = emptyList(),
        val trimmed: Boolean = false,
        val earliestRemainingEpoch: Long? = null
    )

    internal fun buildSerializedChartData(
        candles: List<ChartCandle>,
        timeframe: ChartTimeframe,
        theme: ChartThemePayload,
        fitContent: Boolean,
        initialVisibleBars: Int?
    ): SerializedChartDataResult {
        val maxBars = maxBridgeBarsFor(timeframe)
        var visibleCandles = if (maxBars != null && candles.size > maxBars) {
            candles.takeLast(maxBars)
        } else {
            candles
        }
        var minEpoch = visibleCandles.firstOrNull()?.epochSeconds
        var payload = buildChartDataPayload(
            candles = visibleCandles,
            theme = theme,
            fitContent = fitContent,
            initialVisibleBars = initialVisibleBars
        )
        var json = ChartBridgeJson.encodeToString(ChartDataPayload.serializer(), payload)
        var guard = 0
        while (json.length > MAX_BRIDGE_PAYLOAD_CHARS && visibleCandles.size > 250 && guard < 24) {
            val nextSize = (visibleCandles.size * 3) / 4
            visibleCandles = visibleCandles.takeLast(nextSize.coerceAtLeast(250))
            minEpoch = visibleCandles.firstOrNull()?.epochSeconds
            payload = buildChartDataPayload(
                candles = visibleCandles,
                theme = theme,
                fitContent = fitContent,
                initialVisibleBars = initialVisibleBars
            )
            json = ChartBridgeJson.encodeToString(ChartDataPayload.serializer(), payload)
            guard++
        }
        return SerializedChartDataResult(json = json, minEpochSeconds = minEpoch)
    }

    internal fun buildSerializedStudiesWithMeta(
        computedStudies: List<ComputedStudyOutput>,
        customStudies: List<ComputedCustomThinkScriptOutput>,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): SerializedStudiesResult {
        val buildResult = buildStudiesBridge(
            computedStudies = computedStudies,
            customStudies = customStudies,
            barTimestamps = barTimestamps,
            minEpochSeconds = minEpochSeconds
        )
        var payload = buildResult.payload
        var json = ChartBridgeJson.encodeToString(ChartStudiesBridgePayload.serializer(), payload)
        var guard = 0
        var trimmed = false
        while (json.length > MAX_BRIDGE_PAYLOAD_CHARS && guard < 24) {
            val nextPayload = trimOldestStudyPoints(payload)
            if (nextPayload == payload) break
            val nextJson = ChartBridgeJson.encodeToString(ChartStudiesBridgePayload.serializer(), nextPayload)
            if (nextJson.length >= json.length) break
            payload = nextPayload
            json = nextJson
            trimmed = true
            guard++
        }
        return SerializedStudiesResult(
            json = json,
            skippedLowerCustomStudyNames = buildResult.skippedLowerCustomStudyNames,
            trimmed = trimmed,
            earliestRemainingEpoch = if (trimmed) earliestTimeInStudiesPayload(payload) else null
        )
    }

    private fun buildChartDataPayload(
        candles: List<ChartCandle>,
        theme: ChartThemePayload,
        fitContent: Boolean,
        initialVisibleBars: Int?
    ): ChartDataPayload {
        val upVol = theme.upColor + "66"
        val downVol = theme.downColor + "66"
        val jsCandles = candles.mapNotNull { bar ->
            if (bar.open.isFinite() && bar.high.isFinite() && bar.low.isFinite() && bar.close.isFinite()) {
                JsCandleBar(
                    time = bar.epochSeconds,
                    open = roundBridgeDouble(bar.open),
                    high = roundBridgeDouble(bar.high),
                    low = roundBridgeDouble(bar.low),
                    close = roundBridgeDouble(bar.close)
                )
            } else {
                null
            }
        }
        val jsVolume = candles.mapNotNull { bar ->
            if (bar.open.isFinite() && bar.close.isFinite()) {
                JsVolumeBar(
                    time = bar.epochSeconds,
                    value = bar.volume.coerceAtLeast(0L).toDouble(),
                    color = if (bar.close >= bar.open) upVol else downVol
                )
            } else {
                null
            }
        }
        return ChartDataPayload(
            candles = jsCandles,
            volume = jsVolume,
            fitContent = fitContent,
            initialVisibleBars = initialVisibleBars
        )
    }

    private fun countRenderableCustomLowerPanes(
        customStudies: List<ComputedCustomThinkScriptOutput>,
        barTimestamps: List<Long>
    ): Int {
        if (barTimestamps.isEmpty() || customStudies.isEmpty()) return 0
        var count = 0
        for (custom in customStudies) {
            val eval = custom.result
            if (eval.hasErrors || eval.abortedByCancellation) continue
            if (eval.placement != ThinkScriptPlacement.LOWER) continue
            if (shouldSkipHiddenEmptyCustom(eval, barTimestamps)) continue
            if (hasRenderableLowerContent(custom, barTimestamps)) {
                count++
            }
        }
        return count
    }

    private fun hasRenderableLowerContent(
        custom: ComputedCustomThinkScriptOutput,
        barTimestamps: List<Long>
    ): Boolean {
        val eval = custom.result
        for ((plotIdx, plot) in eval.plots.withIndex()) {
            if (plot.isHidden) continue
            if (isArrowMarkerStrategy(plot.paintingStrategy)) {
                if (booleanPlotToMarkers(plot, plotIdx, barTimestamps, minEpochSeconds = null).isNotEmpty()) {
                    return true
                }
            } else {
                val rawArr = plot.rawValues
                val useRaw = rawArr.isNotEmpty()
                val count = minOf(barTimestamps.size, if (useRaw) rawArr.size else plot.values.size)
                for (i in 0 until count) {
                    val v = if (useRaw) rawArr[i] else (plot.values[i] ?: Double.NaN)
                    if (v.isFinite() && roundBridgeDouble(v).isFinite()) {
                        return true
                    }
                }
            }
        }
        if (mapCustomClouds(custom.studyId, eval.clouds, barTimestamps, minEpochSeconds = null).isNotEmpty()) {
            return true
        }
        if (mapCustomOverlaysToMarkers(eval, barTimestamps, minEpochSeconds = null).isNotEmpty()) {
            return true
        }
        if (mapCustomVerticalLines(eval, barTimestamps, minEpochSeconds = null).isNotEmpty()) {
            return true
        }
        return false
    }

    private fun shouldSkipHiddenEmptyCustom(
        eval: ThinkScriptEvalResult,
        barTimestamps: List<Long>
    ): Boolean = (eval.hideOnDaily || eval.hideOnIntraday) &&
        barTimestamps.isNotEmpty() &&
        eval.plots.isEmpty() &&
        eval.clouds.isEmpty() &&
        eval.labels.isEmpty() &&
        eval.bubbles.isEmpty() &&
        eval.verticalLines.isEmpty() &&
        eval.orderMarkers.isEmpty()

    private fun appendUpperToSStudy(
        study: ComputedStudyOutput,
        minEpochSeconds: Long?,
        upperSeries: MutableList<JsStudySeries>,
        upperClouds: MutableList<JsStudyCloud>,
        upperPriceLines: MutableList<JsPriceLine>,
        existingVolumeProfile: JsVolumeProfile?
    ): JsVolumeProfile? {
        var volumeProfile = existingVolumeProfile
        study.series.forEach { s ->
            val js = s.toJsSeries(study.instanceId, minEpochSeconds)
            if (js.points.isNotEmpty()) {
                upperSeries += js
            }
        }
        study.clouds.forEach { c ->
            val pts = c.points.mapNotNull { pt ->
                if ((minEpochSeconds == null || pt.time >= minEpochSeconds) &&
                    pt.upper.isFinite() && pt.lower.isFinite()
                ) {
                    JsStudyCloudPoint(
                        time = pt.time,
                        upper = roundBridgeDouble(pt.upper),
                        lower = roundBridgeDouble(pt.lower)
                    )
                } else {
                    null
                }
            }
            if (pts.size >= 2) {
                upperClouds += JsStudyCloud(
                    id = "${study.instanceId}_${c.id}",
                    bullishFillColor = hexToRgba(c.bullishFillHex, 0.16),
                    bearishFillColor = hexToRgba(c.bearishFillHex, 0.16),
                    points = pts
                )
            }
        }
        study.priceLines.forEach { pl ->
            if (pl.price.isFinite() && pl.price > 0.0) {
                upperPriceLines += JsPriceLine(
                    price = roundBridgeDouble(pl.price),
                    color = pl.colorHex,
                    lineWidth = 1,
                    dashed = pl.dashed,
                    title = pl.label
                )
            }
        }
        if (volumeProfile == null && study.volumeProfile != null && study.volumeProfile.bins.isNotEmpty()) {
            val vp = study.volumeProfile
            if (vp.vpocPrice.isFinite() && vp.vahPrice.isFinite() && vp.valPrice.isFinite()) {
                val validBins = vp.bins.mapNotNull { b ->
                    if (b.lowPrice.isFinite() && b.highPrice.isFinite() && b.volume.isFinite()) {
                        JsVolumeProfileBin(
                            lowPrice = roundBridgeDouble(b.lowPrice),
                            highPrice = roundBridgeDouble(b.highPrice),
                            volume = roundBridgeDouble(b.volume)
                        )
                    } else {
                        null
                    }
                }
                if (validBins.isNotEmpty()) {
                    volumeProfile = JsVolumeProfile(
                        bins = validBins,
                        vpocPrice = roundBridgeDouble(vp.vpocPrice),
                        vahPrice = roundBridgeDouble(vp.vahPrice),
                        valPrice = roundBridgeDouble(vp.valPrice)
                    )
                }
            }
        }
        return volumeProfile
    }

    private fun buildToSLowerPane(
        study: ComputedStudyOutput,
        minEpochSeconds: Long?
    ): LowerSubgraphPanePayload? {
        val paneSeries = study.series.mapNotNull { s ->
            s.toJsSeries(study.instanceId, minEpochSeconds).takeIf { it.points.isNotEmpty() }
        }
        if (paneSeries.isEmpty()) return null
        val meta = ToSStudyCatalog.metadataFor(study.type)
        return LowerSubgraphPanePayload(
            paneId = study.instanceId,
            title = study.title,
            yAxisFormat = meta.yAxisFormat,
            series = paneSeries,
            guideLines = study.guideLines.mapNotNull { gl ->
                if (gl.price.isFinite()) {
                    JsGuideLine(
                        price = roundBridgeDouble(gl.price),
                        label = gl.label,
                        color = gl.colorHex,
                        dashed = gl.dashed
                    )
                } else {
                    null
                }
            }
        )
    }

    private fun buildCombinedPriceLines(
        baseLines: List<JsPriceLine>,
        analyzerOverlays: AnalyzerChartOverlaysPayload?,
        previewStrategyLines: List<ChartStrategyOverlayLine>,
        chandelierTelemetry: ChandelierTelemetryUiModel?,
        showChandelierStop: Boolean
    ): List<JsPriceLine> {
        val chandelierLine = buildChandelierStopPriceLine(
            activeStop = chandelierTelemetry?.activeStop,
            enabled = showChandelierStop
        )
        val effectiveBaseLines = resolveEffectiveBasePriceLines(
            baseLines = baseLines,
            analyzerOverlays = analyzerOverlays,
            chandelierStopLine = chandelierLine
        )
        val strategyLines = previewStrategyLines.mapNotNull { line ->
            if (!line.price.isFinite() || line.price <= 0.0) return@mapNotNull null
            val roundedPrice = roundBridgeDouble(line.price)
            if (!roundedPrice.isFinite() || roundedPrice <= 0.0) return@mapNotNull null
            JsPriceLine(
                price = roundedPrice,
                color = if (line.isBreakeven) "#FFB300" else "#A78BFA",
                lineWidth = if (line.isBreakeven) 2 else 1,
                dashed = true,
                title = line.label
            )
        }
        return effectiveBaseLines + strategyLines
    }

    private fun computeChandelierTelemetry(
        candles: List<ChartCandle>,
        timeframe: ChartTimeframe,
        executionMode: ExecutionMode,
        accountHash: String?,
        positions: List<Position>,
        anchorMode: ChandelierAnchorMode
    ): ChandelierTelemetryUiModel? {
        val bars = candles.mapNotNull { candle ->
            val o = candle.open
            val h = candle.high
            val l = candle.low
            val c = candle.close
            if (!o.isFinite() || !h.isFinite() || !l.isFinite() || !c.isFinite() ||
                o <= 0.0 || h <= 0.0 || l <= 0.0 || c <= 0.0 ||
                h < maxOf(o, c) || l > minOf(o, c)
            ) {
                null
            } else {
                ChandelierBar(
                    epochSeconds = candle.epochSeconds,
                    open = o,
                    high = h,
                    low = l,
                    close = c,
                    isSettled = true,
                    isEntryBar = false
                )
            }
        }
        if (bars.size < 2) return null

        val isIntraday = timeframe.isIntraday
        val atrPeriod = if (isIntraday) {
            ChandelierConfig.DEFAULT_INTRADAY_ATR_PERIOD
        } else {
            ChandelierConfig.DEFAULT_SWING_ATR_PERIOD
        }
        val kTiers = if (isIntraday) {
            ChandelierConfig.DEFAULT_INTRADAY_K_TIERS
        } else {
            ChandelierConfig.DEFAULT_SWING_K_TIERS
        }

        // Shadow-Mode Firewall: never leak SHADOW_PAPER or shadow positions into LIVE mode.
        val normalizedHash = accountHash?.trim().orEmpty()
        val isShadowAccount = normalizedHash.equals("SHADOW_PAPER", ignoreCase = true) ||
            normalizedHash.equals("SHADOW", ignoreCase = true)
        val allowPosition = executionMode == ExecutionMode.SHADOW || !isShadowAccount
        val heldEquity = if (allowPosition) {
            positions.firstOrNull { pos ->
                pos.category == AssetCategory.EQUITY &&
                    pos.averageCost > BigDecimal.ZERO &&
                    pos.quantity.compareTo(BigDecimal.ZERO) != 0 &&
                    (executionMode == ExecutionMode.SHADOW || !pos.isShadowPosition)
            }
        } else {
            null
        }

        val side: PositionSide
        val isPositionAnchored: Boolean
        val startIdx: Int
        val entryPrice: Double
        val rawInitialStop: Double

        if (heldEquity != null) {
            side = if (heldEquity.quantity < BigDecimal.ZERO) PositionSide.SHORT else PositionSide.LONG
            isPositionAnchored = true
            entryPrice = heldEquity.averageCost.toDouble()
            if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
            startIdx = if (bars.size > atrPeriod) {
                maxOf(atrPeriod, bars.size - 20).coerceAtMost(bars.size - 1)
            } else {
                0
            }
            val warmSeed = if (startIdx > 0) {
                ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
            } else {
                null
            }
            val atrOffset = if (warmSeed?.atrReady == true && warmSeed.atr.isFinite() && warmSeed.atr > 0.0) {
                warmSeed.atr * 2.0
            } else {
                entryPrice * 0.02
            }
            val offset = maxOf(atrOffset, entryPrice * 0.02, 0.02)
            rawInitialStop = if (side == PositionSide.LONG) {
                (entryPrice - offset).coerceAtLeast(entryPrice * 0.5)
            } else {
                entryPrice + offset
            }
        } else {
            side = PositionSide.LONG
            isPositionAnchored = false
            val baseSplit = if (bars.size > atrPeriod) {
                maxOf(atrPeriod, bars.size - 20).coerceAtMost(bars.size - 1)
            } else {
                0
            }
            val searchEndExclusive = (bars.size - 1).coerceAtLeast(baseSplit + 1)
            var swingLowIdx = baseSplit
            var minLow = bars[baseSplit].low
            for (idx in (baseSplit + 1) until searchEndExclusive) {
                if (bars[idx].low < minLow) {
                    minLow = bars[idx].low
                    swingLowIdx = idx
                }
            }
            startIdx = swingLowIdx
            val warmSeed = if (startIdx > 0) {
                ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
            } else {
                null
            }
            val anchorBar = bars[startIdx]
            entryPrice = anchorBar.close
            if (!entryPrice.isFinite() || entryPrice <= 0.0) return null
            val atrOffset = if (warmSeed?.atrReady == true && warmSeed.atr.isFinite() && warmSeed.atr > 0.0) {
                warmSeed.atr * 2.0
            } else {
                entryPrice * 0.015
            }
            rawInitialStop = if (anchorBar.low < entryPrice - 0.02) {
                anchorBar.low
            } else {
                (entryPrice - maxOf(atrOffset, 0.02)).coerceAtLeast(entryPrice * 0.5)
            }
        }

        val warmSeed = if (startIdx > 0) {
            ChandelierExitEngine.warmUpAtr(bars.subList(0, startIdx), atrPeriod)
        } else {
            null
        }
        val safeInitialStop = run {
            val rounded = ChandelierTickRounder.roundConservative(rawInitialStop, side)
            val validSide = if (side == PositionSide.LONG) rounded < entryPrice else rounded > entryPrice
            if (validSide && rounded.isFinite() && rounded > 0.0) {
                rounded
            } else {
                val fallback = if (side == PositionSide.LONG) entryPrice * 0.95 else entryPrice * 1.05
                val roundedFallback = ChandelierTickRounder.roundConservative(fallback, side)
                val fallbackValid = if (side == PositionSide.LONG) {
                    roundedFallback < entryPrice
                } else {
                    roundedFallback > entryPrice
                }
                if (!fallbackValid || !roundedFallback.isFinite() || roundedFallback <= 0.0) return null
                roundedFallback
            }
        }

        val config = ChandelierConfig(
            side = side,
            atrPeriod = atrPeriod,
            anchorMode = anchorMode,
            kTiers = kTiers
        )
        var state = ChandelierExitEngine.initialize(
            config = config,
            entryPrice = entryPrice,
            initialStop = safeInitialStop,
            entryEpochSeconds = bars[startIdx].epochSeconds,
            atrSeed = warmSeed
        )
        var lastEvent: ChandelierEvent? = null
        for (idx in startIdx until bars.size) {
            val bar = if (idx == startIdx) bars[idx].copy(isEntryBar = true) else bars[idx]
            val result = ChandelierExitEngine.step(state, bar)
            state = result.nextState
            lastEvent = result.event
        }

        val finalStop = state.activeStop
        if (!finalStop.isFinite() || finalStop <= 0.0) return null
        val atrVal = state.atr?.takeIf { state.atrReady && it.isFinite() }
        val peakRVal = state.peakR.takeIf { it.isFinite() } ?: 0.0
        val activeKVal = state.activeK.takeIf { it.isFinite() } ?: kTiers.first().kMultiplier
        val stopDist = lastEvent?.stopDistancePct?.takeIf { it.isFinite() }

        return ChandelierTelemetryUiModel(
            side = side,
            anchorMode = anchorMode,
            phase = state.phase,
            activeStop = finalStop,
            entryReferencePrice = state.entryPrice,
            initialStop = state.initialStop,
            peakR = peakRVal,
            activeK = activeKVal,
            atr = atrVal,
            atrReady = state.atrReady && atrVal != null,
            atrPeriod = atrPeriod,
            stopDistancePct = stopDist,
            isPositionAnchored = isPositionAnchored,
            triggered = state.phase == ChandelierPhase.TRIGGERED
        )
    }

    private fun toStudyBarInputs(
        candles: List<ChartCandle>,
        isIntraday: Boolean,
        zoneId: ZoneId
    ): List<StudyBarInput> = candles.map { bar ->
        val dateStr = if (isIntraday) {
            Instant.ofEpochSecond(bar.epochSeconds).atZone(zoneId).toLocalDate().toString()
        } else {
            Instant.ofEpochSecond(bar.epochSeconds).atZone(ZoneOffset.UTC).toLocalDate().toString()
        }
        StudyBarInput(
            epochSeconds = bar.epochSeconds,
            isoDate = dateStr,
            open = bar.open,
            high = bar.high,
            low = bar.low,
            close = bar.close,
            volume = bar.volume
        )
    }

    private fun addQuickPriceLegendItem(
        items: MutableList<ChartLegendItem>,
        enabled: Boolean,
        study: ComputedStudyOutput?,
        plotKey: String,
        key: String,
        label: String,
        defaultColorHex: String,
        hovering: Boolean,
        hoveredEpoch: Long?
    ) {
        if (!enabled || study == null || study.intradayOnlySkipped) return
        val series = study.series.firstOrNull { it.plotKey == plotKey }
            ?: study.series.firstOrNull()
            ?: return
        val pt = if (hovering && hoveredEpoch != null) {
            findStudyPointAt(series.points, hoveredEpoch)
        } else {
            series.points.lastOrNull()
        }
        val colorHex = pt?.colorHex ?: series.colorHex.ifBlank { defaultColorHex }
        addPriceLegendItem(items, true, key, label, pt?.value, colorHex)
    }

    private fun addPriceLegendItem(
        items: MutableList<ChartLegendItem>,
        enabled: Boolean,
        key: String,
        label: String,
        value: Double?,
        colorHex: String
    ) {
        if (enabled && value != null && value.isFinite() && value > 0.0) {
            items += ChartLegendItem(
                key = key,
                label = label,
                formattedValue = formatPrice(value),
                colorHex = colorHex
            )
        }
    }

    private fun resolveAvwapLevelsForLegend(
        analyzerOverlays: AnalyzerChartOverlaysPayload?,
        isIntraday: Boolean,
        hovering: Boolean,
        hoveredEpoch: Long?
    ): List<Pair<String, Double>> {
        if (analyzerOverlays == null) return emptyList()
        return if (isIntraday) {
            analyzerOverlays.keyLevels
                .filter { it.style == AnalyzerChartOverlayBuilder.STYLE_AVWAP_REF }
                .map { it.label to it.price }
        } else if (hovering && hoveredEpoch != null) {
            val hoveredDate = Instant.ofEpochSecond(hoveredEpoch).atZone(ZoneOffset.UTC).toLocalDate()
            val hoveredIso = hoveredDate.toString()
            analyzerOverlays.avwapCurves.mapNotNull { curve ->
                if (hoveredIso < curve.anchorDate) {
                    null
                } else {
                    val exact = curve.points.firstOrNull { it.isoDate == hoveredIso }
                    val resolved = exact ?: curve.points.lastOrNull { pt ->
                        pt.isoDate <= hoveredIso && runCatching {
                            ChronoUnit.DAYS.between(LocalDate.parse(pt.isoDate), hoveredDate) <= 6L
                        }.getOrDefault(false)
                    }
                    resolved?.let { curve.label to it.value }
                }
            }
        } else {
            analyzerOverlays.avwapCurves.map { it.label to it.latestValue }
        }
    }

    private fun buildNonQuickStudyLegendItems(
        computedStudies: List<ComputedStudyOutput>,
        computedCustomStudies: List<ComputedCustomThinkScriptOutput>,
        candles: List<ChartCandle>,
        hovering: Boolean,
        hoveredEpoch: Long?
    ): List<ChartLegendItem> {
        if (computedStudies.isEmpty() && computedCustomStudies.isEmpty()) return emptyList()
        val items = mutableListOf<ChartLegendItem>()
        for (study in computedStudies) {
            if (study.intradayOnlySkipped) continue
            if (study.type == StudyType.TTM_SQUEEZE) {
                val momSeries = study.series.firstOrNull { it.plotKey == "momentum" }
                val sqzSeries = study.series.firstOrNull { it.plotKey == "squeeze" }
                val momPt = momSeries?.let { s ->
                    if (hovering && hoveredEpoch != null) findStudyPointAt(s.points, hoveredEpoch) else s.points.lastOrNull()
                }
                val sqzPt = sqzSeries?.let { s ->
                    if (hovering && hoveredEpoch != null) findStudyPointAt(s.points, hoveredEpoch) else s.points.lastOrNull()
                }
                items += formatTtmSqueezeLegendItems(
                    instanceId = study.instanceId,
                    momentumPoint = momPt,
                    squeezePoint = sqzPt,
                    momentumFallbackColor = momSeries?.colorHex ?: "#00E5FF"
                )
                continue
            }
            val meta = ToSStudyCatalog.metadataFor(study.type)
            val singleSeries = study.series.size == 1
            for (series in study.series) {
                val pt = if (hovering && hoveredEpoch != null) {
                    findStudyPointAt(series.points, hoveredEpoch)
                } else {
                    series.points.lastOrNull()
                }
                val valNum = pt?.value?.takeIf { it.isFinite() } ?: continue
                val formatted = when (meta.yAxisFormat) {
                    "volume" -> formatCompactStudyNumber(valNum)
                    "percent" -> String.format(Locale.US, "%.1f", valNum)
                    else -> String.format(Locale.US, "%.2f", valNum)
                }
                val label = if (singleSeries) study.title else series.label
                items += ChartLegendItem(
                    key = "study_${study.instanceId}_${series.plotKey}",
                    label = label,
                    formattedValue = formatted,
                    colorHex = pt.colorHex ?: series.colorHex
                )
            }
            study.volumeProfile?.let { vp ->
                if (vp.vpocPrice.isFinite() && vp.vpocPrice > 0.0) {
                    items += ChartLegendItem(
                        key = "study_${study.instanceId}_vpoc",
                        label = "VPOC",
                        formattedValue = String.format(Locale.US, "%.2f", vp.vpocPrice),
                        colorHex = "#FFCA28"
                    )
                }
            }
        }
        val customBarIdx = if (candles.isEmpty()) {
            -1
        } else if (hovering && hoveredEpoch != null) {
            candles.binarySearchBy(hoveredEpoch) { it.epochSeconds }
        } else {
            candles.lastIndex
        }
        if (customBarIdx >= 0) {
            for (custom in computedCustomStudies) {
                val res = custom.result
                if (res.hasErrors || res.abortedByCancellation) continue
                for (plot in res.plots) {
                    if (plot.isHidden || plot.hideTitle) continue
                    val valSize = if (plot.rawValues.isNotEmpty()) plot.rawValues.size else plot.values.size
                    val plotIdx = if (hovering) customBarIdx else minOf(customBarIdx, valSize - 1)
                    if (plotIdx < 0) continue
                    val v = if (plot.rawValues.isNotEmpty()) {
                        plot.rawValues.getOrNull(plotIdx)
                    } else {
                        plot.values.getOrNull(plotIdx)
                    } ?: continue
                    if (!v.isFinite()) continue
                    val dynamicColor = plot.barColorsArgb?.getOrNull(plotIdx)
                        ?.takeIf { it != 0 }
                        ?.let { ThinkScriptSanitizer.argbToHex(it) }
                        ?: plot.colorHex
                    items += ChartLegendItem(
                        key = "custom_${custom.studyId}_${plot.name}",
                        label = plot.name,
                        formattedValue = String.format(Locale.US, "%.2f", v),
                        colorHex = dynamicColor
                    )
                }
            }
        }
        return items
    }

    private fun formatTtmSqueezeLegendItems(
        instanceId: String,
        momentumPoint: StudyPoint?,
        squeezePoint: StudyPoint?,
        momentumFallbackColor: String = "#00E5FF"
    ): List<ChartLegendItem> {
        val out = mutableListOf<ChartLegendItem>()
        if (momentumPoint != null && momentumPoint.value.isFinite()) {
            val normalized = if (momentumPoint.value == 0.0) 0.0 else momentumPoint.value
            val sign = if (normalized >= 0.0) "+" else ""
            out += ChartLegendItem(
                key = "study_${instanceId}_momentum",
                label = "Mom",
                formattedValue = String.format(Locale.US, "%s%.2f", sign, normalized),
                colorHex = momentumPoint.colorHex ?: momentumFallbackColor
            )
        }
        if (squeezePoint != null) {
            val stateText = squeezePoint.stateLabel?.takeIf { it.isNotBlank() }
                ?: if (squeezePoint.colorHex.equals("#FF3B30", ignoreCase = true) ||
                    squeezePoint.colorHex.equals("#FF5252", ignoreCase = true)
                ) {
                    "ON"
                } else {
                    "OFF"
                }
            val colorHex = when {
                stateText.startsWith("ON") -> "#FF3B30"
                stateText == "FIRED ▲" -> "#22C55E"
                stateText == "FIRED ▼" -> "#F97316"
                else -> "#6EE7B7"
            }
            out += ChartLegendItem(
                key = "study_${instanceId}_squeeze",
                label = "Sqz:",
                formattedValue = stateText,
                colorHex = colorHex
            )
        }
        return out
    }

    private fun findCandleByEpoch(candles: List<ChartCandle>, epochSeconds: Long): ChartCandle? {
        if (candles.isEmpty()) return null
        val idx = candles.binarySearchBy(epochSeconds) { it.epochSeconds }
        return if (idx >= 0) candles[idx] else null
    }

    private fun findStudyPointAt(points: List<StudyPoint>, epochSeconds: Long): StudyPoint? {
        if (points.isEmpty()) return null
        val idx = points.binarySearchBy(epochSeconds) { it.time }
        return if (idx >= 0) points[idx] else null
    }

    private fun formatLegendTimestamp(
        epochSeconds: Long,
        isIntraday: Boolean,
        zoneId: ZoneId
    ): String {
        val instant = Instant.ofEpochSecond(epochSeconds)
        return if (isIntraday) {
            INTRADAY_LEGEND_FMT.withZone(zoneId).format(instant)
        } else {
            DAILY_LEGEND_FMT.format(instant)
        }
    }

    private fun formatPrice(value: Double): String = String.format(Locale.US, "%.2f", value)

    private fun formatCompactStudyNumber(value: Double): String {
        val absVal = abs(value)
        return when {
            absVal >= 1_000_000_000.0 -> String.format(Locale.US, "%.2fB", value / 1_000_000_000.0)
            absVal >= 1_000_000.0 -> String.format(Locale.US, "%.2fM", value / 1_000_000.0)
            absVal >= 1_000.0 -> String.format(Locale.US, "%.1fK", value / 1_000.0)
            else -> String.format(Locale.US, "%.0f", value)
        }
    }

    private fun normalizeAvwapLabel(rawKey: String): String {
        val trimmed = rawKey.trim()
        if (trimmed.startsWith("AVWAP", ignoreCase = true)) {
            return trimmed
        }
        return when (trimmed.lowercase(Locale.US)) {
            "pullback low", "swing low" -> "AVWAP Low"
            "run peak" -> "AVWAP Peak"
            "swing high" -> "AVWAP High"
            "latest catalyst day" -> "AVWAP Cat"
            "" -> "AVWAP"
            else -> "AVWAP $trimmed"
        }
    }

    private fun maxBridgeBarsFor(timeframe: ChartTimeframe): Int? = when (timeframe) {
        ChartTimeframe.M1 -> 2_500
        ChartTimeframe.M5 -> 3_000
        ChartTimeframe.M15,
        ChartTimeframe.M30,
        ChartTimeframe.H1 -> 3_500
        ChartTimeframe.D1,
        ChartTimeframe.W1,
        ChartTimeframe.MO1 -> null
    }

    private fun trimOldestStudyPoints(payload: ChartStudiesBridgePayload): ChartStudiesBridgePayload =
        payload.copy(
            upperSeries = payload.upperSeries.map { s -> s.copy(points = trimListHead(s.points)) },
            upperClouds = payload.upperClouds.map { c -> c.copy(points = trimListHead(c.points, minKeep = 2)) },
            upperMarkers = trimListHead(payload.upperMarkers, minKeep = 32),
            upperVerticalLines = trimListHead(payload.upperVerticalLines, minKeep = 16),
            barColorOverrides = trimListHead(payload.barColorOverrides, minKeep = 64),
            lowerPanes = payload.lowerPanes.map { pane ->
                pane.copy(
                    series = pane.series.map { s -> s.copy(points = trimListHead(s.points)) },
                    clouds = pane.clouds.map { c -> c.copy(points = trimListHead(c.points, minKeep = 2)) },
                    markers = trimListHead(pane.markers, minKeep = 32),
                    verticalLines = trimListHead(pane.verticalLines, minKeep = 16)
                )
            }
        )

    private fun <T> trimListHead(list: List<T>, minKeep: Int = 64): List<T> {
        if (list.size <= minKeep) return list
        val nextCount = ((list.size * 3) / 4).coerceAtLeast(minKeep)
        return list.takeLast(nextCount)
    }

    private fun earliestTimeInStudiesPayload(payload: ChartStudiesBridgePayload): Long? {
        var minTime: Long? = null
        fun consider(t: Long) {
            val cur = minTime
            if (cur == null || t < cur) {
                minTime = t
            }
        }
        payload.upperSeries.forEach { s -> s.points.firstOrNull()?.let { consider(it.time) } }
        payload.upperClouds.forEach { c -> c.points.firstOrNull()?.let { consider(it.time) } }
        payload.upperMarkers.firstOrNull()?.let { consider(it.time) }
        payload.upperVerticalLines.firstOrNull()?.let { consider(it.time) }
        payload.barColorOverrides.firstOrNull()?.let { consider(it.time) }
        payload.lowerPanes.forEach { pane ->
            pane.series.forEach { s -> s.points.firstOrNull()?.let { consider(it.time) } }
            pane.clouds.forEach { c -> c.points.firstOrNull()?.let { consider(it.time) } }
            pane.markers.firstOrNull()?.let { consider(it.time) }
            pane.verticalLines.firstOrNull()?.let { consider(it.time) }
        }
        return minTime
    }

    private fun isArrowMarkerStrategy(ps: ThinkScriptPaintingStrategy): Boolean =
        ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_DOWN ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_DOWN ||
            ps == ThinkScriptPaintingStrategy.ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.ARROW_DOWN ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_POINTS ||
            ps == ThinkScriptPaintingStrategy.VALUES_ABOVE ||
            ps == ThinkScriptPaintingStrategy.VALUES_BELOW

    private fun booleanPlotToMarkers(
        plot: ThinkScriptPlotOutput,
        plotIndex: Int,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsChartMarker> {
        val ps = plot.paintingStrategy
        val isValuesLabel = ps == ThinkScriptPaintingStrategy.VALUES_ABOVE ||
            ps == ThinkScriptPaintingStrategy.VALUES_BELOW
        val isBooleanPoints = ps == ThinkScriptPaintingStrategy.BOOLEAN_POINTS
        val isUp = ps == ThinkScriptPaintingStrategy.BOOLEAN_ARROW_UP ||
            ps == ThinkScriptPaintingStrategy.BOOLEAN_WEDGE_UP ||
            ps == ThinkScriptPaintingStrategy.ARROW_UP
        val position = when (ps) {
            ThinkScriptPaintingStrategy.BOOLEAN_POINTS -> "inBar"
            ThinkScriptPaintingStrategy.VALUES_ABOVE -> "aboveBar"
            ThinkScriptPaintingStrategy.VALUES_BELOW -> "belowBar"
            else -> if (isUp) "belowBar" else "aboveBar"
        }
        val shape = when {
            isBooleanPoints || isValuesLabel -> "circle"
            isUp -> "arrowUp"
            else -> "arrowDown"
        }
        val cleanColor = ThinkScriptSanitizer.sanitizeHexColor(
            plot.colorHex,
            ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[plotIndex % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
        )
        val raw = plot.rawValues
        val count = minOf(barTimestamps.size, if (raw.isNotEmpty()) raw.size else plot.values.size)
        val out = ArrayList<JsChartMarker>()
        for (i in 0 until count) {
            val t = barTimestamps[i]
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val v = if (raw.isNotEmpty()) raw[i] else (plot.values[i] ?: Double.NaN)
            if (!v.isFinite()) continue
            if (!isValuesLabel && v == 0.0) continue
            val argb = plot.barColorsArgb?.getOrNull(i) ?: 0
            val ptColor = if (argb != 0) ThinkScriptSanitizer.argbToHex(argb) else cleanColor
            val markerText = if (isValuesLabel) {
                formatMarkerNumericValue(roundBridgeDouble(v))
            } else {
                null
            }
            out += JsChartMarker(
                time = t,
                position = position,
                shape = shape,
                color = ptColor,
                text = markerText,
                size = if (isValuesLabel) 0 else 1
            )
        }
        return out
    }

    private fun formatMarkerNumericValue(value: Double): String {
        if (!value.isFinite()) return ""
        val asLong = value.toLong()
        return if (abs(value) < 1e12 && value == asLong.toDouble()) {
            asLong.toString()
        } else {
            String.format(Locale.US, "%.2f", value)
        }
    }

    private fun mapCustomClouds(
        studyId: String,
        clouds: List<ThinkScriptCloudOutput>,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsStudyCloud> {
        val out = mutableListOf<JsStudyCloud>()
        clouds.forEachIndexed { cloudIdx, cloud ->
            val count = minOf(barTimestamps.size, cloud.series1.size, cloud.series2.size)
            val pts = ArrayList<JsStudyCloudPoint>(count)
            for (i in 0 until count) {
                val t = barTimestamps[i]
                if (minEpochSeconds != null && t < minEpochSeconds) continue
                val u = cloud.series1[i]
                val l = cloud.series2[i]
                if (u != null && l != null && u.isFinite() && l.isFinite()) {
                    val ru = roundBridgeDouble(u)
                    val rl = roundBridgeDouble(l)
                    if (ru.isFinite() && rl.isFinite()) {
                        pts += JsStudyCloudPoint(time = t, upper = ru, lower = rl)
                    }
                }
            }
            if (pts.size >= 2) {
                out += JsStudyCloud(
                    id = "custom_${studyId}_cloud_$cloudIdx",
                    bullishFillColor = hexToRgba(
                        ThinkScriptSanitizer.sanitizeHexColor(cloud.positiveColorHex, "#22C55E"),
                        0.16
                    ),
                    bearishFillColor = hexToRgba(
                        ThinkScriptSanitizer.sanitizeHexColor(cloud.negativeColorHex, "#EF4444"),
                        0.16
                    ),
                    points = pts
                )
            }
        }
        return out
    }

    private fun mapCustomOverlaysToMarkers(
        eval: ThinkScriptEvalResult,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsChartMarker> {
        val out = mutableListOf<JsChartMarker>()
        for (b in eval.bubbles) {
            val t = barTimestamps.getOrNull(b.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            out += JsChartMarker(
                time = t,
                position = if (b.isUp) "aboveBar" else "belowBar",
                shape = "circle",
                color = ThinkScriptSanitizer.sanitizeHexColor(b.colorHex),
                text = b.text.takeIf { it.isNotBlank() },
                size = 1
            )
        }
        for (om in eval.orderMarkers) {
            val t = barTimestamps.getOrNull(om.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val isBuy = om.side == ThinkScriptOrderSide.BUY_AUTO ||
                om.side == ThinkScriptOrderSide.BUY_TO_OPEN ||
                om.side == ThinkScriptOrderSide.BUY_TO_CLOSE
            out += JsChartMarker(
                time = t,
                position = if (isBuy) "belowBar" else "aboveBar",
                shape = if (isBuy) "arrowUp" else "arrowDown",
                color = ThinkScriptSanitizer.sanitizeHexColor(om.colorHex),
                text = om.label.takeIf { it.isNotBlank() },
                size = 2
            )
        }
        return out
    }

    private fun mapCustomVerticalLines(
        eval: ThinkScriptEvalResult,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): List<JsVerticalLine> {
        val out = mutableListOf<JsVerticalLine>()
        for (vl in eval.verticalLines) {
            val t = barTimestamps.getOrNull(vl.barIndex) ?: continue
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            out += JsVerticalLine(
                time = t,
                color = ThinkScriptSanitizer.sanitizeHexColor(vl.colorHex, "#9CA3AF"),
                label = vl.text.takeIf { it.isNotBlank() },
                dashed = vl.strokeStyle != ThinkScriptCurveStyle.FIRM
            )
        }
        return out
    }

    private fun isDiscreteIntegerSeries(seriesList: List<JsStudySeries>): Boolean {
        if (seriesList.isEmpty()) return false
        var anyPoint = false
        for (s in seriesList) {
            for (pt in s.points) {
                anyPoint = true
                val v = pt.value
                if (!v.isFinite() || v < -100.0 || v > 100.0 || abs(v - kotlin.math.round(v)) > 1e-6) {
                    return false
                }
            }
        }
        return anyPoint
    }

    private fun customPlotToJsSeries(
        studyId: String,
        plotIndex: Int,
        plot: ThinkScriptPlotOutput,
        barTimestamps: List<Long>,
        minEpochSeconds: Long?
    ): JsStudySeries {
        val cleanName = ThinkScriptSanitizer.sanitizePlotName(plot.name).ifBlank { "plot_$plotIndex" }
        val cleanColor = ThinkScriptSanitizer.sanitizeHexColor(
            plot.colorHex,
            ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE[plotIndex % ThinkScriptSanitizer.DEFAULT_PLOT_PALETTE.size]
        )
        val mappedStyle = when (plot.style) {
            ThinkScriptPlotStyle.LINE -> StudyLineStyle.SOLID.name
            ThinkScriptPlotStyle.DASHED -> StudyLineStyle.DASHED.name
            ThinkScriptPlotStyle.HISTOGRAM -> StudyLineStyle.HISTOGRAM.name
            ThinkScriptPlotStyle.POINTS -> StudyLineStyle.DOTS.name
        }
        val rawArr = plot.rawValues
        val useRaw = rawArr.isNotEmpty()
        val valCount = if (useRaw) rawArr.size else plot.values.size
        val count = minOf(barTimestamps.size, valCount)
        val barColors = plot.barColorsArgb
        val pts = ArrayList<JsStudyPoint>(count)
        for (i in 0 until count) {
            val t = barTimestamps[i]
            if (minEpochSeconds != null && t < minEpochSeconds) continue
            val v = if (useRaw) rawArr[i] else (plot.values[i] ?: Double.NaN)
            if (v.isFinite()) {
                val rv = roundBridgeDouble(v)
                if (rv.isFinite()) {
                    val argb = barColors?.getOrNull(i) ?: 0
                    val ptColor = if (argb != 0) {
                        val hex = ThinkScriptSanitizer.argbToHex(argb)
                        if (hex == cleanColor) null else hex
                    } else {
                        null
                    }
                    pts += JsStudyPoint(time = t, value = rv, color = ptColor)
                }
            }
        }
        val strategyName = if (plot.paintingStrategy != ThinkScriptPaintingStrategy.LINE) {
            plot.paintingStrategy.name
        } else {
            null
        }
        return JsStudySeries(
            id = "custom_${studyId}_${plotIndex}_${cleanName}",
            plotKey = cleanName,
            label = cleanName,
            color = cleanColor,
            lineWidth = plot.lineWidth.coerceIn(1, 5),
            style = mappedStyle,
            points = pts,
            paintingStrategy = strategyName
        )
    }

    private fun StudySeriesOutput.toJsSeries(
        instanceId: String,
        minEpochSeconds: Long? = null
    ): JsStudySeries = JsStudySeries(
        id = "${instanceId}_${plotKey}",
        plotKey = plotKey,
        label = label,
        color = colorHex,
        lineWidth = lineWidth.coerceIn(1, 4),
        style = style.name,
        points = points.mapNotNull { pt ->
            if ((minEpochSeconds == null || pt.time >= minEpochSeconds) && pt.value.isFinite()) {
                JsStudyPoint(time = pt.time, value = roundBridgeDouble(pt.value), color = pt.colorHex)
            } else {
                null
            }
        }
    )

    private fun hexToRgba(hex: String, alpha: Double): String {
        val clean = hex.trim().removePrefix("#")
        val rgb = when (clean.length) {
            6 -> clean
            8 -> clean.substring(0, 6)
            else -> return "rgba(56, 189, 248, $alpha)"
        }
        val r = rgb.substring(0, 2).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        val g = rgb.substring(2, 4).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        val b = rgb.substring(4, 6).toIntOrNull(16) ?: return "rgba(56, 189, 248, $alpha)"
        return "rgba($r, $g, $b, $alpha)"
    }

    companion object {
        const val MAX_BRIDGE_PAYLOAD_CHARS = 3_000_000
        const val MAX_LOWER_PANES = 3

        private const val MAX_TOTAL_CUSTOM_LABELS = 12
        private const val QUICK_STUDY_PREFIX = "quick_"
        private const val QUICK_RSI_PREFIX = "quick_rsi_"
        private const val QUICK_EMA9_ID = "quick_ema9"
        private const val QUICK_EMA21_ID = "quick_ema21"
        private const val QUICK_SMA50_ID = "quick_sma50"
        private const val QUICK_SMA200_ID = "quick_sma200"
        private const val QUICK_RMA9_ID = "quick_rma9"
        private const val QUICK_RMA21_ID = "quick_rma21"
        private const val QUICK_VWAP_ID = "quick_vwap"

        private val AVWAP_PALETTE = listOf("#A78BFA", "#22D3EE", "#F472B6")
        private val INTRADAY_LEGEND_FMT = DateTimeFormatter.ofPattern("MMM d HH:mm", Locale.US)
        private val DAILY_LEGEND_FMT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
            .withZone(ZoneOffset.UTC)

        fun themePayloadFor(themeType: AppThemeType): ChartThemePayload = when (themeType) {
            AppThemeType.INSTITUTIONAL_DAY -> ChartThemePayload(
                backgroundColor = "#F5F7FA",
                gridColor = "#E7ECF3",
                textColor = "#475569",
                borderColor = "#D8E0EB",
                upColor = "#0E7C47",
                downColor = "#C62828",
                accentColor = "#0F2942"
            )
            AppThemeType.OLED_NIGHT -> ChartThemePayload(
                backgroundColor = "#000000",
                gridColor = "#161B22",
                textColor = "#8B949E",
                borderColor = "#242A33",
                upColor = "#00E676",
                downColor = "#FF5252",
                accentColor = "#58A6FF"
            )
            AppThemeType.TERMINAL_AMBER -> ChartThemePayload(
                backgroundColor = "#0B0906",
                gridColor = "#1F1A12",
                textColor = "#C2A366",
                borderColor = "#3D311C",
                upColor = "#5CE65C",
                downColor = "#FF5733",
                accentColor = "#FFB000"
            )
            AppThemeType.STEALTH_MIDNIGHT -> ChartThemePayload(
                backgroundColor = "#0B101B",
                gridColor = "#1B2436",
                textColor = "#8C9AB0",
                borderColor = "#27344D",
                upColor = "#5CC9B0",
                downColor = "#E57373",
                accentColor = "#7CA7D9"
            )
            AppThemeType.COLORBLIND_SAFE -> ChartThemePayload(
                backgroundColor = "#0C1017",
                gridColor = "#1D2535",
                textColor = "#AAB6C8",
                borderColor = "#2E3A4F",
                upColor = "#56B4E9",
                downColor = "#D55E00",
                accentColor = "#56B4E9"
            )
        }

        fun serializePriceLines(lines: List<JsPriceLine>): String =
            ChartBridgeJson.encodeToString(ListSerializer(JsPriceLine.serializer()), lines)

        fun serializeAnalyzerOverlays(payload: AnalyzerChartOverlaysPayload?): String? =
            payload?.let { ChartBridgeJson.encodeToString(AnalyzerChartOverlaysPayload.serializer(), it) }

        fun buildLiveBarUpdate(
            candle: ChartCandle,
            theme: ChartThemePayload
        ): JsLiveBarUpdate? {
            if (!candle.open.isFinite() || !candle.high.isFinite() || !candle.low.isFinite() || !candle.close.isFinite()) {
                return null
            }
            val open = roundBridgeDouble(candle.open)
            val high = roundBridgeDouble(candle.high)
            val low = roundBridgeDouble(candle.low)
            val close = roundBridgeDouble(candle.close)
            if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) {
                return null
            }
            val color = if (candle.close >= candle.open) theme.upColor + "66" else theme.downColor + "66"
            return JsLiveBarUpdate(
                candle = JsCandleBar(
                    time = candle.epochSeconds,
                    open = open,
                    high = high,
                    low = low,
                    close = close
                ),
                volume = JsVolumeBar(
                    time = candle.epochSeconds,
                    value = candle.volume.coerceAtLeast(0L).toDouble(),
                    color = color
                )
            )
        }

        fun buildChandelierStopPriceLine(
            activeStop: Double?,
            enabled: Boolean
        ): JsPriceLine? {
            if (!enabled || activeStop == null || !activeStop.isFinite() || activeStop <= 0.0) {
                return null
            }
            val rounded = roundBridgeDouble(activeStop)
            if (!rounded.isFinite() || rounded <= 0.0) return null
            return JsPriceLine(
                price = rounded,
                color = "#F59E0B",
                lineWidth = 2,
                dashed = true,
                title = "CHANDELIER STOP"
            )
        }

        fun resolveEffectiveBasePriceLines(
            baseLines: List<JsPriceLine>,
            analyzerOverlays: AnalyzerChartOverlaysPayload?,
            chandelierStopLine: JsPriceLine? = null
        ): List<JsPriceLine> {
            val hasAnalyzerPositionCost = analyzerOverlays?.keyLevels?.any {
                it.style == AnalyzerChartOverlayBuilder.STYLE_POSITION_COST
            } == true
            val filteredBase = if (hasAnalyzerPositionCost) {
                baseLines.filterNot { it.title == "AVG" }
            } else {
                baseLines
            }
            return if (chandelierStopLine != null &&
                chandelierStopLine.price.isFinite() &&
                chandelierStopLine.price > 0.0
            ) {
                filteredBase + chandelierStopLine
            } else {
                filteredBase
            }
        }
    }
}
