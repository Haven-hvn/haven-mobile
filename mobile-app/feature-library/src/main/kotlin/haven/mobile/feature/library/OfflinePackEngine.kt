package haven.mobile.feature.library

import android.content.Context
import android.media.MediaMetadataRetriever
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.cache.HavenCache
import haven.mobile.core.cache.PlaintextSpool
import haven.mobile.core.cache.UnlockedStore
import haven.mobile.core.cache.mirror.CachedChapter
import haven.mobile.core.cache.mirror.MediaRepository
import haven.mobile.core.crypto.AesKeyCache
import haven.mobile.core.crypto.HavenCipher
import haven.mobile.core.crypto.stripCarContainer
import haven.mobile.core.domain.KeyGateVerdict
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.MediaKind
import haven.mobile.core.domain.MimeSniffer
import haven.mobile.core.domain.artworkFileFor
import haven.mobile.core.domain.error.HavenError
import haven.mobile.core.domain.gateKeyAcquisition
import haven.mobile.core.haven.aol.HavenAol
import haven.mobile.core.haven.aol.hasSessionKey
import haven.mobile.core.haven.aol.walletPieceKey
import haven.mobile.core.wallet.WalletSession
import haven.mobile.feature.watch.readId3Chapters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Executes an [OfflinePackPlan] across a checked selection in the Archive Shelf.
 *
 * Two guarantees:
 *  1. **Value before signature**: for items not already cached on disk, availability is
 *     probed concurrently via [gateKeyAcquisition] before `havenAol.decryptAll` runs, so the
 *     reader never signs for a piece no provider can serve.
 *  2. **True zero-latency offline playback**: when [OfflinePackIntent.STAGE_OFFLINE] runs,
 *     decrypted plaintext is streamed straight to [UnlockedStore] (when "Keep unlocked content"
 *     is enabled, the default) or [PlaintextSpool], and audio items have their cover art and ID3
 *     chapters extracted on the spot — so tapping any item later in airplane mode opens instantly
 *     and joins Global Shuffle without ever touching a canister or provider.
 */
@Singleton
class OfflinePackEngine @Inject constructor(
    private val havenAol: HavenAol,
    private val havenCache: HavenCache,
    private val unlockedStore: UnlockedStore,
    private val plaintextSpool: PlaintextSpool,
    private val havenCipher: HavenCipher,
    private val aesKeyCache: AesKeyCache,
    private val mediaRepository: MediaRepository,
    private val walletSession: WalletSession,
    @ApplicationContext private val appContext: Context,
) {

    /**
     * Subset of [items] whose decryption key (or already-staged plaintext) is already on
     * device for the active wallet — drives the `Unlocked` badge in the Archive Shelf and
     * excludes already-unlocked items from signature estimation.
     */
    suspend fun resolveKeyReadyIds(items: List<MediaItem>): Set<String> = withContext(Dispatchers.IO) {
        val wallet = walletSession.address.value
        val keepUnlocked = runCatching { havenCache.storesUnlocked() }.getOrDefault(true)
        val ready = mutableSetOf<String>()
        for (item in items) {
            if (item.feedLocked || !item.isEncrypted) continue
            val cid = item.pieceRef?.pieceCid
            val hasKey = (cid != null && keepUnlocked && unlockedStore.exists(cid)) ||
                (cid != null && plaintextSpool.find(cid) != null) ||
                havenAol.hasSessionKey(item, aesKeyCache, wallet)
            if (hasKey) ready += item.id
        }
        ready
    }

    /**
     * Subset of [items] whose playable plaintext is already materialized on disk (or whose
     * clear unencrypted piece is already in [havenCache]).
     */
    suspend fun resolvePlayableOnDiskIds(items: List<MediaItem>): Set<String> = withContext(Dispatchers.IO) {
        val keepUnlocked = runCatching { havenCache.storesUnlocked() }.getOrDefault(true)
        val ready = mutableSetOf<String>()
        for (item in items) {
            if (item.feedLocked) continue
            val cid = item.pieceRef?.pieceCid ?: continue
            val onDisk = (keepUnlocked && unlockedStore.exists(cid)) ||
                plaintextSpool.find(cid) != null ||
                (!item.isEncrypted && havenCache.exists(cid))
            if (onDisk) ready += item.id
        }
        ready
    }

    /**
     * Runs [plan], emitting live progress via [onProgress] and returning the terminal summary.
     */
    suspend fun execute(
        plan: OfflinePackPlan,
        onProgress: (BatchPackState.Running) -> Unit,
    ): BatchPackState.Finished = withContext(Dispatchers.IO) {
        val eligible = plan.items.filter { !it.feedLocked }
        if (eligible.isEmpty()) {
            return@withContext BatchPackState.Finished(plan.intent, succeeded = 0, failed = 0)
        }

        val walletAddress = walletSession.address.value
        val needsSignature = plan.itemsNeedingKeys.isNotEmpty()
        if (needsSignature && walletAddress != null && !walletSession.isLive.value) {
            onProgress(
                BatchPackState.Running(
                    intent = plan.intent,
                    phase = "Reconnecting wallet\u2026",
                    completed = 0,
                    total = eligible.size,
                ),
            )
            walletSession.reconnect().onFailure { err ->
                return@withContext BatchPackState.Finished(
                    intent = plan.intent,
                    succeeded = 0,
                    failed = eligible.size,
                    firstError = "Reconnect your wallet to unlock gated items (${err.message ?: "not connected"}).",
                )
            }
        }

        val failedErrors = linkedMapOf<String, String>()
        val keyById = mutableMapOf<String, ByteArray>()

        // ── Phase 1: Batch key acquisition (minimum wallet signatures) ──────────────────
        val toUnlock = mutableListOf<MediaItem>()
        for (item in eligible) {
            currentCoroutineContext().ensureActive()
            if (!item.isEncrypted) continue
            val cid = item.pieceRef?.pieceCid
            val cached = cid?.let { aesKeyCache.getSuspend(walletPieceKey(walletAddress, it)) }
            if (cached != null) {
                keyById[item.id] = cached
                continue
            }
            if (havenAol.hasCachedKey(item)) {
                // Local unwrap (e.g. v3/v4 durable epoch unlock already held) — no signature.
                val local = havenAol.decrypt(item, walletSession)
                val key = local.getOrNull()
                if (key != null) {
                    keyById[item.id] = key
                    if (cid != null) aesKeyCache.putSuspend(walletPieceKey(walletAddress, cid), key)
                } else {
                    failedErrors[item.id] = local.exceptionOrNull()?.message ?: "Could not derive item key."
                }
                continue
            }
            toUnlock += item
        }

        if (toUnlock.isNotEmpty()) {
            onProgress(
                BatchPackState.Running(
                    intent = plan.intent,
                    phase = "Checking provider availability\u2026",
                    completed = 0,
                    total = toUnlock.size,
                ),
            )
            // Only probe pieces not already cached locally.
            val uncachedOnDisk = toUnlock.filter { item ->
                val cid = item.pieceRef?.pieceCid
                cid != null && !havenCache.exists(cid)
            }
            val probeVerdicts = if (uncachedOnDisk.isEmpty()) {
                emptyMap()
            } else {
                gateKeyAcquisition(
                    items = uncachedOnDisk,
                    isKeyCached = { false },
                    isAvailable = havenCache::isAvailable,
                ).associate { (item, verdict) -> item.id to verdict }
            }

            val signable = mutableListOf<MediaItem>()
            for (item in toUnlock) {
                when (probeVerdicts[item.id]) {
                    KeyGateVerdict.UNAVAILABLE ->
                        failedErrors[item.id] = "No provider is serving \u201c${item.title}\u201d right now."
                    KeyGateVerdict.UNKNOWN ->
                        failedErrors[item.id] = "Couldn't reach providers to verify \u201c${item.title}\u201d."
                    else -> signable += item
                }
            }

            if (signable.isNotEmpty()) {
                onProgress(
                    BatchPackState.Running(
                        intent = plan.intent,
                        phase = "Unlocking keys\u2026",
                        completed = 0,
                        total = signable.size,
                    ),
                )
                val results = havenAol.decryptAll(signable, walletSession) { done, total ->
                    onProgress(
                        BatchPackState.Running(
                            intent = plan.intent,
                            phase = "Unlocking keys\u2026",
                            completed = done,
                            total = total,
                        ),
                    )
                }
                signable.zip(results).forEach { (item, result) ->
                    val key = result.getOrNull()
                    if (key != null) {
                        keyById[item.id] = key
                        item.pieceRef?.pieceCid?.let { cid ->
                            aesKeyCache.putSuspend(walletPieceKey(walletAddress, cid), key)
                        }
                    } else {
                        failedErrors[item.id] = result.exceptionOrNull()?.message ?: "Could not unlock \u201c${item.title}\u201d."
                    }
                }
            }
        }

        if (plan.intent == OfflinePackIntent.UNLOCK_KEYS) {
            val succeeded = eligible.count { it.id !in failedErrors }
            return@withContext BatchPackState.Finished(
                intent = plan.intent,
                succeeded = succeeded,
                failed = failedErrors.size,
                firstError = failedErrors.values.firstOrNull(),
            )
        }

        // ── Phase 2: Offline staging (fetch + decrypt + cover art + chapters) ───────────
        val keepUnlocked = havenCache.storesUnlocked()
        val stageTargets = eligible.filter { it.id !in failedErrors }
        var stagedDone = 0

        for (item in stageTargets) {
            currentCoroutineContext().ensureActive()
            val piece = item.pieceRef
            if (piece == null) {
                failedErrors[item.id] = "\u201c${item.title}\u201d has no stored content reference."
                continue
            }

            onProgress(
                BatchPackState.Running(
                    intent = plan.intent,
                    phase = "Saving offline\u2026",
                    completed = stagedDone,
                    total = stageTargets.size,
                    currentTitle = item.title,
                ),
            )

            val existing = (if (keepUnlocked) unlockedStore.find(piece.pieceCid) else null)
                ?: plaintextSpool.find(piece.pieceCid)
            if (existing != null) {
                materializeExtras(item, existing)
                runCatching { mediaRepository.noteAccessed(item.id) }
                stagedDone++
                continue
            }

            val contentKey = if (item.isEncrypted) {
                keyById[item.id]
                    ?: aesKeyCache.getSuspend(walletPieceKey(walletAddress, piece.pieceCid))
                    ?: havenAol.decrypt(item, walletSession).getOrNull()
            } else {
                null
            }

            if (item.isEncrypted && contentKey == null) {
                failedErrors[item.id] = "No decryption key available for \u201c${item.title}\u201d."
                continue
            }

            try {
                val ciphertext = havenCache.streamLive(piece).stripCarContainer()
                val plaintext = if (contentKey == null) {
                    ciphertext
                } else {
                    havenCipher.decryptStream(contentKey, ciphertext, null)
                }
                val written = if (keepUnlocked) {
                    unlockedStore.write(piece.pieceCid, plaintext)
                } else {
                    plaintextSpool.write(piece.pieceCid, plaintext)
                }
                val file = written.getOrElse { throw it }
                materializeExtras(item, file)
                runCatching { mediaRepository.noteAccessed(item.id) }
                stagedDone++
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val msg = when (e) {
                    is HavenError -> e.message
                    else -> e.message ?: "Download failed for \u201c${item.title}\u201d."
                }
                failedErrors[item.id] = msg
            }
        }

        val succeeded = eligible.count { it.id !in failedErrors }
        BatchPackState.Finished(
            intent = plan.intent,
            succeeded = succeeded,
            failed = failedErrors.size,
            firstError = failedErrors.values.firstOrNull(),
        )
    }

    /**
     * Extracts embedded cover art and ID3 chapters for audio items (including `FILE` items
     * that sniff as audio) so offline cards show real cover art and Global Shuffle includes
     * the newly staged album immediately.
     */
    private suspend fun materializeExtras(item: MediaItem, file: File) {
        val effectiveKind = if (item.kind == MediaKind.FILE) {
            val head = runCatching {
                file.inputStream().use { input ->
                    val buf = ByteArray(MimeSniffer.HEAD_BYTES)
                    val n = input.read(buf)
                    if (n <= 0) ByteArray(0) else if (n == buf.size) buf else buf.copyOf(n)
                }
            }.getOrDefault(ByteArray(0))
            MimeSniffer.presentationKind(item.kind, head)
        } else {
            item.kind
        }
        if (effectiveKind != MediaKind.AUDIO) return

        runCatching {
            if (mediaRepository.cachedChapters(item, file.length()) == null) {
                val parsed = readId3Chapters(file)
                mediaRepository.cacheChapters(
                    item,
                    file.length(),
                    parsed.map { CachedChapter(it.startMs, it.title) },
                )
            }
        }
        runCatching {
            val target = artworkFileFor(appContext.cacheDir, item.id)
            if (!target.exists()) {
                val retriever = MediaMetadataRetriever()
                val bytes = try {
                    retriever.setDataSource(file.absolutePath)
                    retriever.embeddedPicture
                } finally {
                    runCatching { retriever.release() }
                }
                if (bytes != null) {
                    target.parentFile?.mkdirs()
                    val part = File(target.parentFile, "${target.name}.part")
                    part.writeBytes(bytes)
                    if (!part.renameTo(target)) part.delete()
                }
            }
        }
    }
}
