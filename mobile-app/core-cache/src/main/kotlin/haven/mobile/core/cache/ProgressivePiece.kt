package haven.mobile.core.cache

import cloud.filecoin.foc.cache.PieceRef
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.min

/**
 * One byte range of a piece, fetched on demand over HTTP `Range`.
 *
 * [downloadRange] must deliver the requested bytes through [sink] as they arrive (each call
 * carries its absolute file offset), and return the piece's total byte size when the response
 * reveals it (`Content-Range` on a 206, `Content-Length` on a 200). A 200 answer is only valid
 * for a range starting at 0: it is the whole body, streamed through [sink] in order.
 */
interface RangeTransport {
    @Throws(IOException::class)
    fun downloadRange(offset: Long, length: Long, sink: (bytes: ByteArray, atOffset: Long) -> Unit): Long?

    /** Cheap size probe (a 1-byte range request); null when no endpoint will say. */
    fun probeTotalBytes(): Long? = runCatching { downloadRange(0, 1) { _, _ -> } }.getOrNull()
}

/**
 * A piece file that is playable while it is still downloading — the Netflix shape:
 *
 *  - [startPrefetch] walks the file sequentially in [chunkBytes] steps, so the bytes the
 *    player needs next are usually already on disk;
 *  - [readAt] never waits for the whole file: a missing range is fetched immediately, on the
 *    caller's thread, at the requested offset (a seek fetches the seek target first), and
 *    bytes arriving through any in-flight download are visible to waiters as they land.
 *
 * Bytes are kept in [file] at their absolute offsets (sparse until filled). [intervals]
 * records what is actually on disk; nothing outside an interval is ever handed out.
 */
class ProgressivePieceFile(
    val file: File,
    private val transport: RangeTransport,
    private val chunkBytes: Int = DEFAULT_CHUNK_BYTES,
) : PieceByteSource {

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val raf = RandomAccessFile(file, "rw")
    private val intervals = mutableListOf<LongRange>() // sorted, disjoint, guarded by lock
    private val inFlight = mutableListOf<LongRange>() // guarded by lock
    private var closed = false

    @Volatile
    override var totalBytes: Long? = null
        private set

    @Volatile
    var failure: IOException? = null
        private set

    /** Bytes actually on disk so far. */
    val downloadedBytes: Long get() = lock.withLock { intervals.sumOf { it.last - it.first + 1 } }

    val isComplete: Boolean
        get() {
            val total = totalBytes ?: return false
            return lock.withLock { total == 0L || (intervals.size == 1 && intervals[0] == 0L until total) }
        }

    /** Learns the total size (one 1-byte range fetch) if no download has revealed it yet. */
    override fun awaitTotalBytes(): Long {
        totalBytes?.let { return it }
        readAt(0, 1)
        return totalBytes ?: throw IOException("Piece endpoint did not report a total size for ${file.name}")
    }

    /**
     * Sequential background download from byte 0, skipping ranges already present. Runs until
     * the file is complete, the scope is cancelled, or a download fails (recorded in [failure];
     * a later [readAt] retries on demand). Safe to call more than once.
     */
    fun startPrefetch(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        var next = 0L
        while (isActive && !closed) {
            val total = totalBytes
            if (total != null && next >= total) break
            val missing = lock.withLock { firstMissing(next, chunkBytes.toLong()) }
            if (missing == null) {
                if (total == null) {
                    // Nothing missing near `next` but the end is unknown: probe via a read.
                    runCatching { readAt(next, 1) }
                }
                next += chunkBytes
                continue
            }
            next = missing.first
            runCatching { ensureRange(missing.first, (missing.last - missing.first + 1).toInt()) }
                .onFailure { if (it is IOException) return@launch }
            next = missing.last + 1
        }
    }

    /**
     * Blocking read of [length] bytes at [offset]. Fetches exactly the missing sub-ranges
     * (waiting for an in-flight download covering them when there is one) and returns only
     * once every byte is on disk.
     */
    override fun readAt(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length >= 0) { "negative range $offset/$length" }
        if (length == 0) return ByteArray(0)
        ensureRange(offset, length)
        // The total may only have been learned by the fetch above; never read past it.
        val effective = totalBytes?.let { minOf(length.toLong(), (it - offset).coerceAtLeast(0)) } ?: length.toLong()
        if (effective <= 0) return ByteArray(0)
        val out = ByteArray(effective.toInt())
        synchronized(raf) {
            raf.seek(offset)
            raf.readFully(out)
        }
        return out
    }

    private fun ensureRange(offset: Long, length: Int) {
        var remaining = length
        var pos = offset
        while (remaining > 0) {
            totalBytes?.let { total ->
                // Ranges past the end can never be filled; clamp instead of refetching.
                val clamped = minOf(remaining.toLong(), (total - pos).coerceAtLeast(0)).toInt()
                if (clamped <= 0) return
                remaining = clamped
            }
            val step = lock.withLock {
                checkOpen()
                failure?.let {
                    // A previous on-demand failure must not poison later reads forever;
                    // only the prefetch records it. Clear and retry once per call site:
                    // if a range is still missing below we re-download it ourselves.
                    failure = null
                }
                val missing = firstMissingLocked(pos, min(remaining, chunkBytes).toLong())
                when {
                    missing == null -> {
                        val covered = coveredLengthLocked(pos, remaining.toLong())
                        if (covered > 0) Step.Advance(covered.toInt()) else Step.Wait
                    }
                    overlapsInFlightLocked(missing) -> Step.Wait
                    else -> {
                        val want = LongRange(missing.first, missing.last)
                        inFlight += want
                        Step.Fetch(want)
                    }
                }
            }
            when (step) {
                is Step.Advance -> { pos += step.bytes; remaining -= step.bytes }
                Step.Wait -> lock.withLock { changed.await(READ_WAIT_MS, TimeUnit.MILLISECONDS); checkOpen() }
                is Step.Fetch -> fetchAndStore(step.range)
            }
        }
    }

    private sealed interface Step {
        data class Advance(val bytes: Int) : Step
        data class Fetch(val range: LongRange) : Step
        data object Wait : Step
    }

    private fun fetchAndStore(range: LongRange) {
        // Tentative coverage only: bytes are written to the sparse file but NOT published
        // as intervals until the transport returns success AND coverage validates the
        // full requested range. A short/failed transfer therefore cannot poison the cache
        // with a partial interval that later reads mistake for present bytes.
        val tentative = mutableListOf<LongRange>()
        try {
            val learned = transport.downloadRange(
                range.first,
                range.last - range.first + 1,
            ) { bytes, atOffset ->
                if (bytes.isEmpty()) return@downloadRange
                synchronized(raf) { raf.seek(atOffset); raf.write(bytes) }
                synchronized(tentative) { tentative += atOffset..(atOffset + bytes.size - 1) }
            }
            val covered = synchronized(tentative) { coversFully(tentative, range) }
            if (!covered) throw IOException("Incomplete range ${range.first}-${range.last} for ${file.name}: coverage missing")
            lock.withLock {
                if (learned != null) totalBytes = learned
                // Re-clamp to learned total if present (200-whole-body may overrun range).
                tentative.forEach { addIntervalLocked(it.first, it.last) }
                changed.signalAll()
            }
        } catch (e: IOException) {
            // Partial bytes are on disk but unpublished; explicitly drop any tentative interval.
            lock.withLock { synchronized(tentative) { tentative.forEach { removeIntervalLocked(it.first, it.last) } }; failure = e; changed.signalAll() }
            throw e
        } finally {
            lock.withLock { inFlight.remove(range); changed.signalAll() }
        }
    }

    private fun coversFully(parts: List<LongRange>, want: LongRange): Boolean {
        var cursor = want.first
        for (iv in parts.sortedBy { it.first }) {
            if (iv.last < cursor) continue
            if (iv.first > cursor) return false
            cursor = maxOf(cursor, iv.last + 1)
            if (cursor > want.last) return true
        }
        return cursor > want.last
    }

    // -- interval bookkeeping (call with lock held) --

    private fun firstMissingLocked(from: Long, length: Long): LongRange? {
        var cursor = from
        val end = from + length - 1
        for (iv in intervals) {
            if (iv.last < cursor) continue
            if (iv.first > cursor) return LongRange(cursor, min(iv.first - 1, end))
            cursor = maxOf(cursor, iv.last + 1)
            if (cursor > end) return null
        }
        return if (cursor <= end) LongRange(cursor, end) else null
    }

    private fun firstMissing(from: Long, length: Long): LongRange? = firstMissingLocked(from, length)

    private fun coveredLengthLocked(from: Long, length: Long): Long {
        val end = from + length - 1
        for (iv in intervals) {
            if (iv.first <= from && from <= iv.last) return min(iv.last, end) - from + 1
        }
        return 0
    }

    private fun overlapsInFlightLocked(range: LongRange): Boolean =
        inFlight.any { it.first <= range.last && range.first <= it.last }

    private fun addIntervalLocked(first: Long, last: Long) {
        if (last < first) return
        var f = first
        var l = last
        val merged = mutableListOf<LongRange>()
        for (iv in intervals) {
            when {
                iv.last < f - 1 -> merged += iv
                iv.first > l + 1 -> merged += iv
                else -> { f = min(f, iv.first); l = maxOf(l, iv.last) }
            }
        }
        merged += LongRange(f, l)
        merged.sortBy { it.first }
        intervals.clear()
        intervals.addAll(merged)
    }

    /** Removes [first]..[last] from published intervals (splitting overlaps). Lock held. */
    private fun removeIntervalLocked(first: Long, last: Long) {
        if (last < first || intervals.isEmpty()) return
        val kept = mutableListOf<LongRange>()
        for (iv in intervals) {
            when {
                iv.last < first || iv.first > last -> kept += iv
                iv.first < first -> kept += iv.first..(first - 1)
            }
            if (iv.last > last && iv.first <= last) kept += (last + 1)..iv.last
        }
        intervals.clear(); intervals.addAll(kept.sortedBy { it.first })
    }

    private fun checkOpen() {
        if (closed) throw IOException("Progressive piece ${file.name} is closed")
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            changed.signalAll()
        }
        synchronized(raf) { runCatching { raf.close() } }
    }

    companion object {
        const val DEFAULT_CHUNK_BYTES = 512 * 1024
        private const val READ_WAIT_MS = 5_000L
    }
}

/** [RangeTransport] over the piece's HTTP endpoints, tried in order per range. */
class HttpRangeTransport(
    private val urls: List<String>,
    private val client: OkHttpClient = sharedClient,
) : RangeTransport {

    override fun downloadRange(
        offset: Long,
        length: Long,
        sink: (bytes: ByteArray, atOffset: Long) -> Unit,
    ): Long? {
        require(urls.isNotEmpty()) { "no endpoints" }
        var lastError: IOException? = null
        for (url in urls) {
            // 2 attempts per URL (1 retry) for transient 429/503/IO; IllegalArgumentException
            // from a malformed URL is per-URL fatal, not retried and not fatal to other URLs.
            for (attempt in 0..1) {
                try {
                    return downloadFrom(url, offset, length, sink, attempt)
                } catch (e: IllegalArgumentException) {
                    lastError = IOException("Bad URL $url: ${e.message}", e); break
                } catch (e: HttpStatusException) {
                    lastError = IOException("HTTP ${e.code} from $url for range $offset/$length", e)
                    if (attempt == 1 || e.code !in RETRYABLE) break
                    sleepBeforeRetry(e.retryAfterMs, attempt)
                } catch (e: IOException) {
                    lastError = e
                    if (attempt == 1) break
                    sleepBeforeRetry(null, attempt)
                }
            }
        }
        throw lastError ?: IOException("No endpoint could serve range $offset/$length")
    }

    private class HttpStatusException(val code: Int, val retryAfterMs: Long?) : IOException("HTTP $code")

    private fun sleepBeforeRetry(retryAfterMs: Long?, attempt: Int) {
        val backoff = minOf(5_000L, 250L shl attempt)
        val delayMs = retryAfterMs?.coerceIn(backoff, 10_000L) ?: backoff
        try { Thread.sleep(delayMs) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw IOException("range fetch interrupted", e) }
    }

    private fun downloadFrom(
        url: String,
        offset: Long,
        length: Long,
        sink: (ByteArray, Long) -> Unit,
        attempt: Int = 0,
    ): Long? {
        val request = Request.Builder()
            .url(url)
            .header("Accept-Encoding", "identity")
            .header("Range", "bytes=$offset-${offset + length - 1}")
            .get()
            .build()
        client.newCall(request).execute().use { response ->
            val body = response.body ?: throw IOException("Empty body from $url")
            when (response.code) {
                206 -> {
                    val total = response.header("Content-Range")
                        ?.substringAfterLast('/', "")
                        ?.toLongOrNull()
                    val buffer = ByteArray(64 * 1024)
                    var at = offset
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            sink(buffer.copyOf(n), at)
                            at += n
                        }
                    }
                    if (at != offset + length) {
                        throw IOException("Short range body from $url: got ${at - offset} of $length")
                    }
                    return total
                }
                200 -> {
                    if (offset != 0L) throw IOException("$url ignored the Range header")
                    val total = body.contentLength().takeIf { it >= 0 }
                    val buffer = ByteArray(64 * 1024)
                    var at = 0L
                    body.byteStream().use { input ->
                        while (true) {
                            val n = input.read(buffer)
                            if (n <= 0) break
                            sink(buffer.copyOf(n), at)
                            at += n
                        }
                    }
                    if (total != null && at != total) {
                        throw IOException("Short body from $url: got $at of $total")
                    }
                    return total ?: at
                }
                else -> throw HttpStatusException(response.code, response.header("Retry-After")?.toLongOrNull()?.let { minOf(it, 10L) * 1_000L })
            }
        }
    }

    companion object {
        private val RETRYABLE = setOf(429, 503)
        private val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .callTimeout(120, TimeUnit.SECONDS)
            .build()
    }
}

/**
 * The piece's directly addressable HTTP endpoints, mirroring `foc-cache`'s own URL building
 * (`{serviceUrl}/piece/{cid}`, the FilBeam URL, and `/ipfs/{root}?format=raw` on providers and
 * trustless gateways). Empty when the piece can only be found through foc's on-chain provider
 * discovery — those pieces keep the whole-piece path.
 */
object ProgressiveEndpoints {
    fun urlsFor(ref: PieceRef): List<String> {
        val out = LinkedHashSet<String>()
        val unixFsRoot = ref.unixFsRoot
        if (ref.ipfsIndexed && unixFsRoot != null) {
            for (base in ref.providerServiceUrls) out += ipfsUrl(base, unixFsRoot)
            for (gateway in ref.trustlessGateways) out += ipfsUrl(gateway, unixFsRoot)
            return out.toList()
        }
        for (base in ref.providerServiceUrls) out += pieceUrl(base, ref.pieceCid)
        ref.filBeamUrl?.let { out += it } // metered CDN last, as in foc-cache
        return out.toList()
    }

    private fun enc(segment: String): String =
        java.net.URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    /** Path-only base: drop any query/fragment so appending a path cannot corrupt it. */
    private fun basePath(base: String): String =
        base.substringBefore('?').substringBefore('#').trimEnd('/')

    private fun pieceUrl(base: String, pieceCid: String): String {
        val b = basePath(base).removeSuffix("/piece")
        return try { b + "/piece/" + enc(pieceCid) } catch (e: IllegalArgumentException) { b + "/piece/" }
    }

    private fun ipfsUrl(base: String, cid: String): String {
        // Avoid double /ipfs if the provider base already ends with it.
        val b = basePath(base).removeSuffix("/ipfs")
        return try { b + "/ipfs/" + enc(cid) + "?format=raw" } catch (e: IllegalArgumentException) { b + "/ipfs/?format=raw" }
    }
}

/** A progressive download in progress, handed from the cache layer to the player. */
class ProgressivePieceHandle(
    val piece: ProgressivePieceFile,
    /** The backing file; complete (every byte present) only once [ProgressivePieceFile.isComplete]. */
    val file: File,
) : Closeable {
    override fun close() = piece.close()
}
