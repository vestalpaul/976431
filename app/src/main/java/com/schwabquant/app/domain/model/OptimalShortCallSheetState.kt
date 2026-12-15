package com.schwabquant.app.domain.model

data class OptimalShortCallSheetState(
    val leapsLeg: PmccOptionLeg,
    val currentShortLeg: PmccOptionLeg? = null,
    val filterConfig: ShortCallFilterConfig = ShortCallFilterConfig(),
    val isLoading: Boolean = false,
    val errorMessage: String? = null,
    val result: ShortCallEvaluationResult? = null,
    val availableUncoveredLots: Int = 1,
    val stagingBlockedReason: String? = null,
    val isDemoChain: Boolean = false
)
