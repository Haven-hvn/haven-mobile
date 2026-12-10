package haven.mobile.app

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.SwapHoriz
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
    data object Watch : AppRoute
    data object Shoutbox : AppRoute
    data object Launches : AppRoute
    data object Trade : AppRoute
    data object Settings : AppRoute
    data object Debug : AppRoute
}

/** Route pattern, including the argument placeholder where there is one. */
fun AppRoute.route(): String = when (this) {
    AppRoute.Onboarding -> "onboarding"
    AppRoute.Library -> "library"
    AppRoute.Watch -> "watch/{$ARG_ITEM_ID}"
    AppRoute.Shoutbox -> "shoutbox"
    AppRoute.Launches -> "launches"
    AppRoute.Trade -> "trade"
    AppRoute.Settings -> "settings"
    AppRoute.Debug -> "debug"
}

const val ARG_ITEM_ID: String = "itemId"

/** Concrete navigation target for one item. */
fun watchRouteFor(itemId: String): String = "watch/$itemId"

/**
 * Bottom navigation: four destinations. Trading and launch discovery share one
 * tab (Trade): launch stages and gate tokens are listed there and expand the
 * trade panel inline; the launches route stays registered for deep links into
 * a specific premiere (watch), but no longer takes a tab slot.
 *
 * Watch is not among them — it is a detail screen reached by choosing an item, and a nav slot that
 * needs an argument it does not have can only guess. Onboarding is a gate rather than a destination.
 * The Feed list and Communities roster tabs were retired in the navigation cleanup: attestation,
 * publisher search/follow, and unlock-all live in Library now, and a locked item's Trade pill goes
 * straight to its gate's market (or to Launches for a premiere) — discovery starts from
 * content, not from a roster of truncated token addresses.
 *
 * Launches sits next to the library because it is the library's complement: global discovery
 * without gate membership, for finding premieres to pump rather than reading what you can
 * already open.
 *
 * The last slot is who-you-are: the active identity's avatar (Instagram-style, bottom-right)
 * opening the Profile screen — settings, identities, and wallet all in one. Debug has no bar
 * slot anymore; its entry lives in Profile, debug builds only.
 */
val bottomDestinations: List<HavenDestination> = listOf(
    HavenDestination(route = "library", label = "Library", icon = Icons.Default.VideoLibrary),
    // OpenFileBot is the agent: the room conversation (feed/ask/launch help from
    // the standing XMTP agent) sits second, right behind consuming content --
    // forefront, but never ahead of the files themselves.
    HavenDestination(route = "shoutbox", label = "Agent", icon = Icons.Default.Forum),
    HavenDestination(route = "trade", label = "Trade", icon = Icons.Default.SwapHoriz),
    HavenDestination(
        route = "settings",
        label = "Profile",
        icon = Icons.Default.Settings,
        isAvatar = true,
    ),
)
