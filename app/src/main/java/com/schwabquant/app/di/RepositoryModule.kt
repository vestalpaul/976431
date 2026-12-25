package com.schwabquant.app.di

import com.schwabquant.app.core.quant.analyzer.AssetLadderOddsProvider
import com.schwabquant.app.core.quant.analyzer.LadderOddsProvider
import com.schwabquant.app.data.repository.AuthRepositoryImpl
import com.schwabquant.app.data.repository.CustomThinkScriptRepositoryImpl
import com.schwabquant.app.data.repository.MarketDataRepositoryImpl
import com.schwabquant.app.data.repository.MarketNewsRepositoryImpl
import com.schwabquant.app.data.repository.OrderRepositoryImpl
import com.schwabquant.app.data.repository.PmccLedgerRepositoryImpl
import com.schwabquant.app.data.repository.PortfolioRepositoryImpl
import com.schwabquant.app.data.repository.SentinelRepositoryImpl
import com.schwabquant.app.data.repository.ShortDteBacktestDataRepositoryImpl
import com.schwabquant.app.data.repository.ShortDteConfigRepositoryImpl
import com.schwabquant.app.domain.repository.AuthRepository
import com.schwabquant.app.domain.repository.CustomThinkScriptRepository
import com.schwabquant.app.domain.repository.MarketDataRepository
import com.schwabquant.app.domain.repository.MarketNewsRepository
import com.schwabquant.app.domain.repository.OrderRepository
import com.schwabquant.app.domain.repository.PmccLedgerRepository
import com.schwabquant.app.domain.repository.PortfolioRepository
import com.schwabquant.app.domain.repository.SentinelRepository
import com.schwabquant.app.domain.repository.ShortDteBacktestDataRepository
import com.schwabquant.app.domain.repository.ShortDteConfigRepository
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class RepositoryModule {

    @Binds
    @Singleton
    abstract fun bindAuthRepository(impl: AuthRepositoryImpl): AuthRepository

    @Binds
    @Singleton
    abstract fun bindPortfolioRepository(impl: PortfolioRepositoryImpl): PortfolioRepository

    @Binds
    @Singleton
    abstract fun bindMarketDataRepository(impl: MarketDataRepositoryImpl): MarketDataRepository

    @Binds
    @Singleton
    abstract fun bindMarketNewsRepository(impl: MarketNewsRepositoryImpl): MarketNewsRepository

    @Binds
    @Singleton
    abstract fun bindOrderRepository(impl: OrderRepositoryImpl): OrderRepository

    @Binds
    @Singleton
    abstract fun bindSentinelRepository(impl: SentinelRepositoryImpl): SentinelRepository

    @Binds
    @Singleton
    abstract fun bindPmccLedgerRepository(impl: PmccLedgerRepositoryImpl): PmccLedgerRepository

    @Binds
    @Singleton
    abstract fun bindLadderOddsProvider(impl: AssetLadderOddsProvider): LadderOddsProvider

    @Binds
    @Singleton
    abstract fun bindCustomThinkScriptRepository(
        impl: CustomThinkScriptRepositoryImpl
    ): CustomThinkScriptRepository

    @Binds
    @Singleton
    abstract fun bindShortDteConfigRepository(
        impl: ShortDteConfigRepositoryImpl
    ): ShortDteConfigRepository

    @Binds
    @Singleton
    abstract fun bindShortDteBacktestDataRepository(
        impl: ShortDteBacktestDataRepositoryImpl
    ): ShortDteBacktestDataRepository
}
