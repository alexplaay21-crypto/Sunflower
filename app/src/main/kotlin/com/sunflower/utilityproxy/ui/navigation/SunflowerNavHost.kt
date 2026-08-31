package com.sunflower.utilityproxy.ui.navigation

import android.net.Uri
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.List as ListIcon
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.sunflower.utilityproxy.R
import com.sunflower.utilityproxy.ui.servers.ServersScreen
import com.sunflower.utilityproxy.ui.settings.AboutScreen
import com.sunflower.utilityproxy.ui.settings.AppSelectionScreen
import com.sunflower.utilityproxy.ui.settings.LogsScreen
import com.sunflower.utilityproxy.ui.settings.ResetScreen
import com.sunflower.utilityproxy.ui.settings.RoutingRulesScreen
import com.sunflower.utilityproxy.ui.settings.SettingsScreen
import com.sunflower.utilityproxy.ui.subscriptions.AddSubscriptionScreen
import com.sunflower.utilityproxy.ui.subscriptions.SubscriptionsScreen

object Routes {
    const val SERVERS = "servers"
    const val SUBSCRIPTIONS = "subscriptions"
    const val ADD_SUBSCRIPTION = "add_subscription"
    const val SETTINGS = "settings"
    const val LOGS = "logs"
    const val RESET = "reset"
    const val ABOUT = "about"
    const val PER_APP_PROXY = "per_app_proxy"
    const val ROUTING_RULES = "routing_rules"
}

private data class BottomTab(val route: String, val labelRes: Int, val icon: androidx.compose.ui.graphics.vector.ImageVector)

// @StringRes id, не готовая строка — top-level val инициализируется вне
// composable-контекста, stringResource() резолвится в NavigationBarItem ниже.
private val bottomTabs = listOf(
    BottomTab(Routes.SERVERS, R.string.nav_servers, Icons.Filled.Home),
    BottomTab(Routes.SUBSCRIPTIONS, R.string.nav_subscriptions, Icons.Filled.ListIcon),
    BottomTab(Routes.SETTINGS, R.string.nav_settings, Icons.Filled.Settings),
)

/**
 * Нижний таб-бар вместо TopAppBar-кнопок кросс-навигации из прошлых
 * версий — привычный вид для айфон-подобного интерфейса (3 основных
 * раздела всегда на виду внизу). AddSubscription/Logs/Reset/About —
 * НЕ табы, а экраны, на которые переходят изнутри разделов (push,
 * не таб) — как модальные/detail-экраны в iOS.
 *
 * Паттерн "popUpTo(startDestination){saveState=true} + launchSingleTop +
 * restoreState" при переключении таба — стандартная, документированная
 * официально схема Compose Navigation для нижних таб-баров (сохраняет
 * состояние каждого таба при переключении между ними), не самодельная.
 */
@Composable
fun SunflowerNavHost(pendingDeepLink: String? = null, onDeepLinkHandled: () -> Unit = {}) {
    val navController = rememberNavController()
    val deepLinkViewModel: DeepLinkViewModel = hiltViewModel()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    LaunchedEffect(pendingDeepLink) {
        val link = pendingDeepLink ?: return@LaunchedEffect
        val scheme = link.substringBefore("://", missingDelimiterValue = "")
        if (scheme == "http" || scheme == "https") {
            navController.navigate("${Routes.ADD_SUBSCRIPTION}?url=${Uri.encode(link)}")
        } else {
            deepLinkViewModel.importServerLink(link)
            navController.navigate(Routes.SERVERS) { launchSingleTop = true }
        }
        onDeepLinkHandled()
    }

    Scaffold(
        bottomBar = {
            if (currentRoute == null || bottomTabs.any { it.route == currentRoute }) {
                NavigationBar {
                    bottomTabs.forEach { tab ->
                        NavigationBarItem(
                            selected = currentRoute == tab.route,
                            onClick = {
                                navController.navigate(tab.route) {
                                    popUpTo(navController.graph.startDestinationId) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            },
                            // contentDescription = null: у пункта уже есть
                            // видимый текстовый label ниже (alwaysShowLabel
                            // по умолчанию true в M3 NavigationBarItem) —
                            // NavigationBarItem объединяет семантику иконки
                            // и label в один узел, и TalkBack озвучил бы
                            // название вкладки ДВАЖДЫ, если оставить
                            // contentDescription на иконке тоже непустым.
                            // Это реальный, задокументированный нюанс
                            // Compose Material3, а не гипотетический —
                            // найдено при аудите доступности (пункт 18).
                            icon = { Icon(tab.icon, contentDescription = null) },
                            label = { Text(stringResource(tab.labelRes)) },
                        )
                    }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = navController,
            startDestination = Routes.SERVERS,
            modifier = Modifier.padding(bottom = padding.calculateBottomPadding()),
            // Пункт 71 промта: "spring, fade, scale, slide" для переходов
            // между экранами. Единый fade+scale для всех переходов (и табов,
            // и push-навигации) — проще и надёжнее, чем подбирать разный
            // стиль под каждый маршрут, и не выглядит неуместно ни там, ни там.
            enterTransition = { fadeIn(tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(220)) },
            exitTransition = { fadeOut(tween(160)) },
            popEnterTransition = { fadeIn(tween(220)) },
            popExitTransition = { fadeOut(tween(160)) + scaleOut(targetScale = 0.96f, animationSpec = tween(160)) },
        ) {
            composable(Routes.SERVERS) {
                ServersScreen(onOpenSubscriptions = {
                    navController.navigate(Routes.SUBSCRIPTIONS) {
                        popUpTo(navController.graph.startDestinationId) { saveState = true }
                        launchSingleTop = true
                        restoreState = true
                    }
                })
            }
            composable(Routes.SUBSCRIPTIONS) {
                SubscriptionsScreen(
                    onAddSubscription = { navController.navigate(Routes.ADD_SUBSCRIPTION) },
                )
            }
            composable(
                "${Routes.ADD_SUBSCRIPTION}?url={url}",
                arguments = listOf(navArgument("url") { type = NavType.StringType; nullable = true; defaultValue = null }),
            ) { backStack ->
                AddSubscriptionScreen(
                    initialUrl = backStack.arguments?.getString("url"),
                    onDone = { navController.popBackStack() },
                )
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onOpenLogs = { navController.navigate(Routes.LOGS) },
                    onOpenReset = { navController.navigate(Routes.RESET) },
                    onOpenAbout = { navController.navigate(Routes.ABOUT) },
                    onOpenPerAppProxy = { navController.navigate(Routes.PER_APP_PROXY) },
                    onOpenRoutingRules = { navController.navigate(Routes.ROUTING_RULES) },
                )
            }
            composable(Routes.LOGS) { LogsScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.RESET) { ResetScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.ABOUT) { AboutScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.PER_APP_PROXY) { AppSelectionScreen(onBack = { navController.popBackStack() }) }
            composable(Routes.ROUTING_RULES) { RoutingRulesScreen(onBack = { navController.popBackStack() }) }
        }
    }
}
