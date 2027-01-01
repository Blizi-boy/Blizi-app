package ai.blizi.app

import ai.blizi.feature.logs.LogsRoute
import ai.blizi.feature.settings.SettingsRoute
import androidx.compose.runtime.Composable
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController

object Routes {
    const val HOME = "home"
    const val SETTINGS = "settings"
    const val LOGS = "logs"
}

@Composable
fun BliziNavHost(container: AppContainer) {
    val navController = rememberNavController()

    NavHost(navController = navController, startDestination = Routes.HOME) {
        composable(Routes.HOME) {
            HomeRoute(
                repository = container.settingsRepository,
                brain = container.brain,
                toolRegistry = container.toolRegistry,
                fishSpeech = container.fishAudioApi,
                speechInput = container.speechInput,
                speaker = container.voiceSpeaker,
                log = container.log,
                onOpenSettings = {
                    navController.navigate(Routes.SETTINGS) { launchSingleTop = true }
                },
                onOpenLogs = {
                    navController.navigate(Routes.LOGS) { launchSingleTop = true }
                },
            )
        }
        composable(Routes.SETTINGS) {
            SettingsRoute(
                repository = container.settingsRepository,
                toolRegistry = container.toolRegistry,
                nvidiaApi = container.nvidiaApi,
                fishAudioApi = container.fishAudioApi,
                phoneControl = container.phoneControl,
                log = container.log,
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.LOGS) {
            LogsRoute(
                logStore = container.log,
                log = container.log,
                onBack = { navController.popBackStack() },
            )
        }
    }
}
