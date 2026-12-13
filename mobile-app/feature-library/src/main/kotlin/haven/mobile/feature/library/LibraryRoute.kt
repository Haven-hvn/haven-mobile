package haven.mobile.feature.library

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

fun NavGraphBuilder.libraryRoute(
    navController: NavController,
    chromeVisible: Boolean = true,
    onChromeToggle: () -> Unit = {},
    onChromeShow: () -> Unit = {},
    onChromeHide: () -> Unit = {},
    onChromeEffectiveChange: (Boolean) -> Unit = {},
    onFeedModeChange: (Boolean) -> Unit = {},
) {
    composable("library") {
        LibraryScreen(
            navController = navController,
            chromeVisible = chromeVisible,
            onChromeToggle = onChromeToggle,
            onChromeShow = onChromeShow,
            onChromeHide = onChromeHide,
            onChromeEffectiveChange = onChromeEffectiveChange,
            onFeedModeChange = onFeedModeChange,
        )
    }
}