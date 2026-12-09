package haven.mobile.feature.community

import androidx.compose.runtime.Composable
import androidx.navigation.NavController
import androidx.navigation.NavGraphBuilder
import androidx.navigation.compose.composable

/** The shoutbox room chat, reached from Profile — not a bottom-bar destination. */
fun NavGraphBuilder.shoutboxRoute(
    navController: NavController,
) {
    composable(SHOUTBOX_ROUTE) {
        ShoutboxScreen(
            navController = navController,
        )
    }
}