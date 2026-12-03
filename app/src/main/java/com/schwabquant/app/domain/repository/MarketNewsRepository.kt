package com.schwabquant.app.domain.repository

import com.schwabquant.app.domain.model.MarketNewsFeedResult

interface MarketNewsRepository {
    suspend fun getNewsForSymbol(
        symbol: String,
        forceRefresh: Boolean = false
    ): MarketNewsFeedResult
}
