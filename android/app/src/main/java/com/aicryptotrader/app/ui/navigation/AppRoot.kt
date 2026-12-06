package com.aicryptotrader.app.ui.navigation

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.aicryptotrader.app.AppContainer
import com.aicryptotrader.app.R
import com.aicryptotrader.app.data.MarketRepository
import com.aicryptotrader.app.ui.analysis.AnalysisScreen
import com.aicryptotrader.app.ui.analysis.AnalysisViewModel
import com.aicryptotrader.app.ui.dashboard.DashboardScreen
import com.aicryptotrader.app.ui.dashboard.DashboardViewModel
import com.aicryptotrader.app.ui.dashboard.coinName
import com.aicryptotrader.app.ui.detail.CoinDetailScreen
import com.aicryptotrader.app.ui.detail.CoinDetailViewModel
import com.aicryptotrader.app.ui.portfolio.PortfolioScreen
import com.aicryptotrader.app.ui.portfolio.PortfolioViewModel
import com.aicryptotrader.app.ui.settings.SettingsScreen
import com.aicryptotrader.app.ui.signals.SignalsScreen
import com.aicryptotrader.app.ui.signals.SignalsViewModel
import com.aicryptotrader.app.ui.settings.SettingsViewModel

object Routes {
    const val DASHBOARD = "dashboard"
    const val ANALYSIS = "analysis?symbol={symbol}"
    const val SETTINGS = "settings"
    const val SIGNALS = "signals"
    const val PORTFOLIO = "portfolio"
    const val DETAIL = "detail/{symbol}"

    /** "BTC/USDT" ⇄ "BTC-USDT" so the symbol is safe inside a route. */
    fun encode(symbol: String) = symbol.replace('/', '-')
    fun decode(arg: String) = arg.replace('-', '/')

    fun detail(symbol: String) = "detail/${encode(symbol)}"
    fun analysis(symbol: String) = "analysis?symbol=${encode(symbol)}"
}

private data class TopLevel(val route: String, val navRoute: String, val label: Int, val icon: ImageVector, val tag: String)

private val topLevels = listOf(
    TopLevel(Routes.DASHBOARD, Routes.DASHBOARD, R.string.nav_dashboard, Icons.Filled.Dashboard, "nav_dashboard"),
    TopLevel(Routes.ANALYSIS, "analysis", R.string.nav_analysis, Icons.AutoMirrored.Filled.ShowChart, "nav_analysis"),
    TopLevel(Routes.SIGNALS, Routes.SIGNALS, R.string.nav_signals, Icons.Filled.AutoAwesome, "nav_signals"),
    TopLevel(Routes.PORTFOLIO, Routes.PORTFOLIO, R.string.nav_portfolio, Icons.Filled.AccountBalanceWallet, "nav_portfolio"),
    TopLevel(Routes.SETTINGS, Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings, "nav_settings"),
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(container: AppContainer, nav: NavHostController = rememberNavController()) {
    val backStack by nav.currentBackStackEntryAsState()
    val route = backStack?.destination?.route
    val isDetail = route == Routes.DETAIL

    fun navigateTop(t: TopLevel) {
        nav.navigate(t.navRoute) {
            popUpTo(nav.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= 600.dp
        Row(Modifier.fillMaxSize()) {
            if (wide && !isDetail) {
                NavigationRail(Modifier.testTag("nav_rail")) {
                    topLevels.forEach { t ->
                        NavigationRailItem(
                            selected = route == t.route,
                            onClick = { navigateTop(t) },
                            icon = { Icon(t.icon, contentDescription = null) },
                            label = { Text(stringResource(t.label)) },
                            modifier = Modifier.testTag(t.tag),
                        )
                    }
                }
            }
            Scaffold(
                modifier = Modifier.weight(1f),
                topBar = {
                    CenterAlignedTopAppBar(
                        title = {
                            val title = when (route) {
                                Routes.DETAIL -> backStack?.arguments?.getString("symbol")?.let {
                                    val s = Routes.decode(it); "${coinName(s.substringBefore('/'))} · $s"
                                } ?: ""
                                Routes.ANALYSIS -> stringResource(R.string.nav_analysis)
                                Routes.SETTINGS -> stringResource(R.string.nav_settings)
                                Routes.SIGNALS -> stringResource(R.string.signals_title)
                                Routes.PORTFOLIO -> stringResource(R.string.virtual_portfolio)
                                else -> stringResource(R.string.app_name)
                            }
                            Text(title, style = MaterialTheme.typography.titleMedium)
                        },
                        navigationIcon = {
                            if (isDetail) {
                                IconButton(onClick = { nav.popBackStack() }, modifier = Modifier.testTag("back")) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                                }
                            }
                        },
                        colors = TopAppBarDefaults.centerAlignedTopAppBarColors(containerColor = MaterialTheme.colorScheme.background),
                    )
                },
                bottomBar = {
                    if (!wide && !isDetail) {
                        NavigationBar {
                            topLevels.forEach { t ->
                                NavigationBarItem(
                                    selected = route == t.route,
                                    onClick = { navigateTop(t) },
                                    icon = { Icon(t.icon, contentDescription = null) },
                                    label = { Text(stringResource(t.label), maxLines = 1) },
                                    alwaysShowLabel = false,
                                    modifier = Modifier.testTag(t.tag),
                                )
                            }
                        }
                    }
                },
            ) { padding ->
                AppNavHost(container, nav, padding)
            }
        }
    }
}

@Composable
private fun AppNavHost(c: AppContainer, nav: NavHostController, padding: PaddingValues) {
    NavHost(nav, startDestination = Routes.DASHBOARD) {
        composable(Routes.DASHBOARD) {
            val vm: DashboardViewModel = viewModel(factory = viewModelFactory {
                initializer { DashboardViewModel(c.marketRepository, c.settingsRepository) }
            })
            DashboardScreen(
                vm,
                onOpenCoin = { nav.navigate(Routes.detail(it)) },
                onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                contentPadding = padding,
            )
        }
        composable(Routes.DETAIL, arguments = listOf(navArgument("symbol") { type = NavType.StringType })) { entry ->
            val symbol = Routes.decode(entry.arguments?.getString("symbol") ?: Routes.encode(MarketRepository.DEFAULT_SYMBOLS[0]))
            val vm: CoinDetailViewModel = viewModel(factory = viewModelFactory {
                initializer { CoinDetailViewModel(symbol, c.marketRepository, c.settingsRepository) }
            })
            CoinDetailScreen(vm, onOpenAnalysis = { nav.navigate(Routes.analysis(it)) { launchSingleTop = true } }, contentPadding = padding)
        }
        composable(
            Routes.ANALYSIS,
            arguments = listOf(navArgument("symbol") { type = NavType.StringType; nullable = true; defaultValue = null }),
        ) { entry ->
            val symbol = entry.arguments?.getString("symbol")?.let(Routes::decode) ?: MarketRepository.DEFAULT_SYMBOLS[0]
            val vm: AnalysisViewModel = viewModel(factory = viewModelFactory {
                initializer { AnalysisViewModel(symbol, c.marketRepository, c.settingsRepository) }
            })
            AnalysisScreen(vm, contentPadding = padding)
        }
        composable(Routes.SIGNALS) {
            val vm: SignalsViewModel = viewModel(factory = viewModelFactory {
                initializer { SignalsViewModel(c.signalRepository, c.settingsRepository, c.portfolioRepository, c.orderRepository) }
            })
            SignalsScreen(vm, contentPadding = padding)
        }
        composable(Routes.PORTFOLIO) {
            val vm: PortfolioViewModel = viewModel(factory = viewModelFactory {
                initializer { PortfolioViewModel(c.portfolioRepository, c.orderRepository, c.marketRepository, c.engine, c.settingsRepository) }
            })
            PortfolioScreen(vm, contentPadding = padding)
        }
        composable(Routes.SETTINGS) {
            val vm: SettingsViewModel = viewModel(factory = viewModelFactory {
                initializer { SettingsViewModel(c.settingsRepository, c.marketRepository) }
            })
            SettingsScreen(vm, contentPadding = padding)
        }
    }
}
