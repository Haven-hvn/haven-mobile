package haven.mobile.feature.settings

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

fun NavGraphBuilder.settingsRoute(
    navController: NavController,
    onNavigateBack: () -> Unit,
    onOpenDebug: (() -> Unit)? = null,
    showDebugEntry: Boolean = false,
    onOpenShoutbox: (() -> Unit)? = null,
) {
    composable("settings") {
        SettingsScreen(
            navController = navController,
            onNavigateBack = onNavigateBack,
            onOpenDebug = onOpenDebug,
            showDebugEntry = showDebugEntry,
            onOpenShoutbox = onOpenShoutbox,
        )
    }
}