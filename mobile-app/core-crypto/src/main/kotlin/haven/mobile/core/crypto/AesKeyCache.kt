package haven.mobile.core.crypto

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AesKeyCache(
    private val capacity: Int = 256,
    private val persistentStore: PersistentAesKeyStore? = null,
) {
    private val cache = LinkedHashMap<String, ByteArray>(capacity, 0.75f, true)
    private val mutex = Mutex()
    @Volatile private var loaded = false

    /** Caller holds [mutex]. Loads the durable copy once per process. */
    private fun ensureLoadedLocked() {
        if (loaded) return
        loaded = true
        val store = persistentStore ?: return
        runCatching { store.load() }.getOrDefault(emptyMap()).forEach { (k, v) -> cache[k] = v.copyOf() }
    }

    /** Caller holds [mutex]. */
    private fun persistLocked() {
        runCatching { persistentStore?.save(cache.mapValues { it.value.copyOf() }) }
    }

    fun put(pieceCid: String, key: ByteArray) {
        runBlocking {
            mutex.withLock {
                ensureLoadedLocked()
                if (cache.size >= capacity) {
                    val eldest = cache.entries.first()
                    zeroize(eldest.value)
                    cache.remove(eldest.key)
                }
                cache[pieceCid] = key.copyOf()
                persistLocked()
            }
        }
    }

    fun get(pieceCid: String): ByteArray? {
        return runBlocking {
            mutex.withLock {
                ensureLoadedLocked()
                cache[pieceCid]?.copyOf()
            }
        }
    }

    suspend fun getSuspend(pieceCid: String): ByteArray? {
        return mutex.withLock { ensureLoadedLocked(); cache[pieceCid]?.copyOf() }
    }

    suspend fun putSuspend(pieceCid: String, key: ByteArray) {
        mutex.withLock {
            ensureLoadedLocked()
            if (cache.size >= capacity) {
                val eldest = cache.entries.first()
                zeroize(eldest.value)
                cache.remove(eldest.key)
            }
            cache[pieceCid] = key.copyOf()
            persistLocked()
        }
    }

    fun clearAll() {
        runBlocking {
            mutex.withLock {
                ensureLoadedLocked()
                for (entry in cache.entries) {
                    zeroize(entry.value)
                }
                cache.clear()
                persistLocked()
            }
        }
    }

    /**
     * Drops only [walletAddress]'s keys. Wallet-scoped keys are stored as
     * `<walletLower>:<rest>`; unprefixed entries (canister verification keys)
     * are identity-independent and survive.
     */
    suspend fun clearForWallet(walletAddress: String) {
        val prefix = walletAddress.trim().lowercase() + ":"
        mutex.withLock {
            ensureLoadedLocked()
            val doomed = cache.keys.filter { it.startsWith(prefix) }
            doomed.forEach { key -> cache.remove(key)?.let { zeroize(it) } }
            if (doomed.isNotEmpty()) persistLocked()
        }
    }

    suspend fun clearAllSuspend() {
        mutex.withLock {
            ensureLoadedLocked()
            for (entry in cache.entries) {
                zeroize(entry.value)
            }
            cache.clear()
            persistLocked()
        }
    }

    private fun zeroize(bytes: ByteArray) {
        for (i in bytes.indices) {
            bytes[i] = 0
        }
    }
}
