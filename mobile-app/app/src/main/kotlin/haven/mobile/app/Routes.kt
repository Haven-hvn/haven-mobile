package haven.mobile.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.RocketLaunch
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import haven.mobile.core.design.component.HavenDestination

/**
 * Route table.
 *
 * The strings are a contract shared with the feature modules and the Maestro flows
 * (tasking plan §4.8), so they are declared once here and referenced — never retyped at a
 * call site.
 */
sealed interface AppRoute {
    data object Onboarding : AppRoute
    data object Library : AppRoute
    data object Collections : AppRoute
    data object Watch : AppRoute
    data object Community : AppRoute
    data object Shoutbox : AppRoute
    data object Launches : AppRoute
    data object Settings : AppRoute
    data object Debug : AppRoute
}

/** Route pattern, including the argument placeholder where there is one. */
fun AppRoute.route(): String = when (this) {
    AppRoute.Onboarding -> "onboarding"
    AppRoute.Library -> "library"
    AppRoute.Collections -> "collections"
    AppRoute.Watch -> "watch/{$ARG_ITEM_ID}"
    AppRoute.Community -> "community"
    AppRoute.Shoutbox -> "shoutbox"
    AppRoute.Launches -> "launches"
    AppRoute.Settings -> "settings"
    AppRoute.Debug -> "debug"
}

const val ARG_ITEM_ID: String = "itemId"

/** Concrete navigation target for one item. */
fun watchRouteFor(itemId: String): String = "watch/$itemId"

/**
 * Bottom navigation: five destinations.
 *
 * Watch is not among them — it is a detail screen reached by choosing an item, and a nav slot that
 * needs an argument it does not have can only guess. Onboarding is a gate rather than a destination.
 *
 * Communities earns a permanent slot because joining one is how reading works at all, and the question
 * "why is my library empty" arrives at the worst possible moment. Launches sits next to the feed
 * because it is the feed's complement: global discovery without gate membership, for finding
 * premieres to pump rather than reading what you can already open.
 *
 * The last slot is who-you-are: the active identity's avatar (Instagram-style, bottom-right)
 * opening the Profile screen — settings, identities, and wallet all in one. Debug has no bar
 * slot anymore (it crowded debug builds to six); its entry lives in Profile, debug builds only.
 */
val bottomDestinations: List<HavenDestination> = listOf(
    HavenDestination(route = "library", label = "Library", icon = Icons.Default.VideoLibrary),
    HavenDestination(route = "community", label = "Feed", icon = Icons.Default.Groups),
    HavenDestination(route = "launches", label = "Launches", icon = Icons.Default.RocketLaunch),
    HavenDestination(route = "collections", label = "Communities", icon = Icons.Default.Explore),
    HavenDestination(
        route = "settings",
        label = "Profile",
        icon = Icons.Default.Settings,
        isAvatar = true,
    ),
)
