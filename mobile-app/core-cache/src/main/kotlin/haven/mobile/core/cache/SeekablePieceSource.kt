package haven.mobile.core.cache

import cloud.filecoin.foc.cache.SeekablePiece
import java.io.IOException

/** Optional [PieceByteSource] capability: notified once the whole piece verifies and installs. */
interface VerifiedCompletionSource {
    val isComplete: Boolean

    /** Invokes [listener] at most once on verified completion; immediately if already complete. */
    fun onVerifiedComplete(listener: () -> Unit): AutoCloseable
}

/**
 * [PieceByteSource] over foc-cache 0.8.0's seekable piece: every [readAt] demand-prioritizes
 * its blocks in the shared multi-provider transfer, so a media extractor seeking to a
 * trailing container index fetches that range first instead of waiting for the whole piece.
 */
class SeekablePieceSource(
    private val seekable: SeekablePiece,
) : PieceByteSource, VerifiedCompletionSource {

    override val totalBytes: Long? get() = seekable.totalBytes

    override val isComplete: Boolean get() = seekable.isComplete

    /** Bytes committed so far across all blocks (not just the contiguous prefix). */
    val downloadedBytes: Long get() = seekable.downloadedBytes

    @Throws(IOException::class)
    override fun readAt(offset: Long, length: Int): ByteArray = seekable.readAt(offset, length)

    @Throws(IOException::class)
    override fun awaitTotalBytes(): Long = seekable.awaitTotalBytes()

    override fun onVerifiedComplete(listener: () -> Unit): AutoCloseable =
        seekable.onVerifiedComplete(listener)

    override fun close() = seekable.close()
}
