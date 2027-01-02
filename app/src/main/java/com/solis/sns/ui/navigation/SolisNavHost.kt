package com.solis.sns.ui.navigation

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.solis.sns.ui.SolisMotion
import com.solis.sns.ui.SolisViewModel
import com.solis.sns.ui.components.ReportDialog
import com.solis.sns.ui.compose.ComposePostScreen
import com.solis.sns.ui.detail.PostDetailScreen
import com.solis.sns.ui.explore.ExploreScreen
import com.solis.sns.ui.home.FeedTuningChatScreen
import com.solis.sns.ui.home.HomeScreen
import com.solis.sns.ui.notifications.NotificationsScreen
import com.solis.sns.ui.profile.ProfileScreen
import com.solis.sns.ui.settings.AlgorithmInsightScreen
import com.solis.sns.ui.settings.ApiCostAnalyticsScreen
import com.solis.sns.ui.settings.AppUpdateDialog
import com.solis.sns.ui.settings.EcosystemCustomizationScreen
import com.solis.sns.ui.settings.LlmProviderScreen
import com.solis.sns.ui.settings.McpSettingsScreen
import com.solis.sns.ui.settings.ModelRoutingScreen
import com.solis.sns.ui.settings.ModerationHistoryScreen
import com.solis.sns.ui.settings.SettingsChatScreen
import com.solis.sns.ui.settings.SettingsScreen
import com.solis.sns.ui.settings.TermsScreen
import com.solis.sns.ui.theme.LocalSolisSemanticColors
import com.solis.sns.ui.theme.LocalSolisUiTokens

private object Routes {
    const val HOME = "home"
    const val EXPLORE = "explore"
    const val NOTIFICATIONS = "notifications"
    const val MY_PROFILE = "my_profile"
    const val COMPOSE = "compose"
    const val REPLY = "reply/{postId}"
    const val QUOTE = "quote/{postId}"
    const val POST_DETAIL = "post/{postId}"
    const val PROFILE = "profile/{accountId}"
    const val SETTINGS = "settings"
    const val SETTINGS_CHAT = "settings/chat"
    const val FEED_TUNING_CHAT = "home/feed-tuning-chat"
    const val SETTINGS_PROVIDERS = "settings/providers"
    const val SETTINGS_ROUTING = "settings/routing"
    const val SETTINGS_ECOSYSTEM = "settings/ecosystem"
    const val SETTINGS_MCP = "settings/mcp"
    const val SETTINGS_ALGORITHM = "settings/algorithm"
    const val SETTINGS_API_COST = "settings/api-cost"
    const val SETTINGS_MODERATION = "settings/moderation"
    const val SETTINGS_TERMS = "settings/terms"
}

@Composable
fun SolisNavHost(
    viewModel: SolisViewModel,
) {
    val navController = rememberNavController()
    val uiTokens = LocalSolisUiTokens.current
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val notifications by viewModel.ownerNotifications.collectAsState()
    val statusMessage by viewModel.statusMessage.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(statusMessage) {
        val msg = statusMessage
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearStatusMessage()
        }
    }

    val unreadCount = remember(notifications) { notifications.count { !it.isRead } }

    // Update announcement/download/install dialog, shown above any screen.
    AppUpdateDialog(viewModel)

    // Report dialog, opened from any post card's report button.
    val reportTarget by viewModel.reportTarget.collectAsState()
    val isSubmittingReport by viewModel.isSubmittingReport.collectAsState()
    reportTarget?.let { target ->
        ReportDialog(
            author = target.author,
            isSubmitting = isSubmittingReport,
            onDismiss = { viewModel.dismissReport() },
            onSubmit = { category -> viewModel.submitReport(category) },
        )
    }

    val showBottomBar = currentRoute in setOf(Routes.HOME, Routes.EXPLORE, Routes.NOTIFICATIONS, Routes.MY_PROFILE)

    Scaffold(
        // Each destination has its own Scaffold/TopAppBar that applies the
        // status-bar inset. Applying system-bar insets here as well would
        // double the top padding and leave a blank strip above every title.
        contentWindowInsets = WindowInsets(0.dp),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            AnimatedVisibility(
                visible = showBottomBar,
                enter = fadeIn(tween(150, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 2 },
                exit = fadeOut(tween(110, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(140, easing = FastOutSlowInEasing)) { it / 2 },
            ) {
                val navigateTopLevel: (String) -> Unit = { route ->
                    navController.navigate(route) { launchSingleTop = true }
                }
                if (uiTokens.refresh) {
                    val semantic = LocalSolisSemanticColors.current
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(
                                horizontal = uiTokens.bottomNavHorizontalPadding,
                                vertical = uiTokens.bottomNavVerticalPadding,
                            ),
                    ) {
                        Surface(
                            shape = RoundedCornerShape(uiTokens.bottomNavCornerRadius),
                            color = MaterialTheme.colorScheme.surface,
                            tonalElevation = 0.dp,
                            shadowElevation = 4.dp,
                            border = BorderStroke(1.dp, semantic.cardBorder),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            NavigationBar(
                                containerColor = Color.Transparent,
                                tonalElevation = 0.dp,
                                windowInsets = WindowInsets(0.dp),
                                modifier = Modifier.height(62.dp),
                            ) {
                                SolisBottomNavItems(currentRoute, unreadCount, navigateTopLevel)
                            }
                        }
                    }
                } else {
                    NavigationBar {
                        SolisBottomNavItems(currentRoute, unreadCount, navigateTopLevel)
                    }
                }
            }
        },
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            val topLevelRoutes = setOf(
                Routes.HOME,
                Routes.EXPLORE,
                Routes.NOTIFICATIONS,
                Routes.MY_PROFILE,
            )
            NavHost(
                navController = navController,
                startDestination = Routes.HOME,
                enterTransition = {
                    if (initialState.destination.route in topLevelRoutes &&
                        targetState.destination.route in topLevelRoutes
                    ) {
                        SolisMotion.topLevelEnter
                    } else {
                        SolisMotion.pushEnter
                    }
                },
                exitTransition = {
                    if (initialState.destination.route in topLevelRoutes &&
                        targetState.destination.route in topLevelRoutes
                    ) {
                        SolisMotion.topLevelExit
                    } else {
                        SolisMotion.pushExit
                    }
                },
                popEnterTransition = { SolisMotion.popEnter },
                popExitTransition = { SolisMotion.popExit },
            ) {
                composable(Routes.HOME) {
                    HomeScreen(
                        viewModel = viewModel,
                        onComposeClick = { navController.navigate(Routes.COMPOSE) },
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                        onSettingsClick = { navController.navigate(Routes.SETTINGS) },
                        onOpenFeedTuningChat = { navController.navigate(Routes.FEED_TUNING_CHAT) },
                    )
                }
                composable(Routes.EXPLORE) {
                    ExploreScreen(
                        viewModel = viewModel,
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                    )
                }
                composable(Routes.NOTIFICATIONS) {
                    NotificationsScreen(
                        viewModel = viewModel,
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                    )
                }
                composable(Routes.MY_PROFILE) {
                    ProfileScreen(
                        viewModel = viewModel,
                        accountId = null,
                        showBackButton = false,
                        onBack = {},
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                    )
                }
                composable(Routes.COMPOSE) {
                    ComposePostScreen(
                        viewModel = viewModel,
                        replyToPostId = null,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = Routes.REPLY,
                    arguments = listOf(navArgument("postId") { type = NavType.StringType }),
                ) { entry ->
                    ComposePostScreen(
                        viewModel = viewModel,
                        replyToPostId = entry.arguments?.getString("postId"),
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = Routes.QUOTE,
                    arguments = listOf(navArgument("postId") { type = NavType.StringType }),
                ) { entry ->
                    ComposePostScreen(
                        viewModel = viewModel,
                        quoteOfPostId = entry.arguments?.getString("postId"),
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(
                    route = Routes.POST_DETAIL,
                    arguments = listOf(navArgument("postId") { type = NavType.StringType }),
                ) { entry ->
                    PostDetailScreen(
                        viewModel = viewModel,
                        postId = entry.arguments?.getString("postId").orEmpty(),
                        onBack = { navController.popBackStack() },
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                    )
                }
                composable(
                    route = Routes.PROFILE,
                    arguments = listOf(navArgument("accountId") { type = NavType.StringType }),
                ) { entry ->
                    ProfileScreen(
                        viewModel = viewModel,
                        accountId = entry.arguments?.getString("accountId"),
                        showBackButton = true,
                        onBack = { navController.popBackStack() },
                        onPostClick = { id -> navController.navigate("post/$id") },
                        onReplyClick = { id -> navController.navigate("reply/$id") },
                        onQuoteClick = { id -> navController.navigate("quote/$id") },
                        onProfileClick = { id -> navController.navigate("profile/$id") },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        viewModel = viewModel,
                        onBack = { navController.popBackStack() },
                        onOpenProviders = { navController.navigate(Routes.SETTINGS_PROVIDERS) },
                        onOpenModelRouting = { navController.navigate(Routes.SETTINGS_ROUTING) },
                        onOpenEcosystem = { navController.navigate(Routes.SETTINGS_ECOSYSTEM) },
                        onOpenMcp = { navController.navigate(Routes.SETTINGS_MCP) },
                        onOpenAlgorithmInsight = { navController.navigate(Routes.SETTINGS_ALGORITHM) },
                        onOpenApiCostAnalytics = { navController.navigate(Routes.SETTINGS_API_COST) },
                        onOpenModeration = { navController.navigate(Routes.SETTINGS_MODERATION) },
                        onOpenTerms = { navController.navigate(Routes.SETTINGS_TERMS) },
                        onOpenSettingsChat = { navController.navigate(Routes.SETTINGS_CHAT) },
                    )
                }
                composable(Routes.FEED_TUNING_CHAT) {
                    FeedTuningChatScreen(
                        viewModel = viewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(Routes.SETTINGS_CHAT) {
                    SettingsChatScreen(
                        viewModel = viewModel,
                        onBack = { navController.popBackStack() },
                    )
                }
                composable(Routes.SETTINGS_PROVIDERS) {
                    LlmProviderScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_ROUTING) {
                    ModelRoutingScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_ECOSYSTEM) {
                    EcosystemCustomizationScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_MCP) {
                    McpSettingsScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_ALGORITHM) {
                    AlgorithmInsightScreen(
                        viewModel = viewModel,
                        onBack = { navController.popBackStack() },
                        onOpenModeration = { navController.navigate(Routes.SETTINGS_MODERATION) },
                    )
                }
                composable(Routes.SETTINGS_MODERATION) {
                    ModerationHistoryScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_API_COST) {
                    ApiCostAnalyticsScreen(viewModel = viewModel, onBack = { navController.popBackStack() })
                }
                composable(Routes.SETTINGS_TERMS) {
                    TermsScreen(onBack = { navController.popBackStack() })
                }
            }
        }
    }
}

@Composable
private fun RowScope.SolisBottomNavItems(
    currentRoute: String?,
    unreadCount: Int,
    onNavigate: (String) -> Unit,
) {
    val homeSelected = currentRoute == Routes.HOME
    val exploreSelected = currentRoute == Routes.EXPLORE
    val notifSelected = currentRoute == Routes.NOTIFICATIONS
    val profileSelected = currentRoute == Routes.MY_PROFILE
    NavigationBarItem(
        selected = homeSelected,
        onClick = { onNavigate(Routes.HOME) },
        icon = {
            Icon(
                imageVector = if (homeSelected) Icons.Filled.Home else Icons.Outlined.Home,
                contentDescription = "ホーム",
            )
        },
        label = { Text("ホーム") },
    )
    NavigationBarItem(
        selected = exploreSelected,
        onClick = { onNavigate(Routes.EXPLORE) },
        icon = {
            Icon(
                imageVector = if (exploreSelected) Icons.Filled.Search else Icons.Outlined.Search,
                contentDescription = "検索",
            )
        },
        label = { Text("検索") },
    )
    NavigationBarItem(
        selected = notifSelected,
        onClick = { onNavigate(Routes.NOTIFICATIONS) },
        icon = {
            BadgedBox(
                badge = {
                    if (unreadCount > 0) Badge { Text(unreadCount.coerceAtMost(99).toString()) }
                },
            ) {
                Icon(
                    imageVector = if (notifSelected) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                    contentDescription = "通知",
                )
            }
        },
        label = { Text("通知") },
    )
    NavigationBarItem(
        selected = profileSelected,
        onClick = { onNavigate(Routes.MY_PROFILE) },
        icon = {
            Icon(
                imageVector = if (profileSelected) Icons.Filled.Person else Icons.Outlined.Person,
                contentDescription = "プロフィール",
            )
        },
        label = { Text("自分") },
    )
}
