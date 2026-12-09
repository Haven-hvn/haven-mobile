package haven.mobile.feature.library

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.filled.LibraryAddCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavController
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import haven.mobile.core.design.HavenSpacing
import haven.mobile.core.design.HavenTheme
import haven.mobile.core.design.component.ConfirmDialog
import haven.mobile.core.design.component.EmptyState
import haven.mobile.core.design.component.ErrorState
import haven.mobile.core.design.component.HavenSearchField
import haven.mobile.core.design.component.LibrarySkeleton
import haven.mobile.core.domain.FEED_LAUNCH_QUERY_KEY
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.WATCH_UNAVAILABLE_NOTICE_KEY
import haven.mobile.core.domain.WatchUnavailableNotice
import haven.mobile.core.domain.signDisclosureBatchBody
import haven.mobile.core.domain.UNAVAILABLE_NOTICE_MILLIS
import haven.mobile.core.domain.unavailableReturnMessage
import haven.mobile.core.wallet.WalletIdentity
import haven.mobile.feature.identity.IdentityAvatar
import haven.mobile.feature.identity.IdentityChip
import haven.mobile.feature.identity.IdentitySwitcherSheet
import haven.mobile.feature.identity.IdentityViewModel
import haven.mobile.feature.watch.FeedPager
import kotlinx.coroutines.delay

/**
 * The feed.
 *
 * The whole catalogue as a full-screen vertical pager, newest first: one media item
 * fills the screen, swipe up/down moves between items, and the settled page autoplays
 * (see `FeedPager` in feature-watch, which owns the pages, staging and players). The
 * wallet's holdings decide how much of an entry may be shown: a locked entry is a
 * type-only page — no title or artwork, because none of that is theirs to see until
 * they hold the gate asset.
 *
 * Reads one stream (the Room mirror), so it behaves the same on a train as on wifi.
 * Search and the kind filters sit behind the top bar's filter toggle, collapsed by
 * default so the page gets the screen; an active filter re-expands the header so the
 * narrowing is never invisible.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    navController: NavController,
    // Immersive chrome state, hoisted to the app shell so the bottom sections bar
    // follows the same visibility as this screen's top bar and the feed overlays.
    // The state deliberately lives above the pager: scrolling between items never
    // resets it, so a hidden bar stays hidden on the next page.
    chromeVisible: Boolean = true,
    onChromeToggle: () -> Unit = {},
    onChromeShow: () -> Unit = {},
    onChromeHide: () -> Unit = {},
    onChromeEffectiveChange: (Boolean) -> Unit = {},
    viewModel: LibraryViewModel = hiltViewModel(),
    identityViewModel: IdentityViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsState()
    val walletAddress by viewModel.walletAddress.collectAsState()
    val identityState by identityViewModel.uiState.collectAsState()
    var showIdentitySwitcher by remember { mutableStateOf(false) }
    var headerExpanded by rememberSaveable { mutableStateOf(false) }
    val filtersActive = (uiState as? LibraryUiState.Ready)?.let { state ->
        state.query.isNotBlank() || state.category != LibraryCategory.ALL ||
            state.offlineOnly || state.favouritesOnly
    } == true
    LaunchedEffect(filtersActive) {
        if (filtersActive) headerExpanded = true
    }
    val unavailableNotice by viewModel.unavailableNotice.collectAsState()
    val currentEntry by navController.currentBackStackEntryAsState()
    val savedStateHandle = currentEntry?.savedStateHandle
    val unavailableReturn by remember(savedStateHandle) {
        savedStateHandle?.getStateFlow<WatchUnavailableNotice?>(
            WATCH_UNAVAILABLE_NOTICE_KEY,
            null,
        )
    }?.collectAsState() ?: remember { mutableStateOf<WatchUnavailableNotice?>(null) }
    val batchState = (uiState as? LibraryUiState.Ready)?.batch
    LaunchedEffect(unavailableReturn, batchState) {
        val notice = unavailableReturn ?: return@LaunchedEffect
        if (batchState is SelectionBatch.Working) return@LaunchedEffect
        viewModel.hideUnavailableItem(notice.itemId)
        savedStateHandle?.remove<WatchUnavailableNotice>(WATCH_UNAVAILABLE_NOTICE_KEY)
        viewModel.showUnavailableNotice(notice)
    }

    val selecting = (uiState as? LibraryUiState.Ready)?.selecting == true
    val selectedCount = (uiState as? LibraryUiState.Ready)?.selectedIds?.size ?: 0
    val readyState = uiState as? LibraryUiState.Ready
    val reconnectBanner = identityState.active != null && !identityState.isLive
    // Chrome is forced visible whenever something on screen needs acting on — a
    // collapsed header, selection mode, a banner, or a non-feed state — so the
    // immersive toggle only ever hides chrome that is safe to hide. The shell's
    // bottom bar mirrors this effective state (see onChromeEffectiveChange).
    val forceChromeVisible = selecting || headerExpanded || filtersActive ||
        reconnectBanner || unavailableNotice != null ||
        readyState?.refreshError != null || readyState == null
    val effectiveChromeVisible = chromeVisible || forceChromeVisible
    LaunchedEffect(effectiveChromeVisible) { onChromeEffectiveChange(effectiveChromeVisible) }
    val overFeed = readyState?.items?.isNotEmpty() == true

    Box(modifier = Modifier.fillMaxSize()) {
        // Overlaid top chrome: a transparent slim toolbar over the feed (scrim +
        // translucent pills keep its text/icons legible; banners and the filter
        // header carry their own surface). AnimatedVisibility collapses it
        // entirely so hiding chrome never resizes the pager underneath.
        AnimatedVisibility(
            visible = effectiveChromeVisible,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .zIndex(2f),
            enter = fadeIn() + slideInVertically { -it / 3 },
            exit = fadeOut() + slideOutVertically { -it / 3 },
        ) {
            Column(modifier = Modifier.fillMaxWidth().statusBarsPadding()) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (overFeed) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .height(128.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(Color.Black.copy(alpha = 0.55f), Color.Transparent),
                                    ),
                                ),
                        )
                    }
                    // On-demand top edge (replaces the old HavenTopBar, then the
                    // first slim toolbar): while browsing, the user is watching
                    // — the top edge carries only a mini identity avatar (who
                    // am I, live or stale; tap to switch). Filter entry lives
                    // on the feed rail, selection entry is long-press or the
                    // Details sheet, and refresh is the long pull / silent
                    // sync. The full toolbar exists only where its actions are
                    // the task: selection mode (count + Done) and non-feed
                    // states (identity + refresh for recovery).
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (selecting) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                            ) {
                                Column(modifier = Modifier.padding(horizontal = HavenSpacing.md, vertical = HavenSpacing.sm)) {
                                    Text(
                                        text = if (selectedCount == 0) "Select items" else "$selectedCount selected",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Tick pages, then unlock or download them together.",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            LibraryToolbarButton(onClick = { viewModel.setSelecting(false) }) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = "Done selecting",
                                )
                            }
                        } else if (readyState != null) {
                            identityState.active?.let { identity ->
                                MiniIdentityButton(
                                    identity = identity,
                                    isLive = identityState.isLive,
                                    onClick = { showIdentitySwitcher = true },
                                )
                            }
                        } else {
                            if (identityState.active != null) {
                                // Non-feed states: identity/recovery is the task,
                                // so the full chip (name + connection state) and
                                // refresh return. Translucent backing keeps the
                                // chip's text legible over bright poster art.
                                Surface(
                                    shape = MaterialTheme.shapes.small,
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
                                ) {
                                    IdentityChip(
                                        identity = identityState.active,
                                        isLive = identityState.isLive,
                                        onClick = { showIdentitySwitcher = true },
                                    )
                                }
                            }
                            Spacer(Modifier.weight(1f))
                            LibraryToolbarButton(
                                onClick = { viewModel.refresh(userInitiated = true) },
                                enabled = uiState !is LibraryUiState.Loading,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Refresh library",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                // Transient sync state (the old top-bar subtitle's syncing half):
                // counts persist in the filter header chips, so this row only
                // exists while a background check is running.
                if (!selecting) {
                    readyState?.takeIf { it.isSyncing }?.let { state ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                                .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                        ) {
                            Text(
                                text = listOfNotNull(
                                    if (state.totalCount > 0) "${state.totalCount} items · ${state.offlineCount} offline" else null,
                                    "Checking for new items",
                                ).joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }

                if (identityState.active != null && !identityState.isLive) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f))
                    .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Viewing ${identityState.active?.displayLabel} — reconnect to sign or unlock.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = { identityViewModel.reconnect() }, enabled = !identityState.working) {
                    Text("Reconnect")
                }
            }
        }

        unavailableNotice?.let { notice ->
            UnavailableNotice(
                message = unavailableReturnMessage(notice.title),
                onShowHidden = {
                    viewModel.showHiddenItems()
                    viewModel.dismissUnavailableNotice()
                },
                onDismiss = { viewModel.dismissUnavailableNotice() },
            )
        }

                readyState?.refreshError?.let { message ->
                    RefreshErrorBanner(message = message, onDismiss = { viewModel.dismissRefreshError() })
                }

                if (headerExpanded) {
                    readyState?.let { state ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
                        ) {
                            LibraryHeader(
                                query = state.query,
                                counts = state.counts,
                                selected = state.category,
                                offlineOnly = state.offlineOnly,
                                offlineCount = state.offlineCount,
                                favouritesOnly = state.favouritesOnly,
                                favouriteCount = state.favouriteCount,
                                onQueryChange = viewModel::setQuery,
                                onCategoryChange = viewModel::selectCategory,
                                onToggleOffline = viewModel::toggleOfflineOnly,
                                onToggleFavourites = viewModel::toggleFavouritesOnly,
                                onCollapse = { headerExpanded = false },
                            )
                        }
                    }
                }
                if ((readyState?.hiddenCount ?: 0) > 0) {
                    val state = readyState
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)),
                    ) {
                        TextButton(onClick = { viewModel.toggleShowHidden() }) {
                            Text(
                                if (state?.showHidden == true) {
                                    "Showing ${state.hiddenCount} hidden — tap to hide"
                                } else {
                                    "Show ${state?.hiddenCount ?: 0} hidden"
                                },
                            )
                        }
                    }
                }
            }
        }

        if (showIdentitySwitcher) {
            IdentitySwitcherSheet(
                state = identityState,
                viewModel = identityViewModel,
                onDismiss = { showIdentitySwitcher = false },
            )
        }

        when (val state = uiState) {
            LibraryUiState.Loading -> LibrarySkeleton(
                modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
            )

            LibraryUiState.Disconnected -> EmptyState(
                icon = Icons.Default.LibraryAddCheck,
                title = "No wallet connected",
                body = "Connect a wallet to load the content it has access to.",
                modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
            )

            is LibraryUiState.Error -> ErrorState(
                title = "Couldn't open your library",
                message = state.message,
                modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                onRetry = { viewModel.retry() },
            )

            is LibraryUiState.Ready -> {
                // Refresh errors, the expanded filter header, and the hidden-items
                // affordance live in the overlaid top chrome above — not in flow —
                // so they never resize the feed. Background sync stays named in the
                // top-bar subtitle.

                // The full-screen paging feed (see FeedPager), drawing behind the
                // overlaid top chrome and the shell's floating sections bar. Refresh
                // is the top-bar button plus the silent background sync on
                // entry/tab return; a vertical pager owns its own drag.
                Box(modifier = Modifier.fillMaxSize()) {
                // Empty because the holdings-only setting hid every locked row.
                val holdingsEmpty = state.onlyHeld && state.query.isBlank() &&
                    !state.offlineOnly && !state.favouritesOnly
                // Empty because Settings switched the remaining kinds off.
                val typesEmpty = state.feedMediaKinds.size < MediaKind.entries.size &&
                    state.query.isBlank() && !state.offlineOnly && !state.favouritesOnly &&
                    !holdingsEmpty
                when {
                    state.totalCount == 0 -> EmptyState(
                        icon = Icons.Default.LibraryAddCheck,
                        title = "Nothing published yet",
                        body = "The feed is the whole public catalogue, newest first. " +
                            "Nothing has been published to it yet — pull to refresh.",
                        modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                    )

                    state.items.isEmpty() -> EmptyState(
                        icon = Icons.Default.SearchOff,
                        title = "No matches",
                        body = when {
                            holdingsEmpty ->
                                "Your wallet doesn't hold anything here yet, and locked items " +
                                    "are hidden. Turn off \u201cShow only what I hold\u201d in Settings " +
                                    "to browse the full feed."
                            typesEmpty ->
                                "Nothing here matches the media types shown in Settings. " +
                                    "Enable more types there, or show all of them here."
                            state.favouritesOnly && state.query.isBlank() && !state.offlineOnly ->
                                "Nothing hearted yet. Tap the heart on anything in the feed " +
                                    "and it is kept here, on this device only."
                            state.offlineOnly && state.query.isBlank() ->
                                "Nothing in ${state.category.label.lowercase()} is available offline yet. " +
                                    "Open something once and it stays."
                            state.query.isBlank() ->
                                "Nothing in ${state.category.label.lowercase()} in this library."
                            else ->
                                "Nothing matches \u201c${state.query}\u201d in ${state.category.label.lowercase()}."
                        },
                        actionLabel = when {
                            holdingsEmpty -> "Show everything"
                            typesEmpty -> "Show all types"
                            else -> "Clear filters"
                        },
                        modifier = Modifier.padding(top = 88.dp, bottom = 96.dp),
                        onAction = {
                            if (holdingsEmpty) {
                                viewModel.showEverything()
                            } else if (typesEmpty) {
                                viewModel.showAllMediaTypes()
                            } else {
                                viewModel.setQuery("")
                                viewModel.selectCategory(LibraryCategory.ALL)
                                if (state.offlineOnly) viewModel.toggleOfflineOnly()
                                if (state.favouritesOnly) viewModel.toggleFavouritesOnly()
                            }
                        },
                    )

                    else -> FeedPager(
                        items = state.items,
                        // The pager's snapshot refreshes when the filter signature
                        // changes (or a refresh grows the catalogue); a seen item
                        // leaving the filtered list mid-swipe must not move the page.
                        snapshotKey = listOf(
                            state.query,
                            state.category.name,
                            state.offlineOnly.toString(),
                            state.favouritesOnly.toString(),
                            state.showHidden.toString(),
                            state.onlyHeld.toString(),
                            state.hideSeen.toString(),
                            // Identity is part of the signature: an unlocked snapshot
                            // from the previous wallet must never render under the next.
                            walletAddress.orEmpty(),
                            state.feedMediaKinds.map { it.name }.sorted().joinToString(","),
                        ).joinToString("|"),
                        selecting = state.selecting,
                        selectedIds = state.selectedIds,
                        keyReadyIds = state.keyReadyIds,
                        onToggleSelection = viewModel::toggleSelection,
                        onCheckItem = viewModel::checkItem,
                        onTrade = { navController.openTradingFor(it) },
                        modifier = Modifier.fillMaxSize(),
                        chromeVisible = effectiveChromeVisible,
                        onToggleChrome = { if (!state.selecting) onChromeToggle() },
                        onShowChrome = onChromeShow,
                        onHideChrome = onChromeHide,
                        isRefreshing = state.isRefreshing,
                        onRefreshRequest = { if (!state.selecting) viewModel.refresh(userInitiated = true) },
                        onToggleFilters = { headerExpanded = !headerExpanded },
                        filtersHighlighted = headerExpanded || filtersActive,
                        onEnterSelectionMode = { viewModel.setSelecting(true) },
                    )
                }
                }
                if (state.selecting) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(bottom = 88.dp)
                            .zIndex(2f),
                    ) {
                        SelectionActionBar(
                            state = state,
                            onSelectAll = { viewModel.selectAllVisible(state.items) },
                            onClear = { viewModel.setSelecting(false) },
                            onUnlock = { viewModel.unlockSelected(state.items) },
                            onDownload = { viewModel.downloadSelected(state.items) },
                            onHideChecked = viewModel::hideChecked,
                            onUnhideChecked = viewModel::unhideChecked,
                            onDismissBatch = { viewModel.dismissBatch() },
                        )
                    }
                }
            }
        }
    }
}

/**
 * A locked card's chest: one same-tab switch to wherever this item's gate asset trades
 * (see [lockedUnlockTarget]). For a drip premiere the Launches tab also receives the
 * gate token as its search, handed over through the destination's saved-state handle —
 * the same mechanism the viewer uses to return its unavailable notice here — because a
 * reader facing a type-only locked card has no title to search by themselves.
 */
private fun NavController.openTradingFor(item: MediaItem) {
    fun NavController.switchTab(route: String) {
        navigate(route) {
            popUpTo(graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    when (val target = item.lockedUnlockTarget()) {
        is LockedUnlockTarget.Launches -> {
            switchTab("launches")
            val query = target.query
            if (!query.isNullOrBlank()) {
                runCatching { getBackStackEntry("launches") }.getOrNull()
                    ?.savedStateHandle?.set(FEED_LAUNCH_QUERY_KEY, query)
            }
        }

        LockedUnlockTarget.Communities -> switchTab("collections")
    }
}

/**
 * Search, an offline filter, and kind filters.
 *
 * Counts live on the chips so an empty category is visible before tapping it, and the offline chip
 * carries its own count — the answer to "how much of this works on the train" without leaving.
 */
@Composable
private fun LibraryHeader(
    query: String,
    counts: Map<LibraryCategory, Int>,
    selected: LibraryCategory,
    offlineOnly: Boolean,
    offlineCount: Int,
    favouritesOnly: Boolean,
    favouriteCount: Int,
    onQueryChange: (String) -> Unit,
    onCategoryChange: (LibraryCategory) -> Unit,
    onToggleOffline: () -> Unit,
    onToggleFavourites: () -> Unit,
    onCollapse: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter),
    ) {
        // Collapse lives in the header itself: while searching, the keyboard
        // covers the feed rail, so the rail's Filters toggle must not be the
        // only way back out.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            TextButton(onClick = onCollapse) {
                Text("Done")
            }
        }
        HavenSearchField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = "Search this library",
        )
        Spacer(Modifier.height(HavenSpacing.md))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
        ) {
            // Residency first: it is a different axis from kind, and the one a reader reaches for
            // when the signal drops.
            FilterChip(
                selected = offlineOnly,
                onClick = onToggleOffline,
                label = {
                    Text(
                        text = if (offlineCount > 0) "Offline $offlineCount" else "Offline",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.CloudDone,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )

            // Hearts second: a local bookmark axis, like Offline, counted on the chip.
            FilterChip(
                selected = favouritesOnly,
                onClick = onToggleFavourites,
                label = {
                    Text(
                        text = if (favouriteCount > 0) "Favourites $favouriteCount" else "Favourites",
                        style = MaterialTheme.typography.labelMedium,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (favouritesOnly) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                },
                shape = MaterialTheme.shapes.small,
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                    selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    selectedLeadingIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )

            LibraryCategory.entries.forEach { category ->
                val count = counts[category] ?: 0
                FilterChip(
                    selected = category == selected,
                    onClick = { onCategoryChange(category) },
                    enabled = count > 0 || category == LibraryCategory.ALL,
                    label = {
                        Text(
                            text = if (count > 0) "${category.label} $count" else category.label,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    shape = MaterialTheme.shapes.small,
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                )
            }
        }
        Spacer(Modifier.height(HavenSpacing.md))
    }
}

/**
 * A transient automatically-dismissing notice for a suppressed row. It keeps
 * the reader oriented after the viewer returns, names the recovery path, and
 * then clears itself without another tap.
 */
@Composable
private fun UnavailableNotice(
    message: String,
    onShowHidden: () -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(message) {
        delay(UNAVAILABLE_NOTICE_MILLIS)
        onDismiss()
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Row(
            modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(HavenSpacing.sm))
            TextButton(onClick = onShowHidden) { Text("Show hidden") }
            IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Browsing-state identity: a mini avatar with a live/stale dot — the glanceable
 * "who am I" without the full chip's text crowding every chrome reveal. Tap
 * opens the same switcher the chip did. The full chip returns in non-feed
 * states, where identity/reconnect is the task.
 */
@Composable
private fun MiniIdentityButton(
    identity: WalletIdentity,
    isLive: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(36.dp)
            .clickable(onClick = onClick)
            .semantics {
                contentDescription =
                    "Switch identity, ${identity.displayLabel}, " +
                        if (isLive) "connected" else "reconnect to sign"
            },
        contentAlignment = Alignment.Center,
    ) {
        IdentityAvatar(identity = identity, size = 32)
        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(10.dp)
                .background(
                    color = if (isLive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                    shape = CircleShape,
                )
                .border(1.5.dp, MaterialTheme.colorScheme.surface, CircleShape),
        )
    }
}

/**
 * One slim-toolbar action: a translucent circular pill so the icon stays
 * legible over bright video while the toolbar row itself stays transparent.
 */
@Composable
private fun LibraryToolbarButton(
    onClick: () -> Unit,
    enabled: Boolean = true,
    icon: @Composable () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.72f),
        modifier = Modifier.size(40.dp),
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxSize(),
        ) {
            icon()
        }
    }
}

/**
 * The batch entry point: what is checked gets unlocked or downloaded together.
 *
 * Unlock fetches keys only (one signature per gate, rows open instantly after);
 * Download fetches keys plus the files themselves, so they play with no signal.
 * The wallet line is the pre-disclosure — the signature count is stated before
 * anything pops the wallet.
 */
@Composable
private fun SelectionActionBar(
    state: LibraryUiState.Ready,
    onSelectAll: () -> Unit,
    onClear: () -> Unit,
    onUnlock: () -> Unit,
    onDownload: () -> Unit,
    onHideChecked: () -> Unit,
    onUnhideChecked: () -> Unit,
    onDismissBatch: () -> Unit,
) {
    val checked = state.items.filter { it.id in state.selectedIds }
    val gatedCount = checked.count { it.isEncrypted }
    val downloadableCount = checked.count { it.pieceRef != null }
    val working = state.batch as? SelectionBatch.Working
    val done = state.batch as? SelectionBatch.Done
    // Nothing signs from this bar without the guarantees in front of the
    // reader first: a batch tap used to pop the wallet cold, which is the
    // exact blind-signing habit the viewer's disclosure exists to prevent.
    var pendingBatch by remember { mutableStateOf<BatchOp?>(null) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = HavenSpacing.xs,
    ) {
        Column(modifier = Modifier.padding(HavenSpacing.md)) {
            when {
                working != null -> {
                    val fraction = working.done.toFloat() / working.total.coerceAtLeast(1).toFloat()
                    Text(
                        text = "${working.phase} ${working.done} of ${working.total}…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Spacer(Modifier.height(HavenSpacing.xs))
                    LinearProgressIndicator(
                        progress = { fraction.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                done != null -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = when (done.op) {
                                BatchOp.UNLOCK ->
                                    if (done.failed == 0) {
                                        "${done.succeeded} unlocked — rows open instantly."
                                    } else {
                                        "${done.succeeded} unlocked, ${done.failed} failed" +
                                            failedNamesSuffix(done.failedNames) + " — " +
                                            "open a failed row to retry it alone."
                                    }
                                BatchOp.DOWNLOAD ->
                                    if (done.failed == 0) {
                                        "${done.succeeded} saved — they play with no signal."
                                    } else {
                                        "${done.succeeded} saved, ${done.failed} failed" +
                                            failedNamesSuffix(done.failedNames) + " — " +
                                            "retry the failed rows alone."
                                    }
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.weight(1f),
                        )
                        IconButton(onClick = onDismissBatch) {
                            Icon(Icons.Default.Close, contentDescription = "Dismiss batch summary")
                        }
                    }
                }

                else -> {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(HavenSpacing.sm),
                    ) {
                        Button(
                            onClick = { pendingBatch = BatchOp.UNLOCK },
                            enabled = gatedCount > 0,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (gatedCount > 0) "Unlock $gatedCount" else "Unlock")
                        }
                        FilledTonalButton(
                            onClick = {
                                // Ungated downloads sign nothing, so they
                                // need no disclosure and keep their one tap.
                                if (gatedCount > 0) pendingBatch = BatchOp.DOWNLOAD else onDownload()
                            },
                            enabled = downloadableCount > 0,
                            modifier = Modifier.weight(1f),
                        ) {
                            Text(if (downloadableCount > 0) "Download $downloadableCount" else "Download")
                        }
                    }
                    Spacer(Modifier.height(HavenSpacing.xs))
                    Text(
                        text = "Your wallet will ask you to sign — once per gate, however many " +
                            "checked share it. Downloads additionally save the files on this device.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row {
                        TextButton(onClick = onSelectAll) { Text("Select all") }
                        TextButton(onClick = onClear) { Text("Clear") }
                        // Hide/Unhide lives with the other checked-set actions
                        // (it used to be a top-bar icon; the bar is gone).
                        if (checked.isNotEmpty()) {
                            val checkedHidden = checked.all { it.id in state.hiddenIds }
                            TextButton(
                                onClick = { if (checkedHidden) onUnhideChecked() else onHideChecked() },
                            ) {
                                Text(if (checkedHidden) "Unhide" else "Hide")
                            }
                        }
                    }
                }
            }
        }
    }

    pendingBatch?.let { op ->
        ConfirmDialog(
            title = when (op) {
                BatchOp.UNLOCK -> "Unlock $gatedCount?"
                BatchOp.DOWNLOAD -> "Download $downloadableCount?"
            },
            body = signDisclosureBatchBody(gatedCount) +
                (if (op == BatchOp.DOWNLOAD) "\n\nDownloads additionally save the files on this device." else ""),
            confirmLabel = when (op) {
                BatchOp.UNLOCK -> "Sign to unlock"
                BatchOp.DOWNLOAD -> "Sign and download"
            },
            destructive = false,
            onConfirm = {
                pendingBatch = null
                when (op) {
                    BatchOp.UNLOCK -> onUnlock()
                    BatchOp.DOWNLOAD -> onDownload()
                }
            },
            onDismiss = { pendingBatch = null },
        )
    }
}

/**
 * A failed refresh is not a failed screen: the mirror is still valid, so this is a dismissible
 * banner rather than an error state that throws the list away.
 */
@Composable
private fun RefreshErrorBanner(
    message: String,
    onDismiss: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = HavenSpacing.gutter, vertical = HavenSpacing.sm),
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Row(
            modifier = Modifier.padding(start = HavenSpacing.md, end = HavenSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f).padding(vertical = HavenSpacing.sm)) {
                Text(
                    text = "Showing cached library",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                )
                Text(
                    text = message,
                    style = HavenTheme.text.monoSmall,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    maxLines = 2,
                )
            }
            Spacer(Modifier.width(HavenSpacing.sm))
            IconButton(onClick = onDismiss, modifier = Modifier.size(HavenSpacing.touchTarget)) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Dismiss",
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                )
            }
        }
    }
}
