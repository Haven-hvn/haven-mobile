package haven.mobile.core.arkiv

import haven.mobile.core.domain.Community
import haven.mobile.core.domain.HavenChain
import haven.mobile.core.domain.LaunchStage
import haven.mobile.core.domain.MediaItem
import haven.mobile.core.domain.TokenGate

interface ArkivClient {
    /**
     * Items **published by** [owner].
     *
     * Parity with `haven-dapp`'s `fetchAllVideos(ownerAddress)`. A creator sees their own uploads through
     * this, whether or not they still hold the asset they gated on.
     */
    suspend fun listMediaForOwner(
        owner: String,
        pageSize: Int = 20,
        cursor: String? = null,
        atBlock: Long? = null,
    ): Result<ArkivPage<MediaItem>>

    /** Items **gated by** [gate], whoever published them. */
    suspend fun listMediaForCommunity(
        gate: TokenGate,
        pageSize: Int = 20,
        cursor: String? = null,
        atBlock: Long? = null,
    ): Result<ArkivPage<MediaItem>>

    /**
     * Every distinct gate condition recorded on Arkiv, optionally narrowed to [chains].
     *
     * The right-hand side of the intersection that decides what a wallet can read: Arkiv stores what each
     * archive requires, the wallet's holdings say what it has, and the overlap is the library. Without
     * this the app can only ask about gates it already knows of — a bundled roster, or gates the wallet
     * itself published under — and a reader who holds an asset nobody hard-coded sees nothing.
     */
    suspend fun discoverGates(
        chains: Set<HavenChain> = HavenChain.mainnets.toSet(),
    ): Result<List<TokenGate>>

    /**
     * The communities this address has **published under**.
     *
     * `haven-dapp`'s own discovery, which derives gates from entities you own. Kept for parity and for
     * creators; it answers "nothing" for a reader who has never published, which is why
     * [discoverGates] exists.
     */
    suspend fun discoverUserCommunities(address: String): Result<List<Community>>

    /**
     * Every live premiere stage on Arkiv, whoever published it.
     *
     * Parity with `haven-dapp`'s `UpcomingDrops`: premiere PART entities joined to their SERIES header
     * per `drip_id` (parts carry no title, token or chain of their own), stages past an expiry gap
     * trimmed reader-side. Global discovery — no wallet, no gate membership — so a reader who holds
     * nothing can still find launches to pump.
     */
    suspend fun listLaunches(): Result<List<LaunchStage>>

    suspend fun getMedia(id: String): Result<MediaItem?>

    /**
     * Every live media record on Arkiv, read in one walk.
     *
     * The same listing [discoverGates] pages to collect gate conditions, returned whole instead of
     * reduced to gates. One walk answers what would otherwise be a gate scan, a page loop per gate
     * and a lookup per uploader: the caller derives the gates, each community's archive, each
     * uploader's uploads and the feed from this one result.
     *
     * Differences from the per-gate listings: expired records are dropped, and premiere PARTs are joined
     * to their SERIES header for a title and a gate. [MediaItem.createdAt] is left unresolved (epoch)
     * — resolve it for just the items a caller keeps with [resolveCreatedAt], so a scan never pays a
     * block-header lookup per record in the whole catalogue.
     */
    suspend fun scanCatalog(maxPages: Int = 200): Result<ArkivScan<MediaItem>>

    /**
     * Every live `haven.board.post` comment on Arkiv, in one bounded paged walk (threads
     * and board definitions are not read — the feed shows comments under media records).
     *
     * Read-only and best-effort: expired rows are dropped, anything unparsable is skipped,
     * and a failure is the caller's to degrade (the previous snapshot stays). Bounded to a
     * few pages like Songbook's board read: comments are short-lived (7-day leases), so the
     * live set is small and a busy day must not eat the hour's Arkiv budget. Defaulted so
     * lightweight fakes need not implement it.
     */
    suspend fun listBoardPosts(): Result<List<BoardPostRecord>> = Result.success(emptyList())

    /**
     * Fill in wall-clock [MediaItem.createdAt] from the chain for [items].
     *
     * 2.0 entities carry only a creation block, so items parse with [MediaItem.createdAt] on epoch
     * meaning "unknown". The block header holds the real time, one lookup per distinct block through
     * the session cache; anything unresolvable keeps epoch and still renders "Unknown date".
     */
    suspend fun resolveCreatedAt(items: List<MediaItem>): List<MediaItem>
}
