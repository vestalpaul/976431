package com.schwabquant.app.core.quant.studies

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Pure-JVM primitive DoubleArray technical study math shared between [ToSStudyEngine]
 * and the sandboxed thinkScript `reference StudyName(...)` registry.
 */
object ToSStudyMath {

    fun smaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteCount = 0
        var sum = 0.0
        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteCount = 0
                sum = 0.0
                continue
            }
            sum += v
            if (!sum.isFinite()) {
                finiteCount = 0
                sum = 0.0
                continue
            }
            finiteCount++
            if (finiteCount > period) {
                sum -= values[i - period]
                if (!sum.isFinite()) {
                    finiteCount = 0
                    sum = 0.0
                    continue
                }
                finiteCount = period
            }
            if (finiteCount == period) {
                val avg = sum / period
                if (avg.isFinite()) out[i] = avg
            }
        }
        return out
    }

    fun emaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val k = 2.0 / (period + 1.0)
        var finiteRun = 0
        var sum = 0.0
        var prevEma = Double.NaN

        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteRun = 0
                sum = 0.0
                prevEma = Double.NaN
                continue
            }
            if (!prevEma.isFinite()) {
                sum += v
                finiteRun++
                if (finiteRun == period) {
                    prevEma = sum / period
                    out[i] = prevEma
                }
            } else {
                val ema = v * k + prevEma * (1.0 - k)
                out[i] = ema
                prevEma = ema
            }
        }
        return out
    }

    fun rmaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteRun = 0
        var sum = 0.0
        var prevRma = Double.NaN

        for (i in 0 until n) {
            val v = values[i]
            if (!v.isFinite()) {
                finiteRun = 0
                sum = 0.0
                prevRma = Double.NaN
                continue
            }
            if (!prevRma.isFinite()) {
                sum += v
                finiteRun++
                if (finiteRun == period) {
                    prevRma = sum / period
                    out[i] = prevRma
                }
            } else {
                val rma = (prevRma * (period - 1) + v) / period
                out[i] = rma
                prevRma = rma
            }
        }
        return out
    }

    fun wmaArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val denom = period * (period + 1) / 2.0
        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                var weightedSum = 0.0
                val start = i - period + 1
                for (j in 0 until period) {
                    weightedSum += (j + 1) * values[start + j]
                }
                out[i] = weightedSum / denom
            }
        }
        return out
    }

    fun hmaArray(values: DoubleArray, period: Int): DoubleArray {
        if (period <= 0 || values.isEmpty()) return DoubleArray(values.size) { Double.NaN }
        val halfPeriod = max(1, period / 2)
        val sqrtPeriod = max(1, sqrt(period.toDouble()).roundToInt())
        val wmaHalf = wmaArray(values, halfPeriod)
        val wmaFull = wmaArray(values, period)
        val diff = DoubleArray(values.size) { i ->
            if (wmaHalf[i].isFinite() && wmaFull[i].isFinite()) 2.0 * wmaHalf[i] - wmaFull[i] else Double.NaN
        }
        return wmaArray(diff, sqrtPeriod)
    }

    fun vwmaArray(values: DoubleArray, volumes: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period || volumes.size < n) return out

        for (i in period - 1 until n) {
            var pvSum = 0.0
            var vSum = 0.0
            var pSum = 0.0
            var valid = true
            for (j in i - period + 1..i) {
                if (!values[j].isFinite()) {
                    valid = false
                    break
                }
                val vol = if (volumes[j].isFinite() && volumes[j] >= 0.0) volumes[j] else 0.0
                pvSum += values[j] * vol
                vSum += vol
                pSum += values[j]
            }
            if (valid) {
                out[i] = if (vSum > 0.0) pvSum / vSum else pSum / period
            }
        }
        return out
    }

    fun popStdDevArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        val means = smaArray(values, period)
        for (i in period - 1 until n) {
            val mean = means[i]
            if (!mean.isFinite()) continue
            var sqDiffSum = 0.0
            for (j in i - period + 1..i) {
                val d = values[j] - mean
                sqDiffSum += d * d
            }
            out[i] = sqrt(max(0.0, sqDiffSum / period))
        }
        return out
    }

    fun linRegEndpointArray(values: DoubleArray, period: Int): DoubleArray =
        linRegWithResidualStdDev(values, period).first

    fun linRegSlopeArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val slopes = DoubleArray(n) { Double.NaN }
        if (period < 2 || n < period) return slopes

        val p = period.toDouble()
        val sumX = p * (p - 1.0) / 2.0
        val sumX2 = (p - 1.0) * p * (2.0 * p - 1.0) / 6.0
        val denom = p * sumX2 - sumX * sumX
        if (denom <= 0.0) return slopes

        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                val start = i - period + 1
                var sumY = 0.0
                var sumXY = 0.0
                for (x in 0 until period) {
                    val y = values[start + x]
                    sumY += y
                    sumXY += x * y
                }
                slopes[i] = (p * sumXY - sumX * sumY) / denom
            }
        }
        return slopes
    }

    fun linRegWithResidualStdDev(values: DoubleArray, period: Int): Pair<DoubleArray, DoubleArray> {
        val n = values.size
        val endpoints = DoubleArray(n) { Double.NaN }
        val residSd = DoubleArray(n) { Double.NaN }
        if (period < 2 || n < period) return endpoints to residSd

        val p = period.toDouble()
        val sumX = p * (p - 1.0) / 2.0
        val sumX2 = (p - 1.0) * p * (2.0 * p - 1.0) / 6.0
        val denom = p * sumX2 - sumX * sumX
        if (denom <= 0.0) return endpoints to residSd

        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                val start = i - period + 1
                var sumY = 0.0
                var sumXY = 0.0
                for (x in 0 until period) {
                    val y = values[start + x]
                    sumY += y
                    sumXY += x * y
                }
                val slope = (p * sumXY - sumX * sumY) / denom
                val intercept = (sumY - slope * sumX) / p
                endpoints[i] = intercept + slope * (p - 1.0)

                var sqErr = 0.0
                for (x in 0 until period) {
                    val err = values[start + x] - (intercept + slope * x)
                    sqErr += err * err
                }
                residSd[i] = sqrt(max(0.0, sqErr / period))
            }
        }
        return endpoints to residSd
    }

    fun rollingMaxArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        for (i in period - 1 until n) {
            var m = Double.NEGATIVE_INFINITY
            var valid = true
            for (j in i - period + 1..i) {
                val v = values[j]
                if (!v.isFinite()) {
                    valid = false
                    break
                }
                if (v > m) m = v
            }
            if (valid && m.isFinite()) out[i] = m
        }
        return out
    }

    fun rollingMinArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        for (i in period - 1 until n) {
            var m = Double.POSITIVE_INFINITY
            var valid = true
            for (j in i - period + 1..i) {
                val v = values[j]
                if (!v.isFinite()) {
                    valid = false
                    break
                }
                if (v < m) m = v
            }
            if (valid && m.isFinite()) out[i] = m
        }
        return out
    }

    fun midpointArray(highs: DoubleArray, lows: DoubleArray, period: Int): DoubleArray {
        val hh = rollingMaxArray(highs, period)
        val ll = rollingMinArray(lows, period)
        return DoubleArray(highs.size) { i ->
            if (hh[i].isFinite() && ll[i].isFinite()) (hh[i] + ll[i]) / 2.0 else Double.NaN
        }
    }

    fun trueRangeArray(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray): DoubleArray {
        val n = minOf(highs.size, lows.size, closes.size)
        if (n == 0) return DoubleArray(0)
        return DoubleArray(n) { i ->
            val h = highs[i]
            val l = lows[i]
            val c = closes[i]
            if (!h.isFinite() || !l.isFinite() || !c.isFinite()) {
                Double.NaN
            } else if (i == 0 || !closes[i - 1].isFinite()) {
                h - l
            } else {
                val prevC = closes[i - 1]
                max(h, prevC) - min(l, prevC)
            }
        }
    }

    fun wilderAtrArray(highs: DoubleArray, lows: DoubleArray, closes: DoubleArray, period: Int): DoubleArray {
        val tr = trueRangeArray(highs, lows, closes)
        return rmaArray(tr, period)
    }

    fun parabolicSarArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        step: Double,
        maxAf: Double
    ): DoubleArray {
        val n = minOf(highs.size, lows.size, closes.size)
        val out = DoubleArray(n) { Double.NaN }
        if (n < 2 || !step.isFinite() || !maxAf.isFinite()) return out
        if (!highs[0].isFinite() || !highs[1].isFinite() ||
            !lows[0].isFinite() || !lows[1].isFinite() ||
            !closes[0].isFinite() || !closes[1].isFinite()
        ) {
            return out
        }

        var isUp = closes[1] >= closes[0]
        var sar = if (isUp) lows[0] else highs[0]
        var ep = if (isUp) max(highs[0], highs[1]) else min(lows[0], lows[1])
        var af = min(step, maxAf)
        out[1] = sar

        for (i in 2 until n) {
            if (!highs[i].isFinite() || !lows[i].isFinite() || !closes[i].isFinite() ||
                !highs[i - 1].isFinite() || !lows[i - 1].isFinite() ||
                !highs[i - 2].isFinite() || !lows[i - 2].isFinite() ||
                !sar.isFinite() || !ep.isFinite()
            ) {
                continue
            }
            var nextSar = sar + af * (ep - sar)
            if (!nextSar.isFinite()) continue
            if (isUp) {
                nextSar = min(nextSar, min(lows[i - 1], lows[i - 2]))
                if (lows[i] < nextSar) {
                    isUp = false
                    sar = max(ep, highs[i])
                    ep = lows[i]
                    af = min(step, maxAf)
                } else {
                    sar = nextSar
                    if (highs[i] > ep) {
                        ep = highs[i]
                        af = min(maxAf, af + step)
                    }
                }
            } else {
                nextSar = max(nextSar, max(highs[i - 1], highs[i - 2]))
                if (highs[i] > nextSar) {
                    isUp = true
                    sar = min(ep, lows[i])
                    ep = highs[i]
                    af = min(step, maxAf)
                } else {
                    sar = nextSar
                    if (lows[i] < ep) {
                        ep = lows[i]
                        af = min(maxAf, af + step)
                    }
                }
            }
            if (sar.isFinite()) {
                out[i] = sar
            }
        }
        return out
    }

    fun atrTrailingStopArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        atrPeriod: Int,
        multiplier: Double
    ): DoubleArray {
        val n = minOf(highs.size, lows.size, closes.size)
        val out = DoubleArray(n) { Double.NaN }
        val atr = wilderAtrArray(highs, lows, closes, atrPeriod)
        var prevStop = Double.NaN

        for (i in 0 until n) {
            if (!atr[i].isFinite() || !closes[i].isFinite() || !multiplier.isFinite()) continue
            val loss = multiplier * atr[i]
            if (!loss.isFinite()) continue
            val close = closes[i]
            val prevClose = if (i > 0 && closes[i - 1].isFinite()) closes[i - 1] else close
            val stop = if (!prevStop.isFinite()) {
                if (close >= prevClose) close - loss else close + loss
            } else {
                when {
                    close > prevStop && prevClose > prevStop -> max(prevStop, close - loss)
                    close < prevStop && prevClose < prevStop -> min(prevStop, close + loss)
                    close > prevStop -> close - loss
                    else -> close + loss
                }
            }
            if (stop.isFinite()) {
                out[i] = stop
                prevStop = stop
            }
        }
        return out
    }

    fun rsiArray(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period < 1 || n < period + 1) return out

        var prevPrice = Double.NaN
        var seeded = false
        var deltaCount = 0
        var sumGain = 0.0
        var sumLoss = 0.0
        var avgGain = Double.NaN
        var avgLoss = Double.NaN

        for (i in 0 until n) {
            val price = values[i]
            if (!price.isFinite()) {
                prevPrice = Double.NaN
                seeded = false
                deltaCount = 0
                sumGain = 0.0
                sumLoss = 0.0
                avgGain = Double.NaN
                avgLoss = Double.NaN
                continue
            }
            if (!prevPrice.isFinite()) {
                prevPrice = price
                continue
            }
            val diff = price - prevPrice
            prevPrice = price
            val gain = if (diff > 0.0) diff else 0.0
            val loss = if (diff < 0.0) -diff else 0.0

            if (!seeded) {
                sumGain += gain
                sumLoss += loss
                deltaCount++
                if (deltaCount == period) {
                    avgGain = sumGain / period
                    avgLoss = sumLoss / period
                    seeded = true
                    out[i] = rsiFromAverages(avgGain, avgLoss)
                }
            } else {
                avgGain = (avgGain * (period - 1) + gain) / period
                avgLoss = (avgLoss * (period - 1) + loss) / period
                out[i] = rsiFromAverages(avgGain, avgLoss)
            }
        }
        return out
    }

    fun rsiFromAverages(avgGain: Double, avgLoss: Double): Double = when {
        !avgGain.isFinite() || !avgLoss.isFinite() -> Double.NaN
        avgGain <= 0.0 && avgLoss <= 0.0 -> 50.0
        avgLoss <= 0.0 -> 100.0
        avgGain <= 0.0 -> 0.0
        else -> {
            val raw = 100.0 - 100.0 / (1.0 + avgGain / avgLoss)
            if (raw.isFinite()) raw.coerceIn(0.0, 100.0) else 100.0
        }
    }

    fun rawStochasticArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        period: Int
    ): DoubleArray {
        val hh = rollingMaxArray(highs, period)
        val ll = rollingMinArray(lows, period)
        return DoubleArray(closes.size) { i ->
            if (!hh[i].isFinite() || !ll[i].isFinite() || !closes[i].isFinite()) {
                Double.NaN
            } else {
                val range = hh[i] - ll[i]
                if (range <= 0.0) 50.0 else 100.0 * (closes[i] - ll[i]) / range
            }
        }
    }

    fun stochasticOverSeries(values: DoubleArray, period: Int): DoubleArray {
        val n = values.size
        val out = DoubleArray(n) { Double.NaN }
        if (period <= 0 || n < period) return out

        var finiteRun = 0
        for (i in 0 until n) {
            if (!values[i].isFinite()) {
                finiteRun = 0
                continue
            }
            finiteRun++
            if (finiteRun >= period) {
                var minV = Double.POSITIVE_INFINITY
                var maxV = Double.NEGATIVE_INFINITY
                for (j in i - period + 1..i) {
                    val v = values[j]
                    if (v < minV) minV = v
                    if (v > maxV) maxV = v
                }
                val range = maxV - minV
                out[i] = if (range <= 0.0) 50.0 else 100.0 * (values[i] - minV) / range
            }
        }
        return out
    }

    fun williamsRArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        period: Int
    ): DoubleArray {
        val hh = rollingMaxArray(highs, period)
        val ll = rollingMinArray(lows, period)
        return DoubleArray(closes.size) { i ->
            if (!hh[i].isFinite() || !ll[i].isFinite() || !closes[i].isFinite()) {
                Double.NaN
            } else {
                val range = hh[i] - ll[i]
                if (range <= 0.0) -50.0 else -100.0 * (hh[i] - closes[i]) / range
            }
        }
    }

    fun cciArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        period: Int
    ): DoubleArray {
        val n = minOf(highs.size, lows.size, closes.size)
        val out = DoubleArray(n) { Double.NaN }
        if (period < 2 || n < period) return out

        val tp = DoubleArray(n) { i -> (highs[i] + lows[i] + closes[i]) / 3.0 }
        val smaTp = smaArray(tp, period)

        for (i in period - 1 until n) {
            val mean = smaTp[i]
            if (!mean.isFinite()) continue
            var devSum = 0.0
            for (j in i - period + 1..i) {
                devSum += abs(tp[j] - mean)
            }
            val meanDev = devSum / period
            out[i] = if (meanDev <= 0.0) 0.0 else (tp[i] - mean) / (0.015 * meanDev)
        }
        return out
    }

    fun mfiArray(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        volumes: DoubleArray,
        period: Int
    ): DoubleArray {
        val n = minOf(highs.size, lows.size, closes.size, volumes.size)
        val out = DoubleArray(n) { Double.NaN }
        if (period < 1 || n < period + 1) return out

        val tp = DoubleArray(n) { i ->
            val h = highs[i]
            val l = lows[i]
            val c = closes[i]
            if (h.isFinite() && l.isFinite() && c.isFinite()) (h + l + c) / 3.0 else Double.NaN
        }
        val posFlow = DoubleArray(n)
        val negFlow = DoubleArray(n)
        for (i in 1 until n) {
            val v = volumes[i]
            if (!tp[i].isFinite() || !tp[i - 1].isFinite() || !v.isFinite()) continue
            val rmf = tp[i] * v
            if (!rmf.isFinite()) continue
            if (tp[i] > tp[i - 1]) {
                posFlow[i] = rmf
            } else if (tp[i] < tp[i - 1]) {
                negFlow[i] = rmf
            }
        }

        for (i in period until n) {
            var posSum = 0.0
            var negSum = 0.0
            var valid = true
            for (j in i - period + 1..i) {
                if (!tp[j].isFinite() || !volumes[j].isFinite()) {
                    valid = false
                    break
                }
                posSum += posFlow[j]
                negSum += negFlow[j]
            }
            if (!valid || !posSum.isFinite() || !negSum.isFinite()) continue
            out[i] = when {
                posSum == 0.0 && negSum == 0.0 -> 50.0
                negSum == 0.0 -> 100.0
                posSum == 0.0 -> 0.0
                else -> 100.0 - 100.0 / (1.0 + posSum / negSum)
            }
        }
        return out
    }

    fun obvArray(closes: DoubleArray, volumes: DoubleArray): DoubleArray {
        val n = minOf(closes.size, volumes.size)
        val out = DoubleArray(n)
        if (n == 0) return out
        out[0] = if (closes[0].isFinite() && volumes[0].isFinite()) 0.0 else Double.NaN
        for (i in 1 until n) {
            val prev = out[i - 1]
            if (!closes[i].isFinite() || !closes[i - 1].isFinite() || !volumes[i].isFinite()) {
                out[i] = prev
                continue
            }
            val base = if (prev.isFinite()) prev else 0.0
            val delta = when {
                closes[i] > closes[i - 1] -> volumes[i]
                closes[i] < closes[i - 1] -> -volumes[i]
                else -> 0.0
            }
            val next = base + delta
            out[i] = if (next.isFinite()) next else base
        }
        return out
    }

    data class AdxDmiResult(
        val adx: DoubleArray,
        val plusDi: DoubleArray,
        val minusDi: DoubleArray
    )

    fun adxDmiArrays(
        highs: DoubleArray,
        lows: DoubleArray,
        closes: DoubleArray,
        period: Int
    ): AdxDmiResult {
        val n = minOf(highs.size, lows.size, closes.size)
        val plusDi = DoubleArray(n) { Double.NaN }
        val minusDi = DoubleArray(n) { Double.NaN }
        val adx = DoubleArray(n) { Double.NaN }

        if (period >= 1 && n >= period + 1) {
            val tr = DoubleArray(n) { Double.NaN }
            val plusDm = DoubleArray(n) { Double.NaN }
            val minusDm = DoubleArray(n) { Double.NaN }
            for (i in 1 until n) {
                if (!highs[i].isFinite() || !lows[i].isFinite() ||
                    !highs[i - 1].isFinite() || !lows[i - 1].isFinite() || !closes[i - 1].isFinite()
                ) {
                    continue
                }
                val upMove = highs[i] - highs[i - 1]
                val downMove = lows[i - 1] - lows[i]
                plusDm[i] = if (upMove > downMove && upMove > 0.0) upMove else 0.0
                minusDm[i] = if (downMove > upMove && downMove > 0.0) downMove else 0.0
                val hl = highs[i] - lows[i]
                val hc = abs(highs[i] - closes[i - 1])
                val lc = abs(lows[i] - closes[i - 1])
                tr[i] = max(hl, max(hc, lc))
            }

            val smoothTr = rmaArray(tr, period)
            val smoothPlusDm = rmaArray(plusDm, period)
            val smoothMinusDm = rmaArray(minusDm, period)
            val dx = DoubleArray(n) { Double.NaN }

            for (i in period until n) {
                val sTr = smoothTr[i]
                val sP = smoothPlusDm[i]
                val sM = smoothMinusDm[i]
                if (sTr.isFinite() && sP.isFinite() && sM.isFinite()) {
                    plusDi[i] = if (sTr <= 0.0) 0.0 else 100.0 * sP / sTr
                    minusDi[i] = if (sTr <= 0.0) 0.0 else 100.0 * sM / sTr
                    val sum = plusDi[i] + minusDi[i]
                    dx[i] = if (sum <= 0.0) 0.0 else 100.0 * abs(plusDi[i] - minusDi[i]) / sum
                }
            }
            val adxRma = rmaArray(dx, period)
            for (i in 0 until n) {
                adx[i] = adxRma[i]
            }
        }
        return AdxDmiResult(adx = adx, plusDi = plusDi, minusDi = minusDi)
    }
}
