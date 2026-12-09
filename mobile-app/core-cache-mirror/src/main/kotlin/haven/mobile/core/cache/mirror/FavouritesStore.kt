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

private val Context.favouritesDataStore by preferencesDataStore(name = "haven_favourites")

/**
 * Ids the reader hearted, kept on the device only — nothing here is published to Arkiv or
 * anywhere else, so a heart is a private bookmark, not a public endorsement.
 *
 * Scoped per identity (`favourite_ids/<walletLower>`), for the same reason
 * `HiddenItemsStore` scopes its set: hearts under one wallet must not surface under
 * another. DataStore rather than the Room mirror on purpose — the mirror is a cache that
 * is dropped on schema change, and a heart cannot be refetched. Ids for items that no
 * longer exist linger harmlessly and simply never match a row.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class FavouritesStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
) {
    private fun scopedKey(walletLower: String?) =
        stringSetPreferencesKey(if (walletLower.isNullOrBlank()) "favourite_ids" else "favourite_ids/$walletLower")

    private fun walletLower(): String? =
        walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotBlank() }

    /** Hearted entity ids for the connected wallet; empty while disconnected. */
    val favouriteIds: Flow<Set<String>> =
        walletSession.address.flatMapLatest { address ->
            val lower = address?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
            if (lower == null) {
                flowOf(emptySet())
            } else {
                context.favouritesDataStore.data.map { prefs ->
                    prefs[scopedKey(lower)] ?: emptySet()
                }
            }
        }

    /** Drops [walletAddress]'s hearts (disconnect / identity removal). */
    suspend fun clearFor(walletAddress: String) {
        val key = scopedKey(walletAddress.trim().lowercase())
        context.favouritesDataStore.edit { prefs -> prefs.remove(key) }
    }

    /** Heart or un-heart [id] for the connected wallet. No wallet, no write. */
    suspend fun setFavourite(id: String, favourite: Boolean) {
        val lower = walletLower() ?: return
        val key = scopedKey(lower)
        context.favouritesDataStore.edit { prefs ->
            val current = prefs[key] ?: emptySet()
            prefs[key] = if (favourite) current + id else current - id
        }
    }
}
