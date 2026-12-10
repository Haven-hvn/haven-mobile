package haven.mobile.feature.library

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.FollowStore
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.domain.ContentCacheStatus
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.WatchUnavailableNotice
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Which kinds the grid is showing. `ALL` is a filter, not a special case. */
enum class LibraryCategory(val label: String, val kind: MediaKind?) {
    ALL("All", null),
    VIDEO("Video", MediaKind.VIDEO),
    AUDIO("Audio", MediaKind.AUDIO),
    IMAGE("Image", MediaKind.IMAGE),
    DOCUMENT("Docs", MediaKind.DOCUMENT),
    FILE("Files", MediaKind.FILE),
}

/**
 * Everything the screen draws, in one object.
 *
 * Previously `filteredItems`, `categoryCounts` and `selectedCategory` were plain getters reading
 * `MutableStateFlow.value`, and `selectCategory` "notified" by re-emitting the same state
 * instance — which `StateFlow` drops as a duplicate. Compose therefore never recomposed and the
 * category chips did nothing. Derived values belong in the emitted state, not beside it.
 */
sealed interface LibraryUiState {
    data object Loading : LibraryUiState
    data object Disconnected : LibraryUiState

    data class Ready(
        /** Already filtered by query + category + residency, sorted newest first. */
        val items: List<MediaItem>,
        /** Everything accessible, before filters — the denominator for "3 of 27". */
        val totalCount: Int,
        /** How many of those will play with no signal. */
        val offlineCount: Int,
        val counts: Map<LibraryCategory, Int>,
        val query: String,
        val category: LibraryCategory,
        val offlineOnly: Boolean,
        /** Favourites-only filter: hearted items (local hearts, see [Filters.favouritesOnly]). */
        val favouritesOnly: Boolean,
        /** How many mirrored items carry a heart — the Favourites chip's count. */
        val favouriteCount: Int,
        /** Following-only filter: items from followed publishers (local follows). */
        val followingOnly: Boolean = false,
        /** How many mirrored items are from followed publishers — the Following chip's count. */
        val followingCount: Int = 0,
        /** Holdings-only switch is on: locked rows are hidden, counts follow what is shown. */
        val onlyHeld: Boolean,
        /** Media kinds shown (Settings); restricted sets hide other kinds entirely. */
        val feedMediaKinds: Set<MediaKind>,
        /** True only for a refresh the user asked for (pull / refresh button). */
        val isRefreshing: Boolean,
        /** True while a silent background sync checks Arkiv. Never drives a spinner. */
        val isSyncing: Boolean = false,
        /** Non-fatal: the mirror still has content, but the last refresh failed. */
        val refreshError: String? = null,
        /** Hidden items in this mirror (shown only while [showHidden]). */
        val hiddenCount: Int,
        val showHidden: Boolean,
        /** Ids hidden via the long-press menu — drives Hide vs Unhide per row. */
        val hiddenIds: Set<String>,
        /** Hide-seen switch is on (Settings): opened-and-unhearted rows leave the feed. */
        val hideSeen: Boolean = false,
    ) : LibraryUiState

    data class Error(val message: String) : LibraryUiState
}

/**
 * The mirror's own loading tri-state. It replaces the old nullable list, where null
 * carried two meanings at once — "address/feed not resolved yet" and "no wallet" —
 * and the UI read the first as the second, flashing "connect a wallet" over a
 * connected wallet on every cold start and tab re-entry.
 */
internal sealed interface MirrorState {
    data object Loading : MirrorState
    data object Disconnected : MirrorState
    data class Ready(val items: List<MediaItem>) : MirrorState
}

internal data class Filters(
    val query: String,
    val category: LibraryCategory,
    val offlineOnly: Boolean = false,
    /** Narrows to hearted items. Hearts are local bookmarks stamped onto items before filtering. */
    val favouritesOnly: Boolean = false,
    /** Holdings-only feed (Settings): locked rows leave the list entirely. */
    val onlyHeld: Boolean = false,
    /** Media kinds the feed shows (Settings); every kind by default. */
    val allowedKinds: Set<MediaKind> = MediaKind.entries.toSet(),
    val hiddenIds: Set<String> = emptySet(),
    val showHidden: Boolean = false,
    /** Ids this wallet already opened; with [hideSeen], unhearted ones leave the feed. */
    val seenIds: Set<String> = emptySet(),
    /** Hide-seen (Settings): opened-and-unhearted rows leave the list entirely. */
    val hideSeen: Boolean = false,
    /** Following-only filter: narrowed to followed publishers' items. */
    val followingOnly: Boolean = false,
    /** Lowercased publisher addresses this wallet follows (local bookmarks). */
    val followedOwners: Set<String> = emptySet(),
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class LibraryViewModel @Inject constructor(
    private val mediaRepository: MediaRepository,
    /** Exposed so the trade sheet can execute swaps through the connected wallet. */
    val walletSession: WalletSession,
    private val hiddenItems: HiddenItemsStore,
    private val favouritesStore: FavouritesStore,
    private val followStore: FollowStore,
    private val seenStore: SeenStore,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val category = MutableStateFlow(LibraryCategory.ALL)
    private val offlineOnly = MutableStateFlow(false)
    private val favouritesOnly = MutableStateFlow(false)
    private val followingOnly = MutableStateFlow(false)
    private val refreshing = MutableStateFlow(false)
    private val syncing = MutableStateFlow(false)
    private val refreshError = MutableStateFlow<String?>(null)
    private val fatalError = MutableStateFlow<String?>(null)
    private val _unavailableNotice = MutableStateFlow<WatchUnavailableNotice?>(null)
    private val showHidden = MutableStateFlow(false)

    /** Ids the reader hid via the long-press menu; persisted in DataStore. */
    private val hiddenIds: StateFlow<Set<String>> = hiddenItems.hiddenIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Ids the reader hearted on this device; stamped onto items before filtering. */
    private val favouriteIds: StateFlow<Set<String>> = favouritesStore.favouriteIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Publisher addresses the reader follows on this device (local bookmarks). */
    private val followedOwners: StateFlow<Set<String>> = followStore.followedOwners
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Holdings-only feed switch (Settings); when on, locked rows never reach the screen. */
    private val onlyHeldInFeed: StateFlow<Boolean> = settingsRepository.onlyHeldInFeed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Ids this wallet opened on this device; drives the hide-seen feed filter. */
    private val seenIds: StateFlow<Set<String>> = seenStore.seenIds
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Hide-seen feed switch (Settings); off by default. */
    private val hideSeenInFeed: StateFlow<Boolean> = settingsRepository.hideSeenInFeed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), false)

    /** Networks enabled in Settings; trading chain resolution follows these (Arbitrum default). */
    val enabledChains: StateFlow<Set<HavenChain>> = settingsRepository.enabledChains
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptySet())

    /** Media kinds the feed shows (Settings); every kind by default. */
    private val feedMediaKinds: StateFlow<Set<MediaKind>> = settingsRepository.feedMediaKinds
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            MediaKind.entries.toSet(),
        )

    /**
     * Connected wallet, for provenance language (`My contribution` vs `The pool`).
     * See `LibraryLabels`: "mine" is an on-chain comparison, not a text handle.
     */
    val walletAddress: StateFlow<String?> = walletSession.address

    /** Transient notice for a row automatically suppressed after a failed open. */
    val unavailableNotice: StateFlow<WatchUnavailableNotice?> = _unavailableNotice

    /**
     * Everything this wallet can read.
     *
     * You join a community and that is how you read, so the library is the union of every archive the
     * wallet has access to — not a list of its own uploads, and not only what happens to be
     * downloaded. Parity with `haven-dapp`, which shows Arkiv's answer merged with the cache
     * (including entities that have since expired on Arkiv) and reports residency per item with a
     * badge rather than by hiding rows.
     *
     * The "Offline" filter narrows it to what plays with no signal, for the times that is the actual
     * question — a filter the reader chooses, not a rule the app imposes.
     */
    private val mirror: StateFlow<MirrorState> =
        combine(walletSession.address, walletSession.isRestored) { address, restored ->
            address to restored
        }.flatMapLatest { (address, restored) ->
            when {
                // Session restore still running: a null address here is unknown,
                // not disconnected — the skeleton (Loading) is the honest state.
                !restored -> flowOf(MirrorState.Loading)
                address == null -> flowOf(MirrorState.Disconnected)
                else -> mediaRepository.observeFeed()
                    .catch { throwable ->
                        fatalError.value = throwable.message ?: "Could not read the local library"
                        emit(emptyList())
                    }
                    .map { MirrorState.Ready(it) }
            }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), MirrorState.Loading)

    private val filters: StateFlow<Filters> =
        combine(
            query, category, offlineOnly, showHidden, hiddenIds, favouritesOnly,
            onlyHeldInFeed, feedMediaKinds, seenIds, hideSeenInFeed,
            followingOnly, followedOwners,
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            Filters(
                query = args[0] as String,
                category = args[1] as LibraryCategory,
                offlineOnly = args[2] as Boolean,
                showHidden = args[3] as Boolean,
                hiddenIds = args[4] as Set<String>,
                favouritesOnly = args[5] as Boolean,
                onlyHeld = args[6] as Boolean,
                allowedKinds = args[7] as Set<MediaKind>,
                seenIds = args[8] as Set<String>,
                hideSeen = args[9] as Boolean,
                followingOnly = args[10] as Boolean,
                followedOwners = args[11] as Set<String>,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            Filters("", LibraryCategory.ALL),
        )

    val uiState: StateFlow<LibraryUiState> =
        combine(
            mirror,
            filters,
            refreshing,
            syncing,
            refreshError,
            fatalError,
            favouriteIds,
            onlyHeldInFeed,
            feedMediaKinds,
        ) { args ->
            @Suppress("UNCHECKED_CAST")
            val mirrorState = args[0] as MirrorState
            val f = args[1] as Filters
            val isRefreshing = args[2] as Boolean
            val isSyncing = args[3] as Boolean
            val softError = args[4] as String?
            val hardError = args[5] as String?
            val favourites = args[6] as Set<String>
            val onlyHeld = args[7] as Boolean
            val allowedKinds = args[8] as Set<MediaKind>
            // Hearts are local state: stamp them here so filters, chips and cards all
            // read one stamped list. Locked rows carry the flag too — a hearted item
            // whose gate later slips still belongs in Favourites, as a locked card.
            val items = (mirrorState as? MirrorState.Ready)?.items
                ?.map { it.copy(isFavourite = it.id in favourites) }
                ?: emptyList()
            // Chip counts follow what the feed can show, hide-seen included: a seen,
            // unhearted row is out of the denominator just like a locked one under
            // holdings-only, so no chip promises items the list then hides.
            val counted: List<MediaItem> = items.filter {
                it.kind in allowedKinds && (!onlyHeld || !it.feedLocked) &&
                    (!f.hideSeen || it.isFavourite || it.id !in f.seenIds)
            }
            when {
                hardError != null -> LibraryUiState.Error(hardError)
                mirrorState is MirrorState.Loading -> LibraryUiState.Loading
                mirrorState is MirrorState.Disconnected -> LibraryUiState.Disconnected
                else -> LibraryUiState.Ready(
                    items = applyFilters(items, f),
                    totalCount = items.size,
                    // Chip counts describe what the feed can show: with holdings-only on,
                    // locked rows are out of the denominator too, so a chip never promises
                    // items the filter then hides. totalCount stays the full catalogue.
                    offlineCount = counted.count { it.isOnDevice() },
                    favouritesOnly = f.favouritesOnly,
                    favouriteCount = counted.count { it.isFavourite },
                    followingOnly = f.followingOnly,
                    followingCount = counted.count { it.owner.lowercase() in f.followedOwners },
                    onlyHeld = onlyHeld,
                    feedMediaKinds = allowedKinds,
                    counts = countByCategory(counted),
                    query = f.query,
                    category = f.category,
                    offlineOnly = f.offlineOnly,
                    isRefreshing = isRefreshing,
                    isSyncing = isSyncing,
                    refreshError = softError,
                    hiddenCount = counted.count { it.id in f.hiddenIds },
                    showHidden = f.showHidden,
                    hiddenIds = f.hiddenIds,
                    hideSeen = f.hideSeen,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LibraryUiState.Loading)

    init {
        // Stale-while-revalidate: the mirror renders instantly from Room, then the
        // Arkiv page walk updates it in place. Silent — see refresh(userInitiated).
        viewModelScope.launch {
            walletSession.address.collect { address ->
                if (address != null) refresh()
            }
        }
    }

    /**
     * Revalidate the Room mirror against Arkiv.
     *
     * Automatic calls (app load, returning to this tab) are silent: the already
     * mirrored list — remote and local items alike — stays on screen untouched,
     * new/removed items land in place via observeAccessible, and no spinner or
     * progress bar announces the check. Only [userInitiated] refreshes (pull,
     * refresh button, retry) set [LibraryUiState.Ready.isRefreshing], which is
     * what the pull indicator keys off — the user asked, so feedback is due.
     * A sync already in flight absorbs repeat calls instead of re-walking Arkiv.
     */
    fun refresh(userInitiated: Boolean = false) {
        if (walletSession.address.value == null) return
        if (syncing.value) return
        syncing.value = true
        if (userInitiated) refreshing.value = true
        viewModelScope.launch {
            refreshError.value = null
            // Resolves the wallet's communities and pages each archive into the mirror.
            val result = mediaRepository.refreshAccessible()
            syncing.value = false
            refreshing.value = false
            result.exceptionOrNull()?.let { throwable ->
                // Soft failure: whatever is already mirrored stays on screen.
                refreshError.value = throwable.message ?: "Refresh failed"
            }
        }
    }

    /** Turns the holdings-only setting off — the empty feed's escape hatch. */
    fun showEverything() {
        viewModelScope.launch { settingsRepository.setOnlyHeldInFeed(false) }
    }

    /** Restores every media kind in the feed — the other empty-feed escape hatch. */
    fun showAllMediaTypes() {
        viewModelScope.launch { settingsRepository.setFeedMediaKinds(MediaKind.entries.toSet()) }
    }

    fun toggleOfflineOnly() {
        offlineOnly.value = !offlineOnly.value
    }

    fun toggleFavouritesOnly() {
        favouritesOnly.value = !favouritesOnly.value
    }

    fun toggleFollowingOnly() {
        followingOnly.value = !followingOnly.value
    }

    /** Heart or un-heart [id] on this device only; the stamped list re-emits from the store. */
    fun toggleFavourite(id: String) {
        val favourite = id !in favouriteIds.value
        viewModelScope.launch { favouritesStore.setFavourite(id, favourite) }
    }

    fun setQuery(value: String) {
        query.value = value
    }

    fun selectCategory(value: LibraryCategory) {
        category.value = value
    }

    /** Hide an item the viewer confirmed is unavailable. Uses the same persisted hidden set. */
    fun hideUnavailableItem(id: String) {
        hideItem(id)
    }

    /** Hide from the list (top-bar action on the checked set). Persisted; refresh never resurrects it. */
    fun hideItem(id: String) {
        viewModelScope.launch { hiddenItems.setHidden(id, true) }
    }

    /** Restore a hidden item to the list. */
    fun unhideItem(id: String) {
        viewModelScope.launch { hiddenItems.setHidden(id, false) }
    }

    fun toggleShowHidden() {
        showHidden.value = !showHidden.value
    }

    /** Reveal hidden rows, including an automatically suppressed unavailable item. */
    fun showHiddenItems() {
        showHidden.value = true
    }

    /** Stage the transient notice for an automatically suppressed row. */
    fun showUnavailableNotice(notice: WatchUnavailableNotice) {
        _unavailableNotice.value = notice
    }

    /** Clear the transient notice, whether it timed out or was dismissed. */
    fun dismissUnavailableNotice() {
        _unavailableNotice.value = null
    }

    fun dismissRefreshError() {
        refreshError.value = null
    }

    fun retry() {
        fatalError.value = null
        refresh(userInitiated = true)
    }

    private companion object {
        /** Keeps the Room subscription alive across a configuration change. */
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/** The media-type label a locked row may be searched by — the one fact a locked row shows. */
internal fun MediaKind.feedTypeLabel(): String = when (this) {
    MediaKind.VIDEO -> "Video"
    MediaKind.AUDIO -> "Audio"
    MediaKind.IMAGE -> "Image"
    MediaKind.DOCUMENT -> "Document"
    MediaKind.FILE -> "File"
}

/**
 * Pure so it can be tested without Room, a wallet, or a coroutine dispatcher.
 *
 * The feed is sequential, newest first: block height leads (every row has one, locked
 * rows included), resolved creation date breaks ties for rows that carry one.
 *
 * Search is lock-aware: an unlocked row matches on title, description or piece CID; a
 * locked row matches only on its media type. Matching a locked title would leak it one
 * yes/no at a time — the same oracle the redacted card exists to close.
 */
internal fun applyFilters(items: List<MediaItem>, filters: Filters): List<MediaItem> {
    val kind = filters.category.kind
    val needle = filters.query.trim().lowercase()
    return items.asSequence()
        .filter { kind == null || it.kind == kind }
        // Media kinds shown (Settings): a kind switched off leaves the feed entirely,
        // whatever the chip says. The chip still composes — it narrows within the kinds.
        .filter { it.kind in filters.allowedKinds }
        .filter { !filters.offlineOnly || it.isOnDevice() }
        .filter { !filters.favouritesOnly || it.isFavourite }
        // Following is a local bookmark axis like Favourites: the followed set
        // is publishers (owners), stamped by address — a follow grants no
        // access, it only narrows the feed to those publishers' rows.
        .filter { !filters.followingOnly || it.owner.lowercase() in filters.followedOwners }
        // Hide-seen (Settings): opened and not hearted leaves the feed. A heart keeps
        // the row — hearting is the reader saying "keep this in front of me".
        .filter { !filters.hideSeen || it.isFavourite || it.id !in filters.seenIds }
        // Holdings-only (Settings): the reader asked to see only what the wallet can
        // open, so locked rows leave the list instead of rendering redacted.
        .filter { !filters.onlyHeld || !it.feedLocked }
        .filter { filters.showHidden || it.id !in filters.hiddenIds }
        .filter { item ->
            needle.isEmpty() || if (item.feedLocked) {
                // Locked rows stay oracle-safe: no title/owner matching, ever.
                item.kind.feedTypeLabel().lowercase().contains(needle)
            } else {
                // Publisher search (owner address / creator handle) lives here
                // for unlocked rows — the retired Feed tab's one unique search.
                item.title.lowercase().contains(needle) ||
                    item.description?.lowercase()?.contains(needle) == true ||
                    item.pieceRef?.pieceCid?.lowercase()?.contains(needle) == true ||
                    item.owner.lowercase().contains(needle) ||
                    item.creatorHandle?.lowercase()?.contains(needle) == true
            }
        }
        .sortedWith(
            // Total order: id breaks block+date ties. Without it, tied rows took the
            // DAO's undefined order, and the feed's first slot could drift between
            // refreshes (REPLACE rewrites rowids) even though nothing was shuffled.
            compareByDescending<MediaItem> { it.createdAtBlock ?: Long.MIN_VALUE }
                .thenByDescending { it.createdAt }
                .thenBy { it.id },
        )
        .toList()
}

internal fun countByCategory(items: List<MediaItem>): Map<LibraryCategory, Int> =
    LibraryCategory.entries.associateWith { category ->
        val kind = category.kind
        if (kind == null) items.size else items.count { it.kind == kind }
    }

/**
 * Will this play without a connection?
 *
 * Drives the "Offline" filter and its count. `PARTIAL` counts: a partly-resident piece still opens, it
 * just finishes fetching. `EXPIRED` does not — it is on disk but past its TTL, so opening it needs the
 * network, and counting it as offline-ready would be a promise the app cannot keep.
 */
internal fun MediaItem.isOnDevice(): Boolean =
    contentCacheStatus == ContentCacheStatus.CACHED || contentCacheStatus == ContentCacheStatus.PARTIAL
