package haven.mobile.core.cache

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Random-access byte source over a piece, however its bytes are arriving: range fetches
 * ([ProgressivePieceFile]) or a sequential fanout stream ([StreamedPieceFile]).
 * [readAt] blocks until the requested bytes have arrived (or the source is known to be
 * complete, in which case reads clamp to [totalBytes]).
 */
interface PieceByteSource : Closeable {
    /** Total piece size once known; null while the end has not been seen yet. */
    val totalBytes: Long?

    @Throws(IOException::class)
    fun readAt(offset: Long, length: Int): ByteArray

    /** Blocks until the total size is known (the stream completed, or a fetch revealed it). */
    @Throws(IOException::class)
    fun awaitTotalBytes(): Long
}

/**
 * A piece file whose bytes arrive sequentially from foc-cache's fanout stream
 * (`HavenCache.stream`): the multi-provider, hedged retrieval writes the piece in order
 * via [append], and readers play from the prefix that has landed so far.
 *
 * Unlike [ProgressivePieceFile] there is no random access to the network — a read past
 * the downloaded frontier waits for the stream to get there — but retrieval itself is
 * exactly the package's fanout: fastest source wins, failures fail over inside foc.
 */
class StreamedPieceFile(val file: File) : PieceByteSource {

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val raf = RandomAccessFile(file, "rw")

    private var available = 0L // bytes appended so far, contiguous from 0; guarded by lock
    private var completed = false // guarded by lock
    private var closed = false // guarded by lock
    private var failure: IOException? = null // guarded by lock

    override val totalBytes: Long?
        get() = lock.withLock { if (completed) available else null }

    /** Bytes actually on disk so far. */
    val downloadedBytes: Long get() = lock.withLock { available }

    val isComplete: Boolean get() = lock.withLock { completed }

    /** Appends the next sequential chunk from the fanout stream. Single writer only. */
    fun append(bytes: ByteArray) {
        if (bytes.isEmpty()) return
        synchronized(raf) {
            lock.withLock { checkOpenLocked(); check(!completed) { "append after complete" } }
            raf.seek(available)
            raf.write(bytes)
        }
        lock.withLock {
            available += bytes.size
            changed.signalAll()
        }
    }

    /** Marks the stream finished: [totalBytes] is now known and reads clamp to it. */
    fun complete() {
        lock.withLock {
            if (closed) return
            completed = true
            changed.signalAll()
        }
    }

    /** Marks the stream failed: waiting readers that cannot be satisfied throw [error]. */
    fun fail(error: IOException) {
        lock.withLock {
            if (closed || completed) return
            failure = error
            changed.signalAll()
        }
    }

    override fun readAt(offset: Long, length: Int): ByteArray {
        require(offset >= 0 && length >= 0) { "negative range $offset/$length" }
        if (length == 0) return ByteArray(0)
        val effective = lock.withLock {
            while (available < offset + length && !completed && failure == null) {
                checkOpenLocked()
                changed.await()
            }
            checkOpenLocked()
            val avail = (available - offset).coerceAtLeast(0)
            // A failed stream can never satisfy this read; a completed one clamps to EOF.
            if (avail < length) failure?.let { throw it }
            minOf(length.toLong(), avail).toInt()
        }
        if (effective <= 0) return ByteArray(0)
        val out = ByteArray(effective)
        synchronized(raf) {
            raf.seek(offset)
            raf.readFully(out)
        }
        return out
    }

    override fun awaitTotalBytes(): Long = lock.withLock {
        while (!completed) {
            checkOpenLocked()
            failure?.let { throw it }
            changed.await()
        }
        available
    }

    private fun checkOpenLocked() {
        if (closed) throw IOException("Streamed piece ${file.name} is closed")
    }

    override fun close() {
        lock.withLock {
            if (closed) return
            closed = true
            changed.signalAll()
        }
        synchronized(raf) { runCatching { raf.close() } }
    }
}

/** A fanout stream in progress, handed from the cache layer to the player. */
class StreamedPieceHandle(
    val piece: StreamedPieceFile,
    /** The backing file; complete only once [StreamedPieceFile.isComplete]. */
    val file: File,
) : Closeable {
    override fun close() = piece.close()
}
