package haven.mobile.core.domain

import cloud.filecoin.foc.cache.PieceRef
import kotlinx.datetime.Instant

/**
 * One item in an archive.
 *
 * Generalised from `haven-dapp`'s `Video` (requirements §4): same fields, plus a `kind` discriminator so
 * the viewer can dispatch. **`haven-dapp` is the spec** — specifically `lib/parse-arkiv-video.ts`, which
 * is the only code that turns a real Arkiv entity into a domain object. If a field is not read there, it
 * does not exist in practice, whatever a document says it could contain.
 *
 * Two fields were removed again after checking against it:
 *  - `thumbnailCid` — `MEDIA_CONTENT_SPEC.md` lists `thumbnail_cid` as an optional payload key, and the
 *    dapp never reads it. Nothing writes it either, so it would have been a permanently null column.
 *  - a size read — no entity carries one. [PieceRef.size] is the size of record, filled in when foc
 *    resolves the piece, which is why [sizeBytes] is nullable and often null until then.
 */
data class MediaItem(
    val id: String,
    val kind: MediaKind,
    /** Publishing wallet, lowercased — `entity.owner`. */
    val owner: String,
    val title: String,
    val description: String?,
    /** Attribute `mime` (shared enum int), resolved to a MIME string. */
    val mimeType: String?,
    /** Derived from the MIME type or source URI; entities carry no filename. */
    val fileExtension: String?,
    val filenameHint: String?,
    /** From `PieceRef.size` once foc has resolved the piece; null before that. */
    val sizeBytes: Long?,
    val createdAt: Instant,
    val createdAtBlock: Long?,
    val expiresAtBlock: Long?,
    val pieceRef: PieceRef?,
    val filecoinCid: String?,
    /** 2.0 never indexes the encrypted locator — always null (kept for API stability). */
    val encryptedCid: String?,
    val cidHash: String?,
    val gate: TokenGate?,
    val isEncrypted: Boolean,
    val encryptionMetadata: GateMetadata?,
    val cidEncryptionMetadata: GateMetadata?,
    val attestation: Attestation?,
    val arkivStatus: ArkivStatus,
    val contentCacheStatus: ContentCacheStatus,
    val lastAccessedAt: Instant?,

    /**
     * Runtime in seconds. Attribute `dur_s` (whole seconds, 0/omit = unknown).
     */
    val durationSeconds: Long? = null,

    /**
     * The publisher's own name for themselves (payload `creator`).
     *
     * Read by the dapp and worth having here: the feed can credit "moth.eth" instead of a hex address,
     * which is both friendlier and the only human identity an entity carries.
     */
    val creatorHandle: String? = null,

    /**
     * The entity creator's address (`entity.creator`), preserved for attestation cross-checks.
     *
     * Distinct from [creatorHandle] on purpose: an entity may also carry a `creator` *attribute*
     * (a display name), which takes over the handle slot. The binding check needs the address.
     */
    val creatorAddress: String? = null,

    /**
     * Feed lock state for this wallet: true when the item is encrypted and the connected
     * wallet does not hold what its gate asks for (and did not publish it). A locked item is
     * present in the feed — the catalogue is public — but nothing of its metadata may be
     * shown: no title, description, artwork, owner, size or dates, only its [kind].
     *
     * Derived at mirror-write time by [feedLockedFor]; the default is unlocked so fixtures
     * and ungated items need not say so. The watch screen refuses a locked item outright,
     * so this flag is a presentation rule enforced at the viewer too, not just the feed.
     */
    val feedLocked: Boolean = false,

    /**
     * Whether the reader hearted this item, Instagram-style. Purely local: derived from the
     * favourites store at observation time, never from the chain and never written back to
     * Arkiv. The default is un-hearted so fixtures and surfaces that do not stamp it
     * (Community) simply show no heart state.
     */
    val isFavourite: Boolean = false,
)

/**
 * The one lock rule for the feed: encrypted content the wallet cannot open is locked.
 * Ungated content is never locked (there is nothing to hold), and neither is the wallet's
 * own work nor anything under a gate it satisfies — the caller folds those into
 * [accessible] before asking. Fail-closed: an encrypted item whose gate could not be
 * evaluated lands here as not accessible, hence locked.
 */
fun feedLockedFor(isEncrypted: Boolean, accessible: Boolean): Boolean =
    isEncrypted && !accessible

/** Web home of the reader-facing dapp; share links point here, not at the phone app. */
const val HAVEN_DAPP_ORIGIN: String = "https://haven-dapp.pinme.dev"

/**
 * The share link for this item: the dapp's watch route keyed by the Arkiv entity address,
 * `/watch?v=<entityKey>`.
 *
 * That route is the dapp's own convention (its publish handoff copies
 * `<origin>/watch?v=<firstEntityKey>`), and the watch page resolves `v` as the entity key
 * and routes audio/video to their players. The id is the entity's `0x` key, which is public
 * catalogue data — sharing leaks nothing the catalogue does not already say.
 */
fun MediaItem.shareUrl(): String = "$HAVEN_DAPP_ORIGIN/watch?v=$id"
