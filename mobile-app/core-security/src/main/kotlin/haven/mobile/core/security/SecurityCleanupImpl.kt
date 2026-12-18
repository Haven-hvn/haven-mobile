package haven.mobile.core.security

import android.content.Context
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.mirror.FavouritesStore
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.cache.mirror.SeenStore
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Disconnect cleanup (FR-SEC-1/2).
 *
 * Order matters and is deliberate:
 *
 *  1. cancel queued work first, so nothing re-populates what is about to be deleted;
 *  2. wipe in-memory key material, so anything still running cannot decrypt further;
 *  3. **staged plaintext**, because it is the most sensitive thing on disk;
 *  4. ciphertext cache;
 *  5. the Room mirror;
 *  6. end the wallet session last, since the earlier steps need the address to know what to delete.
 *
 * Every step runs even if an earlier one failed, and each result is reported: a partial wipe is
 * precisely the case a user must be told about (FR-SEC-2).
 */
@Singleton
class SecurityCleanupImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
    private val havenAol: HavenAol,
    private val havenCache: HavenCache,
    private val unlockedStore: UnlockedStore,
    private val plaintextSpool: PlaintextSpool,
    private val mediaRepository: MediaRepository,
    private val settingsRepository: SettingsRepository,
    private val favouritesStore: FavouritesStore,
    private val seenStore: SeenStore,
) : SecurityCleanup {

    override suspend fun runDisconnect(walletAddress: String): DisconnectReport {
        val steps = mutableListOf<DisconnectReport.StepResult>()
        val clearOnDisconnect = runCatching { settingsRepository.clearOnDisconnect.first() }
            .getOrDefault(true)

        steps += runStep("work_manager") {
            withContext(Dispatchers.IO) {
                WorkManager.getInstance(context).cancelAllWorkByTag("wallet:$walletAddress")
            }
        }

        // Not conditional on the preference: unwrapped keys must never survive a disconnect, whatever
        // the user chose about cached content.
        steps += runStep("haven_aol_keys") { havenAol.clearFor(walletAddress) }

        // Also unconditional. "Keep cached content" is a convenience choice about *ciphertext*;
        // leaving decrypted files behind for a wallet that is no longer connected is not something a
        // user is asking for when they tick that box.
        steps += runStep("plaintext_spool") { plaintextSpool.clearFor(walletAddress) }
        // Same reasoning for content kept unlocked on the device: it goes with the wallet, always.
        steps += runStep("unlocked_content") {
            clearUnlockedContent(walletAddress)
        }
        // Extracted cover art is derived from decrypted content and filed shared
        // (not per wallet), so it goes with the wallet too — it regenerates on
        // the next open under whichever identity comes next.
        steps += runStep("artwork") {
            clearArtworkCache()
        }

        if (clearOnDisconnect) {
            steps += runStep("content_cache") { havenCache.clearFor(walletAddress) }
            steps += runStep("media_mirror") { mediaRepository.clearFor(walletAddress) }
            // Hearts/seen are per-wallet local state: they go with the mirror
            // wipe instead of resurrecting if the wallet is re-added later.
            steps += runStep("favourites") { favouritesStore.clearFor(walletAddress) }
            steps += runStep("seen") { seenStore.clearFor(walletAddress) }
            // Paired XMTP chat database and skip marker are per-wallet state too.
            steps += runStep("xmtp_data") { clearXmtpData(walletAddress) }
        }

        steps += runStep("wallet_session") { walletSession.disconnect() }

        return DisconnectReport(steps = steps, overallOk = steps.all { it.ok })
    }

    override suspend fun removeIdentity(walletAddress: String): DisconnectReport {
        val steps = mutableListOf<DisconnectReport.StepResult>()
        val isActive = walletSession.address.value?.equals(walletAddress, ignoreCase = true) == true

        steps += runStep("work_manager") {
            withContext(Dispatchers.IO) {
                WorkManager.getInstance(context).cancelAllWorkByTag("wallet:$walletAddress")
            }
        }
        steps += runStep("haven_aol_keys") { havenAol.clearFor(walletAddress) }
        steps += runStep("plaintext_spool") { plaintextSpool.clearFor(walletAddress) }
        steps += runStep("unlocked_content") {
            clearUnlockedContent(walletAddress)
        }
        steps += runStep("artwork") {
            clearArtworkCache()
        }
        steps += runStep("content_cache") { havenCache.clearFor(walletAddress) }
        steps += runStep("media_mirror") { mediaRepository.clearFor(walletAddress) }
        steps += runStep("favourites") { favouritesStore.clearFor(walletAddress) }
        steps += runStep("seen") { seenStore.clearFor(walletAddress) }
        steps += runStep("xmtp_data") { clearXmtpData(walletAddress) }
        steps += runStep("identity_settings") { settingsRepository.clearFor(walletAddress) }
        if (isActive) {
            steps += runStep("wallet_session") { walletSession.disconnect() }
        }
        steps += runStep("identity_record") { walletSession.forgetIdentity(walletAddress).getOrThrow() }

        return DisconnectReport(steps = steps, overallOk = steps.all { it.ok })
    }

    private suspend fun clearUnlockedContent(walletAddress: String) {
        val firstFailure = runCatching { unlockedStore.clearFor(walletAddress) }.exceptionOrNull()
        val secondFailure = runCatching { havenCache.clearUnlockedFor(walletAddress) }.exceptionOrNull()
        if (firstFailure != null) {
            if (secondFailure != null) firstFailure.addSuppressed(secondFailure)
            throw firstFailure
        }
        if (secondFailure != null) throw secondFailure
    }

    private suspend fun clearArtworkCache() {
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "haven-artwork")
            if (dir.exists() && !dir.deleteRecursively()) {
                throw java.io.IOException("Failed to delete cached artwork directory")
            }
        }
    }

    /**
     * Deletes this wallet's on-device XMTP SQLCipher directory (`xmtp_db/<addr>`)
     * and its onboarding skip marker (`haven_xmtp` prefs `skip_identity/<addr>`).
     * Mirrors `XmtpDbKeyStore.dbDirectory` and `ShoutboxRepositoryImpl.skipPrefs`
     * without introducing a `core-security -> core-xmtp` Gradle dependency.
     */
    private suspend fun clearXmtpData(walletAddress: String) {
        withContext(Dispatchers.IO) {
            val addr = walletAddress.trim().lowercase()
            if (addr.isEmpty()) return@withContext
            val dbDir = File(context.filesDir, "xmtp_db/$addr")
            if (dbDir.exists() && !dbDir.deleteRecursively()) {
                throw java.io.IOException("Failed to delete XMTP database directory")
            }
            context.getSharedPreferences("haven_xmtp", Context.MODE_PRIVATE)
                .edit()
                .remove("skip_identity/$addr")
                .apply()
        }
    }

    private suspend fun runStep(name: String, block: suspend () -> Unit): DisconnectReport.StepResult {
        return try {
            block()
            DisconnectReport.StepResult(name = name, ok = true, errorCode = null)
        } catch (e: HavenError) {
            DisconnectReport.StepResult(name = name, ok = false, errorCode = e.code)
        } catch (e: Exception) {
            DisconnectReport.StepResult(name = name, ok = false, errorCode = e.message)
        }
    }
}
