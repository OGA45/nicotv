package com.example.nicotv.ui.nav

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.nicotv.NicoTvApp
import com.example.nicotv.ui.accounts.AccountPickerScreen
import com.example.nicotv.ui.accounts.AccountsScreen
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
fun NicoNavGraph(showPicker: Boolean) {
    val nav = rememberNavController()
    val auth = (LocalContext.current.applicationContext as NicoTvApp).container.authRepository
    val openVideo: (String) -> Unit = { nav.navigate(Routes.detail(it)) }
    val openLogin: () -> Unit = { nav.navigate(Routes.LOGIN) }
    // After the account changed: start over at home with an empty back stack, so no screen keeps the previous
    // account's data.
    val restartAtHome: () -> Unit = {
        nav.navigate(Routes.HOME) {
            popUpTo(nav.graph.id) { inclusive = true }
            launchSingleTop = true
        }
    }

    // Leaves the startup picker for home. Back from home exits the app (the picker is not kept).
    val leavePicker: () -> Unit = {
        nav.navigate(Routes.HOME) {
            popUpTo(Routes.PICKER) { inclusive = true }
            launchSingleTop = true
        }
    }

    // No transitions: the TV SoC is weak and animations only add dropped frames.
    NavHost(
        navController = nav,
        // A restore keeps its saved back stack whatever this is; showPicker is false then.
        startDestination = if (showPicker) Routes.PICKER else Routes.HOME,
        enterTransition = { EnterTransition.None },
        exitTransition = { ExitTransition.None },
        popEnterTransition = { EnterTransition.None },
        popExitTransition = { ExitTransition.None },
    ) {
        composable(Routes.PICKER) {
            AccountPickerScreen(onHome = leavePicker, onLogin = openLogin, onNoAccounts = leavePicker)
        }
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
            MainScaffold(Routes.SETTINGS, nav) {
                SettingsScreen(onLogin = openLogin, onAccounts = { navigateToSection(nav, Routes.ACCOUNTS) })
            }
        }
        composable(Routes.ACCOUNTS) {
            MainScaffold(Routes.ACCOUNTS, nav) { AccountsScreen(onLogin = openLogin, onSwitched = restartAtHome) }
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
            // The active account when this screen opened ("" = none). Taken whatever the auth state is: an expired
            // or not-yet-verified account may still have its data in screens on the back stack.
            val before = rememberSaveable { auth.accounts.value?.activeId.orEmpty() }
            LoginScreen(
                onLoggedIn = {
                    // The active account changed: restart at home, so no ViewModel keeps the previous account's
                    // data. No account before (or the same one again): back to where the user came from
                    // (LoginGate re-renders).
                    val after = auth.accounts.value?.activeId.orEmpty()
                    val fromPicker = nav.previousBackStackEntry?.destination?.route == Routes.PICKER
                    when {
                        // Opened from the startup picker: always end at home, never back on the picker.
                        fromPicker -> leavePicker()
                        before.isNotEmpty() && after != before -> restartAtHome()
                        else -> nav.popBackStack()
                    }
                },
                onBack = { nav.popBackStack() },
            )
        }
    }
}
