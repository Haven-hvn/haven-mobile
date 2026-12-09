package haven.mobile.core.cache.mirror

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.seenDataStore by preferencesDataStore(name = "haven_seen")

/**
 * Ids the reader has opened (staged successfully, or streaming started), kept on the
 * device only — nothing here is published anywhere. Scoped per identity
 * (`seen_ids/<walletLower>`) exactly like [FavouritesStore]: what one wallet watched
 * must not hide rows under another.
 *
 * The feed hides seen-and-not-hearted rows only when Settings `feed.hide_seen` is on
 * (now off by default: watched items stay, and the reader resumes at the last-played
 * cursor — [resumeCursor] — instead). DataStore rather than the Room mirror for the
 * same reason hearts are — the mirror is a cache dropped on schema change, and seen
 * state cannot be refetched. Ids for items that no longer exist linger harmlessly
 * and simply never match a row.
 */

/**
 * The resume cursor's load state. [Loading] is distinct from "no cursor":
 * the feed must not settle (open the first page) until the stored value has
 * been read, or a cold start would briefly open — and play — the wrong video
 * before the restore scroll lands on the cursor item.
 */
sealed interface ResumeCursor {
    data object Loading : ResumeCursor
    data class Loaded(val id: String?) : ResumeCursor
}
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class SeenStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) {
    private fun scopedKey(walletLower: String?) =
        stringSetPreferencesKey(if (walletLower.isNullOrBlank()) "seen_ids" else "seen_ids/$walletLower")

    private fun lastOpenedKey(walletLower: String?) =
        stringPreferencesKey(if (walletLower.isNullOrBlank()) "last_opened_id" else "last_opened_id/$walletLower")

    private fun walletLower(): String? =
        walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    /** Ids opened by the connected wallet; empty while disconnected. */
    val seenIds: Flow<Set<String>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (lower == null) {
                flowOf(emptySet())
            } else {
                context.seenDataStore.data.map { prefs ->
                    prefs[scopedKey(lower)] ?: emptySet()
                }
            }
        }

    /**
     * The last item this wallet actually opened (staged/streaming publish — the
     * same moments that mark seen), or null when nothing has played yet. The
     * feed restores its pager to this id on entry instead of always starting
     * at the newest item, so re-entering continues where you left off even
     * after a background sync inserts newer rows above the cursor.
     */
    val resumeCursor: Flow<ResumeCursor> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (lower == null) {
                flowOf(ResumeCursor.Loaded(null))
            } else {
                context.seenDataStore.data.map { prefs ->
                    ResumeCursor.Loaded(prefs[lastOpenedKey(lower)])
                }.catch { emit(ResumeCursor.Loaded(null)) }
            }
        }

    /** Drops [walletAddress]'s seen set and resume cursor (disconnect / identity removal). */
    suspend fun clearFor(walletAddress: String) {
        val key = scopedKey(walletAddress.trim().lowercase())
        context.seenDataStore.edit { prefs ->
            prefs.remove(key)
            prefs.remove(lastOpenedKey(walletAddress.trim().lowercase()))
        }
    }

    /** Records [id] as opened and as the resume cursor. No wallet, no write. Idempotent. */
    suspend fun markSeen(id: String) {
        val lower = walletLower() ?: return
        val key = scopedKey(lower)
        context.seenDataStore.edit { prefs ->
            val current = prefs[key] ?: emptySet()
            if (id !in current) prefs[key] = current + id
            prefs[lastOpenedKey(lower)] = id
        }
    }
}
