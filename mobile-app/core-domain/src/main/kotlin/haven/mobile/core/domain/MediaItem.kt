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

/**
 * The item id a watch link names, or null when [url] is not one.
 *
 * The receiving half of [shareUrl]: a link minted for the web dApp
 * (`https://haven-dapp.pinme.dev/watch?v=<entityKey>`) — or the app's own
 * `haven://watch` spelling of it — opened on a phone that holds Haven should
 * land in the app's viewer, where the reader's gate access actually lives,
 * not in a browser that can only show a locked page. Accepted shapes:
 *
 * - `https://haven-dapp.pinme.dev/watch?v=<id>` (extra query params and a
 *   fragment are ignored, as is a path-segment id: `/watch/<id>`)
 * - `haven://watch?v=<id>` and `haven://watch/<id>`
 *
 * The id must be a real Arkiv entity key — `0x` plus 64 hex chars, the same
 * shape `ArkivClient.getMedia` insists on — returned lowercased with the
 * prefix. Anything else (wrong host, wrong path, short or non-hex id) is
 * null, so a lookalike link can never navigate the app somewhere unintended;
 * a valid-shaped id that names nothing simply resolves to the watch screen's
 * not-found state.
 */
fun watchItemIdFromUrl(url: String): String? {
    val trimmed = url.trim().substringBefore('#')
    val schemeSep = trimmed.indexOf("://")
    if (schemeSep <= 0) return null
    val scheme = trimmed.substring(0, schemeSep).lowercase()
    val rest = trimmed.substring(schemeSep + 3)

    val queryStart = rest.indexOf('?')
    val authorityAndPath = if (queryStart >= 0) rest.substring(0, queryStart) else rest
    val query = if (queryStart >= 0) rest.substring(queryStart + 1) else ""
    val pathStart = authorityAndPath.indexOf('/')
    val host = (if (pathStart >= 0) authorityAndPath.substring(0, pathStart) else authorityAndPath)
        .substringBefore(':')
        .lowercase()
    val segments = if (pathStart >= 0) {
        authorityAndPath.substring(pathStart).split('/').filter { it.isNotEmpty() }
    } else {
        emptyList()
    }

    val candidate = when {
        scheme == "https" && host == "haven-dapp.pinme.dev" && segments.firstOrNull() == "watch" ->
            segments.getOrNull(1) ?: queryParam(query, "v")
        scheme == "haven" && host == "watch" ->
            segments.firstOrNull() ?: queryParam(query, "v")
        else -> return null
    } ?: return null

    val clean = candidate.trim().let {
        if (it.startsWith("0x") || it.startsWith("0X")) it.substring(2) else it
    }
    if (clean.length != 64 || !clean.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
        return null
    }
    return "0x" + clean.lowercase()
}

/** The first `key=value` pair in an `&`-joined query string, or null when absent or valueless. */
private fun queryParam(query: String, key: String): String? =
    query.split('&').firstOrNull { it.startsWith("$key=") }?.substringAfter('=')
