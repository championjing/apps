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
                onImport = { nav.navigate(Routes.PREPARE) },
                onGain = { nav.navigate(Routes.GAIN) }
            )
        }
        composable(Routes.GAIN) {
            GainRoute(onBack = { nav.popBackStack() })
        }
        composable(Routes.PREPARE) {
            PrepareScreen(
                onBack = { nav.popBackStack() },
                onContinue = { id -> nav.navigate(Routes.align(id)) }
            )
        }
        composable(Routes.ALIGN, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            AlignRoute(
                e.arguments!!.getLong("recordId"),
                onBack = { nav.popBackStack() },
                onDone = { id -> nav.navigate(Routes.done(id)) }
            )
        }
        composable(Routes.DONE, arguments = listOf(navArgument("recordId") { type = NavType.LongType })) { e ->
            DoneScreen(
                e.arguments!!.getLong("recordId"),
                onHome = { nav.popBackStack(Routes.HOME, false) },
                onAgain = {
                    nav.popBackStack(Routes.HOME, false)
                    nav.navigate(Routes.PREPARE)
                }
            )
        }
    }
}
