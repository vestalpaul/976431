package com.schwabquant.app.presentation.navigation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.schwabquant.app.BuildConfig
import com.schwabquant.app.core.security.TokenExpiryTier
import com.schwabquant.app.domain.model.ExecutionMode
import com.schwabquant.app.domain.repository.AuthSessionState
import com.schwabquant.app.presentation.components.QuantConcept
import com.schwabquant.app.presentation.components.QuantExplainerSheet
import com.schwabquant.app.presentation.dashboard.DashboardScreen
import com.schwabquant.app.presentation.market.MarketDetailScreen
import com.schwabquant.app.presentation.market.TickerPickerSheet
import com.schwabquant.app.presentation.regime.RegimeChecklistScreen
import com.schwabquant.app.presentation.scanner.ScannerScreen
import com.schwabquant.app.presentation.sentinel.OrderTicketSheet
import com.schwabquant.app.presentation.sentinel.OrderTicketViewModel
import com.schwabquant.app.presentation.sentinel.SentinelScreen
import com.schwabquant.app.presentation.settings.SchwabAuthSetupScreen
import com.schwabquant.app.presentation.settings.SettingsScreen
import com.schwabquant.app.presentation.shortdte.ShortDteDeskScreen
import com.schwabquant.app.presentation.theme.SchwabQuantTheme

@Composable
fun MainScaffold(
    executionMode: ExecutionMode,
    authSession: AuthSessionState,
    pendingNavRoute: String? = null,
    onPendingNavRouteConsumed: () -> Unit = {},
    pendingNotice: String? = null,
    onPendingNoticeConsumed: () -> Unit = {},
    orderTicketViewModel: OrderTicketViewModel = hiltViewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isAuthSetupScreen = currentDestination?.route == NavRoutes.SCHWAB_AUTH_SETUP
    val isMarketDetailScreen = currentDestination?.route == NavRoutes.MARKET_DETAIL_ROUTE
    val isShortDteDeskScreen = currentDestination?.route == NavRoutes.SHORT_DTE_DESK
    val ticketState by orderTicketViewModel.uiState.collectAsStateWithLifecycle()
    val globalSnackbarHostState = remember { SnackbarHostState() }
    var showTickerPicker by rememberSaveable { mutableStateOf(false) }
    var isChartFullscreen by rememberSaveable { mutableStateOf(false) }
    var isLandscapeChartCompact by remember { mutableStateOf(false) }
    val hideGlobalChrome = isMarketDetailScreen && (isChartFullscreen || isLandscapeChartCompact)

    LaunchedEffect(isMarketDetailScreen) {
        if (!isMarketDetailScreen) {
            isChartFullscreen = false
            isLandscapeChartCompact = false
        }
    }

    val openMarketDetail: (String) -> Unit = { rawSymbol ->
        navController.navigate(NavRoutes.marketDetail(rawSymbol)) {
            launchSingleTop = true
        }
    }

    val openShortDteDesk: () -> Unit = {
        navController.navigate(NavRoutes.SHORT_DTE_DESK) {
            launchSingleTop = true
        }
    }

    LaunchedEffect(ticketState.globalMessage) {
        val msg = ticketState.globalMessage ?: return@LaunchedEffect
        globalSnackbarHostState.showSnackbar(msg)
        orderTicketViewModel.consumeGlobalMessage()
    }

    LaunchedEffect(pendingNotice) {
        val msg = pendingNotice ?: return@LaunchedEffect
        globalSnackbarHostState.showSnackbar(msg)
        onPendingNoticeConsumed()
    }

    LaunchedEffect(pendingNavRoute) {
        val target = pendingNavRoute ?: return@LaunchedEffect
        if (target in NavRoutes.VALID_ROUTES) {
            navController.navigate(target) {
                launchSingleTop = true
            }
        }
        onPendingNavRouteConsumed()
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = globalSnackbarHostState) },
        contentWindowInsets = if (hideGlobalChrome) WindowInsets(0, 0, 0, 0) else ScaffoldDefaults.contentWindowInsets,
        topBar = {
            if (!hideGlobalChrome) {
                PersistentSafetyTopBar(
                    executionMode = executionMode,
                    authSession = authSession,
                    onSearchChartClick = { showTickerPicker = true },
                    onTokenPillClick = {
                        if (!isAuthSetupScreen) {
                            navController.navigate(NavRoutes.SCHWAB_AUTH_SETUP) {
                                launchSingleTop = true
                            }
                        }
                    }
                )
            }
        },
        bottomBar = {
            if (!isAuthSetupScreen && !isMarketDetailScreen && !isShortDteDeskScreen && !isChartFullscreen) {
                TerminalBottomBar(
                    currentDestination = currentDestination,
                    onNavigate = { route ->
                        navController.navigate(route) {
                            popUpTo(navController.graph.findStartDestination().id) {
                                saveState = true
                            }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = NavRoutes.DASHBOARD,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            composable(NavRoutes.DASHBOARD) {
                DashboardScreen(
                    onOpenMarketDetail = openMarketDetail,
                    onOpenShortDteDesk = openShortDteDesk
                )
            }
            composable(NavRoutes.SCANNER) {
                ScannerScreen(onOpenMarketDetail = openMarketDetail)
            }
            composable(NavRoutes.REGIME) { RegimeChecklistScreen() }
            composable(NavRoutes.SENTINEL) {
                SentinelScreen(onOpenShortDteDesk = openShortDteDesk)
            }
            composable(NavRoutes.SETTINGS) {
                SettingsScreen(
                    onOpenAuthSetup = {
                        navController.navigate(NavRoutes.SCHWAB_AUTH_SETUP) {
                            launchSingleTop = true
                        }
                    }
                )
            }
            composable(NavRoutes.SCHWAB_AUTH_SETUP) {
                SchwabAuthSetupScreen(
                    onNavigateBack = { navController.popBackStack() }
                )
            }
            composable(NavRoutes.SHORT_DTE_DESK) {
                ShortDteDeskScreen(
                    onNavigateBack = { navController.popBackStack() },
                    onOpenMarketDetail = openMarketDetail
                )
            }
            composable(
                route = NavRoutes.MARKET_DETAIL_ROUTE,
                arguments = listOf(
                    navArgument(NavRoutes.MARKET_DETAIL_ARG_SYMBOL) { type = NavType.StringType }
                )
            ) {
                MarketDetailScreen(
                    onNavigateBack = { navController.popBackStack() },
                    isChartFullscreen = isChartFullscreen,
                    onToggleChartFullscreen = { isChartFullscreen = !isChartFullscreen },
                    onExitChartFullscreen = { isChartFullscreen = false },
                    onLandscapeCompactChanged = { compact -> isLandscapeChartCompact = compact }
                )
            }
        }
    }

    if (showTickerPicker) {
        TickerPickerSheet(
            onDismiss = { showTickerPicker = false },
            onSelectTicker = openMarketDetail
        )
    }

    if (ticketState.isVisible) {
        OrderTicketSheet(
            state = ticketState,
            viewModel = orderTicketViewModel
        )
    }
}

@Composable
private fun TerminalBottomBar(
    currentDestination: androidx.navigation.NavDestination?,
    onNavigate: (String) -> Unit
) {
    val colors = SchwabQuantTheme.colors
    Surface(
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.navigationBarsPadding()) {
            HorizontalDivider(color = colors.borderSubtle)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(62.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                BottomNavDestination.entries.forEach { destination ->
                    val selected = currentDestination?.hierarchy?.any {
                        it.route == destination.route
                    } == true
                    val activeColor = MaterialTheme.colorScheme.primary
                    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .clickable(role = Role.Tab) { onNavigate(destination.route) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.SpaceBetween
                    ) {
                        Box(
                            modifier = Modifier
                                .width(28.dp)
                                .height(2.dp)
                                .background(
                                    color = if (selected) activeColor else Color.Transparent,
                                    shape = RoundedCornerShape(bottomStart = 2.dp, bottomEnd = 2.dp)
                                )
                        )

                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                            modifier = Modifier.padding(bottom = 6.dp)
                        ) {
                            Box(
                                contentAlignment = Alignment.Center,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(
                                        if (selected) activeColor.copy(alpha = 0.14f) else Color.Transparent
                                    )
                                    .padding(horizontal = 12.dp, vertical = 3.dp)
                            ) {
                                Icon(
                                    imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                                    contentDescription = destination.label,
                                    tint = if (selected) activeColor else inactiveColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Text(
                                text = destination.label,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) activeColor else inactiveColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PersistentSafetyTopBar(
    executionMode: ExecutionMode,
    authSession: AuthSessionState,
    onSearchChartClick: () -> Unit,
    onTokenPillClick: () -> Unit
) {
    val isLive = executionMode == ExecutionMode.LIVE
    val colors = SchwabQuantTheme.colors
    val bannerBg = if (isLive) colors.liveBannerBg else colors.shadowBannerBg
    val bannerFg = if (isLive) colors.liveBannerFg else colors.shadowBannerFg
    val beaconColor = if (isLive) colors.loss else colors.warning
    var showModeHelp by remember { mutableStateOf(false) }

    val (pillText, pillColor) = formatTokenCountdownPill(authSession)

    Surface(
        color = bannerBg,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .clickable { showModeHelp = true }
                        .padding(vertical = 2.dp, horizontal = 2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(beaconColor)
                    )
                    Text(
                        text = if (isLive) {
                            "LIVE · ARMED"
                        } else {
                            "SHADOW · PAPER"
                        },
                        style = SchwabQuantTheme.numericTypography.badgeMono,
                        color = bannerFg,
                        maxLines = 1,
                        softWrap = false
                    )
                    Text(
                        text = BuildConfig.APP_VERSION_LABEL,
                        style = SchwabQuantTheme.numericTypography.sectionTag,
                        color = bannerFg.copy(alpha = 0.72f),
                        maxLines = 1,
                        softWrap = false
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onSearchChartClick)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Search,
                                contentDescription = "Open Chart & Options Chain",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "Ticker",
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f),
                        border = BorderStroke(1.dp, pillColor.copy(alpha = 0.75f)),
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable(onClick = onTokenPillClick)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(pillColor)
                            )
                            Text(
                                text = pillText,
                                style = SchwabQuantTheme.numericTypography.badgeMono,
                                color = pillColor,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            HorizontalDivider(thickness = 1.5.dp, color = beaconColor.copy(alpha = 0.55f))
        }
    }

    if (showModeHelp) {
        QuantExplainerSheet(
            concept = QuantConcept.EXECUTION_MODE,
            onDismiss = { showModeHelp = false }
        )
    }
}

@Composable
private fun formatTokenCountdownPill(authSession: AuthSessionState): Pair<String, Color> {
    val colors = SchwabQuantTheme.colors
    return when (authSession.expiryTier) {
        TokenExpiryTier.NOT_CONNECTED -> "Connect" to MaterialTheme.colorScheme.onSurfaceVariant
        TokenExpiryTier.HEALTHY -> authSession.countdownLabel to colors.tokenHealthy
        TokenExpiryTier.DAY_5_WARNING -> authSession.countdownLabel to colors.tokenWarning
        TokenExpiryTier.DAY_6_CRITICAL -> authSession.countdownLabel to colors.tokenCritical
        TokenExpiryTier.EXPIRED -> "Expired" to colors.tokenCritical
    }
}
