package haven.mobile.app

import androidx.compose.runtime.Composable
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import haven.mobile.feature.community.SHOUTBOX_ROUTE
import haven.mobile.feature.community.shoutboxRoute
import haven.mobile.feature.launches.launchesRoute
import haven.mobile.feature.library.libraryRoute
import haven.mobile.feature.onboarding.onboardingRoute
import haven.mobile.feature.settings.settingsRoute
import haven.mobile.feature.watch.tradeRoute
import haven.mobile.feature.watch.watchRoute

/**
 * The navigation graph.
 *
 * Each feature exposes a `NavGraphBuilder.xxxRoute(...)` extension that registers its own
 * destination, so they are called here directly on the `NavHost` builder.
 *
 * This previously read `composable(route) { libraryRoute(navController) }` — which compiles,
 * because the outer `NavGraphBuilder` receiver is still in scope inside the content lambda, but
 * means the destination body's only effect was to register *another* destination while
 * composing. The result was a blank screen for every feature route: nothing was ever drawn.
 */
@Composable
fun AppNavGraph(
    navController: NavHostController,
    startRoute: AppRoute = AppRoute.Onboarding,
    onConnected: () -> Unit = {},
    // Library immersive chrome, owned by the shell (HavenApp) so the bottom
    // sections bar can float over — and hide with — the feed.
    libraryChromeVisible: Boolean = true,
    onLibraryChromeToggle: () -> Unit = {},
    onLibraryChromeShow: () -> Unit = {},
    onLibraryChromeHide: () -> Unit = {},
    onLibraryChromeEffectiveChange: (Boolean) -> Unit = {},
    onLibraryFeedModeChange: (Boolean) -> Unit = {},
) {
    NavHost(
        navController = navController,
        startDestination = startRoute.route(),
    ) {
        onboardingRoute(navController = navController, onNavigate = onConnected)
        libraryRoute(
            navController = navController,
            chromeVisible = libraryChromeVisible,
            onChromeToggle = onLibraryChromeToggle,
            onChromeShow = onLibraryChromeShow,
            onChromeHide = onLibraryChromeHide,
            onChromeEffectiveChange = onLibraryChromeEffectiveChange,
            onFeedModeChange = onLibraryFeedModeChange,
        )
        watchRoute(navController = navController)
        shoutboxRoute(navController = navController)
        launchesRoute(navController = navController)
        tradeRoute(navController = navController)
        settingsRoute(
            navController = navController,
            onNavigateBack = { navController.popBackStack() },
            onOpenDebug = { navController.navigate(AppRoute.Debug.route()) },
            showDebugEntry = BuildConfig.DEBUG,
            onOpenShoutbox = { navController.navigate(SHOUTBOX_ROUTE) },
        )
        composable(AppRoute.Debug.route()) { DebugRoute() }

        // appKitGraph disabled for cold-start stability — wallet connect via accompanist bottomSheet
        // was crashing before Compose could draw (rememberBottomSheetNavigator). Re-enable after
        // verifying plain NavHost launches.
    }
}
