package haven.mobile.feature.launches

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import haven.mobile.core.arkiv.ArkivClient
import haven.mobile.core.domain.LaunchStage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber
import javax.inject.Inject

sealed interface LaunchesUiState {
    data object Loading : LaunchesUiState

    data class Ready(
        val items: List<LaunchStage>,
        val totalCount: Int,
        val query: String,
        val isRefreshing: Boolean,
        val refreshError: String? = null,
    ) : LaunchesUiState

    data class Error(val message: String) : LaunchesUiState
}

/**
 * Global launches: every live premiere stage on Arkiv, whoever published it.
 *
 * Unlike the library and the feed this asks nothing of the wallet — no address, no gate
 * membership — because discovery is the point: a reader who holds nothing can still find launches
 * to pump. The query goes straight to [ArkivClient] rather than through the mirror, which only
 * holds what the wallet can open.
 */
@HiltViewModel
class LaunchesViewModel @Inject constructor(
    private val arkivClient: ArkivClient,
) : ViewModel() {

    private val query = MutableStateFlow("")
    private val refreshing = MutableStateFlow(false)
    private val refreshError = MutableStateFlow<String?>(null)
    private val fatalError = MutableStateFlow<String?>(null)
    private val stages = MutableStateFlow<List<LaunchStage>?>(null)

    val uiState: StateFlow<LaunchesUiState> =
        combine(stages, query, refreshing, refreshError, fatalError) { found, q, isRefreshing, softError, hardError ->
            when {
                hardError != null -> LaunchesUiState.Error(hardError)
                found == null -> LaunchesUiState.Loading
                else -> LaunchesUiState.Ready(
                    items = filterLaunches(found, q),
                    totalCount = found.size,
                    query = q,
                    isRefreshing = isRefreshing,
                    refreshError = softError,
                )
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), LaunchesUiState.Loading)

    init {
        refresh()
    }

    fun refresh() {
        viewModelScope.launch {
            refreshing.value = true
            refreshError.value = null
            val result = arkivClient.listLaunches()
            refreshing.value = false
            result.fold(
                onSuccess = {
                    Timber.i("listLaunches: %d stages", it.size)
                    stages.value = it
                },
                onFailure = { throwable ->
                    Timber.w(throwable, "listLaunches failed")
                    val message = friendlyLaunchesError(throwable)
                    if (stages.value == null) fatalError.value = message
                    else refreshError.value = message
                },
            )
        }
    }

    fun setQuery(value: String) {
        query.value = value
    }

    fun dismissRefreshError() {
        refreshError.value = null
    }

    fun retry() {
        fatalError.value = null
        refresh()
    }

    private companion object {
        const val STOP_TIMEOUT_MS = 5_000L
    }
}

/**
 * Pure: title, token, creator handle or launch id — then newest launch first, stages in order.
 *
 * A launch's recency is its newest part's block height, so a fresh premiere surfaces even when its
 * earlier stages are old. Launches with no recorded height sort last rather than first: "unknown"
 * is not "new".
 */
internal fun filterLaunches(items: List<LaunchStage>, query: String): List<LaunchStage> {
    val needle = query.trim().lowercase()
    val filtered = items.filter { item ->
        needle.isEmpty() ||
            item.title.lowercase().contains(needle) ||
            item.gateToken.lowercase().contains(needle) ||
            item.creatorHandle?.lowercase()?.contains(needle) == true ||
            item.seriesId.lowercase().contains(needle)
    }
    val newestBlock = filtered.groupBy { it.seriesId }
        .mapValues { (_, group) -> group.maxOfOrNull { it.createdAtBlock ?: -1 } ?: -1 }
    return filtered.sortedWith(
        compareByDescending<LaunchStage> { newestBlock[it.seriesId] }
            .thenBy { it.seriesId }
            .thenBy { it.stageIndex },
    )
}

/**
 * A launches failure must not hand the reader a socket message or an endpoint. Map the
 * cause chain to a short sentence + the obvious next step (pull to refresh / retry);
 * the raw cause is already in Timber.
 */
internal fun friendlyLaunchesError(throwable: Throwable): String {
    val haystack = generateSequence(throwable) { it.cause }
        .joinToString(" ") { listOfNotNull(it.javaClass.simpleName, it.message).joinToString(":") }
        .lowercase()
    return when {
        "429" in haystack || "ratelimit" in haystack || "rate limit" in haystack ||
            "too many requests" in haystack || "busy right now" in haystack ->
            "Launches are busy right now. Pull to refresh in a moment."
        "timeout" in haystack || "timed out" in haystack ->
            "Checking launches timed out. Pull to refresh when you have a better connection."
        "unknownhost" in haystack || "unable to resolve" in haystack ||
            "socket" in haystack || "network" in haystack || "offline" in haystack ||
            "unreachable" in haystack || "no connection" in haystack ->
            "No connection just now. Pull to refresh when you have signal."
        else -> "Couldn't load launches just now. Pull to refresh to try again."
    }
}
