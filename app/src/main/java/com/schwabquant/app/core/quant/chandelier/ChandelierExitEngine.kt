package com.schwabquant.app.core.quant.chandelier

import kotlin.math.abs

/**
 * Pure-JVM, deterministic, side-effect-free Chandelier Exit state machine.
 *
 * Enforces strict zero-look-ahead ordering on every bar:
 * 1. Entry-bar (`t0`) isolation: skips open-gap and exit-trigger checks on `t0`, running only
 *    settled state updates when `bar.isSettled == true`.
 * 2. Provisional-bar isolation (`!bar.isSettled`): never mutates committed [ChandelierState];
 *    in [ChandelierTriggerMode.INTRABAR_TICK], emits a provisional breach signal against `S_prev`.
 * 3. Step A: Open gap-through vs `S_prev` fills at `bar.open` with positive adverse slippage.
 * 4. Step B: Bar-close or intrabar breach vs `S_prev` halts ratcheting immediately.
 * 5. Step C: Wilder ATR, EMA reference, trade-anchored extreme, R-tier & extension guard,
 *    SEC Rule 612 conservative rounding, and monotonic stop ratchet preparing `S_t` for `t + 1`.
 */
object ChandelierExitEngine {

    /**
     * Pre-warms Wilder's RMA ATR and EMA reference across prior settled bars before entry.
     *
     * Unsettled bars (`!bar.isSettled`) are ignored. If fewer than [atrPeriod] settled bars are
     * supplied, returns [WarmedAtrSeed.atrReady] `= false` and [WarmedAtrSeed.atr] `= Double.NaN`.
     */
    fun warmUpAtr(
        priorSettledBars: List<ChandelierBar>,
        atrPeriod: Int,
        emaPeriod: Int = 20
    ): WarmedAtrSeed {
        require(atrPeriod >= 1) { "atrPeriod must be >= 1, got $atrPeriod" }
        require(emaPeriod >= 1) { "emaPeriod must be >= 1, got $emaPeriod" }

        var prevClose: Double? = null
        var trWarmupCount = 0
        var trWarmupSum = 0.0
        var atr = Double.NaN
        var atrReady = false
        var emaRef: Double? = null

        for (bar in priorSettledBars) {
            if (!bar.isSettled) continue
            validateBar(bar)

            val tr = computeTrueRange(bar, prevClose)
            trWarmupCount += 1
            trWarmupSum += tr
            check(trWarmupSum.isFinite()) { "trWarmupSum overflowed to non-finite value" }

            if (!atrReady) {
                if (trWarmupCount >= atrPeriod) {
                    atr = trWarmupSum / atrPeriod
                    atrReady = true
                }
            } else {
                atr = ((atrPeriod - 1) * atr + tr) / atrPeriod
            }
            if (atrReady) {
                check(atr.isFinite() && atr >= 0.0) { "Warmup ATR must be finite and >= 0.0, got $atr" }
            }

            emaRef = advanceEma(emaRef, bar.close, emaPeriod)
            prevClose = bar.close
        }

        return WarmedAtrSeed(
            atr = if (atrReady) atr else Double.NaN,
            atrReady = atrReady,
            prevClose = prevClose,
            trWarmupCount = trWarmupCount,
            trWarmupSum = trWarmupSum,
            emaRef = emaRef
        )
    }

    /**
     * Initializes a new [ChandelierState] at trade entry in [ChandelierPhase.INITIAL_STRUCTURAL].
     */
    fun initialize(
        config: ChandelierConfig,
        entryPrice: Double,
        initialStop: Double,
        entryEpochSeconds: Long,
        atrSeed: WarmedAtrSeed? = null
    ): ChandelierState {
        require(entryPrice.isFinite() && entryPrice > 0.0) {
            "entryPrice must be finite and > 0.0, got $entryPrice"
        }
        require(initialStop.isFinite() && initialStop > 0.0) {
            "initialStop must be finite and > 0.0, got $initialStop"
        }
        validateStopSide(stop = initialStop, entryPrice = entryPrice, side = config.side)

        val normalizedInitialStop = if (config.applyRule612TickRounding) {
            ChandelierTickRounder.roundConservative(initialStop, config.side)
        } else {
            initialStop
        }
        require(normalizedInitialStop.isFinite() && normalizedInitialStop > 0.0) {
            "Normalized initialStop must be finite and > 0.0, got $normalizedInitialStop"
        }
        validateStopSide(stop = normalizedInitialStop, entryPrice = entryPrice, side = config.side)

        val riskUnitR = abs(entryPrice - normalizedInitialStop)
        require(riskUnitR.isFinite() && riskUnitR > 0.0) {
            "riskUnitR must be finite and > 0.0, got $riskUnitR"
        }

        if (atrSeed != null) {
            require(atrSeed.trWarmupCount >= 0) {
                "atrSeed.trWarmupCount must be >= 0, got ${atrSeed.trWarmupCount}"
            }
            require(atrSeed.trWarmupSum.isFinite() && atrSeed.trWarmupSum >= 0.0) {
                "atrSeed.trWarmupSum must be finite and >= 0.0, got ${atrSeed.trWarmupSum}"
            }
            atrSeed.prevClose?.let { prev ->
                require(prev.isFinite() && prev > 0.0) {
                    "atrSeed.prevClose must be finite and > 0.0, got $prev"
                }
            }
            atrSeed.emaRef?.let { ema ->
                require(ema.isFinite() && ema > 0.0) {
                    "atrSeed.emaRef must be finite and > 0.0, got $ema"
                }
            }
        }

        val seedAtrReady = atrSeed != null &&
            atrSeed.atrReady &&
            atrSeed.atr.isFinite() &&
            atrSeed.atr >= 0.0
        val seedAtr = if (seedAtrReady) atrSeed!!.atr else null

        return ChandelierState(
            config = config,
            entryPrice = entryPrice,
            initialStop = normalizedInitialStop,
            riskUnitR = riskUnitR,
            entryEpochSeconds = entryEpochSeconds,
            atr = seedAtr,
            atrReady = seedAtrReady,
            trWarmupCount = atrSeed?.trWarmupCount ?: 0,
            trWarmupSum = atrSeed?.trWarmupSum ?: 0.0,
            prevSettledClose = atrSeed?.prevClose,
            emaRef = atrSeed?.emaRef,
            anchorExtreme = entryPrice,
            peakR = 0.0,
            activeK = config.kTiers.first().kMultiplier,
            latchedKCap = null,
            rawCandidateStop = null,
            activeStop = normalizedInitialStop,
            phase = ChandelierPhase.INITIAL_STRUCTURAL,
            barsProcessed = 0
        )
    }

    /**
     * Evaluates a single OHLC [bar] against [state] and returns the next state and trigger event.
     */
    fun step(state: ChandelierState, bar: ChandelierBar): ChandelierStepResult {
        validateBar(bar)

        val side = state.config.side
        val sPrev = state.activeStop

        if (state.phase == ChandelierPhase.TRIGGERED) {
            return ChandelierStepResult(
                nextState = state,
                event = ChandelierEvent(
                    triggered = false,
                    isProvisionalSignal = false,
                    triggerReason = ChandelierTriggerReason.NONE,
                    fillPrice = null,
                    slippage = null,
                    activeStopEvaluated = sPrev,
                    stopDistancePct = computeDistancePct(bar.close, sPrev, side)
                )
            )
        }

        val isEntry = bar.isEntryBar || bar.epochSeconds <= state.entryEpochSeconds

        if (!bar.isSettled) {
            return evaluateProvisionalBar(
                state = state,
                bar = bar,
                isEntry = isEntry,
                sPrev = sPrev
            )
        }

        if (!isEntry) {
            evaluatePostEntryExit(state = state, bar = bar, sPrev = sPrev)?.let { exitResult ->
                return exitResult
            }
        }

        return advanceSettledState(state = state, bar = bar, sPrev = sPrev)
    }

    private fun evaluateProvisionalBar(
        state: ChandelierState,
        bar: ChandelierBar,
        isEntry: Boolean,
        sPrev: Double
    ): ChandelierStepResult {
        val side = state.config.side
        val distPct = computeDistancePct(bar.close, sPrev, side)

        if (isEntry || state.config.triggerMode == ChandelierTriggerMode.BAR_CLOSE) {
            return ChandelierStepResult(
                nextState = state,
                event = ChandelierEvent(
                    triggered = false,
                    isProvisionalSignal = false,
                    triggerReason = ChandelierTriggerReason.NONE,
                    fillPrice = null,
                    slippage = null,
                    activeStopEvaluated = sPrev,
                    stopDistancePct = distPct
                )
            )
        }

        val hit = when (side) {
            PositionSide.LONG -> bar.low <= sPrev
            PositionSide.SHORT -> bar.high >= sPrev
        }
        return ChandelierStepResult(
            nextState = state,
            event = ChandelierEvent(
                triggered = hit,
                isProvisionalSignal = hit,
                triggerReason = if (hit) ChandelierTriggerReason.INTRABAR_BREACH else ChandelierTriggerReason.NONE,
                fillPrice = if (hit) sPrev else null,
                slippage = if (hit) 0.0 else null,
                activeStopEvaluated = sPrev,
                stopDistancePct = distPct
            )
        )
    }

    private fun evaluatePostEntryExit(
        state: ChandelierState,
        bar: ChandelierBar,
        sPrev: Double
    ): ChandelierStepResult? {
        val side = state.config.side

        // Step A: Gap-through at open evaluated strictly against S_prev.
        val gappedThrough = when (side) {
            PositionSide.LONG -> bar.open <= sPrev
            PositionSide.SHORT -> bar.open >= sPrev
        }
        if (gappedThrough) {
            val fill = bar.open
            val slippage = abs(sPrev - bar.open)
            check(fill.isFinite() && slippage.isFinite()) { "Gap-open fill/slippage must be finite" }
            return ChandelierStepResult(
                nextState = state.copy(
                    phase = ChandelierPhase.TRIGGERED,
                    barsProcessed = state.barsProcessed + 1
                ),
                event = ChandelierEvent(
                    triggered = true,
                    isProvisionalSignal = false,
                    triggerReason = ChandelierTriggerReason.GAP_OPEN,
                    fillPrice = fill,
                    slippage = slippage,
                    activeStopEvaluated = sPrev,
                    stopDistancePct = computeDistancePct(bar.open, sPrev, side)
                )
            )
        }

        // Step B: Exit trigger vs S_prev (zero look-ahead).
        when (state.config.triggerMode) {
            ChandelierTriggerMode.BAR_CLOSE -> {
                val breached = when (side) {
                    PositionSide.LONG -> bar.close <= sPrev
                    PositionSide.SHORT -> bar.close >= sPrev
                }
                if (breached) {
                    val fill = bar.close
                    val slippage = maxOf(
                        0.0,
                        when (side) {
                            PositionSide.LONG -> sPrev - bar.close
                            PositionSide.SHORT -> bar.close - sPrev
                        }
                    )
                    check(fill.isFinite() && slippage.isFinite()) { "Bar-close fill/slippage must be finite" }
                    return ChandelierStepResult(
                        nextState = state.copy(
                            phase = ChandelierPhase.TRIGGERED,
                            barsProcessed = state.barsProcessed + 1
                        ),
                        event = ChandelierEvent(
                            triggered = true,
                            isProvisionalSignal = false,
                            triggerReason = ChandelierTriggerReason.BAR_CLOSE_BREACH,
                            fillPrice = fill,
                            slippage = slippage,
                            activeStopEvaluated = sPrev,
                            stopDistancePct = computeDistancePct(bar.close, sPrev, side)
                        )
                    )
                }
            }

            ChandelierTriggerMode.INTRABAR_TICK -> {
                val breached = when (side) {
                    PositionSide.LONG -> bar.low <= sPrev
                    PositionSide.SHORT -> bar.high >= sPrev
                }
                if (breached) {
                    return ChandelierStepResult(
                        nextState = state.copy(
                            phase = ChandelierPhase.TRIGGERED,
                            barsProcessed = state.barsProcessed + 1
                        ),
                        event = ChandelierEvent(
                            triggered = true,
                            isProvisionalSignal = false,
                            triggerReason = ChandelierTriggerReason.INTRABAR_BREACH,
                            fillPrice = sPrev,
                            slippage = 0.0,
                            activeStopEvaluated = sPrev,
                            stopDistancePct = computeDistancePct(bar.close, sPrev, side)
                        )
                    )
                }
            }
        }

        return null
    }

    private fun advanceSettledState(
        state: ChandelierState,
        bar: ChandelierBar,
        sPrev: Double
    ): ChandelierStepResult {
        val config = state.config
        val side = config.side

        // Wilder ATR update
        val tr = computeTrueRange(bar, state.prevSettledClose)
        val nextTrCount = state.trWarmupCount + 1
        val nextTrSum = state.trWarmupSum + tr
        check(nextTrSum.isFinite()) { "trWarmupSum must remain finite" }

        val nextAtrReady: Boolean
        val nextAtr: Double?
        if (!state.atrReady) {
            if (nextTrCount >= config.atrPeriod) {
                nextAtr = nextTrSum / config.atrPeriod
                nextAtrReady = true
            } else {
                nextAtr = null
                nextAtrReady = false
            }
        } else {
            val prevAtr = state.atr
                ?: error("State invariant violated: atrReady is true but atr is null")
            nextAtr = ((config.atrPeriod - 1) * prevAtr + tr) / config.atrPeriod
            nextAtrReady = true
        }
        if (nextAtr != null) {
            check(nextAtr.isFinite() && nextAtr >= 0.0) { "Computed ATR must be finite and >= 0.0" }
        }

        // EMA reference update
        val nextEmaRef = advanceEma(state.emaRef, bar.close, config.extensionEmaPeriod)

        // Trade-anchored favorable extreme E_t
        val barAnchorSample = when (side) {
            PositionSide.LONG -> when (config.anchorMode) {
                ChandelierAnchorMode.HIGHEST_CLOSE -> bar.close
                ChandelierAnchorMode.HIGHEST_HIGH -> bar.high
            }
            PositionSide.SHORT -> when (config.anchorMode) {
                ChandelierAnchorMode.HIGHEST_CLOSE -> bar.close
                ChandelierAnchorMode.HIGHEST_HIGH -> bar.low
            }
        }
        val nextAnchor = when (side) {
            PositionSide.LONG -> maxOf(state.anchorExtreme, barAnchorSample)
            PositionSide.SHORT -> minOf(state.anchorExtreme, barAnchorSample)
        }

        // Peak R-multiple
        val favorableExcursion = when (side) {
            PositionSide.LONG -> nextAnchor - state.entryPrice
            PositionSide.SHORT -> state.entryPrice - nextAnchor
        }
        val nextPeakR = maxOf(state.peakR, favorableExcursion / state.riskUnitR)
        check(nextPeakR.isFinite()) { "nextPeakR must be finite" }

        // Dynamic K-tier resolution + extension guard
        val tierK = config.kTiers.last { it.minPeakR <= nextPeakR }.kMultiplier
        val isExtended = config.extensionGuardEnabled &&
            nextAtrReady &&
            nextAtr != null &&
            abs(bar.close - nextEmaRef) > config.extensionAtrMultiple * nextAtr

        val nextLatchedCap: Double?
        val effectiveK: Double
        if (isExtended) {
            val extendedK = minOf(tierK, config.extensionKFloor)
            when (config.extensionGuardMode) {
                ExtensionGuardMode.TRANSIENT -> {
                    nextLatchedCap = state.latchedKCap
                    effectiveK = extendedK
                }
                ExtensionGuardMode.LATCHED -> {
                    val cap = minOf(state.latchedKCap ?: Double.POSITIVE_INFINITY, extendedK)
                    nextLatchedCap = cap
                    effectiveK = minOf(tierK, cap)
                }
            }
        } else {
            nextLatchedCap = state.latchedKCap
            effectiveK = if (
                config.extensionGuardEnabled &&
                config.extensionGuardMode == ExtensionGuardMode.LATCHED &&
                nextLatchedCap != null
            ) {
                minOf(tierK, nextLatchedCap)
            } else {
                tierK
            }
        }
        check(effectiveK.isFinite() && effectiveK > 0.0) { "effectiveK must be finite and > 0.0" }

        // Candidate stop + Rule 612 conservative rounding + monotonic ratchet
        var nextRawCandidate = state.rawCandidateStop
        var newStop = sPrev
        var nextPhase = state.phase

        if (nextAtrReady && nextAtr != null && nextPeakR >= config.activationR) {
            val candidate = when (side) {
                PositionSide.LONG -> nextAnchor - effectiveK * nextAtr
                PositionSide.SHORT -> nextAnchor + effectiveK * nextAtr
            }
            if (candidate.isFinite() && candidate > 0.0) {
                nextRawCandidate = candidate
                val roundedCandidate = if (config.applyRule612TickRounding) {
                    ChandelierTickRounder.roundConservative(candidate, side)
                } else {
                    candidate
                }
                if (roundedCandidate.isFinite() && roundedCandidate > 0.0) {
                    newStop = when (side) {
                        PositionSide.LONG -> maxOf(sPrev, roundedCandidate)
                        PositionSide.SHORT -> minOf(sPrev, roundedCandidate)
                    }
                    val crossedInitial = when (side) {
                        PositionSide.LONG -> roundedCandidate > state.initialStop
                        PositionSide.SHORT -> roundedCandidate < state.initialStop
                    }
                    nextPhase = if (state.phase == ChandelierPhase.CHANDELIER_ACTIVE || crossedInitial) {
                        ChandelierPhase.CHANDELIER_ACTIVE
                    } else {
                        ChandelierPhase.INITIAL_STRUCTURAL
                    }
                }
            }
        }

        val nextState = state.copy(
            atr = nextAtr,
            atrReady = nextAtrReady,
            trWarmupCount = nextTrCount,
            trWarmupSum = nextTrSum,
            prevSettledClose = bar.close,
            emaRef = nextEmaRef,
            anchorExtreme = nextAnchor,
            peakR = nextPeakR,
            activeK = effectiveK,
            latchedKCap = nextLatchedCap,
            rawCandidateStop = nextRawCandidate,
            activeStop = newStop,
            phase = nextPhase,
            barsProcessed = state.barsProcessed + 1
        )

        return ChandelierStepResult(
            nextState = nextState,
            event = ChandelierEvent(
                triggered = false,
                isProvisionalSignal = false,
                triggerReason = ChandelierTriggerReason.NONE,
                fillPrice = null,
                slippage = null,
                activeStopEvaluated = sPrev,
                stopDistancePct = computeDistancePct(bar.close, newStop, side)
            )
        )
    }

    private fun validateBar(bar: ChandelierBar) {
        require(bar.open.isFinite() && bar.open > 0.0) { "bar.open must be finite and > 0.0, got ${bar.open}" }
        require(bar.high.isFinite() && bar.high > 0.0) { "bar.high must be finite and > 0.0, got ${bar.high}" }
        require(bar.low.isFinite() && bar.low > 0.0) { "bar.low must be finite and > 0.0, got ${bar.low}" }
        require(bar.close.isFinite() && bar.close > 0.0) { "bar.close must be finite and > 0.0, got ${bar.close}" }
        val maxOpenClose = maxOf(bar.open, bar.close)
        val minOpenClose = minOf(bar.open, bar.close)
        require(bar.high >= maxOpenClose) {
            "bar.high (${bar.high}) must be >= max(open, close) ($maxOpenClose)"
        }
        require(bar.low <= minOpenClose) {
            "bar.low (${bar.low}) must be <= min(open, close) ($minOpenClose)"
        }
    }

    private fun validateStopSide(stop: Double, entryPrice: Double, side: PositionSide) {
        when (side) {
            PositionSide.LONG -> require(stop < entryPrice) {
                "LONG stop ($stop) must be strictly below entryPrice ($entryPrice)"
            }
            PositionSide.SHORT -> require(stop > entryPrice) {
                "SHORT stop ($stop) must be strictly above entryPrice ($entryPrice)"
            }
        }
    }

    private fun computeTrueRange(bar: ChandelierBar, prevClose: Double?): Double {
        val highLow = bar.high - bar.low
        val tr = if (prevClose == null) {
            highLow
        } else {
            maxOf(
                highLow,
                abs(bar.high - prevClose),
                abs(bar.low - prevClose)
            )
        }
        check(tr.isFinite() && tr >= 0.0) { "True range must be finite and >= 0.0, got $tr" }
        return tr
    }

    private fun advanceEma(prevEma: Double?, close: Double, emaPeriod: Int): Double {
        val alpha = 2.0 / (emaPeriod + 1.0)
        val ema = if (prevEma == null) close else alpha * close + (1.0 - alpha) * prevEma
        check(ema.isFinite() && ema > 0.0) { "EMA reference must be finite and > 0.0, got $ema" }
        return ema
    }

    private fun computeDistancePct(referencePrice: Double, stopPrice: Double, side: PositionSide): Double? {
        if (!referencePrice.isFinite() || referencePrice <= 0.0 || !stopPrice.isFinite()) return null
        val pct = when (side) {
            PositionSide.LONG -> (referencePrice - stopPrice) / referencePrice * 100.0
            PositionSide.SHORT -> (stopPrice - referencePrice) / referencePrice * 100.0
        }
        return pct.takeIf { it.isFinite() }
    }
}
