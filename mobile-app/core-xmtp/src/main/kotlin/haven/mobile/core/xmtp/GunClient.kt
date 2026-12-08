package haven.mobile.core.xmtp

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * A minimal GunDB relay client over one websocket: subscribe (`get`), write
 * (`put`), and stream graph pushes. Reconnects with backoff and replays the
 * subscription set on every (re)connect — the relay keeps no server-side
 * subscription state for us across connections.
 *
 * [relayConnected] mirrors the desktop's flag: latched true once a put ack
 * arrives without error. It is the gate for "the Gun record is the source of
 * truth" decisions (group creation/reuse fallbacks).
 *
 * One collector is expected on [puts] (the repository session owns it).
 */
class GunClient(
    relayUrl: String,
    private val scope: CoroutineScope,
) {
    private val wsUrl: String = ShoutboxProtocol.relayWebSocketUrl(relayUrl)
    private val http = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS)
        .build()

    private val putsChannel = Channel<Map<String, Map<String, Any?>>>(Channel.UNLIMITED)

    /** Graph pushes from the relay: soul → node fields. */
    val puts: Flow<Map<String, Map<String, Any?>>> = putsChannel.receiveAsFlow()

    private val _relayConnected = MutableStateFlow(false)
    val relayConnected: StateFlow<Boolean> = _relayConnected.asStateFlow()

    private val subscriptions = LinkedHashSet<String>()
    private val pendingAcks = ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<Boolean>>()

    @Volatile
    private var socket: WebSocket? = null

    private var job: Job? = null

    fun start() {
        if (job?.isActive == true) return
        job = scope.launch { connectLoop() }
    }

    /** Subscribes to [soul] now (if connected) and on every reconnect. */
    fun subscribe(soul: String) {
        val added = synchronized(subscriptions) { subscriptions.add(soul) }
        if (added) socket?.send(GunWire.getFrame(soul))
    }

    /**
     * Writes one node; true when the relay acks it ok within [timeoutMs].
     * Fire-and-forget callers can ignore the result (presence heartbeats do,
     * except they rely on the ack to latch [relayConnected] internally).
     */
    suspend fun put(
        soul: String,
        fields: Map<String, Any?>,
        nowMs: Long = System.currentTimeMillis(),
        timeoutMs: Long = 5_000L,
    ): Boolean {
        val ws = socket ?: return false
        val id = GunWire.newId()
        val ack = kotlinx.coroutines.CompletableDeferred<Boolean>()
        pendingAcks[id] = ack
        try {
            if (!ws.send(GunWire.putFrame(soul, fields, nowMs, id))) return false
            return withTimeoutOrNull(timeoutMs) { ack.await() } ?: false
        } finally {
            pendingAcks.remove(id)
        }
    }

    fun close() {
        job?.cancel()
        job = null
        socket?.cancel()
        socket = null
        http.dispatcher.executorService.shutdown()
        http.connectionPool.evictAll()
    }

    private sealed interface WsEvent {
        data object Open : WsEvent
        data object Failed : WsEvent
    }

    private suspend fun connectLoop() {
        var backoffMs = 1_000L
        while (scope.isActive) {
            val events = Channel<WsEvent>(Channel.UNLIMITED)
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    events.trySend(WsEvent.Open)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    handleFrame(text)
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    events.trySend(WsEvent.Failed)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    events.trySend(WsEvent.Failed)
                }
            }
            val ws = http.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
            socket = ws
            try {
                val first = events.receive()
                if (first == WsEvent.Open) {
                    backoffMs = 1_000L
                    synchronized(subscriptions) { subscriptions.toList() }
                        .forEach { ws.send(GunWire.getFrame(it)) }
                    events.receive() // wait for failure/close
                }
            } catch (_: Exception) {
                // scope cancelled or channel closed: loop condition decides.
            } finally {
                if (socket === ws) socket = null
                ws.cancel()
            }
            if (!scope.isActive) break
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
        }
    }

    private fun handleFrame(text: String) {
        for (frame in GunWire.parseFrame(text)) {
            when (frame) {
                is GunWire.Frame.Put -> putsChannel.trySend(frame.graph)
                is GunWire.Frame.Ack -> {
                    if (frame.ok) _relayConnected.value = true
                    pendingAcks.remove(frame.id)?.complete(frame.ok)
                }
                GunWire.Frame.Other -> Unit
            }
        }
    }
}
