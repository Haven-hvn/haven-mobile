package haven.mobile.core.domain

/**
 * Magic-byte sniffing of decrypted plaintext, used as a presentation fallback only.
 *
 * Records published without a usable mime (absent, `0`, octet-stream with an unknown
 * extension — seen in practice on `*.mp3.enc` uploads) resolve to [MediaKind.FILE] in
 * the catalogue, which reaches the viewer as a download tile even after a fully
 * successful fetch and decrypt. When the catalogue kind is FILE, the first bytes of
 * the *authenticated plaintext* identify the real format and choose the player.
 *
 * Rules (see workspace todo.md "Content sniffing as a mime fallback"):
 *  - Metadata first: a known catalogue kind always wins, even on disagreement.
 *    Sniffing runs only when the catalogue kind is [MediaKind.FILE], which is where
 *    both the mime and the extension already failed to identify the item.
 *  - Never on sealed bytes: callers pass bytes downstream of GCM authentication
 *    (a staged plaintext file, or a decrypted head chunk), never ciphertext.
 *  - Presentation only: a sniff result selects a viewer/player; it never affects
 *    storage, gating, or verification decisions.
 *  - A miss changes nothing: the item stays [MediaKind.FILE].
 */
object MimeSniffer {

    /** Bytes of head a caller needs to pass for every signature below (max reach is offset 12). */
    const val HEAD_BYTES = 64

    // Audio-only ISOBMFF major brands. M4V is deliberately absent: it is video in practice.
    private val AUDIO_BRANDS = setOf("M4A ", "M4B ", "M4P ")

    /**
     * The mime a head of decrypted plaintext sniffs as, or null on a miss (including
     * truncated/empty input — never throws).
     */
    fun sniffMime(head: ByteArray): String? {
        if (head.size >= 3 && head.u(0) == 0x49 && head.u(1) == 0x44 && head.u(2) == 0x33) return "audio/mpeg" // ID3
        if (isMp3FrameSync(head)) return "audio/mpeg"
        if (head.size >= 12 && head.ascii(0, 4) == "RIFF" && head.ascii(8, 12) == "WAVE") return "audio/wav"
        if (head.size >= 4 && head.ascii(0, 4) == "OggS") return "audio/ogg"
        if (head.size >= 4 && head.ascii(0, 4) == "fLaC") return "audio/flac"
        if (head.size >= 8 && head.ascii(4, 8) == "ftyp") return isoBmffMime(head.ascii(8, 12))
        if (head.size >= 4 && head.u(0) == 0x1A && head.u(1) == 0x45 && head.u(2) == 0xDF && head.u(3) == 0xA3) return "video/webm"
        if (head.size >= 8 && head.u(0) == 0x89 && head.u(1) == 0x50 && head.u(2) == 0x4E && head.u(3) == 0x47 &&
            head.u(4) == 0x0D && head.u(5) == 0x0A && head.u(6) == 0x1A && head.u(7) == 0x0A
        ) {
            return "image/png"
        }
        if (head.size >= 3 && head.u(0) == 0xFF && head.u(1) == 0xD8 && head.u(2) == 0xFF) return "image/jpeg"
        if (head.size >= 7 && head.ascii(0, 7) == "#EXTM3U") return "application/vnd.apple.mpegurl"
        if (head.size >= 4 && head.ascii(0, 4) == "GIF8") return "image/gif"
        if (head.size >= 4 && head.ascii(0, 4) == "%PDF") return "application/pdf"
        if (head.size >= 4 && head.u(0) == 0x50 && head.u(1) == 0x4B && head.u(2) == 0x03 && head.u(3) == 0x04) return "application/zip"
        return null
    }

    /** The [MediaKind] a sniffed mime presents as; null on a miss. Zip stays a file. */
    fun sniffKind(head: ByteArray): MediaKind? = when (val mime = sniffMime(head)) {
        null -> null
        "application/pdf" -> MediaKind.DOCUMENT
        else -> when (mime.substringBefore('/')) {
            "audio" -> MediaKind.AUDIO
            "video" -> MediaKind.VIDEO
            "image" -> MediaKind.IMAGE
            else -> MediaKind.FILE // application/zip and anything else: a download, as before
        }
    }

    /**
     * The kind to present an opened item as: the catalogue kind when it identified the
     * item (anything but FILE — mime enum or extension already decided it), otherwise
     * the sniffed kind, otherwise FILE. [head] must be decrypted plaintext head bytes.
     */
    fun presentationKind(catalogueKind: MediaKind, head: ByteArray): MediaKind =
        if (catalogueKind != MediaKind.FILE) catalogueKind else sniffKind(head) ?: MediaKind.FILE

    /** Raw MP3 frame sync: `FF` + top bits set, with valid (non-reserved) version and layer bits. */
    private fun isMp3FrameSync(head: ByteArray): Boolean {
        if (head.size < 2) return false
        if (head.u(0) != 0xFF || (head.u(1) and 0xE0) != 0xE0) return false
        val versionBits = (head.u(1) shr 3) and 0x3 // 01 is reserved
        val layerBits = (head.u(1) shr 1) and 0x3 // 00 is reserved
        return versionBits != 1 && layerBits != 0
    }

    private fun isoBmffMime(brand: String): String = when (brand) {
        in AUDIO_BRANDS -> "audio/mp4"
        else -> "video/mp4" // isom/iso2/avc1/mp41/mp42/… and any other ftyp-bearing brand
    }

    private fun ByteArray.u(index: Int): Int = this[index].toInt() and 0xFF

    private fun ByteArray.ascii(from: Int, until: Int): String =
        (from until until).map { this[it].toInt().toChar() }.joinToString("")
}
