package com.swaralab.app.nav

import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.swaralab.app.TakeRecordingService
import com.swaralab.app.graph.SwaraLabGraph
import com.swaralab.app.ui.ExploreRoute
import com.swaralab.app.ui.GuruRoute
import com.swaralab.app.ui.HomeRoute
import com.swaralab.app.ui.ImportRoute
import com.swaralab.app.ui.ListenRoute
import com.swaralab.app.ui.OnboardingRoute
import com.swaralab.app.ui.TrendingRoute
import com.swaralab.app.ui.VoiceGymRoute
import com.swaralab.app.ui.importStudioRoute
import androidx.compose.ui.platform.LocalContext
import com.swaralab.domain.port.AnalyticsEvent
import com.swaralab.domain.usecase.ImportBackingTrack
import com.swaralab.domain.usecase.RenameSession
import java.io.File
import com.swaralab.feature.account.AccountRoute
import com.swaralab.feature.account.StorageRoute
import com.swaralab.feature.library.LibraryRoute
import com.swaralab.feature.publish.PublishRoute
import com.swaralab.feature.studio.StudioRoute
import com.swaralab.ui.AppCopySet
import com.swaralab.ui.AppLanguage
import com.swaralab.ui.LocalAppCopy
import com.swaralab.ui.SwaraColors
import com.swaralab.ui.SwaraLabTheme
import com.swaralab.ui.SwaraMark
import com.swaralab.ui.SwaraMarkIcon
import com.swaralab.ui.SwaraThemeId

sealed class Screen(val route: String) {
    data object Home : Screen("home")
    data object Start : Screen("explore")
    data object Songs : Screen("library")
    data object Singer : Screen("account")
    data object Import : Screen("import")
    data object Studio : Screen("studio/{sessionId}?sing={sing}") {
        fun create(id: String, sing: String = "") = "studio/$id?sing=$sing"
    }
    data object Mix : Screen("publish/{sessionId}") {
        fun create(id: String) = "publish/$id"
    }
    data object Listen : Screen("listen/{sessionId}") {
        fun create(id: String) = "listen/$id"
    }
    data object Storage : Screen("storage")
    data object Gym : Screen("gym")
    data object Guru : Screen("guru")
}

object Routes {
    const val HOME = "home"
    const val EXPLORE = "explore"
    const val LIBRARY = "library"
    const val ACCOUNT = "account"
    const val IMPORT = "import"
    const val STUDIO = "studio/{sessionId}?sing={sing}"
    const val PUBLISH = "publish/{sessionId}"
    const val LISTEN = "listen/{sessionId}"
    const val STORAGE = "storage"
    const val GYM = "gym"
    const val GURU = "guru"

    fun studio(id: String, sing: String = "") = Screen.Studio.create(id, sing)
    fun publish(id: String) = Screen.Mix.create(id)
    fun listen(id: String) = Screen.Listen.create(id)
}

@Composable
fun SwaraLabNav(graph: SwaraLabGraph) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val showTabs = route == Routes.HOME
    val tabPager = rememberPagerState(pageCount = { 6 })
    val tabScope = rememberCoroutineScope()
    fun navigateSingleTop(target: String) {
        nav.navigate(target) {
            launchSingleTop = true
        }
    }
    fun openTab(index: Int) {
        if (route != Routes.HOME) {
            nav.navigate(Routes.HOME) {
                popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                launchSingleTop = true
                restoreState = true
            }
        }
        tabScope.launch {
            if (kotlin.math.abs(tabPager.currentPage - index) <= 1) {
                tabPager.animateScrollToPage(index)
            } else {
                tabPager.scrollToPage(index)
            }
        }
    }
    // System back on any tab returns to Home instead of leaving the app.
    androidx.activity.compose.BackHandler(enabled = route == Routes.HOME && tabPager.currentPage != 0) {
        tabScope.launch { tabPager.animateScrollToPage(0) }
    }
    var appLanguage by remember {
        mutableStateOf(AppLanguage.fromTag(graph.appSettings.uiLanguage()))
    }
    var themeId by remember {
        mutableStateOf(SwaraThemeId.fromTag(graph.appSettings.themeId()))
    }
    val copy = AppCopySet.forLanguage(appLanguage)
    var showOnboarding by remember {
        mutableStateOf(!graph.appSettings.firstOpenSeen())
    }
    LaunchedEffect(route, showOnboarding, tabPager.settledPage) {
        val screen = when {
            showOnboarding -> "onboarding"
            route == Routes.HOME -> when (tabPager.settledPage) {
                1 -> "start"
                2 -> "trending"
                3 -> "mentors"
                4 -> "songs"
                5 -> "singer"
                else -> "home"
            }
            route == Screen.Import.route -> "import"
            route?.startsWith("studio/") == true || route == Routes.STUDIO -> "studio"
            route?.startsWith("listen/") == true || route == Routes.LISTEN -> "listen"
            route?.startsWith("publish/") == true || route == Routes.PUBLISH -> "mix"
            route == Routes.STORAGE || route == Screen.Storage.route -> "storage"
            route == Routes.GYM || route == Screen.Gym.route -> "gym"
            route == Routes.GURU || route == Screen.Guru.route -> "guru"
            else -> route ?: "unknown"
        }
        graph.analytics.log(AnalyticsEvent.SCREEN_VIEW, mapOf("screen_name" to screen))
    }

    SwaraLabTheme(themeId) {
    CompositionLocalProvider(LocalAppCopy provides copy) {
    if (showOnboarding) {
        OnboardingRoute(
            onFinished = {
                graph.appSettings.markFirstOpenSeen()
                graph.analytics.log(com.swaralab.domain.port.AnalyticsEvent.ONBOARDING_COMPLETED)
                showOnboarding = false
            },
        )
        return@CompositionLocalProvider
    }
    Scaffold(
        containerColor = SwaraColors.Paper,
        contentColor = SwaraColors.Ink,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = {
            if (showTabs) {
                Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                        .background(SwaraColors.Line),
                )
                NavigationBar(
                    containerColor = SwaraColors.Card.copy(alpha = 0.92f),
                    tonalElevation = 3.dp,
                    windowInsets = WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                    ),
                ) {
                    val tabNav = NavigationBarItemDefaults.colors(
                        selectedIconColor = SwaraColors.Teal,
                        selectedTextColor = SwaraColors.Teal,
                        indicatorColor = SwaraColors.TealWash,
                        unselectedIconColor = SwaraColors.Muted,
                        unselectedTextColor = SwaraColors.Muted,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 0,
                        onClick = { openTab(0) },
                        modifier = Modifier.semantics { contentDescription = copy.tabHome },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.BOOTH,
                                tabPager.currentPage == 0,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabHome) },
                        colors = tabNav,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 1,
                        onClick = { openTab(1) },
                        modifier = Modifier.semantics { contentDescription = copy.tabNew },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.EXPLORE,
                                tabPager.currentPage == 1,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabNew) },
                        colors = tabNav,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 2,
                        onClick = { openTab(2) },
                        modifier = Modifier.semantics { contentDescription = copy.tabTrending },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.TRENDING,
                                tabPager.currentPage == 2,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabTrending) },
                        colors = tabNav,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 3,
                        onClick = { openTab(3) },
                        modifier = Modifier.semantics { contentDescription = copy.tabMentors },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.MENTORS,
                                tabPager.currentPage == 3,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabMentors) },
                        colors = tabNav,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 4,
                        onClick = { openTab(4) },
                        modifier = Modifier.semantics { contentDescription = copy.tabLibrary },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.SONGS,
                                tabPager.currentPage == 4,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabLibrary) },
                        colors = tabNav,
                    )
                    NavigationBarItem(
                        selected = tabPager.currentPage == 5,
                        onClick = { openTab(5) },
                        modifier = Modifier.semantics { contentDescription = copy.tabYou },
                        icon = {
                            SwaraMarkIcon(
                                SwaraMark.PROFILE,
                                tabPager.currentPage == 5,
                                selectedColor = SwaraColors.Teal,
                            )
                        },
                        label = { Text(copy.tabYou) },
                        colors = tabNav,
                    )
                }
                }
            }
        },
    ) { padding ->
        NavHost(
            navController = nav,
            startDestination = Routes.HOME,
            modifier = Modifier.padding(padding),
        ) {
            composable(Routes.HOME) {
                HorizontalPager(
                    state = tabPager,
                    modifier = Modifier.fillMaxSize(),
                    beyondViewportPageCount = 1,
                ) { page ->
                    when (page) {
                        1 -> ExploreRoute(
                            startSession = graph.startSession,
                            onOpen = { id, sing -> navigateSingleTop(Routes.studio(id, sing)) },
                            onImport = { navigateSingleTop(Screen.Import.route) },
                            onVoiceGym = { navigateSingleTop(Screen.Gym.route) },
                            onBookClass = { navigateSingleTop(Screen.Guru.route) },
                        )
                        2 -> TrendingRoute(
                            startSession = graph.startSession,
                            importBackingTrack = graph.importBackingTrack,
                            renameSession = graph.renameSession,
                            updateLyrics = graph.updateLyrics,
                            render = graph.render,
                            projectsDir = graph.projectsDir,
                            onOpen = { id -> navigateSingleTop(Routes.studio(id)) },
                            favoriteIds = { graph.appSettings.trendingFavorites() },
                            onToggleFavorite = { id -> graph.appSettings.toggleTrendingFavorite(id) },
                            isActive = showTabs && tabPager.settledPage == 2,
                        )
                        3 -> GuruRoute(
                            onBack = {},
                            title = "Mentors",
                            heroBody = "Experienced singers who can hear what no app can. Book a 1-on-1 class, or train free in the Voice Gym first. Payment goes directly to the teacher — SwaraLab takes no commission.",
                            showBack = false,
                            onOpenVoiceGym = { navigateSingleTop(Screen.Gym.route) },
                        )
                        4 -> LibraryRoute(
                            listSessions = graph.listSessions,
                            deleteSession = graph.deleteSession,
                            renameSession = graph.renameSession,
                            onOpen = { id -> navigateSingleTop(Routes.studio(id)) },
                            onListen = { id -> navigateSingleTop(Routes.listen(id)) },
                            onImport = { navigateSingleTop(Screen.Import.route) },
                            onOpenNew = { openTab(1) },
                        )
                        5 -> AccountRoute(
                            registerAccount = graph.registerAccount,
                            signIn = graph.signIn,
                            signOut = graph.signOut,
                            currentAccount = graph.currentAccount,
                            listSessions = graph.listSessions,
                            deleteSession = graph.deleteSession,
                            invitePack = graph.invitePack,
                            projectsDir = graph.projectsDir,
                            onOpen = { id -> navigateSingleTop(Routes.studio(id)) },
                            onListen = { id -> navigateSingleTop(Routes.listen(id)) },
                            onStorage = { navigateSingleTop(Screen.Storage.route) },
                            onReplayOnboarding = { showOnboarding = true },
                            takeCatalog = graph.takeCatalog,
                            boothProfile = graph.appSettings,
                            gymProgressProvider = { graph.gymProgress.load() },
                            appLanguage = appLanguage,
                            onAppLanguage = { language ->
                                graph.appSettings.setUiLanguage(language.tag)
                                appLanguage = language
                            },
                            themeId = themeId,
                            onTheme = { theme ->
                                graph.appSettings.setThemeId(theme.tag)
                                themeId = theme
                            },
                        )
                        else -> HomeRoute(
                            startSession = graph.startSession,
                            listSessions = graph.listSessions,
                            appSettings = graph.appSettings,
                            onOpen = { id -> navigateSingleTop(Routes.studio(id)) },
                            onImport = { navigateSingleTop(Screen.Import.route) },
                            onListen = { id -> navigateSingleTop(Routes.listen(id)) },
                            onVoiceGym = { navigateSingleTop(Screen.Gym.route) },
                            onTrending = { openTab(2) },
                            onOpenLibrary = { openTab(4) },
                            gymStreak = { graph.gymProgress.load().streakDays },
                            analytics = graph.analytics,
                        )
                    }
                }
            }
            composable(
                route = Screen.Import.route,
                enterTransition = { slideInHorizontally { it } + fadeIn() },
                exitTransition = { fadeOut() },
                popEnterTransition = { fadeIn() },
                popExitTransition = { slideOutHorizontally { it } },
            ) {
                ImportRoute(
                    projectsDir = graph.projectsDir,
                    startSession = graph.startSession,
                    importBackingTrack = graph.importBackingTrack,
                    renameSession = graph.renameSession,
                    takeCatalog = graph.takeCatalog,
                    onTrackReady = { sessionId ->
                        nav.navigate(importStudioRoute(sessionId)) {
                            popUpTo(Screen.Import.route) { inclusive = true }
                            launchSingleTop = true
                        }
                    },
                    onBack = { nav.popBackStack() },
                    analytics = graph.analytics,
                )
            }
            composable(
                route = Screen.Gym.route,
                enterTransition = { slideInHorizontally { it } + fadeIn() },
                exitTransition = { fadeOut() },
                popEnterTransition = { fadeIn() },
                popExitTransition = { slideOutHorizontally { it } },
            ) {
                VoiceGymRoute(
                    onBack = { nav.popBackStack() },
                    onBookClass = { navigateSingleTop(Screen.Guru.route) },
                    gymProgress = graph.gymProgress,
                )
            }
            composable(
                route = Screen.Guru.route,
                enterTransition = { slideInHorizontally { it } + fadeIn() },
                exitTransition = { fadeOut() },
                popEnterTransition = { fadeIn() },
                popExitTransition = { slideOutHorizontally { it } },
            ) {
                GuruRoute(onBack = { nav.popBackStack() })
            }
            composable(
                route = Routes.STUDIO,
                enterTransition = { slideInHorizontally { it } + fadeIn() },
                exitTransition = { fadeOut() },
                popEnterTransition = { fadeIn() },
                popExitTransition = { slideOutHorizontally { it } },
                arguments = listOf(
                    navArgument("sessionId") { type = NavType.StringType },
                    navArgument("sing") { type = NavType.StringType; defaultValue = "" },
                ),
            ) { entry ->
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                val initialSing = entry.arguments?.getString("sing").orEmpty()
                StudioRoute(
                    sessionId = sessionId,
                    projectsDir = graph.projectsDir,
                    loadSession = graph.loadSession,
                    renameSession = graph.renameSession,
                    updateGear = graph.updateGear,
                    updateVocalPreset = graph.updateVocalPreset,
                    updateLyrics = graph.updateLyrics,
                    addVoicePart = graph.addVoicePart,
                    commitRecordedTake = graph.commitRecordedTake,
                    saveTake = graph.saveTake,
                    deleteRecordedClip = graph.deleteRecordedClip,
                    importBackingTrack = graph.importBackingTrack,
                    updatePublish = graph.updatePublish,
                    updateMusical = graph.updateMusical,
                    trimRecordedClip = graph.trimRecordedClip,
                    splitRecordedClip = graph.splitRecordedClip,
                    updateRecordedClip = graph.updateRecordedClip,
                    updateTrackChain = graph.updateTrackChain,
                    updateTrackMix = graph.updateTrackMix,
                    preferRecordedClip = graph.preferRecordedClip,
                    updatePractice = graph.updatePractice,
                    restoreSession = graph.restoreSession,
                    cleanUnusedTakes = graph.cleanUnusedTakes,
                    sessionAutoSave = graph.sessionAutoSave,
                    audio = graph.audio,
                    render = graph.render,
                    takeCatalog = graph.takeCatalog,
                    takeConversion = graph.takeConversion,
                    analytics = graph.analytics,
                    onBack = { nav.popBackStack() },
                    onPublish = { navigateSingleTop(Routes.publish(sessionId)) },
                    onCaptureActive = { active ->
                        runCatching {
                            if (active) TakeRecordingService.start(context) else TakeRecordingService.stop(context)
                        }
                    },
                    initialLyricTextScale = graph.appSettings.lyricTextScale(),
                    onLyricTextScale = { graph.appSettings.setLyricTextScale(it) },
                    updateVocalSyncOffset = graph.updateVocalSyncOffset,
                    initialSing = initialSing,
                )
            }
            composable(
                route = Routes.LISTEN,
                enterTransition = { fadeIn(tween(220)) + scaleIn(initialScale = 0.98f) },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { fadeOut(tween(180)) + scaleOut(targetScale = 0.98f) },
                arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
            ) { entry ->
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                ListenRoute(
                    sessionId = sessionId,
                    projectsDir = graph.projectsDir,
                    loadSession = graph.loadSession,
                    takeCatalog = graph.takeCatalog,
                    playback = graph.playback,
                    analytics = graph.analytics,
                    onBack = { nav.popBackStack() },
                    onMix = { navigateSingleTop(Routes.publish(sessionId)) },
                )
            }
            composable(
                route = Routes.PUBLISH,
                enterTransition = { fadeIn(tween(220)) + scaleIn(initialScale = 0.98f) },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { fadeOut(tween(180)) + scaleOut(targetScale = 0.98f) },
                arguments = listOf(navArgument("sessionId") { type = NavType.StringType }),
            ) { entry ->
                val sessionId = entry.arguments?.getString("sessionId").orEmpty()
                PublishRoute(
                    sessionId = sessionId,
                    projectsDir = graph.projectsDir,
                    loadSession = graph.loadSession,
                    updatePublish = graph.updatePublish,
                    updateTrackMix = graph.updateTrackMix,
                    updateVocalChain = graph.updateVocalChain,
                    updateVocalSyncOffset = graph.updateVocalSyncOffset,
                    render = graph.render,
                    audio = graph.audio,
                    invitePack = graph.invitePack,
                    onBack = { nav.popBackStack() },
                )
            }
            composable(
                route = Routes.STORAGE,
                enterTransition = { fadeIn(tween(220)) + scaleIn(initialScale = 0.98f) },
                exitTransition = { fadeOut(tween(160)) },
                popEnterTransition = { fadeIn(tween(180)) },
                popExitTransition = { fadeOut(tween(180)) + scaleOut(targetScale = 0.98f) },
            ) {
                StorageRoute(
                    listSessions = graph.listSessions,
                    deleteSession = graph.deleteSession,
                    projectsDir = graph.projectsDir,
                    onBack = { nav.popBackStack() },
                )
            }
        }
    }
    }
    }
}
