package haven.mobile.core.cache.mirror

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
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
 * The feed hides seen-and-not-hearted rows (Settings `feed.hide_seen`, on by default):
 * once you've watched something and didn't heart it, it leaves the feed; hearting it
 * keeps it. DataStore rather than the Room mirror for the same reason hearts are —
 * the mirror is a cache dropped on schema change, and seen state cannot be refetched.
 * Ids for items that no longer exist linger harmlessly and simply never match a row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class SeenStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) {
    private fun scopedKey(walletLower: String?) =
        stringSetPreferencesKey(if (walletLower.isNullOrBlank()) "seen_ids" else "seen_ids/$walletLower")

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

    /** Drops [walletAddress]'s seen set (disconnect / identity removal). */
    suspend fun clearFor(walletAddress: String) {
        val key = scopedKey(walletAddress.trim().lowercase())
        context.seenDataStore.edit { prefs -> prefs.remove(key) }
    }

    /** Records [id] as opened. No wallet, no write. Idempotent. */
    suspend fun markSeen(id: String) {
        val lower = walletLower() ?: return
        val key = scopedKey(lower)
        context.seenDataStore.edit { prefs ->
            val current = prefs[key] ?: emptySet()
            if (id !in current) prefs[key] = current + id
        }
    }
}
