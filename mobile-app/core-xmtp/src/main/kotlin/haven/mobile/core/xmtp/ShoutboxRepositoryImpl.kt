package haven.mobile.core.xmtp

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import haven.mobile.core.cache.mirror.SettingsRepository
import haven.mobile.core.wallet.WalletSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.xmtp.android.library.Client
import org.xmtp.android.library.ClientOptions
import org.xmtp.android.library.Group
import org.xmtp.android.library.XMTPEnvironment
import org.xmtp.android.library.libxmtp.DecodedMessage
import org.xmtp.android.library.libxmtp.GroupPermissionPreconfiguration
import org.xmtp.android.library.libxmtp.IdentityKind
import org.xmtp.android.library.libxmtp.PublicIdentity
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Direct-to-room session (see [ShoutboxRepository]). Mirrors web3-desktop's
 * Clippy rules: presence burst then 10 s heartbeat (35 s staleness), group
 * window winner = higher epoch / smallest groupId, leader = record creator
 * when online else smallest online inboxId (empty set = self), 2 s join
 * polling, leader creates the named group seating standing agents plus
 * online peers that `canMessage`, then publishes the next-epoch record.
 */
@Singleton
class ShoutboxRepositoryImpl @Inject constructor(
    @ApplicationContext private val context: Context,
    private val walletSession: WalletSession,
    private val settingsRepository: SettingsRepository,
) : ShoutboxRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()

    private val _state = MutableStateFlow(ShoutboxUiState())
    override val state: StateFlow<ShoutboxUiState> = _state.asStateFlow()

    private var sessionJob: Job? = null
    private var client: Client? = null
    private var clientForWallet: String? = null
    private var walletAddressLower: String = ""
    private var selfInboxId: String = ""

    // Per-room state, guarded by [lock] unless noted.
    private var gun: GunClient? = null
    private var currentRoomUrl: String? = null
    private var roomKey: String = ""
    private var groupsSoulStr: String = ""
    private var presenceParentStr: String = ""
    private var selfPresenceSoul: String = ""
    private val peers = mutableMapOf<String, PresenceRecord>()
    private val subscribedChildren = mutableSetOf<String>()
    private var lastRecord: GroupWindowRecord? = null
    private var activeWindow: GroupWindowRecord? = null
    private val memberAddresses = mutableMapOf<String, String>()
    private var creatingGroup = false

    @Volatile private var attachedGroup: Group? = null
    @Volatile private var attachedGroupId: String? = null

    private var heartbeatJob: Job? = null
    private var gunCollectJob: Job? = null
    private var relayStateJob: Job? = null
    private var waitingTimeoutJob: Job? = null
    private var attachJob: Job? = null
    private var joinJob: Job? = null
    private var fallbackJob: Job? = null
    @Volatile private var pairedConfig: CompanionPairingConfig? = null

    private fun knownAgentAddresses(): Set<String> {
        val paired = pairedConfig?.agentAddress?.lowercase()
        return if (paired != null) ShoutboxProtocol.AGENT_ADDRESSES + paired else ShoutboxProtocol.AGENT_ADDRESSES
    }

    private fun skipPrefs() = context.getSharedPreferences("haven_xmtp", Context.MODE_PRIVATE)

    private fun connectedWalletLower(): String? =
        walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    override fun hasSkippedIdentity(): Boolean {
        val address = connectedWalletLower() ?: return false
        return runCatching { skipPrefs().getBoolean("skip_identity/$address", false) }.getOrDefault(false)
    }

    override fun markIdentitySkipped() {
        val address = connectedWalletLower() ?: return
        runCatching { skipPrefs().edit().putBoolean("skip_identity/$address", true).apply() }
    }

    override fun clearIdentitySkipped() {
        val address = connectedWalletLower() ?: return
        runCatching { skipPrefs().edit().remove("skip_identity/$address").apply() }
    }

    override suspend fun hasStoredIdentity(): Boolean {
        val address = walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return false
        if (clientForWallet == address && client != null) return true
        val dir = java.io.File(XmtpDbKeyStore.dbDirectory(context, address))
        return runCatching { dir.isDirectory && (dir.list()?.isNotEmpty() == true) }.getOrDefault(false)
    }

    override suspend fun ensureIdentity(): Boolean {
        val address = walletSession.address.value?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
            ?: return false
        if (clientForWallet == address && client != null) {
            _state.update { it.copy(identityReady = true) }
            return true
        }
        walletAddressLower = address
        val created = try {
            buildOrCreateClient(address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Never swallow this: the cause (wallet rejected the signature,
            // session not live, XMTP network unreachable) is the only thing
            // that distinguishes "approve the prompt" from "reconnect the
            // wallet" — discarding it left onboarding with a generic guess.
            android.util.Log.e("ShoutboxRepository", "ensureIdentity failed", e)
            _state.update {
                it.copy(
                    status = ShoutboxStatus.Error(
                        "Couldn't create your XMTP identity (${e.message ?: e.javaClass.simpleName}) — " +
                            "reconnect the wallet and try again.",
                    ),
                )
            }
            return false
        }
        client = created
        clientForWallet = address
        selfInboxId = created.inboxId
        _state.update { it.copy(identityReady = true) }
        return true
    }

    override suspend fun connect() {
        if (sessionJob?.isActive == true) return
        sessionJob = scope.launch { runSession() }
    }

    override suspend fun disconnect() {
        runCatching { publishPresence("offline") }
        sessionJob?.cancel()
        sessionJob = null
        teardownRoom()
        _state.update {
            it.copy(
                status = ShoutboxStatus.Idle,
                messages = emptyList(),
                sendError = null,
                memberCount = null,
                waitingTimedOut = false,
                readiness = CompanionReadiness.Checking,
            )
        }
    }

    override suspend fun applyPairing(config: CompanionPairingConfig) {
        pairedConfig = config
        _state.update {
            it.copy(
                roomUrl = config.roomUrl,
                isPaired = true,
                waitingTimedOut = false,
                readiness = if (!config.xmtpEnv.equals(ShoutboxProtocol.LOCAL_XMTP_ENV, ignoreCase = true)) {
                    CompanionReadiness.EnvMismatch(
                        expected = ShoutboxProtocol.LOCAL_XMTP_ENV,
                        actual = config.xmtpEnv,
                    )
                } else {
                    CompanionReadiness.Checking
                },
            )
        }
        if (sessionJob?.isActive == true) {
            disconnect()
            connect()
        }
    }

    override suspend fun send(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val group = attachedGroup ?: run {
            _state.update {
                it.copy(sendError = "You're not in the room yet. Join, then send again.")
            }
            return false
        }
        val id = try {
            group.send(clean)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _state.update {
                it.copy(sendError = "Couldn't send that message. Check your connection and try again.")
            }
            return false
        }
        _state.update { it.copy(sendError = null) }
        upsertMessage(
            ShoutboxMessage(
                id = id,
                senderInboxId = selfInboxId,
                senderAddress = walletAddressLower,
                text = clean,
                sentAtMs = System.currentTimeMillis(),
                isMine = true,
            ),
        )
        return true
    }

    private suspend fun runSession() {
        val address = walletSession.address.value?.trim()?.lowercase()
            ?.takeIf { it.isNotEmpty() }
        if (address == null) {
            _state.update { it.copy(status = ShoutboxStatus.NoWallet) }
            return
        }
        walletAddressLower = address
        _state.update { it.copy(status = ShoutboxStatus.Connecting, identityReady = it.identityReady || hasStoredIdentity()) }

        val existing = client
        val xmtpClient = if (existing != null && clientForWallet == address) {
            existing
        } else {
            runCatching { buildOrCreateClient(address) }.getOrElse { error ->
                if (error is CancellationException) throw error
                android.util.Log.e("ShoutboxRepository", "runSession: buildOrCreateClient failed", error)
                _state.update {
                    it.copy(
                        status = ShoutboxStatus.Error(
                            "Couldn't start XMTP for this wallet (${error.message ?: error.javaClass.simpleName}) — reconnect the wallet and try again.",
                        ),
                    )
                }
                return
            }
        }
        client = xmtpClient
        clientForWallet = address
        selfInboxId = xmtpClient.inboxId
        _state.update { it.copy(identityReady = true) }

        // Room selection lives in Settings; switching rooms tears down and
        // re-seats the Gun session for the new roomKey. Paired configs take
        // precedence until cleared so `haven://pair?...` works deterministically.
        settingsRepository.shoutboxRoomUrl.collect { raw ->
            val url = pairedConfig?.roomUrl ?: ShoutboxProtocol.normalizeRoomUrl(raw)
            val same = synchronized(lock) { url == currentRoomUrl }
            if (same) return@collect
            if (synchronized(lock) { currentRoomUrl } != null) {
                runCatching { publishPresence("offline") }
            }
            teardownRoom()
            setupRoom(url)
        }
    }

    private suspend fun buildOrCreateClient(addressLower: String): Client {
        val options = ClientOptions(
            api = ClientOptions.Api(XMTPEnvironment.PRODUCTION, true),
            appContext = context,
            dbEncryptionKey = XmtpDbKeyStore.dbKey(context),
            dbDirectory = XmtpDbKeyStore.dbDirectory(context, addressLower),
        )
        val identity = PublicIdentity(IdentityKind.ETHEREUM, addressLower)
        // Returning identity: build loads the stored inbox without signing.
        // First run: build creates the FFI client + DB, finds the identity is
        // not registered yet, and throws "No signer passed but signer was
        // required" — only THAT failure should fall through to create (which
        // drives the wallet signature via WalletSigningKey). Catching every
        // build failure masked real ones (network, DB key, storage) behind a
        // second attempt whose own failure then read as a signature failure.
        try {
            return Client.build(identity, options)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if ("No signer passed" !in (e.message ?: "")) throw e
            android.util.Log.i("ShoutboxRepository", "no stored XMTP identity — creating via wallet signature")
            return Client.create(WalletSigningKey(walletSession, addressLower), options)
        }
    }

    private suspend fun setupRoom(url: String) {
        val xmtp = client ?: return
        val key = ShoutboxProtocol.roomKeyFor(url)
        val groupsSoul = ShoutboxProtocol.groupsSoul(key)
        val parentSoul = ShoutboxProtocol.presenceParentSoul(key)
        val selfSoul = ShoutboxProtocol.presenceSoul(key, selfInboxId)
        synchronized(lock) {
            currentRoomUrl = url
            roomKey = key
            groupsSoulStr = groupsSoul
            presenceParentStr = parentSoul
            selfPresenceSoul = selfSoul
            peers.clear()
            subscribedChildren.clear()
            lastRecord = null
            activeWindow = null
            memberAddresses.clear()
            creatingGroup = false
        }
        attachedGroup = null
        attachedGroupId = null
        _state.update {
            it.copy(
                status = ShoutboxStatus.WaitingForGroup,
                roomUrl = url,
                messages = emptyList(),
                memberCount = null,
                waitingTimedOut = false,
                readiness = CompanionReadiness.Checking,
            )
        }

        val relayUrl = pairedConfig?.gunRelay ?: ShoutboxProtocol.DEFAULT_GUN_RELAY
        val gunClient = GunClient(relayUrl, scope)
        gun = gunClient
        gunClient.start()
        gunClient.subscribe(groupsSoul)
        gunClient.subscribe(parentSoul)

        relayStateJob = scope.launch {
            gunClient.relayConnected.collect { refreshReadiness() }
        }
        waitingTimeoutJob = scope.launch {
            delay(ShoutboxProtocol.WAITING_GROUP_TIMEOUT_MS)
            if (attachedGroupId == null && _state.value.status is ShoutboxStatus.WaitingForGroup) {
                refreshReadiness(timedOut = true)
                _state.update { it.copy(waitingTimedOut = true) }
            }
        }
        gunCollectJob = scope.launch {
            gunClient.puts.collect { graph -> onGunGraph(graph) }
        }
        heartbeatJob = scope.launch {
            publishPresence("online")
            delay(1_000)
            publishPresence("online")
            delay(2_000)
            publishPresence("online")
            while (true) {
                delay(ShoutboxProtocol.HEARTBEAT_INTERVAL_MS)
                publishPresence("online")
                refreshReadiness()
                evaluateElection()
            }
        }

        // Returning member: a group with this room's name from an earlier
        // session attaches immediately; the Gun window supersedes it when a
        // different winning group exists.
        fallbackJob = scope.launch {
            runCatching { xmtp.conversations.sync() }
            val existing = runCatching { xmtp.conversations.listGroups() }
                .getOrNull()?.firstOrNull { it.name == url }
            if (existing != null && attachedGroupId == null) attach(existing)
        }
    }

    private fun teardownRoom() {
        heartbeatJob?.cancel(); heartbeatJob = null
        gunCollectJob?.cancel(); gunCollectJob = null
        relayStateJob?.cancel(); relayStateJob = null
        waitingTimeoutJob?.cancel(); waitingTimeoutJob = null
        attachJob?.cancel(); attachJob = null
        joinJob?.cancel(); joinJob = null
        fallbackJob?.cancel(); fallbackJob = null
        gun?.close(); gun = null
        synchronized(lock) {
            currentRoomUrl = null
            peers.clear()
            subscribedChildren.clear()
            lastRecord = null
            activeWindow = null
            memberAddresses.clear()
            creatingGroup = false
        }
        attachedGroup = null
        attachedGroupId = null
    }

    private suspend fun publishPresence(status: String) {
        val gunClient = gun ?: return
        if (selfInboxId.isEmpty()) return
        val now = System.currentTimeMillis()
        gunClient.put(
            soul = selfPresenceSoul,
            fields = mapOf(
                "inboxId" to selfInboxId,
                "address" to walletAddressLower,
                "ts" to if (status == "online") now else 0L,
                "status" to status,
            ),
            nowMs = now,
        )
        // Parent relation: gun.js creates this link implicitly; subscribers
        // walking the presence map need it to discover the child soul.
        gunClient.put(
            soul = presenceParentStr,
            fields = mapOf(selfInboxId to GunWire.GunRef(selfPresenceSoul)),
            nowMs = now,
        )
    }

    private fun onGunGraph(graph: Map<String, Map<String, Any?>>) {
        val gunClient = gun ?: return
        for ((soul, fields) in graph) {
            when {
                soul == groupsSoulStr -> onGroupRecord(fields)
                soul == presenceParentStr -> {
                    for (value in fields.values) {
                        val ref = value as? GunWire.GunRef ?: continue
                        val added = synchronized(lock) { subscribedChildren.add(ref.soul) }
                        if (added) gunClient.subscribe(ref.soul)
                    }
                }
                else -> {
                    val inboxId = ShoutboxProtocol.presenceInboxIdOf(soul, roomKey) ?: continue
                    val record = PresenceRecord.parse(inboxId, fields) ?: continue
                    synchronized(lock) { peers[inboxId] = record }
                    refreshReadiness()
                }
            }
        }
    }

    private fun onGroupRecord(fields: Map<String, Any?>) {
        val incoming = GroupWindowRecord.parse(fields, System.currentTimeMillis()) ?: return
        var joinedGroupId: String? = null
        var needsElection = false
        synchronized(lock) {
            val last = lastRecord
            lastRecord = when {
                last == null -> incoming
                incoming.epoch != last.epoch ->
                    if (incoming.epoch > last.epoch) incoming else last
                incoming.groupId < last.groupId -> incoming
                else -> last
            }
            if (incoming.isExpired(System.currentTimeMillis())) {
                if (activeWindow?.groupId == incoming.groupId) activeWindow = null
                needsElection = activeWindow == null
            } else {
                val current = activeWindow
                val candidate = current?.let { GroupWindowRecord.winner(it, incoming) } ?: incoming
                if (candidate.groupId != current?.groupId || candidate.epoch != current?.epoch) {
                    activeWindow = candidate
                    joinedGroupId = candidate.groupId
                }
            }
        }
        joinedGroupId?.let { groupId ->
            joinJob?.cancel()
            joinJob = scope.launch { joinPoll(groupId) }
        }
        if (needsElection) {
            scope.launch { evaluateElection() }
        }
    }

    private suspend fun evaluateElection() {
        val snapshot: Triple<Boolean, Boolean, String?> = synchronized(lock) {
            val now = System.currentTimeMillis()
            val hasWindow = activeWindow?.let { !it.isExpired(now) } == true
            Triple(hasWindow, creatingGroup, null as String?)
        }
        if (snapshot.first || snapshot.second) return
        // The Gun record is the source of truth only once the relay has
        // acked a put (desktop relayConnected gate) — never campaign blind.
        if (gun?.relayConnected?.value != true) return

        val now = System.currentTimeMillis()
        val onlineIds: List<String>
        val creatorRecord: GroupWindowRecord?
        synchronized(lock) {
            onlineIds = peers.values
                .filter { it.isOnlineAt(now) }
                .map { it.inboxId } + selfInboxId
            creatorRecord = lastRecord
        }
        if (computeLeaderInboxId(onlineIds, creatorRecord, selfInboxId) != selfInboxId) return

        synchronized(lock) {
            if (creatingGroup) return
            creatingGroup = true
        }
        try {
            createGroup()
        } finally {
            synchronized(lock) { creatingGroup = false }
        }
    }

    private suspend fun createGroup() {
        val xmtp = client ?: return
        val gunClient = gun ?: return
        val roomUrl = synchronized(lock) { currentRoomUrl } ?: return
        val epoch = synchronized(lock) { (lastRecord?.epoch ?: 0L) + 1L }

        val now = System.currentTimeMillis()
        val peerAddresses = synchronized(lock) {
            peers.values
                .filter { it.isOnlineAt(now) }
                .mapNotNull { it.address }
                .filter { it != walletAddressLower }
        }
        val candidates = (knownAgentAddresses() + peerAddresses)
            .map { it.lowercase() }
            .distinct()
            .filter { it != walletAddressLower }
        val identities = candidates.map { PublicIdentity(IdentityKind.ETHEREUM, it) }
        val canMessage = runCatching { xmtp.canMessage(identities) }.getOrNull()
        val memberIdentities = identities.filter { identity ->
            canMessage == null ||
                canMessage[identity.identifier] == true ||
                canMessage[identity.identifier.lowercase()] == true
        }

        val group = xmtp.conversations.newGroupWithIdentities(
            memberIdentities,
            GroupPermissionPreconfiguration.ALL_MEMBERS,
            roomUrl,
        )
        val record = GroupWindowRecord(
            groupId = group.id,
            epoch = epoch,
            createdBy = selfInboxId,
            createdAt = now,
            expiresAt = now + ShoutboxProtocol.WINDOW_MINUTES * 60_000L,
            windowMinutes = ShoutboxProtocol.WINDOW_MINUTES,
        )
        synchronized(lock) {
            lastRecord = record
            activeWindow = record
        }
        gunClient.put(groupsSoulStr, recordFields(record), now)
        attach(group)
    }

    private fun recordFields(record: GroupWindowRecord): Map<String, Any?> = mapOf(
        "groupId" to record.groupId,
        "epoch" to record.epoch,
        "createdBy" to record.createdBy,
        "createdAt" to record.createdAt,
        "expiresAt" to record.expiresAt,
        "windowMinutes" to record.windowMinutes,
    )

    private suspend fun joinPoll(groupId: String) {
        val xmtp = client ?: return
        repeat(10) {
            val superseded = synchronized(lock) {
                val current = activeWindow
                current != null && current.groupId != groupId
            }
            if (superseded) return
            runCatching { xmtp.conversations.sync() }
            val group = runCatching { xmtp.conversations.findGroup(groupId) }.getOrNull()
            if (group != null) {
                attach(group)
                return
            }
            delay(ShoutboxProtocol.JOIN_POLL_INTERVAL_MS)
        }
        // Bounded failure: never strand the user silently at WaitingForGroup.
        if (attachedGroupId == null) {
            refreshReadiness(timedOut = true)
            _state.update {
                it.copy(
                    waitingTimedOut = true,
                    status = ShoutboxStatus.Error(
                        "Timed out waiting to join the room group. Check that the relay and OpenFileBot agent are online, then retry.",
                    ),
                )
            }
        }
    }

    private fun refreshReadiness(timedOut: Boolean = _state.value.waitingTimedOut) {
        val pairedEnv = pairedConfig?.xmtpEnv
        if (pairedEnv != null && !pairedEnv.equals(ShoutboxProtocol.LOCAL_XMTP_ENV, ignoreCase = true)) {
            _state.update {
                it.copy(
                    readiness = CompanionReadiness.EnvMismatch(
                        expected = ShoutboxProtocol.LOCAL_XMTP_ENV,
                        actual = pairedEnv,
                    ),
                )
            }
            return
        }
        val relayUp = gun?.relayConnected?.value == true
        if (!relayUp) {
            _state.update {
                it.copy(
                    readiness = if (timedOut) CompanionReadiness.RelayOffline else CompanionReadiness.Checking,
                )
            }
            return
        }
        val now = System.currentTimeMillis()
        val agentAddrs = knownAgentAddresses()
        val onlineAgent = synchronized(lock) {
            peers.values
                .filter { it.isOnlineAt(now) }
                .firstOrNull { record ->
                    record.address?.lowercase() in agentAddrs || record.protocolVersion != null
                }
        }
        val next = when {
            onlineAgent == null -> CompanionReadiness.AgentNotSeen
            onlineAgent.xmtpEnv != null && !onlineAgent.xmtpEnv.equals(ShoutboxProtocol.LOCAL_XMTP_ENV, ignoreCase = true) ->
                CompanionReadiness.EnvMismatch(
                    expected = ShoutboxProtocol.LOCAL_XMTP_ENV,
                    actual = onlineAgent.xmtpEnv,
                )
            onlineAgent.protocolVersion != null && onlineAgent.protocolVersion != ShoutboxProtocol.COMPANION_PROTOCOL_VERSION ->
                CompanionReadiness.VersionMismatch(
                    expected = ShoutboxProtocol.COMPANION_PROTOCOL_VERSION,
                    actual = onlineAgent.protocolVersion,
                )
            else -> CompanionReadiness.Live(
                agentAddress = onlineAgent.address,
                protocolVersion = onlineAgent.protocolVersion,
            )
        }
        _state.update { it.copy(readiness = next) }
    }

    private fun attach(group: Group) {
        if (attachedGroupId == group.id && attachJob?.isActive == true) return
        attachJob?.cancel()
        attachedGroup = group
        attachedGroupId = group.id
        attachJob = scope.launch {
            runCatching { group.sync() }
            delay(900)
            runCatching { group.publishMessages() }
            runCatching { group.sync() }
            refreshMembers(group)

            waitingTimeoutJob?.cancel(); waitingTimeoutJob = null
            _state.update {
                it.copy(status = ShoutboxStatus.Joined(group.id), messages = emptyList(), waitingTimedOut = false)
            }

            // Live stream first, history catch-up merged after it settles
            // (the desktop's attach order; dedupe is by message id).
            val streamJob = launch {
                group.streamMessages().collect { message ->
                    upsertFromDecoded(group, message)
                }
            }
            delay(1_400)
            runCatching {
                group.messages(
                    limit = 50,
                    direction = DecodedMessage.SortDirection.ASCENDING,
                )
            }.getOrNull()?.forEach { upsertFromDecoded(group, it) }
            streamJob.join()
        }
    }

    private suspend fun refreshMembers(group: Group) {
        val members = runCatching { group.members() }.getOrNull() ?: return
        _state.update { it.copy(memberCount = members.size) }
        synchronized(lock) {
            for (member in members) {
                val address = member.identities
                    .firstOrNull { it.kind == IdentityKind.ETHEREUM }
                    ?.identifier
                    ?.lowercase()
                if (!address.isNullOrEmpty()) memberAddresses[member.inboxId] = address
            }
        }
    }

    private suspend fun upsertFromDecoded(group: Group, message: DecodedMessage) {
        val text = runCatching { message.content<String>() }.getOrNull() ?: return
        var senderAddress = synchronized(lock) { memberAddresses[message.senderInboxId] }
        if (senderAddress == null) {
            refreshMembers(group)
            senderAddress = synchronized(lock) { memberAddresses[message.senderInboxId] }
        }
        upsertMessage(
            ShoutboxMessage(
                id = message.id,
                senderInboxId = message.senderInboxId,
                senderAddress = senderAddress,
                text = text,
                sentAtMs = message.sentAt.time,
                isMine = message.senderInboxId == selfInboxId,
                isAgent = senderAddress?.lowercase() in knownAgentAddresses(),
                feed = HavenFeedCodec.parseFeedReply(text),
            ),
        )
    }

    private fun upsertMessage(message: ShoutboxMessage) {
        _state.update { current ->
            val merged = current.messages.associateBy { it.id } + (message.id to message)
            val sorted = merged.values
                .sortedWith(compareBy<ShoutboxMessage> { it.sentAtMs }.thenBy { it.id })
                .takeLast(200)
            current.copy(messages = sorted)
        }
    }
}
