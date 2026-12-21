package com.schwabquant.app.presentation.navigation

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FactCheck
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.QueryStats
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.ui.graphics.vector.ImageVector

import com.schwabquant.app.data.remote.dto.SchwabSymbolNormalizer
import java.net.URLEncoder

object NavRoutes {
    const val DASHBOARD = "dashboard"
    const val SCANNER = "scanner"
    const val REGIME = "regime"
    const val SENTINEL = "sentinel"
    const val SETTINGS = "settings"
    const val SCHWAB_AUTH_SETUP = "schwab_auth_setup"
    const val SHORT_DTE_DESK = "short_dte_desk"
    const val MARKET_DETAIL_ARG_SYMBOL = "symbol"
    const val MARKET_DETAIL_ROUTE = "market/{$MARKET_DETAIL_ARG_SYMBOL}"

    fun marketDetail(rawSymbol: String): String {
        val clean = SchwabSymbolNormalizer.toDisplaySymbol(rawSymbol).ifBlank { "SPY" }
        return "market/${URLEncoder.encode(clean, Charsets.UTF_8.name())}"
    }

    val VALID_ROUTES: Set<String> = setOf(
        DASHBOARD,
        SCANNER,
        REGIME,
        SENTINEL,
        SETTINGS,
        SCHWAB_AUTH_SETUP,
        SHORT_DTE_DESK
    )
}

enum class BottomNavDestination(
    val route: String,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    DASHBOARD(
        route = NavRoutes.DASHBOARD,
        label = "Portfolio",
        selectedIcon = Icons.Filled.AccountBalanceWallet,
        unselectedIcon = Icons.Outlined.AccountBalanceWallet
    ),
    SCANNER(
        route = NavRoutes.SCANNER,
        label = "Scanner",
        selectedIcon = Icons.Filled.QueryStats,
        unselectedIcon = Icons.Outlined.QueryStats
    ),
    REGIME(
        route = NavRoutes.REGIME,
        label = "Regime",
        selectedIcon = Icons.AutoMirrored.Filled.FactCheck,
        unselectedIcon = Icons.AutoMirrored.Outlined.FactCheck
    ),
    SENTINEL(
        route = NavRoutes.SENTINEL,
        label = "Sentinel",
        selectedIcon = Icons.Filled.Shield,
        unselectedIcon = Icons.Outlined.Shield
    ),
    SETTINGS(
        route = NavRoutes.SETTINGS,
        label = "Settings",
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings
    )
}
