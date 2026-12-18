package haven.mobile.feature.watch

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.writeBytes

/**
 * Chapter parsing for merged single-file albums: the Herald pipeline embeds one ID3 `CHAP`
 * per track plus a `CTOC` table, and the audio viewer turns them into a seekable track list.
 *
 * The headline fixture is not hand-built: it is the verbatim 171-byte tag ffmpeg 4.4.8
 * (`Lavf58.62.100`) wrote for a two-chapter MP3, so the happy path pins the real producer.
 * Everything else pins the parser's failure softness — chapters must never break playback.
 */
class ChaptersTest {

    @Test
    fun `real ffmpeg tag yields ordered titled chapters`() {
        val chapters = parseId3Chapters(REAL_FFMPEG_TAG)

        assertEquals(2, chapters.size)
        assertEquals(AudioChapter(startMs = 0L, title = "Track One", endMs = 2000L), chapters[0])
        assertEquals(AudioChapter(startMs = 2000L, title = "Track Two", endMs = 4000L), chapters[1])
    }

    @Test
    fun `ctoc order wins over storage order`() {
        val tag = tagV3(
            chapV3("ch0", 0, 5000, "First"),
            chapV3("ch1", 5000, 9000, "Second"),
            ctocV3("toc", listOf("ch1", "ch0")),
        )

        val chapters = parseId3Chapters(tag)

        assertEquals(listOf("Second", "First"), chapters.map { it.title })
        assertEquals(listOf(5000L, 0L), chapters.map { it.startMs })
    }

    @Test
    fun `chapters without a table sort by start time`() {
        val tag = tagV3(
            chapV3("late", 9000, 12000, "Late"),
            chapV3("early", 0, 3000, "Early"),
        )

        val chapters = parseId3Chapters(tag)

        assertEquals(listOf("Early", "Late"), chapters.map { it.title })
    }

    @Test
    fun `chapters missing from the table append by start time`() {
        val tag = tagV3(
            chapV3("ch0", 4000, 6000, "Unlisted"),
            chapV3("ch1", 0, 2000, "Listed"),
            ctocV3("toc", listOf("ch1")),
        )

        assertEquals(listOf("Listed", "Unlisted"), parseId3Chapters(tag).map { it.title })
    }

    @Test
    fun `v24 frame sizes read syncsafe`() {
        // A 200-char title pushes the TIT2 past 127 bytes, where syncsafe and plain u32
        // disagree — a plain-u32 read would overrun the CHAP and lose the title.
        val longTitle = "A".repeat(200)
        val tag = tagV4(chapV4("ch0", 0, 42000, longTitle))

        val chapters = parseId3Chapters(tag)

        assertEquals(1, chapters.size)
        assertEquals(longTitle, chapters[0].title)
    }

    @Test
    fun `utf16 chapter title decodes`() {
        val title = "Solitude".toByteArray(Charsets.UTF_16LE)
        val bom: ByteArray = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        val tit2 = frameV3("TIT2", byteArrayOf(0x01) + bom + title + byteArrayOf(0, 0))
        val tag = tagV3(chapFrameV3("ch0", 0, 3000, tit2))

        assertEquals("Solitude", parseId3Chapters(tag).single().title)
    }

    @Test
    fun `unsynchronised tag still parses`() {
        // ÿ is 0xFF in Latin-1, so the unsync encoding stores it as FF 00.
        val tit2 = frameV3("TIT2", byteArrayOf(0x00) + "AÿB".toByteArray(Charsets.ISO_8859_1))
        val chap = chapFrameV3("ch0", 0, 3000, tit2)
        val encoded = chap.flatMap { if (it == 0xFF.toByte()) listOf(it, 0.toByte()) else listOf(it) }
        val tag = tagHeader(major = 3, flags = 0x80, bodySize = encoded.size) + encoded.toByteArray()

        assertEquals("AÿB", parseId3Chapters(tag).single().title)
    }

    @Test
    fun `chapter without a title falls back to its element id`() {
        val tag = tagV3(chapFrameV3("ch7", 1000, 2000, ByteArray(0)))

        assertEquals(AudioChapter(startMs = 1000L, title = "ch7", endMs = 2000L), parseId3Chapters(tag).single())
    }

    @Test
    fun `non-chapter files parse as no chapters, never a crash`() {
        assertTrue(parseId3Chapters(ByteArray(0)).isEmpty())
        assertTrue(parseId3Chapters("not a tag at all........".toByteArray()).isEmpty())
        // v2.2: three-letter frames, no CHAP — nothing to find.
        assertTrue(parseId3Chapters(tagHeader(major = 2, flags = 0, bodySize = 0)).isEmpty())
        // Truncated mid-frame: the header promises more than the bytes hold.
        val tag = tagV3(chapV3("ch0", 0, 3000, "Cut"))
        assertTrue(parseId3Chapters(tag.copyOf(30)).isEmpty())
    }

    @Test
    fun `file read parses the tag without loading the audio`(@TempDir dir: Path) {
        val file = dir.resolve("album.mp3").toFile()
        // A megabyte of fake audio after the tag: the read must stop at the tag end.
        file.writeBytes(REAL_FFMPEG_TAG + ByteArray(1024 * 1024))

        val chapters = readId3Chapters(file)

        assertEquals(listOf("Track One", "Track Two"), chapters.map { it.title })
    }

    @Test
    fun `file read fails soft on missing or tiny files`(@TempDir dir: Path) {
        assertTrue(readId3Chapters(dir.resolve("absent.mp3").toFile()).isEmpty())
        val tiny = dir.resolve("tiny.mp3").toFile().apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertTrue(readId3Chapters(tiny).isEmpty())
    }

    @Test
    fun `chapter index tracks position across boundaries`() {
        val chapters = listOf(
            AudioChapter(0L, "One"),
            AudioChapter(2000L, "Two"),
            AudioChapter(4000L, "Three"),
        )

        assertEquals(0, chapterIndexAt(chapters, 0L))
        assertEquals(0, chapterIndexAt(chapters, 1999L))
        assertEquals(1, chapterIndexAt(chapters, 2000L))
        assertEquals(2, chapterIndexAt(chapters, 99_999L))
        assertEquals(0, chapterIndexAt(chapters, -50L))
    }

    @Test
    fun `chapter index needs no ordering and empties to none`() {
        val shuffled = listOf(AudioChapter(5000L, "B"), AudioChapter(0L, "A"))

        assertEquals(1, chapterIndexAt(shuffled, 100L))
        assertEquals(0, chapterIndexAt(shuffled, 6000L))
        assertEquals(-1, chapterIndexAt(emptyList(), 1000L))
    }

    @Test
    fun `chapter subframes extract endMs artist album and track number with top-level fallback`() {
        val topArtist = frameV4("TPE1", byteArrayOf(0x03) + "Album Artist".toByteArray(Charsets.UTF_8))
        val topAlbum = frameV4("TALB", byteArrayOf(0x03) + "LP Title".toByteArray(Charsets.UTF_8))
        val ch0Sub = tit2V4("Intro") +
            frameV4("TPE1", byteArrayOf(0x03) + "Guest Artist".toByteArray(Charsets.UTF_8)) +
            frameV4("TRCK", byteArrayOf(0x03) + "1/12".toByteArray(Charsets.UTF_8))
        val ch1Sub = tit2V4("Main") +
            frameV4("TRCK", byteArrayOf(0x03) + "2".toByteArray(Charsets.UTF_8))
        val tag = tagV4(
            topArtist,
            topAlbum,
            chapFrameV4("ch0", 0, 1500, ch0Sub),
            chapFrameV4("ch1", 1500, -1, ch1Sub),
        )

        val chapters = parseId3Chapters(tag)

        assertEquals(2, chapters.size)
        assertEquals(
            AudioChapter(
                startMs = 0L,
                title = "Intro",
                endMs = 1500L,
                artist = "Guest Artist",
                album = "LP Title",
                trackNumber = 1,
            ),
            chapters[0],
        )
        assertEquals(
            AudioChapter(
                startMs = 1500L,
                title = "Main",
                endMs = null,
                artist = "Album Artist",
                album = "LP Title",
                trackNumber = 2,
            ),
            chapters[1],
        )
        val meta = parseId3TagMetadata(tag)
        assertEquals("Album Artist", meta.artist)
        assertEquals("LP Title", meta.album)
    }

    @Test
    fun `v24 per-frame unsync and data-length-indicator flags parse cleanly`() {
        // ÿ is 0xFF in Latin-1; with per-frame unsync (0x0002), FF becomes FF 00.
        val rawTitle = byteArrayOf(0x00) + "XÿY".toByteArray(Charsets.ISO_8859_1)
        val unsyncedTitle = rawTitle.flatMap { if (it == 0xFF.toByte()) listOf(it, 0.toByte()) else listOf(it) }.toByteArray()
        val dli = syncsafe(rawTitle.size)
        val tit2 = frameV4("TIT2", dli + unsyncedTitle, flags = 0x0003)
        val tag = tagV4(chapFrameV4("ch0", 0, 5000, tit2))

        val chapter = parseId3Chapters(tag).single()
        assertEquals("XÿY", chapter.title)
        assertEquals(5000L, chapter.endMs)
    }

    @Test
    fun `readId3Chapters rejects non-ID3 file without reading declared size`(@TempDir dir: Path) {
        val file = dir.resolve("not-id3.bin").toFile()
        // Bytes 6..9 look like a valid 8MB syncsafe tag size, but magic is NOT "ID3".
        val fakeHeader = "XXXX\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + syncsafe(8 * 1024 * 1024)
        file.writeBytes(fakeHeader + ByteArray(64))

        assertTrue(readId3Chapters(file).isEmpty())
    }

    @Test
    fun `duplicate startMs chapters keep distinct chapter indices in queue`() {
        val album = AlbumTracks(
            albumId = "a1",
            albumTitle = "Test Album",
            filePath = "/tmp/a1.mp3",
            chapters = listOf(
                AudioChapter(startMs = 0L, title = "Same"),
                AudioChapter(startMs = 0L, title = "Same"),
            ),
        )

        val queue = buildAlbumQueue(album, shuffled = false, durationMs = 10_000L)

        assertEquals(listOf(0, 1), queue.map { it.chapterIndex })
        assertEquals(listOf(null, 10_000L), queue.map { it.endMs })
    }

    // ── Fixture builders ────────────────────────────────────────────────────────────

    private fun tagHeader(major: Int, flags: Int, bodySize: Int): ByteArray {
        val header = "ID3".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(major.toByte(), 0, flags.toByte())
        return header + syncsafe(bodySize)
    }

    private fun tagV3(vararg frames: ByteArray): ByteArray {
        val body = frames.reduce { acc, frame -> acc + frame }
        return tagHeader(major = 3, flags = 0, bodySize = body.size) + body
    }

    private fun tagV4(vararg frames: ByteArray): ByteArray {
        val body = frames.reduce { acc, frame -> acc + frame }
        return tagHeader(major = 4, flags = 0, bodySize = body.size) + body
    }

    private fun frameV3(id: String, data: ByteArray): ByteArray =
        id.toByteArray(Charsets.ISO_8859_1) + u32(data.size) + byteArrayOf(0, 0) + data

    private fun frameV4(id: String, data: ByteArray, flags: Int = 0): ByteArray =
        id.toByteArray(Charsets.ISO_8859_1) + syncsafe(data.size) +
            byteArrayOf((flags shr 8).toByte(), flags.toByte()) + data

    private fun tit2V3(title: String): ByteArray =
        frameV3("TIT2", byteArrayOf(0x03) + title.toByteArray(Charsets.UTF_8) + byteArrayOf(0))

    private fun tit2V4(title: String): ByteArray =
        frameV4("TIT2", byteArrayOf(0x03) + title.toByteArray(Charsets.UTF_8) + byteArrayOf(0))

    private fun chapFrameV3(elementId: String, startMs: Int, endMs: Int, subframes: ByteArray): ByteArray {
        val body = elementId.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) +
            u32(startMs) + u32(endMs) + u32(-1) + u32(-1) + subframes
        return frameV3("CHAP", body)
    }

    private fun chapV3(elementId: String, startMs: Int, endMs: Int, title: String): ByteArray =
        chapFrameV3(elementId, startMs, endMs, tit2V3(title))

    private fun chapFrameV4(elementId: String, startMs: Int, endMs: Int, subframes: ByteArray): ByteArray {
        val body = elementId.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0) +
            u32(startMs) + u32(endMs) + u32(-1) + u32(-1) + subframes
        return frameV4("CHAP", body)
    }

    private fun chapV4(elementId: String, startMs: Int, endMs: Int, title: String): ByteArray =
        chapFrameV4(elementId, startMs, endMs, tit2V4(title))

    private fun ctocV3(elementId: String, entries: List<String>): ByteArray {
        var body = elementId.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0x03, entries.size.toByte())
        for (entry in entries) body += entry.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0)
        return frameV3("CTOC", body)
    }

    private fun u32(value: Int): ByteArray = byteArrayOf(
        (value shr 24).toByte(), (value shr 16).toByte(), (value shr 8).toByte(), value.toByte(),
    )

    private fun syncsafe(value: Int): ByteArray = byteArrayOf(
        (value shr 21).toByte(), (value shr 14).toByte(), (value shr 7).toByte(), value.toByte(),
    )

    companion object {
        private fun hex(text: String): ByteArray {
            val clean = text.filterNot { it.isWhitespace() }
            return ByteArray(clean.length / 2) { clean.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        }

        /**
         * Verbatim tag ffmpeg 4.4.8 wrote for a two-chapter MP3 (2s + 2s sine tones,
         * "Track One" / "Track Two"): ID3v2.4, `TSSE` + `CTOC` + two `CHAP`, 10 bytes
         * of padding. Regenerate with any ffmpeg: concat two MP3s, attach an
         * FFMETADATA chapter file, take the first 171 bytes.
         */
        private val REAL_FFMPEG_TAG = hex(
            "49443304000000000121545353450000000f0000034c61766635382e37362e31" +
                "30300043544f430000000e0000746f6300030263683000636831004348415000" +
                "00002900006368300000000000000007d0ffffffffffffffff54495432000000" +
                "0b000003547261636b204f6e65004348415000000029000063683100000007d0" +
                "00000fa0ffffffffffffffff544954320000000b000003547261636b2054776f" +
                "0000000000000000000000",
        )
    }
}
