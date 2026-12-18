package haven.mobile.core.xmtp

import kotlinx.coroutines.flow.StateFlow

/**
 * One chat message in the room, UI-ready. [feed] is non-null when the text
 * is a `HAVEN_FEED/1` agent reply — locked lines inside it carry only id,
 * kind and the locked flag (see [HavenFeedCodec]). [senderAddress] is the
 * sender's wallet resolved from group membership, or null when unresolved.
 */
data class ShoutboxMessage(
    val id: String,
    val senderInboxId: String,
    val senderAddress: String?,
    val text: String,
    val sentAtMs: Long,
    val isMine: Boolean,
    val isAgent: Boolean = false,
    val feed: List<HavenFeedCodec.FeedLine>? = null,
)

/** Where the room session currently stands. */
sealed interface ShoutboxStatus {
    data object Idle : ShoutboxStatus

    /** Building the XMTP client / waiting on the wallet signature. */
    data object Connecting : ShoutboxStatus

    /** XMTP ready, Gun presence live, waiting for a group (leader/window). */
    data object WaitingForGroup : ShoutboxStatus

    /** Attached to the room group and streaming. */
    data class Joined(val groupId: String) : ShoutboxStatus

    /** No wallet identity connected — the room needs one to join XMTP. */
    data object NoWallet : ShoutboxStatus

    data class Error(val message: String) : ShoutboxStatus
}

/**
 * Live health and compatibility state of the OpenFileBot companion seam,
 * derived from GunDB relay connectivity and the agent's presence heartbeat.
 */
sealed interface CompanionReadiness {
    /** Still waiting for the relay/presence handshake to settle. */
    data object Checking : CompanionReadiness

    /** Relay connected and an online agent matches this app's version and env. */
    data class Live(val agentAddress: String?, val protocolVersion: Int?) : CompanionReadiness

    /** GunDB relay has not acknowledged presence yet. */
    data object RelayOffline : CompanionReadiness

    /** Relay is connected, but no OpenFileBot agent presence is currently online. */
    data object AgentNotSeen : CompanionReadiness

    /** Online agent advertises a different protocol version than this app. */
    data class VersionMismatch(val expected: Int, val actual: Int) : CompanionReadiness

    /** Online agent (or pairing URI) targets a different XMTP environment. */
    data class EnvMismatch(val expected: String, val actual: String) : CompanionReadiness
}

data class ShoutboxUiState(
    val status: ShoutboxStatus = ShoutboxStatus.Idle,
    val roomUrl: String = ShoutboxProtocol.DEFAULT_ROOM_URL,
    val messages: List<ShoutboxMessage> = emptyList(),
    /**
     * True once this wallet's XMTP identity exists on-device (created with the
     * one-time wallet signature, or restored from the stored inbox). The UI
     * gates the first connect on this so the signature is always explained
     * before it is requested — never fired cold on tab entry.
     */
    val identityReady: Boolean = false,
    /**
     * Why the last send failed, while still in the room. A failed send must never
     * look like a sent message (and must not kick the reader out of the room the
     * way [ShoutboxStatus.Error] does) — the screen shows this above the composer
     * and keeps the draft, so tapping send again retries the same text.
     */
    val sendError: String? = null,
    /**
     * Members in the attached group, once known. Presence answers "is anyone
     * here / is the agent seated" before the reader invests in asking - an
     * empty-seeming room with no count reads as broken, not empty.
     */
    val memberCount: Int? = null,
    /** Live relay/agent health & protocol compatibility for the companion strip. */
    val readiness: CompanionReadiness = CompanionReadiness.Checking,
    /** True once [ShoutboxStatus.WaitingForGroup] has exceeded its deadline. */
    val waitingTimedOut: Boolean = false,
    /** True when paired via a `haven://pair?...` container config instead of defaults. */
    val isPaired: Boolean = false,
)

/**
 * The direct-to-room chat session: wallet-keyed XMTP identity, GunDB
 * presence + group-window discovery over the relay websocket, leader
 * election / group creation per the desktop Clippy rules, attach + stream.
 *
 * The room works with no standing agent present — agents are ordinary
 * members the leader seats; nothing here depends on any of them answering.
 */
interface ShoutboxRepository {
    val state: StateFlow<ShoutboxUiState>

    /** True when an XMTP inbox for the connected wallet already exists on-device. */
    suspend fun hasStoredIdentity(): Boolean

    /**
     * True when the connected wallet previously chose "skip for now" on the
     * onboarding XMTP step. Persisted per wallet so the skip sticks across
     * launches — most users never join the room, and re-offering the step on
     * every cold start is friction with no upside. Synchronous (a plain
     * preferences read) so onboarding settles immediately instead of lingering.
     */
    fun hasSkippedIdentity(): Boolean = false

    /** Records the skip for the connected wallet; no wallet, no write. */
    fun markIdentitySkipped() = Unit

    /** Clears a recorded skip (the user joined after all). */
    fun clearIdentitySkipped() = Unit

    /**
     * Creates (first time only, one wallet signature) or restores this wallet's
     * XMTP identity WITHOUT joining the room. This is the onboarding step:
     * explained up front, skippable, and never repeated — later connects use
     * the stored inbox and never touch the signer. False on failure.
     */
    suspend fun ensureIdentity(): Boolean

    /** Idempotent: starts the session when none is running. */
    suspend fun connect()

    /** Ends the session: presence offline, streams cancelled, socket closed. */
    suspend fun disconnect()

    /**
     * Applies an `openmausbot` pairing configuration (`haven://pair?...`) and
     * reconnects to that room/relay when a session is active.
     */
    suspend fun applyPairing(config: CompanionPairingConfig) = Unit

    /**
     * Sends [text] to the room group. Returns false when the message did not go
     * out (not joined, or the send itself failed); [ShoutboxUiState.sendError]
     * then says why in a sentence the reader can act on.
     */
    suspend fun send(text: String): Boolean
}
