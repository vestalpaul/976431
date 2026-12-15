package com.schwabquant.app.domain.model

import com.schwabquant.app.domain.usecase.ExecutionDomainFirewall

sealed interface ExecutionAccount {
    val rawAccountHash: String
    val isShadow: Boolean

    data object ShadowPaper : ExecutionAccount {
        override val rawAccountHash: String = ExecutionDomainFirewall.SHADOW_ACCOUNT_HASH
        override val isShadow: Boolean = true
    }

    data class LiveBrokerage(val accountHash: String) : ExecutionAccount {
        init {
            val trimmed = accountHash.trim()
            require(trimmed.isNotEmpty()) {
                "Live brokerage accountHash must not be blank."
            }
            require(trimmed == accountHash) {
                "Live brokerage accountHash must be trimmed."
            }
            require(!ExecutionDomainFirewall.isShadowAccountHash(trimmed)) {
                "Refusing to construct LiveBrokerage with shadow account hash '$trimmed'."
            }
        }

        override val rawAccountHash: String get() = accountHash
        override val isShadow: Boolean = false
    }
}
