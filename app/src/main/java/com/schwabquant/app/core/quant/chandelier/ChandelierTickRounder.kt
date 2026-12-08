package com.schwabquant.app.core.quant.chandelier

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * SEC Rule 612 minimum tick-size rounder for stop levels and protective limit collars.
 *
 * Prices `>= $1.00` round to `$0.01` increments (`scale = 2`); prices `< $1.00` round to
 * `$0.0001` sub-penny increments (`scale = 4`).
 */
object ChandelierTickRounder {

    private const val PENNY_SCALE = 2
    private const val SUB_PENNY_SCALE = 4

    /**
     * Rounds a stop candidate conservatively so tick normalization never loosens protection:
     * - [PositionSide.LONG]: rounds UP ([RoundingMode.CEILING])
     * - [PositionSide.SHORT]: rounds DOWN ([RoundingMode.FLOOR])
     */
    fun roundConservative(price: Double, side: PositionSide): Double {
        val mode = when (side) {
            PositionSide.LONG -> RoundingMode.CEILING
            PositionSide.SHORT -> RoundingMode.FLOOR
        }
        return roundByRule612(price, mode)
    }

    /**
     * Rounds a protective limit-collar price safely in the direction of fill execution:
     * - `isBuyToCover = true` (closing a SHORT): rounds UP ([RoundingMode.CEILING])
     * - `isBuyToCover = false` (selling a LONG): rounds DOWN ([RoundingMode.FLOOR])
     */
    fun roundLimitForCollar(price: Double, isBuyToCover: Boolean): Double {
        val mode = if (isBuyToCover) RoundingMode.CEILING else RoundingMode.FLOOR
        return roundByRule612(price, mode)
    }

    private fun roundByRule612(price: Double, roundingMode: RoundingMode): Double {
        require(price.isFinite() && price > 0.0) {
            "Price must be finite and > 0.0, got $price"
        }
        val bd = BigDecimal.valueOf(price)
        val scale = if (bd >= BigDecimal.ONE) PENNY_SCALE else SUB_PENNY_SCALE
        val rounded = bd.setScale(scale, roundingMode).toDouble()
        check(rounded.isFinite()) { "Rounded price is not finite for input $price" }
        return rounded
    }
}
