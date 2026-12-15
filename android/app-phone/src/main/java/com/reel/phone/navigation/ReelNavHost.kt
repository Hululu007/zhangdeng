package com.reel.phone.navigation

import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalMovies
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.navigation.NavType
import androidx.navigation.compose.*
import androidx.navigation.navArgument
import com.reel.core.designsystem.theme.ReelColors
import com.reel.phone.player.PlayerActivity
import com.reel.phone.ui.detail.DetailScreen
import com.reel.phone.ui.home.HomeScreen
import com.reel.phone.ui.home.SectionMoreScreen
import com.reel.phone.ui.library.LibraryScreen
import com.reel.phone.ui.me.FamilySyncScreen
import com.reel.phone.ui.me.HomeSectionsSettingsScreen
import com.reel.phone.ui.me.MeCollectionScreen
import com.reel.phone.ui.me.MeScreen
import com.reel.phone.ui.me.SettingsScreen
import com.reel.phone.ui.me.TvRemoteConfigScreen
import com.reel.phone.ui.motion.LamplitMotion
import com.reel.phone.ui.search.SearchScreen
import com.reel.phone.ui.shortdrama.ShortDramaScreen
import com.reel.phone.ui.sources.SourcesScreen

private enum class TopTab(val route: String, val label: String, val icon: ImageVector) {
    HOME("home", "首页", Icons.Default.Home),
    LIBRARY("library", "片库", Icons.Default.LocalMovies),
    SHORT_DRAMA("short_drama", "短剧", Icons.Default.PlayCircle),
    ME("me", "我的", Icons.Default.Person)
}

@Composable
fun ReelNavHost() {
    val navController = rememberNavController()
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val isWideScreen = configuration.screenWidthDp >= 600
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route
    val showTopNav = TopTab.entries.any { it.route == currentRoute }

    val navigateToTab: (TopTab) -> Unit = { tab ->
        if (currentRoute != tab.route) {
            navController.navigate(tab.route) {
                popUpTo(TopTab.HOME.route) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
    }

    Scaffold(
        containerColor = ReelColors.Ink,
        bottomBar = {
            AnimatedVisibility(
                visible = showTopNav && !isWideScreen,
                enter = slideInVertically(
                    animationSpec = tween(220, easing = LamplitMotion.CinemaEasing),
                    initialOffsetY = { it }
                ) + fadeIn(tween(180)),
                exit = slideOutVertically(
                    animationSpec = tween(180, easing = LamplitMotion.ExitEasing),
                    targetOffsetY = { it }
                ) + fadeOut(tween(140))
            ) {
                NavigationBar(containerColor = ReelColors.Ink.copy(alpha = 0.96f)) {
                    TopTab.entries.forEach { tab ->
                        val selected = currentRoute == tab.route
                        val iconScale by animateFloatAsState(
                            targetValue = if (selected) 1.12f else 1f,
                            animationSpec = LamplitMotion.TactileSpring,
                            label = "tab_icon_scale_${tab.route}"
                        )
                        NavigationBarItem(
                            selected = selected,
                            onClick = { navigateToTab(tab) },
                            icon = {
                                Icon(
                                    tab.icon,
                                    contentDescription = tab.label,
                                    modifier = Modifier.graphicsLayer {
                                        scaleX = iconScale
                                        scaleY = iconScale
                                    }
                                )
                            },
                            label = { Text(tab.label) },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = ReelColors.Lamp,
                                selectedTextColor = ReelColors.Paper,
                                indicatorColor = ReelColors.Lamp.copy(alpha = 0.16f),
                                unselectedIconColor = ReelColors.Faint,
                                unselectedTextColor = ReelColors.Faint
                            )
                        )
                    }
                }
            }
        }
    ) { _ ->
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(ReelColors.Ink)
        ) {
            if (showTopNav && isWideScreen) {
                NavigationRail(
                    containerColor = ReelColors.Ink2,
                    modifier = Modifier
                        .fillMaxHeight()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                ) {
                    Spacer(Modifier.height(16.dp))
                    TopTab.entries.forEach { tab ->
                        val selected = currentRoute == tab.route
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateToTab(tab) },
                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                            label = { Text(tab.label) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = ReelColors.Lamp,
                                selectedTextColor = ReelColors.Paper,
                                indicatorColor = ReelColors.Lamp.copy(alpha = 0.16f),
                                unselectedIconColor = ReelColors.Faint,
                                unselectedTextColor = ReelColors.Faint
                            )
                        )
                    }
                }
                VerticalDivider(color = ReelColors.Line)
            }
            Box(Modifier.weight(1f).fillMaxHeight()) {
            val topRoutes = TopTab.entries.map { it.route }.toSet()
            NavHost(
                navController = navController,
                startDestination = TopTab.HOME.route,
                enterTransition = {
                    val isTabSwitch = initialState.destination.route in topRoutes && targetState.destination.route in topRoutes
                    if (isTabSwitch) {
                        fadeIn(tween(150, easing = LamplitMotion.CinemaEasing))
                    } else {
                        slideInHorizontally(
                            animationSpec = tween(LamplitMotion.SCREEN_PUSH_MS, easing = LamplitMotion.CinemaEasing),
                            initialOffsetX = { it / 5 }
                        ) + fadeIn(tween(LamplitMotion.SCREEN_PUSH_MS, easing = LamplitMotion.CinemaEasing))
                    }
                },
                exitTransition = {
                    val isTabSwitch = initialState.destination.route in topRoutes && targetState.destination.route in topRoutes
                    if (isTabSwitch) {
                        fadeOut(tween(110, easing = LamplitMotion.ExitEasing))
                    } else {
                        scaleOut(
                            targetScale = 0.965f,
                            animationSpec = tween(LamplitMotion.SCREEN_PUSH_MS, easing = LamplitMotion.CinemaEasing)
                        ) + fadeOut(tween(180, easing = LamplitMotion.ExitEasing))
                    }
                },
                popEnterTransition = {
                    val isTabSwitch = initialState.destination.route in topRoutes && targetState.destination.route in topRoutes
                    if (isTabSwitch) {
                        fadeIn(tween(150, easing = LamplitMotion.CinemaEasing))
                    } else {
                        scaleIn(
                            initialScale = 0.965f,
                            animationSpec = tween(LamplitMotion.SCREEN_POP_MS, easing = LamplitMotion.CinemaEasing)
                        ) + fadeIn(tween(LamplitMotion.SCREEN_POP_MS, easing = LamplitMotion.CinemaEasing))
                    }
                },
                popExitTransition = {
                    val isTabSwitch = initialState.destination.route in topRoutes && targetState.destination.route in topRoutes
                    if (isTabSwitch) {
                        fadeOut(tween(110, easing = LamplitMotion.ExitEasing))
                    } else {
                        slideOutHorizontally(
                            animationSpec = tween(LamplitMotion.SCREEN_POP_MS, easing = LamplitMotion.CinemaEasing),
                            targetOffsetX = { it / 4 }
                        ) + fadeOut(tween(180, easing = LamplitMotion.ExitEasing))
                    }
                }
            ) {
                composable(TopTab.HOME.route) {
                    HomeScreen(
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") },
                        onOpenSearch = { navController.navigate("search/home") },
                        onOpenSources = { navController.navigate("sources") },
                        onOpenSection = { key, title ->
                            navController.navigate("section/${Uri.encode(key)}/${Uri.encode(title)}")
                        },
                        onResumeHistory = { h ->
                            navController.navigate("detail/${Uri.encode(h.mediaId)}")
                        }
                    )
                }
                composable(TopTab.LIBRARY.route) {
                    LibraryScreen(
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") },
                        onOpenSources = { navController.navigate("sources") },
                        onOpenSearch = { navController.navigate("search/library") }
                    )
                }
                composable(TopTab.SHORT_DRAMA.route) {
                    ShortDramaScreen(
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") },
                        onOpenSearch = { navController.navigate("search/short_drama") }
                    )
                }
                composable(TopTab.ME.route) {
                    MeScreen(
                        onOpenSettings = { navController.navigate("settings") },
                        onOpenCollection = { mode -> navController.navigate("me_collection/$mode") },
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") }
                    )
                }
                composable(
                    route = "me_collection/{mode}",
                    arguments = listOf(navArgument("mode") { type = NavType.StringType })
                ) { entry ->
                    val mode = entry.arguments?.getString("mode") ?: "followed"
                    MeCollectionScreen(
                        mode = mode,
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") }
                    )
                }
                composable("settings") {
                    SettingsScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        onOpenSources = { tab -> navController.navigate("sources/$tab") },
                        onOpenHomeSections = { navController.navigate("home_sections") },
                        onOpenTvRemote = { navController.navigate("tv_remote") },
                        onOpenFamilySync = { navController.navigate("family_sync") },
                        onOpenLocalBackup = { navController.navigate("local_backup") }
                    )
                }
                composable("family_sync") {
                    FamilySyncScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        backupOnly = false
                    )
                }
                composable("local_backup") {
                    FamilySyncScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        backupOnly = true
                    )
                }
                composable("tv_remote") {
                    TvRemoteConfigScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        }
                    )
                }
                composable("home_sections") {
                    HomeSectionsSettingsScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        }
                    )
                }
                composable(
                    route = "section/{sectionKey}/{title}",
                    arguments = listOf(
                        navArgument("sectionKey") { type = NavType.StringType },
                        navArgument("title") { type = NavType.StringType }
                    )
                ) { entry ->
                    val sectionKey = Uri.decode(entry.arguments?.getString("sectionKey").orEmpty())
                    val title = Uri.decode(entry.arguments?.getString("title").orEmpty())
                    SectionMoreScreen(
                        sectionKey = sectionKey,
                        title = title,
                        onBack = {
                            if (navController.previousBackStackEntry != null) {
                                navController.popBackStack()
                            }
                        },
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") }
                    )
                }
                composable(
                    route = "detail/{mediaId}",
                    arguments = listOf(navArgument("mediaId") { type = NavType.StringType })
                ) { entry ->
                    val mediaId = Uri.decode(entry.arguments?.getString("mediaId").orEmpty())
                    DetailScreen(
                        mediaId = mediaId,
                        onBack = {
                            if (navController.previousBackStackEntry != null) {
                                navController.popBackStack()
                            }
                        },
                        onOpenSources = { navController.navigate("sources") },
                        onPlay = { route, ep, title, startPosMs ->
                            PlayerActivity.launch(
                                context = context,
                                mediaId = mediaId,
                                title = title,
                                playUrl = ep.playUrl,
                                episodeName = ep.name,
                                episodeIndex = ep.index,
                                siteKey = route.siteKey,
                                siteName = route.siteName,
                                routeFlag = route.flag,
                                vodId = route.vodId,
                                startPositionMs = startPosMs
                            )
                        }
                    )
                }
                composable("search") {
                    SearchScreen(
                        scope = "home",
                        onBack = { if (navController.previousBackStackEntry != null) navController.popBackStack() },
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") }
                    )
                }
                composable(
                    route = "search/{scope}",
                    arguments = listOf(navArgument("scope") { type = NavType.StringType })
                ) { entry ->
                    val scope = entry.arguments?.getString("scope") ?: "home"
                    SearchScreen(
                        scope = scope,
                        onBack = { if (navController.previousBackStackEntry != null) navController.popBackStack() },
                        onOpenFilm = { id -> navController.navigate("detail/${Uri.encode(id)}") }
                    )
                }
                composable("sources") {
                    SourcesScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        initialTab = 0
                    )
                }
                composable(
                    route = "sources/{tab}",
                    arguments = listOf(navArgument("tab") { type = NavType.IntType })
                ) { entry ->
                    val tab = entry.arguments?.getInt("tab") ?: 0
                    SourcesScreen(
                        onBack = {
                            if (navController.previousBackStackEntry != null) navController.popBackStack()
                        },
                        initialTab = tab
                    )
                }
            }
        }
        }
    }
}
