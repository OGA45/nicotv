package com.example.nicotv.ui.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.nicotv.ui.detail.DetailScreen
import com.example.nicotv.ui.home.HomeScreen
import com.example.nicotv.ui.library.HistoryScreen
import com.example.nicotv.ui.library.MylistItemsScreen
import com.example.nicotv.ui.library.MylistsScreen
import com.example.nicotv.ui.library.WatchLaterScreen
import com.example.nicotv.ui.live.list.LiveHomeScreen
import com.example.nicotv.ui.live.player.LiveWatchScreen
import com.example.nicotv.ui.login.LoginScreen
import com.example.nicotv.ui.player.PlayerScreen
import com.example.nicotv.ui.search.SearchScreen
import com.example.nicotv.ui.search.TagSearchScreen
import com.example.nicotv.ui.uploader.UploaderScreen
import com.example.nicotv.data.model.OwnerType
import com.example.nicotv.ui.settings.SettingsScreen

@Composable
fun NicoNavGraph() {
    val nav = rememberNavController()
    val openVideo: (String) -> Unit = { nav.navigate(Routes.detail(it)) }
    val openLogin: () -> Unit = { nav.navigate(Routes.LOGIN) }

    // No transitions: the TV SoC is weak and animations only add dropped frames.
    NavHost(
        navController = nav,
        startDestination = Routes.HOME,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {
        composable(Routes.HOME) {
            MainScaffold(Routes.HOME, nav) { HomeScreen(onVideoClick = openVideo) }
        }
        composable(Routes.SEARCH) {
            MainScaffold(Routes.SEARCH, nav) { SearchScreen(onVideoClick = openVideo) }
        }
        composable(Routes.LIVE_HOME) {
            MainScaffold(Routes.LIVE_HOME, nav) {
                LiveHomeScreen(onProgramClick = { nav.navigate(Routes.live(it)) }, onLogin = openLogin)
            }
        }
        composable(Routes.HISTORY) {
            MainScaffold(Routes.HISTORY, nav) { HistoryScreen(onVideoClick = openVideo, onLogin = openLogin) }
        }
        composable(Routes.MYLISTS) {
            MainScaffold(Routes.MYLISTS, nav) {
                MylistsScreen(onMylistClick = { nav.navigate(Routes.mylist(it)) }, onLogin = openLogin)
            }
        }
        composable(Routes.WATCH_LATER) {
            MainScaffold(Routes.WATCH_LATER, nav) { WatchLaterScreen(onVideoClick = openVideo, onLogin = openLogin) }
        }
        composable(Routes.SETTINGS) {
            MainScaffold(Routes.SETTINGS, nav) { SettingsScreen(onLogin = openLogin) }
        }
        composable(
            Routes.MYLIST,
            arguments = listOf(navArgument("id") { type = NavType.StringType }),
        ) { entry ->
            MylistItemsScreen(
                mylistId = entry.arguments?.getString("id").orEmpty(),
                onVideoClick = openVideo,
            )
        }
        composable(
            Routes.DETAIL,
            arguments = listOf(navArgument("videoId") { type = NavType.StringType }),
        ) { entry ->
            val id = entry.arguments?.getString("videoId").orEmpty()
            DetailScreen(
                videoId = id,
                onPlay = { nav.navigate(Routes.player(id)) },
                onOpenUploader = { owner -> owner.id?.let { nav.navigate(Routes.uploader(owner.type, it)) } },
                onOpenTag = { nav.navigate(Routes.tag(it)) },
            )
        }
        composable(
            Routes.TAG,
            arguments = listOf(navArgument("tag") { type = NavType.StringType }),
        ) { entry ->
            TagSearchScreen(
                tag = entry.arguments?.getString("tag").orEmpty(),
                onVideoClick = openVideo,
            )
        }
        composable(
            Routes.UPLOADER,
            arguments = listOf(
                navArgument("type") { type = NavType.StringType },
                navArgument("id") { type = NavType.StringType },
            ),
        ) { entry ->
            UploaderScreen(
                type = OwnerType.fromRouteKey(entry.arguments?.getString("type")),
                id = entry.arguments?.getString("id").orEmpty(),
                onVideoClick = openVideo,
            )
        }
        composable(
            Routes.PLAYER,
            arguments = listOf(navArgument("videoId") { type = NavType.StringType }),
        ) { entry ->
            PlayerScreen(
                videoId = entry.arguments?.getString("videoId").orEmpty(),
                onBack = { nav.popBackStack() },
            )
        }
        composable(
            Routes.LIVE,
            arguments = listOf(navArgument("programId") { type = NavType.StringType }),
        ) { entry ->
            LiveWatchScreen(
                programId = entry.arguments?.getString("programId").orEmpty(),
                onBack = { nav.popBackStack() },
            )
        }
        composable(Routes.LOGIN) {
            LoginScreen(onLoggedIn = { nav.popBackStack() }, onBack = { nav.popBackStack() })
        }
    }
}
