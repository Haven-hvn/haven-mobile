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

private val Context.followDataStore by preferencesDataStore(name = "haven_follow")

/**
 * Publisher addresses this wallet follows, kept on the device only — a follow is a
 * private bookmark/filter, not a public subscription and not access: gated items
 * from a followed publisher stay locked until the wallet holds the gate asset.
 * The Following filter in the library is the whole feature.
 *
 * Scoped per identity (`followed_owners/<walletLower>`) like [FavouritesStore]:
 * who one wallet follows must not filter another's feed. DataStore rather than
 * the Room mirror for the same reason hearts are — the mirror is a cache, and a
 * follow cannot be refetched. Addresses are stored lowercased; ids for publishers
 * with nothing in the current catalogue linger harmlessly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class FollowStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) {
    private fun scopedKey(walletLower: String?) =
        stringSetPreferencesKey(
            if (walletLower.isNullOrBlank()) "followed_owners" else "followed_owners/$walletLower",
        )

    private fun walletLower(): String? =
        walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    /** Lowercased publisher addresses followed by the connected wallet; empty while disconnected. */
    val followedOwners: Flow<Set<String>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (lower == null) {
                flowOf(emptySet())
            } else {
                context.followDataStore.data.map { prefs ->
                    prefs[scopedKey(lower)] ?: emptySet()
                }
            }
        }

    /** Drops [walletAddress]'s follows (disconnect / identity removal). */
    suspend fun clearFor(walletAddress: String) {
        val key = scopedKey(walletAddress.trim().lowercase())
        context.followDataStore.edit { prefs -> prefs.remove(key) }
    }

    /** Follow or unfollow [owner] for the connected wallet. No wallet, no write. */
    suspend fun setFollowed(owner: String, followed: Boolean) {
        val lower = walletLower() ?: return
        val target = owner.trim().lowercase().takeIf { it.isNotBlank() } ?: return
        val key = scopedKey(lower)
        context.followDataStore.edit { prefs ->
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (followed) current + target else current - target
        }
    }
}
