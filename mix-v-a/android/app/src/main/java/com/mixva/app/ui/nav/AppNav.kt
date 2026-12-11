package com.mixva.app.ui.nav

import androidx.compose.runtime.Composable
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mixva.app.ui.screen.*

@Composable
fun AppNav() {
    val nav = rememberNavController()
    NavHost(nav, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeScreen(
                onCleanup = { nav.navigate(Routes.CLEANUP) },
                onImport = { nav.navigate(Routes.IMPORT) }
            )
        }
        composable(Routes.IMPORT) {
            ImportScreen(onBack = { nav.popBackStack() }, onNext = { nav.navigate(Routes.MATCH) })
        }
        composable(Routes.MATCH) {
            MatchScreen(
                onBack = { nav.popBackStack() },
                onContinue = { id -> nav.navigate(Routes.align(id)) }
            )
        }
        composable(Routes.CLEANUP) { CleanupScreen(onBack = { nav.popBackStack() }) }
        composable(Routes.ALIGN, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            AlignRoute(e.arguments!!.getLong("recordId"), onBack = { nav.popBackStack() },
                onExport = { id -> nav.navigate(Routes.export(id)) })
        }
        composable(Routes.EXPORT, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            ExportScreen(e.arguments!!.getLong("recordId"), onBack = { nav.popBackStack() },
                onStarted = { id -> nav.navigate(Routes.progress(id)) })
        }
        composable(Routes.PROGRESS, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            ProgressScreen(
                e.arguments!!.getLong("recordId"),
                onDone = { id -> nav.navigate(Routes.done(id)) { popUpTo(Routes.PROGRESS) { inclusive = true } } },
                onRetry = { nav.popBackStack() }
            )
        }
        composable(Routes.DONE, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            DoneScreen(
                e.arguments!!.getLong("recordId"),
                onHome = { nav.popBackStack(Routes.HOME, false) },
                onAgain = {
                    nav.popBackStack(Routes.HOME, false)
                    nav.navigate(Routes.IMPORT)
                }
            )
        }
    }
}
